package app.bilibilisave.di

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import app.bilibilisave.core.net.BiliCookieJar
import app.bilibilisave.core.net.BiliHttp
import app.bilibilisave.core.net.WbiSigner
import app.bilibilisave.core.model.FeedItem
import app.bilibilisave.data.AccountStore
import app.bilibilisave.data.BiliApi
import app.bilibilisave.media.cache.CacheRetention
import app.bilibilisave.media.cache.CacheSettings
import app.bilibilisave.media.cache.CachedMetaStore
import app.bilibilisave.media.cache.CommentStore
import app.bilibilisave.media.cache.DanmakuStore
import app.bilibilisave.media.cache.DislikeStore
import app.bilibilisave.media.cache.PlaybackGuard
import app.bilibilisave.media.cache.PrefetchQueue
import app.bilibilisave.media.cache.PrefetchScheduler
import app.bilibilisave.media.cache.VodCache
import app.bilibilisave.media.cache.WatchHistory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/**
 * Minimal service locator. Koin is intentionally deferred until the module layout is split;
 * there are only a handful of singletons right now.
 */
object ServiceLocator {

    lateinit var cookieJar: BiliCookieJar
        private set

    lateinit var httpClient: OkHttpClient
        private set

    lateinit var wbiSigner: WbiSigner
        private set

    lateinit var api: BiliApi
        private set

    lateinit var settings: CacheSettings
        private set

    private lateinit var appContext: Context

    @Volatile
    private var initialized = false

    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val app = context.applicationContext
            appContext = app
            val prefs = app.getSharedPreferences("bili_cookies", Context.MODE_PRIVATE)
            cookieJar = BiliCookieJar(prefs)
            httpClient = BiliHttp.createClient(cookieJar)
            wbiSigner = WbiSigner(httpClient)
            api = BiliApi(httpClient, wbiSigner, cookieJar)
            settings = CacheSettings.get(app)
            AccountStore.init(app)
            VodCache.init(app, settings.quotaBytes)
            CachedMetaStore.init(app)
            DanmakuStore.init(app)
            CommentStore.init(app, settings.commentCacheBytes)
            WatchHistory.init(app)
            DislikeStore.init(app)
            PrefetchQueue.init(app)
            initialized = true
        }
    }

    /**
     * Records what the user actually sees on the 推荐 page.
     *
     * The feed no longer feeds the cache queue: the home stream and the cache stream are kept
     * apart on purpose (a cached copy of what is already on screen is worth nothing). The worker
     * pulls its own pages, so all this call does is renew the retention clock — a cached video
     * that shows up on the feed stays, one that never shows up ages out.
     */
    fun observeFeedPage(items: List<FeedItem>) {
        if (!initialized) return
        CacheRetention.observeFeed(items.map { it.videoKey })
        // Browsing is a good moment to make sure the filler is alive (it may have finished a run
        // while the cache was below its target), but it never decides *what* gets cached.
        PrefetchScheduler.ensureScheduled(appContext)
    }

    /**
     * Makes sure the background filler is running. Called from Application.onCreate so caching
     * resumes on app start even when the queue is empty and the user has not refreshed yet.
     *
     * `force = true`: a work request that is waiting out its backoff must be replaced, otherwise
     * the unique work stays parked (`KEEP` no-ops) and the cache queue never moves again.
     */
    fun ensureBackgroundFill() {
        if (!initialized) return
        PrefetchScheduler.ensureScheduled(appContext, force = true)
    }

    /**
     * Reconciles the byte cache with [app.bilibilisave.media.cache.CachedMetaStore] in the
     * background.
     *
     * The LRU evictor deletes bytes on its own, and playback streams bytes no metadata knows
     * about. Both leave data that the cache screen cannot show or free, so a cold start is the
     * natural point to resynchronise. Runs off the main thread and stands down while a player is
     * open, since that is the one moment we know the cache is being written right now.
     */
    fun scheduleCacheMaintenance() {
        if (!initialized) return
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            if (PlaybackGuard.isActive) return@launch
            runCatching { VodCache.reconcile() }
            // Retention runs after the cleanup: acting on ghost rows first keeps the ranking
            // from counting entries whose bytes are already gone.
            runCatching { CacheRetention.sweep(appContext) }
        }
    }

    /**
     * Re-validates the stored session against `/x/web-interface/nav` in the background.
     *
     * The cookie jar — not the cached [app.bilibilisave.core.model.Account] — is the source of
     * truth, so this runs on every cold start: it fills in the profile after a restored session
     * and clears a session the server has already rejected.
     */
    fun refreshAccount() {
        if (!initialized) return
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            val nav = runCatching { api.navInfo() }.getOrNull() ?: return@launch
            AccountStore.updateFromNav(nav)
        }
    }

    /**
     * Signs out: invalidates the session server-side (best effort) and wipes the local session
     * cookies. The device identity (`buvid3` / `_uuid`) is kept so the client stays consistent
     * with what the server already knows.
     */
    suspend fun logout() {
        runCatching { api.logout() }
        cookieJar.clearSession()
        AccountStore.clear()
    }

    /** True when the active network is Wi-Fi or otherwise unmetered. */
    fun isUnmetered(context: Context = appContext): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    /**
     * True when a network with actual internet access is available.
     *
     * Lets the player turn "connection closed" into a sentence a human can act on: being offline
     * without a cached copy is not an app failure.
     */
    fun isOnline(context: Context = appContext): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }
}
