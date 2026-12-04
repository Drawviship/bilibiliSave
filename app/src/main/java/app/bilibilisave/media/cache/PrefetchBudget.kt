package app.bilibilisave.media.cache

import android.content.Context

/**
 * How much of the disk quota the background filler may still use.
 *
 * The queue used to be refilled with a fixed page (up to `prefetchCount` cards) whenever it ran
 * empty and the cache was below 90% of the quota. That ignored how much space was actually left:
 * with 200MB of headroom and 100MB videos it still queued eight, downloaded them one by one, and
 * the evictor deleted each of them as soon as the next one finished — bandwidth spent for nothing.
 *
 * This is the single place that answers "may another video still fit?". The target is
 * `quota - one average video`, divided by the **measured** average size of an already-cached video
 * (a real measurement, not a guess; the fallback only applies to an empty cache). Leaving one
 * video's worth of headroom means almost the whole quota is used, while the next download can
 * still finish without pushing the cache over the hard limit — which would make the evictor delete
 * an entry in the middle of the write.
 */
object PrefetchBudget {

    /** Used until at least one video is cached and a real average exists. */
    private const val FALLBACK_ENTRY_BYTES = 80L * 1024 * 1024

    /** Defensive bounds: one corrupt row must not make the estimate absurd. */
    private const val MIN_ENTRY_BYTES = 8L * 1024 * 1024
    private const val MAX_ENTRY_BYTES = 2L * 1024 * 1024 * 1024

    /**
     * One consistent reading of the budget.
     *
     * [capacity] is the number of *average-sized* videos that still fit under [targetBytes]. `0`
     * means the next download would leave the safety margin and immediately be evicted, so the
     * caller must stop instead of queueing more work.
     */
    data class Snapshot(
        val quotaBytes: Long,
        val targetBytes: Long,
        val usedBytes: Long,
        val entryBytes: Long,
        val capacity: Int,
    ) {
        val remainingBytes: Long get() = (targetBytes - usedBytes).coerceAtLeast(0L)
        val hasRoom: Boolean get() = capacity > 0
    }

    /** Reads the current budget. Safe to call from a worker or a UI thread (cheap metadata walk). */
    fun snapshot(context: Context): Snapshot {
        val quota = CacheSettings.get(context).quotaBytes
        val used = if (VodCache.isInitialized()) VodCache.sizeBytes() else 0L
        val entry = estimatedEntryBytes()
        // Exactly one average video of headroom: the next download must fit without the cache
        // crossing the hard quota, which would evict an entry while the download is writing.
        val target = (quota - entry).coerceAtLeast(0L)
        val remaining = (target - used).coerceAtLeast(0L)
        // Integer division is deliberate: a fraction of an entry is not enough room for one more.
        val capacity = (remaining / entry).toInt()
        return Snapshot(
            quotaBytes = quota,
            targetBytes = target,
            usedBytes = used,
            entryBytes = entry,
            capacity = capacity,
        )
    }

    /** True when at least one more average-sized video fits under the target. */
    fun canFitAnother(context: Context): Boolean = snapshot(context).hasRoom

    /**
     * Average on-disk size of a cached video, both tracks included.
     *
     * Measured from [CachedMetaStore] rather than hard-coded: the value swings with quality,
     * duration and feed (a 3-minute clip and a 40-minute one differ by an order of magnitude), and
     * a stale constant would either stop the filler too early or overfill the quota.
     */
    private fun estimatedEntryBytes(): Long {
        if (!VodCache.isInitialized()) return FALLBACK_ENTRY_BYTES
        var total = 0L
        var count = 0
        for (meta in CachedMetaStore.all()) {
            // Ghost rows (metadata without bytes, e.g. after eviction) would drag the average down.
            val bytes = VodCache.metaSizeBytes(meta)
            if (bytes <= 0) continue
            total += bytes
            count++
        }
        if (count == 0) return FALLBACK_ENTRY_BYTES
        val average = total / count
        if (average <= 0) return FALLBACK_ENTRY_BYTES
        return average.coerceIn(MIN_ENTRY_BYTES, MAX_ENTRY_BYTES)
    }

    /** For logging/debugging: a one-line reading of the budget. */
    fun describe(context: Context): String {
        val reading = snapshot(context)
        return "used=${reading.usedBytes / 1024 / 1024}MB " +
            "target=${reading.targetBytes / 1024 / 1024}MB " +
            "entry~${reading.entryBytes / 1024 / 1024}MB " +
            "capacity=${reading.capacity}"
    }
}
