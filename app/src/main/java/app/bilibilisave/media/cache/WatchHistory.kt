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
)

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

    fun markWatched(bvid: String, progressMs: Long = 0, durationMs: Long = 0) {
        records[bvid] = WatchRecord(
            bvid = bvid,
            watchedAt = System.currentTimeMillis(),
            progressMs = progressMs,
            durationMs = durationMs,
        )
        persist()
    }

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
}
