package app.bilibilisave.media.cache

import android.content.Context
import android.util.Log
import app.bilibilisave.core.model.FavMedia
import app.bilibilisave.data.AccountStore
import app.bilibilisave.data.BiliApi
import app.bilibilisave.di.ServiceLocator

/**
 * Turns the account's own lists (favorite folders, 稍后再看) into prefetch sources.
 *
 * This is the "subscription" half of the cache: the recommendation feed is *guessed* content,
 * while these are videos the user explicitly said "keep this". Both sources are opt-in
 * ([CacheSettings.prefetchFavorites] / [CacheSettings.prefetchToView]) because downloading a whole
 * favorites folder without being asked would eat the quota the user set aside for the feed.
 *
 * The sources plug into the existing pipeline instead of bypassing it: they enqueue through
 * [PrefetchQueue.submitExtra], so the budget, entry cap, duration cap, eviction and playback-yield
 * rules all still apply. Only the *selection* of what to download changes.
 *
 * Fetches are rate-limited to one pass per source per [MIN_INTERVAL_MS]: these lists change when
 * the user changes them, not between two worker runs, and hammering the endpoints would only add
 * risk-control exposure for data that is already in the queue.
 */
object CollectionPrefetch {

    private const val TAG = "CollectionPrefetch"
    private const val PREFS = "bili_collection_prefetch"

    private const val KEY_FAV_AT = "fav_at"
    private const val KEY_TOVIEW_AT = "toview_at"
    private const val KEY_FAV_FOLDER_INDEX = "fav_folder_index"
    private const val KEY_FAV_PAGE_PREFIX = "fav_page_"

    /** Favorites / watch-later change only when the user acts, so this can be generous. */
    private const val MIN_INTERVAL_MS = 10 * 60 * 1000L

    /** Upper bound on favorite-folder requests per refill pass (one call each). */
    private const val MAX_FOLDER_REQUESTS = 3

    /**
     * Video keys currently in the account's lists.
     *
     * [CacheRetention] reads this: "still favorited" is a much stronger keep-signal than "was on
     * the recommendation feed a day ago", and without it the retention sweep would quietly delete
     * exactly the videos the user curated.
     */
    @Volatile
    var watchedKeys: Set<String> = emptySet()
        private set

    private var favoriteKeys: Set<String> = emptySet()
    private var toViewKeys: Set<String> = emptySet()

    /**
     * Queues up to [limit] videos from the enabled collection sources.
     *
     * @return how many jobs were queued (0 when nothing new, disabled, logged out or offline).
     */
    suspend fun refill(context: Context, api: BiliApi, limit: Int): Int {
        val settings = ServiceLocator.settings
        val mid = AccountStore.current.mid
        // Turning a source off releases its retention protection immediately.
        if (!settings.prefetchFavorites) favoriteKeys = emptySet()
        if (!settings.prefetchToView) toViewKeys = emptySet()
        publishKeys()
        if (mid <= 0 || limit <= 0) return 0
        if (!settings.prefetchFavorites && !settings.prefetchToView) return 0

        val maxDuration = settings.maxDurationMinutes * 60L
        var queued = 0
        if (settings.prefetchFavorites && queued < limit) {
            queued += refillFavorites(context, api, limit - queued, maxDuration, mid)
        }
        if (settings.prefetchToView && queued < limit) {
            queued += refillToView(context, api, limit - queued, maxDuration)
        }
        publishKeys()
        return queued
    }

    private fun publishKeys() {
        watchedKeys = favoriteKeys + toViewKeys
    }

    /**
     * Walks favorite folders round-robin, one page per folder per pass.
     *
     * Round-robin instead of "always the default folder": a user with three folders would
     * otherwise only ever get the first one downloaded.
     */
    private suspend fun refillFavorites(
        context: Context,
        api: BiliApi,
        limit: Int,
        maxDurationSeconds: Long,
        mid: Long,
    ): Int {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - prefs.getLong(KEY_FAV_AT, 0L) < MIN_INTERVAL_MS) return 0
        val folders = runCatching { api.favFolders(mid) }.getOrNull().orEmpty()
        if (folders.isEmpty()) {
            prefs.edit().putLong(KEY_FAV_AT, now).apply()
            return 0
        }

        val startIndex = prefs.getInt(KEY_FAV_FOLDER_INDEX, 0).coerceIn(0, folders.lastIndex)
        val candidates = ArrayList<FavMedia>()
        var requests = 0
        var offset = 0
        while (requests < MAX_FOLDER_REQUESTS && offset < folders.size) {
            val folder = folders[(startIndex + offset) % folders.size]
            val pageKey = KEY_FAV_PAGE_PREFIX + folder.id
            val page = prefs.getInt(pageKey, 1).coerceAtLeast(1)
            requests++
            val result = runCatching { api.favResources(folder.id, page) }.getOrNull()
            if (result != null) {
                candidates += result.medias
                // Advance the folder's page; wrap back to 1 once the whole folder was walked.
                prefs.edit()
                    .putInt(pageKey, if (result.hasMore) page + 1 else 1)
                    .apply()
            }
            offset++
            if (candidates.size >= limit * 4) break
        }
        if (candidates.isEmpty()) {
            prefs.edit().putLong(KEY_FAV_AT, now).apply()
            return 0
        }

        favoriteKeys = candidates.map { it.videoKey }.toSet()
        // Newest favorite first: that is the one the user most likely wants next.
        val items = candidates
            .sortedByDescending { it.favTime }
            .map { it.toFeedItem() }
        val added = PrefetchQueue.submitExtra(
            context = context,
            items = items,
            limit = limit,
            maxDurationSeconds = maxDurationSeconds,
            tag = "fav",
        )
        prefs.edit()
            .putLong(KEY_FAV_AT, now)
            .putInt(KEY_FAV_FOLDER_INDEX, (startIndex + requests) % folders.size)
            .apply()
        Log.i(TAG, "favorites pass folders=${folders.size} candidates=${candidates.size} queued=$added")
        return added
    }

    private suspend fun refillToView(
        context: Context,
        api: BiliApi,
        limit: Int,
        maxDurationSeconds: Long,
    ): Int {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - prefs.getLong(KEY_TOVIEW_AT, 0L) < MIN_INTERVAL_MS) return 0
        val page = runCatching { api.toView(page = 1) }.getOrNull()
        prefs.edit().putLong(KEY_TOVIEW_AT, now).apply()
        if (page == null || page.items.isEmpty()) return 0

        toViewKeys = page.items.map { it.videoKey }.toSet()
        // Most recently added first: 稍后再看 is an "I meant to watch this" queue.
        val items = page.items
            .sortedByDescending { it.addAt }
            .map { it.toFeedItem() }
        val added = PrefetchQueue.submitExtra(
            context = context,
            items = items,
            limit = limit,
            maxDurationSeconds = maxDurationSeconds,
            tag = "toview",
        )
        Log.i(TAG, "toview pass candidates=${page.items.size} queued=$added")
        return added
    }
}
