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
)

object PrefetchQueue {

    private const val KEY = "prefetch_queue_v1"
    private const val MAX_SIZE = 40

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
    fun submit(context: Context, items: List<FeedItem>, limit: Int, maxDurationSeconds: Long) {
        init(context)
        val now = System.currentTimeMillis()
        items.asSequence()
            .filter { it.isVideo && it.cid > 0 }
            .filter { it.durationSeconds in 1..maxDurationSeconds }
            .take(limit)
            .forEachIndexed { index, item ->
                val bvid = item.bvid ?: return@forEachIndexed
                if (pending.containsKey(bvid)) return@forEachIndexed
                if (CachedMetaStore.get(bvid) != null) return@forEachIndexed
                // Watch-ahead queue: never spend disk on something already watched.
                if (WatchHistory.isWatched(bvid)) return@forEachIndexed
                // Never cache disliked videos or anything from a blocked uploader.
                if (DislikeStore.isBlocked(bvid, item.owner?.mid)) return@forEachIndexed
                if (pending.size >= MAX_SIZE) return@forEachIndexed
                pending[bvid] = PrefetchJob(
                    bvid = bvid,
                    cid = item.cid,
                    title = item.title,
                    cover = item.cover,
                    upName = item.owner?.name,
                    duration = item.durationSeconds,
                    priority = index,
                    enqueuedAt = now,
                )
            }
        persist(context)
    }

    /** Highest-priority pending job, or null when the queue is empty. */
    @Synchronized
    fun next(context: Context): PrefetchJob? {
        init(context)
        return pending.values.minByOrNull { it.priority }?.also { pending.remove(it.bvid) }
    }

    fun markFailed(context: Context, bvid: String, reason: String) {
        failed[bvid] = reason
        persist(context)
    }

    fun pendingCount(context: Context): Int {
        init(context)
        return pending.size
    }

    fun all(context: Context): List<PrefetchJob> {
        init(context)
        return pending.values.sortedBy { it.priority }
    }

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
