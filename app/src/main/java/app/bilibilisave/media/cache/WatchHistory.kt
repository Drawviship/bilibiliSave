package app.bilibilisave.media.cache

import android.content.Context
import android.content.SharedPreferences
import app.bilibilisave.core.net.BiliJson
import kotlinx.serialization.Serializable

/**
 * What the user has already watched.
 *
 * The prefetcher is a *watch-ahead* queue, not a mirror of the feed: caching something the user
 * just finished watching is pure waste. This store lets the prefetcher skip watched videos and
 * lets the cache page split "待看" from "已看".
 */
@Serializable
data class WatchRecord(
    val bvid: String,
    val watchedAt: Long,
    val progressMs: Long = 0,
    val durationMs: Long = 0,
    /** Snapshot of the card, so the history screen needs no network. */
    val title: String? = null,
    val cover: String? = null,
    val upName: String? = null,
    val cid: Long = 0,
    /**
     * How many times the player was opened on this video. The prefetcher uses it to tell
     * "opened once to peek" apart from "watched several times", which does not deserve a cache
     * slot. Defaulted so old records deserialize unchanged.
     */
    val opens: Int = 0,
) {
    val fraction: Float
        get() = if (durationMs > 0) (progressMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
}

object WatchHistory {

    private const val KEY = "watch_history_v1"

    @Volatile
    private var prefs: SharedPreferences? = null

    private val records = java.util.concurrent.ConcurrentHashMap<String, WatchRecord>()

    @Synchronized
    fun init(context: Context) {
        if (prefs != null) return
        val p = context.getSharedPreferences("bili_watch_history", Context.MODE_PRIVATE)
        prefs = p
        p.getString(KEY, null)?.let { raw ->
            runCatching {
                BiliJson.decodeFromString<Map<String, WatchRecord>>(raw)
            }.getOrNull()?.let(records::putAll)
        }
    }

    fun isWatched(bvid: String): Boolean = records.containsKey(bvid)

    /**
     * Whether the prefetcher should skip this video.
     *
     * Mere presence in the history used to be enough, and the player records an open the moment
     * it starts — so a five-second peek permanently removed the video from the watch-ahead queue.
     * Only "almost finished" or "opened repeatedly" counts as watched now.
     */
    fun isFinished(bvid: String): Boolean {
        val record = records[bvid] ?: return false
        if (record.opens >= FINISHED_OPENS) return true
        return record.durationMs > 0 && record.progressMs >= record.durationMs * COMPLETE_RATIO
    }

    /**
     * A video only counts as *finished* after 90% of its duration. Opening something for five
     * seconds must not free (or reclassify) a cached copy.
     */
    fun isCompleted(bvid: String): Boolean {
        val record = records[bvid] ?: return false
        return record.durationMs > 0 && record.progressMs >= record.durationMs * COMPLETE_RATIO
    }

    /** Records an open. Progress is merged monotonically so a quick re-open cannot reset it. */
    fun markWatched(
        bvid: String,
        progressMs: Long = 0,
        durationMs: Long = 0,
        title: String? = null,
        cover: String? = null,
        upName: String? = null,
        cid: Long = 0,
        /** True for the call made when the player screen starts, not the 5-second progress tick. */
        opened: Boolean = false,
    ) {
        val existing = records[bvid]
        val mergedDuration = durationMs.takeIf { it > 0 } ?: existing?.durationMs ?: 0L
        val mergedProgress = maxOf(progressMs, existing?.progressMs ?: 0L)
        records[bvid] = WatchRecord(
            bvid = bvid,
            watchedAt = System.currentTimeMillis(),
            progressMs = mergedProgress,
            durationMs = mergedDuration,
            title = title ?: existing?.title,
            cover = cover ?: existing?.cover,
            upName = upName ?: existing?.upName,
            cid = cid.takeIf { it > 0 } ?: existing?.cid ?: 0L,
            opens = (existing?.opens ?: 0) + if (opened) 1 else 0,
        )
        persist()
    }

    /** Most recent first. */
    fun recent(limit: Int = 200): List<WatchRecord> =
        records.values.sortedByDescending { it.watchedAt }.take(limit)

    fun remove(bvid: String) {
        records.remove(bvid)
        persist()
    }

    fun get(bvid: String): WatchRecord? = records[bvid]

    fun all(): Map<String, WatchRecord> = records.toMap()

    fun clear() {
        records.clear()
        prefs?.edit()?.remove(KEY)?.apply()
    }

    private fun persist() {
        val p = prefs ?: return
        val raw = runCatching { BiliJson.encodeToString(records.toMap()) }.getOrNull() ?: return
        p.edit().putString(KEY, raw).apply()
    }

    private const val COMPLETE_RATIO = 0.9

    /** Two opens is enough evidence that the video is not "waiting to be watched". */
    private const val FINISHED_OPENS = 2
}
