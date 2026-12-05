package app.bilibilisave.media.cache

import android.content.Context
import android.util.Log

/**
 * Retention policy for prefetched videos — "the cache follows the recommendation feed".
 *
 * The cache exists to make the *current* feed open instantly. A video that has slid off the feed
 * is unlikely to be opened from there again, so its value decays with time since it was last
 * seen in the feed ([CachedMeta.lastSeenAt]) rather than with how long ago it was downloaded.
 * Concretely:
 *
 *  - every feed refresh calls [observeFeed]; entries still on screen are renewed, the rest
 *    accumulate [CachedMeta.missStreak];
 *  - a video that is clearly gone (several refreshes in a row, and unseen for half a day) is
 *    released even when there is space left, so "待看" stops growing into the hundreds;
 *  - the newest entries (still on the feed, or played in the last day) are the last to go when
 *    the quota or the entry cap is under pressure;
 *  - a hard entry cap and a minimum keep count bound both ends.
 *
 * Everything is cheap enough to run at the end of each prefetch round.
 */
object CacheRetention {

    private const val TAG = "CacheRetention"

    /** Seen in the feed within this window ⇒ still "hot". */
    private const val HOT_WINDOW_MS = 6L * 60 * 60 * 1000

    /** Unseen for longer than this AND missing from several refreshes ⇒ safe to release. */
    private const val STALE_AFTER_MS = 12L * 60 * 60 * 1000

    /** How many consecutive feed refreshes a video may miss before it counts as gone. */
    private const val MISS_LIMIT = 3

    /** Never let automatic cleanup hollow the cache out entirely. */
    private const val MIN_KEEP = 8

    /** Safety valve: the feed can be refreshed forever, the cache list should not. */
    private const val MAX_ENTRIES = 60

    /**
     * Start reclaiming when usage crosses this fraction of the quota…
     *
     * This is only a floor: the real line is the higher of this and the prefetcher's own target
     * ([PrefetchBudget], `quota - one video`). A fixed line below that target makes every sweep
     * delete what the very next worker run downloads again.
     */
    private const val PRESSURE_RATIO = 0.95

    /** …and stop once it is back under this one. */
    private const val TARGET_RATIO = 0.9

    /** A video played this recently is off-limits for automatic eviction. */
    private const val PLAYED_GRACE_MS = 24L * 60 * 60 * 1000

    /** Don't rewrite the index on every progress tick while playing. */
    private const val PLAY_TOUCH_INTERVAL_MS = 10L * 60 * 1000

    /**
     * Renews entries that are still on the feed and counts a miss for the rest.
     *
     * Called from the feed after each page load (refresh and "load more"): a refreshed feed is
     * the single best signal of what the user may open next.
     */
    fun observeFeed(keys: Collection<String>) {
        if (!VodCache.isInitialized() || keys.isEmpty()) return
        val now = System.currentTimeMillis()
        val seen = keys.toHashSet()
        // Still listed in the user's favorites / 稍后再看: a much stronger keep-signal than "it was
        // on the feed a day ago", so these entries never accumulate a miss streak.
        val curated = CollectionPrefetch.watchedKeys
        for (meta in CachedMetaStore.all()) {
            CachedMetaStore.touch(meta.bvid) {
                if (it.bvid in seen || it.bvid in curated) {
                    it.copy(lastSeenAt = now, missStreak = 0)
                } else if (it.lastSeenAt > 0L) {
                    // Only entries that were actually shown at some point can "slide off" the
                    // feed. A prefetch from page 7 was never on it — counting those misses
                    // deleted every deep-page download after three home refreshes.
                    it.copy(missStreak = it.missStreak + 1)
                } else {
                    it
                }
            }
        }
    }

    /** A cached video was opened in the player: it is valuable again, regardless of the feed. */
    fun notePlayed(videoKey: String) {
        if (!VodCache.isInitialized()) return
        val now = System.currentTimeMillis()
        CachedMetaStore.touch(videoKey) {
            if (now - it.lastSeenAt < PLAY_TOUCH_INTERVAL_MS) it
            else it.copy(lastSeenAt = now, missStreak = 0)
        }
    }

    /**
     * Releases entries that no longer justify their disk space.
     *
     * Stops entirely while a player is open: playback reads from the very files being deleted,
     * and the worker is supposed to yield to the foreground anyway.
     *
     * @return number of videos removed
     */
    fun sweep(context: Context): Int {
        val victims = plan(context)
        if (victims.isEmpty()) return 0
        val before = VodCache.sizeBytes()
        for (meta in victims) VodCache.removeCached(meta)
        Log.i(
            TAG,
            "sweep: removed=${victims.size} left=${CachedMetaStore.size()} " +
                "size=${before / 1024 / 1024}MB->${VodCache.sizeBytes() / 1024 / 1024}MB",
        )
        return victims.size
    }

    /**
     * True when [sweep] would release at least one entry right now.
     *
     * Exists so the scheduler can tell "the quota is full because everything in it is worth
     * keeping" apart from "the quota is full but a cleanup would free room". Without that
     * distinction a full cache deadlocks: [PrefetchScheduler] refuses to schedule, so the worker
     * never runs, and the only sweep is the one at the top of the worker — which therefore never
     * happens either. The visible symptom is the prefetcher going quiet forever with no message.
     *
     * Cheap enough to call on a feed page load: it walks the metadata rows, not the disk.
     */
    fun hasSweepable(context: Context): Boolean = plan(context).isNotEmpty()

    /**
     * Decides what [sweep] would remove, without removing anything.
     *
     * Split out from [sweep] so the decision can be inspected before it is acted on (see
     * [hasSweepable]). The three rules below are ordered by how sure we are that the entry is
     * worthless, and each one re-checks the running totals that the previous rules changed.
     */
    private fun plan(context: Context): List<CachedMeta> {
        if (!VodCache.isInitialized() || PlaybackGuard.isActive) return emptyList()
        val entries = CachedMetaStore.all()
        if (entries.isEmpty()) return emptyList()

        val now = System.currentTimeMillis()
        val quota = CacheSettings.get(context).quotaBytes
        val history = WatchHistory.all()
        val curated = CollectionPrefetch.watchedKeys

        fun rank(meta: CachedMeta): Int {
            if (meta.bvid in curated) return 2
            val record = history[meta.bvid]
            if (record != null && now - record.watchedAt < PLAYED_GRACE_MS) return 3
            val unseenFor = now - meta.lastSeenAt
            return when {
                unseenFor < HOT_WINDOW_MS -> 2
                unseenFor < STALE_AFTER_MS -> 1
                else -> 0
            }
        }

        // Lowest value first: cold and long-missed entries are the first to go.
        val candidates = entries
            .map { it to rank(it) }
            .sortedWith(compareBy({ it.second }, { it.first.lastSeenAt }))

        var count = entries.size
        var sizeBytes = VodCache.sizeBytes()
        val victims = ArrayList<CachedMeta>()
        val gone = HashSet<String>()

        fun take(meta: CachedMeta) {
            victims += meta
            gone += meta.bvid
            count--
            sizeBytes -= VodCache.metaSizeBytes(meta)
        }

        // 1. Slid off the feed: useful to nobody, and it would otherwise sit there for weeks.
        for ((meta, value) in candidates) {
            if (count <= MIN_KEEP) break
            if (value > 0 || meta.missStreak < MISS_LIMIT) continue
            if (meta.bvid in curated) continue
            // A row with no `lastSeenAt` was never shown on the feed (or is legacy data); it must
            // not be reaped by the "slid off the feed" rule.
            if (meta.lastSeenAt <= 0L) continue
            if (now - meta.lastSeenAt < STALE_AFTER_MS) continue
            take(meta)
        }

        // 2. Entry cap: keeps the list browsable even when each video is tiny.
        if (count > MAX_ENTRIES) {
            for ((meta, value) in candidates) {
                if (count <= MAX_ENTRIES) break
                if (value >= 3 || meta.bvid in gone || meta.bvid in curated) continue
                take(meta)
            }
        }

        // 3. Quota pressure: free up to the target, preferring the least valuable entries.
        //
        // The line is the higher of 95% and the prefetcher's target (`quota - one video`). With a
        // plain 95% line and small average videos the filler would fill *above* it, so every worker
        // run would first delete a few entries and then download them right back.
        val budget = PrefetchBudget.snapshot(context)
        val pressureBytes = maxOf(budget.targetBytes, (quota * PRESSURE_RATIO).toLong())
        if (sizeBytes > pressureBytes) {
            val floor = (quota * TARGET_RATIO).toLong()
            for ((meta, value) in candidates) {
                if (sizeBytes <= floor) break
                if (value >= 3 || meta.bvid in gone) continue
                take(meta)
            }
        }

        return victims
    }
}
