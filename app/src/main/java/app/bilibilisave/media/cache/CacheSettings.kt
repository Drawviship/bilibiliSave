package app.bilibilisave.media.cache

import android.content.Context
import android.content.SharedPreferences
import app.bilibilisave.core.model.DanmakuFilter

/**
 * User-tunable prefetch policy.
 *
 * The quota is read live by [AdaptiveEvictor] on every eviction decision, so
 * [VodCache.updateQuota] applies a change immediately (see the settings screen).
 */
class CacheSettings private constructor(private val prefs: SharedPreferences) {

    var autoPrefetch: Boolean
        get() = prefs.getBoolean(KEY_AUTO, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO, value).apply()

    /** How many cards from the head of each feed page are queued. */
    var prefetchCount: Int
        get() = prefs.getInt(KEY_COUNT, DEFAULT_COUNT)
        set(value) = prefs.edit().putInt(KEY_COUNT, value).apply()

    /** Videos longer than this are skipped (they would eat the whole quota). */
    var maxDurationMinutes: Int
        get() = prefs.getInt(KEY_MAX_DURATION, DEFAULT_MAX_DURATION)
        set(value) = prefs.edit().putInt(KEY_MAX_DURATION, value).apply()

    /** Only prefetch on unmetered/Wi-Fi networks. */
    var wifiOnly: Boolean
        get() = prefs.getBoolean(KEY_WIFI_ONLY, true)
        set(value) = prefs.edit().putBoolean(KEY_WIFI_ONLY, value).apply()

    /**
     * Total connections the prefetcher may use for one video: `threads - 1` byte ranges for the
     * video plus one stream for the audio. `1` disables range splitting entirely.
     */
    var downloadThreads: Int
        get() = prefs.getInt(KEY_DOWNLOAD_THREADS, DEFAULT_DOWNLOAD_THREADS)
            .coerceIn(1, MAX_DOWNLOAD_THREADS)
        set(value) = prefs.edit()
            .putInt(KEY_DOWNLOAD_THREADS, value.coerceIn(1, MAX_DOWNLOAD_THREADS))
            .apply()

    /** Disk quota in GB. */
    var quotaGb: Int
        get() = prefs.getInt(KEY_QUOTA_GB, DEFAULT_QUOTA_GB)
        set(value) = prefs.edit().putInt(KEY_QUOTA_GB, value).apply()

    /** Drop the cached file as soon as the video has been watched. */
    var deleteAfterWatch: Boolean
        get() = prefs.getBoolean(KEY_DELETE_AFTER_WATCH, false)
        set(value) = prefs.edit().putBoolean(KEY_DELETE_AFTER_WATCH, value).apply()

    /** Which recommendation pipeline feeds the home page. */
    var feedSource: app.bilibilisave.core.model.FeedSource
        get() = app.bilibilisave.core.model.FeedSource.fromStorage(prefs.getString(KEY_FEED_SOURCE, "pc"))
        set(value) = prefs.edit().putString(KEY_FEED_SOURCE, value.storageValue).apply()

    /** Whether the danmaku layer is drawn in the player. Persisted across sessions. */
    var danmakuEnabled: Boolean
        get() = prefs.getBoolean(KEY_DANMAKU, true)
        set(value) = prefs.edit().putBoolean(KEY_DANMAKU, value).apply()

    /**
     * Danmaku shielding rules (quality weight, layout type, keywords).
     *
     * Stored as flat keys rather than a serialised blob so a bad value in one field cannot wipe
     * the rest, and so the "默认屏蔽等级" could later be edited from the settings screen directly.
     */
    var danmakuFilter: DanmakuFilter
        get() = DanmakuFilter(
            minWeight = prefs.getInt(KEY_DM_MIN_WEIGHT, 0)
                .coerceIn(0, DanmakuFilter.MAX_WEIGHT),
            hideScroll = prefs.getBoolean(KEY_DM_HIDE_SCROLL, false),
            hideTop = prefs.getBoolean(KEY_DM_HIDE_TOP, false),
            hideBottom = prefs.getBoolean(KEY_DM_HIDE_BOTTOM, false),
            keywords = prefs.getString(KEY_DM_KEYWORDS, "").orEmpty()
                .split(',', '，', '\n', ';', '；')
                .map { it.trim() }
                .filter { it.isNotEmpty() },
        )
        set(value) {
            prefs.edit()
                .putInt(KEY_DM_MIN_WEIGHT, value.minWeight.coerceIn(0, DanmakuFilter.MAX_WEIGHT))
                .putBoolean(KEY_DM_HIDE_SCROLL, value.hideScroll)
                .putBoolean(KEY_DM_HIDE_TOP, value.hideTop)
                .putBoolean(KEY_DM_HIDE_BOTTOM, value.hideBottom)
                .putString(KEY_DM_KEYWORDS, value.keywords.joinToString(","))
                .apply()
        }

    /**
     * Cap for the 简介 + comment cache, in MB. `0` turns comment caching off entirely.
     *
     * Kept separate from the video quota because the two have wildly different value densities:
     * a page of comments is ~30KB, a video is hundreds of MB.
     */
    var commentCacheMb: Int
        get() = prefs.getInt(KEY_COMMENT_MB, DEFAULT_COMMENT_MB)
        set(value) = prefs.edit().putInt(KEY_COMMENT_MB, value).apply()

    /** Cache the uploader's avatar on disk so it survives offline playback. */
    var cacheUpAvatar: Boolean
        get() = prefs.getBoolean(KEY_UP_AVATAR, true)
        set(value) = prefs.edit().putBoolean(KEY_UP_AVATAR, value).apply()

    /**
     * Prefetch the account's favorite folders into the cache.
     *
     * Off by default: turning it on means "download what I collected", which can consume the whole
     * quota on its own. When on, the worker walks the folders newest-first and feeds the same queue
     * the feed refill uses, so the budget/eviction/playback-yield rules still apply.
     */
    var prefetchFavorites: Boolean
        get() = prefs.getBoolean(KEY_PREFETCH_FAVORITES, false)
        set(value) = prefs.edit().putBoolean(KEY_PREFETCH_FAVORITES, value).apply()

    /** Prefetch 稍后再看. Same semantics as [prefetchFavorites]; both can be on at once. */
    var prefetchToView: Boolean
        get() = prefs.getBoolean(KEY_PREFETCH_TOVIEW, false)
        set(value) = prefs.edit().putBoolean(KEY_PREFETCH_TOVIEW, value).apply()

    /**
     * Whether the UI animates at all.
     *
     * Kept next to the cache policy because this is the only settings store the app has. Android's
     * animator duration scale is honoured separately (see `MotionProvider`): switching this off
     * makes every screen snap, which is also what "remove animations" should do.
     *
     * Exposed as a flow as well: the settings screen writes it and the app root reads it, and the
     * two are far apart in the tree. Without an observable the switch would only take effect after
     * the activity was recreated.
     */
    var uiMotion: Boolean
        get() = _uiMotion.value
        set(value) {
            prefs.edit().putBoolean(KEY_UI_MOTION, value).apply()
            _uiMotion.value = value
        }

    private val _uiMotion = kotlinx.coroutines.flow.MutableStateFlow(true)
    val uiMotionFlow: kotlinx.coroutines.flow.StateFlow<Boolean> = _uiMotion

    init {
        _uiMotion.value = prefs.getBoolean(KEY_UI_MOTION, true)
    }

    val commentCacheBytes: Long get() = commentCacheMb.toLong() * 1024 * 1024

    val quotaBytes: Long get() = quotaGb.toLong() * 1024 * 1024 * 1024

    companion object {
        private const val KEY_AUTO = "auto_prefetch"
        private const val KEY_COUNT = "prefetch_count"
        private const val KEY_MAX_DURATION = "max_duration_minutes"
        private const val KEY_WIFI_ONLY = "wifi_only"
        private const val KEY_QUOTA_GB = "quota_gb"
        private const val KEY_DELETE_AFTER_WATCH = "delete_after_watch"
        private const val KEY_FEED_SOURCE = "feed_source"
        private const val KEY_DANMAKU = "danmaku_enabled"
        private const val KEY_DM_MIN_WEIGHT = "danmaku_min_weight"
        private const val KEY_DM_HIDE_SCROLL = "danmaku_hide_scroll"
        private const val KEY_DM_HIDE_TOP = "danmaku_hide_top"
        private const val KEY_DM_HIDE_BOTTOM = "danmaku_hide_bottom"
        private const val KEY_DM_KEYWORDS = "danmaku_keywords"
        private const val KEY_COMMENT_MB = "comment_cache_mb"
        private const val KEY_UP_AVATAR = "cache_up_avatar"
        private const val KEY_DOWNLOAD_THREADS = "download_threads"
        private const val KEY_UI_MOTION = "ui_motion"
        private const val KEY_PREFETCH_FAVORITES = "prefetch_favorites"
        private const val KEY_PREFETCH_TOVIEW = "prefetch_toview"

        const val DEFAULT_COUNT = 8
        const val DEFAULT_MAX_DURATION = 20
        const val DEFAULT_QUOTA_GB = 3
        const val DEFAULT_COMMENT_MB = 50
        const val DEFAULT_DOWNLOAD_THREADS = 4
        const val MAX_DOWNLOAD_THREADS = 8

        val THREAD_OPTIONS = listOf(1, 2, 4, 6, 8)
        val COUNT_OPTIONS = listOf(3, 5, 8, 12)
        val DURATION_OPTIONS = listOf(10, 20, 30, 60)
        val QUOTA_OPTIONS = listOf(1, 2, 3, 5, 10)
        val COMMENT_MB_OPTIONS = listOf(0, 20, 50, 100, 200)

        @Volatile
        private var instance: CacheSettings? = null

        fun get(context: Context): CacheSettings = instance ?: synchronized(this) {
            instance ?: CacheSettings(
                context.applicationContext.getSharedPreferences("bili_cache_settings", Context.MODE_PRIVATE),
            ).also { instance = it }
        }
    }
}
