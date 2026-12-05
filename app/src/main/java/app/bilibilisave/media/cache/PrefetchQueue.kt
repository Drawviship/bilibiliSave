package app.bilibilisave.media.cache

import android.content.Context
import app.bilibilisave.core.model.FeedItem
import app.bilibilisave.core.net.BiliJson
import kotlinx.serialization.Serializable

/**
 * Durable prefetch queue.
 *
 * Lives in SharedPreferences so it survives process death: WorkManager may run the worker in a
 * later process/session than the feed refresh that produced the jobs.
 */
@Serializable
data class PrefetchJob(
    val bvid: String,
    val cid: Long,
    val title: String? = null,
    val cover: String? = null,
    val upName: String? = null,
    val duration: Long = 0,
    val priority: Int = 0,
    val enqueuedAt: Long = 0,
    /** Which feed produced this job; the queue is reset when the feed source changes. */
    val source: String = "pc",
    /** Failed attempts so far; a job is retried a couple of times before it is dropped. */
    val attempts: Int = 0,
)

object PrefetchQueue {

    private const val KEY = "prefetch_queue_v1"
    private const val KEY_SOURCE = "queue_source"

    /**
     * Hard cap on queued jobs. The ad-driven feed can be refreshed repeatedly, so without this
     * the queue grows unbounded and the worker ends up downloading far more than "the next few".
     */
    private const val MAX_SIZE = 20

    /** Total tries per video: the first attempt plus two re-queues. */
    private const val MAX_ATTEMPTS = 2

    /** Re-queued jobs go behind everything that has not failed yet. */
    private const val PRIORITY_PENALTY = 1000

    @Volatile
    private var loaded = false

    private val pending = java.util.concurrent.ConcurrentHashMap<String, PrefetchJob>()
    private val failed = java.util.concurrent.ConcurrentHashMap<String, String>()

    @Synchronized
    fun init(context: Context) {
        if (loaded) return
        val prefs = context.getSharedPreferences("bili_prefetch", Context.MODE_PRIVATE)
        prefs.getString(KEY, null)?.let { raw ->
            runCatching {
                BiliJson.decodeFromString<List<PrefetchJob>>(raw)
            }.getOrNull()?.forEach { pending[it.bvid] = it }
        }
        loaded = true
    }

    /** Adds feed items, de-duplicating against the queue and the on-disk cache. */
    @Synchronized
    fun submit(
        context: Context,
        items: List<FeedItem>,
        limit: Int,
        maxDurationSeconds: Long,
        source: String,
    ) {
        init(context)
        val prefs = context.getSharedPreferences("bili_prefetch", Context.MODE_PRIVATE)
        val previousSource = prefs.getString(KEY_SOURCE, null)
        if (previousSource != null && previousSource != source) {
            // Cache should follow the active feed. Switching PC <-> App must not keep pulling
            // the other source's backlog in the background.
            pending.clear()
            failed.clear()
        }
        prefs.edit().putString(KEY_SOURCE, source).apply()

        val now = System.currentTimeMillis()
        var skipCid = 0
        var skipQueued = 0
        var skipCached = 0
        var skipWatched = 0
        var skipDisliked = 0
        var skipFull = 0
        var skipTooLong = 0
        var added = 0
        items.asSequence()
            .filter { it.isVideo }
            .take(limit)
            .forEachIndexed { index, item ->
                // The app feed has no bvid, so identity is bvid-or-"av{aid}".
                val key = item.videoKey
                if (item.cid <= 0) {
                    skipCid++
                    return@forEachIndexed
                }
                // The app feed carries no duration (0 here). Treat unknown length as allowed,
                // otherwise every app-source video is silently dropped from the queue.
                if (item.durationSeconds > 0 && item.durationSeconds > maxDurationSeconds) {
                    skipTooLong++
                    return@forEachIndexed
                }
                if (pending.containsKey(key)) {
                    skipQueued++
                    return@forEachIndexed
                }
                if (CachedMetaStore.get(key)?.let { VodCache.isFullyCached(it) } == true) {
                    skipCached++
                    return@forEachIndexed
                }
                // Watch-ahead queue: skip what is genuinely finished. Merely having opened it once
                // (the player records an open on startup) must not free its cache slot.
                if (WatchHistory.isFinished(key)) {
                    skipWatched++
                    return@forEachIndexed
                }
                // Never cache disliked videos or anything from a blocked uploader.
                if (DislikeStore.isBlocked(key, item.owner?.mid)) {
                    skipDisliked++
                    return@forEachIndexed
                }
                if (pending.size >= MAX_SIZE) {
                    skipFull++
                    return@forEachIndexed
                }
                added++
                pending[key] = PrefetchJob(
                    bvid = key,
                    cid = item.cid,
                    title = item.title,
                    cover = item.cover,
                    upName = item.owner?.name,
                    duration = item.durationSeconds,
                    priority = index,
                    enqueuedAt = now,
                    source = source,
                )
            }
        android.util.Log.i(
            "PrefetchQueue",
            "submit added=$added cid0=$skipCid tooLong=$skipTooLong inQueue=$skipQueued " +
                "cached=$skipCached watched=$skipWatched disliked=$skipDisliked full=$skipFull " +
                "total=${pending.size}",
        )
        persist(context)
    }

    /**
     * Adds jobs from a non-feed source: the account's favorite folders and 稍后再看.
     *
     * Deliberately not [submit]: those lists are not "the active feed", so they must not reset the
     * queue when the source changes, and they carry no cid (the list endpoints do not expose one —
     * [PrefetchEngine.prefetchOne] resolves it from `view` at download time).
     *
     * Everything else is shared with the feed path on purpose: a favorite must not bypass the
     * duration cap, the entry cap, or the cached/watched/disliked filters, otherwise turning this
     * on would download what the user already finished or blocked.
     *
     * @return how many jobs were actually added.
     */
    @Synchronized
    fun submitExtra(
        context: Context,
        items: List<FeedItem>,
        limit: Int,
        maxDurationSeconds: Long,
        tag: String,
    ): Int {
        init(context)
        val now = System.currentTimeMillis()
        var added = 0
        items.asSequence()
            .filter { it.isVideo }
            .take(limit)
            .forEachIndexed { index, item ->
                val key = item.videoKey
                if (item.durationSeconds > 0 && item.durationSeconds > maxDurationSeconds) {
                    return@forEachIndexed
                }
                if (pending.containsKey(key)) return@forEachIndexed
                if (CachedMetaStore.get(key)?.let { VodCache.isFullyCached(it) } == true) {
                    return@forEachIndexed
                }
                if (WatchHistory.isFinished(key)) return@forEachIndexed
                if (DislikeStore.isBlocked(key, item.owner?.mid)) return@forEachIndexed
                if (pending.size >= MAX_SIZE) return@forEachIndexed
                added++
                pending[key] = PrefetchJob(
                    bvid = key,
                    cid = item.cid,
                    title = item.title,
                    cover = item.cover,
                    upName = item.owner?.name,
                    duration = item.durationSeconds,
                    // Negative priority: these jobs are the user's explicit intent, so they go
                    // before the recommendation feed's backlog while still respecting the cap.
                    priority = -1 - index,
                    enqueuedAt = now,
                    source = tag,
                )
            }
        if (added > 0) persist(context)
        android.util.Log.i(
            "PrefetchQueue",
            "submitExtra tag=$tag added=$added limit=$limit total=${pending.size}",
        )
        return added
    }

    /** Highest-priority pending job, or null when the queue is empty. */
    @Synchronized
    fun next(context: Context): PrefetchJob? {        init(context)
        return pending.values.minByOrNull { it.priority }?.also { pending.remove(it.bvid) }
    }

    /**
     * Records why a bvid failed, without touching the queue.
     *
     * Locked like every other mutation: `persist()` serialises the whole `pending` map, so a
     * write racing with `next()`/`requeue()` could snapshot a half-updated map and persist a job
     * that had just been removed.
     */
    @Synchronized
    fun markFailed(context: Context, bvid: String, reason: String) {
        failed[bvid] = reason
        persist(context)
    }

    /**
     * Puts a job back at the end of the queue.
     *
     * `next()` removes a job as soon as it is handed out, so without this a throttled or flaky
     * download would vanish from the queue and the cache screen's "等待下载" row would simply
     * disappear without ever being cached. Bounded by [MAX_ATTEMPTS] so one dead video cannot
     * loop forever.
     *
     * @param consumeAttempt whether this counts against [MAX_ATTEMPTS]. Pass `false` for an
     *   interruption that is not a failure — the user started playing, or the run was stopped.
     *   Charging those an attempt dropped perfectly good queued videos: opening the player twice
     *   while browsing exhausted the budget and the video disappeared from the queue for good,
     *   with only "download failed" in the log to explain it.
     * @return true when the job was re-queued, false when it was given up on.
     */
    @Synchronized
    fun requeue(
        context: Context,
        job: PrefetchJob,
        reason: String,
        consumeAttempt: Boolean = true,
    ): Boolean {
        init(context)
        failed[job.bvid] = reason
        if (consumeAttempt && job.attempts >= MAX_ATTEMPTS) {
            pending.remove(job.bvid)
            persist(context)
            return false
        }
        pending[job.bvid] = job.copy(
            attempts = if (consumeAttempt) job.attempts + 1 else job.attempts,
            // A deferral is not a demotion: the job is still as interesting as it was.
            priority = if (consumeAttempt) job.priority + PRIORITY_PENALTY else job.priority,
        )
        persist(context)
        return true
    }

    /**
     * Reads are locked too, so they observe a consistent snapshot.
     *
     * `pending` is a `ConcurrentHashMap`, so an unlocked read would not throw — but it can see a
     * map that a concurrent `next()`/`requeue()` has half-updated, which showed up as the download
     * page briefly reporting a job as both running and still queued. Locking the whole mutation
     * path (this is the same monitor `persist()` serialises under) makes count/list agree with
     * what is actually waiting.
     */
    @Synchronized
    fun pendingCount(context: Context): Int {
        init(context)
        return pending.size
    }

    @Synchronized
    fun all(context: Context): List<PrefetchJob> {
        init(context)
        return pending.values.sortedBy { it.priority }
    }

    /** Drops one queued job (user cancelled it from the cache screen). */
    @Synchronized
    fun remove(context: Context, bvid: String): Boolean {
        init(context)
        val removed = pending.remove(bvid) != null
        if (removed) persist(context)
        return removed
    }

    @Synchronized
    fun clear(context: Context) {
        pending.clear()
        failed.clear()
        persist(context)
    }

    private fun persist(context: Context) {
        val prefs = context.getSharedPreferences("bili_prefetch", Context.MODE_PRIVATE)
        val raw = runCatching { BiliJson.encodeToString(pending.values.toList()) }.getOrNull() ?: return
        prefs.edit().putString(KEY, raw).apply()
    }
}
