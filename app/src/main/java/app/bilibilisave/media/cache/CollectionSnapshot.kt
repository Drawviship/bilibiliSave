package app.bilibilisave.media.cache

import android.content.Context
import android.util.Log
import app.bilibilisave.core.net.BiliJson
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Last-known contents of the account's lists (favorite folders, one favorite page, 稍后再看,
 * followed uploaders) so those screens open with something on them when the network is gone.
 *
 * These lists are the only way the user's intent reaches the app, and they are pure network data:
 * without a snapshot, opening 收藏 with no connection is a blank page and a spinner that
 * eventually fails. The snapshot is written whenever a list loads successfully and read as the
 * fallback when the request fails — the screen then says 离线快照 instead of erroring out.
 *
 * Storage: one JSON file holding a `key -> raw JSON` map. Keys are per-surface
 * (`fav_folders_<mid>`, `fav_page_<mediaId>`, `toview`, `followings_<mid>`), so a caller decodes
 * the value straight back into its own model with [BiliJson].
 */
object CollectionSnapshot {

    private const val TAG = "CollectionSnapshot"
    private const val FILE_NAME = "collection_snapshot.json"

    /** Total budget for the whole file: a few dozen small cards, not media. */
    private const val MAX_BYTES = 512 * 1024

    @Volatile
    private var file: File? = null

    private val entries = ConcurrentHashMap<String, String>()

    @Synchronized
    fun init(context: Context) {
        if (file != null) return
        val target = File(context.applicationContext.filesDir, FILE_NAME)
        file = target
        if (!target.exists()) return
        runCatching {
            BiliJson.decodeFromString<Map<String, String>>(target.readText())
        }.onSuccess { entries.putAll(it) }
            .onFailure { Log.w(TAG, "failed to read snapshot, starting empty", it) }
    }

    /** The stored JSON for [key], or null when this surface has never loaded. */
    fun get(key: String): String? = entries[key]

    @Synchronized
    fun put(key: String, value: String?) {
        if (value == null) {
            if (entries.remove(key) != null) persist()
        } else if (entries.put(key, value) != value) {
            persist()
        }
    }

    @Synchronized
    fun remove(key: String) {
        if (entries.remove(key) != null) persist()
    }

    fun clear() {
        entries.clear()
        persist()
    }

    /**
     * Writes the map atomically (`tmp` + rename).
     *
     * Same reason as [CachedMetaStore]: a torn file would silently wipe every snapshot, and the
     * only copies of these lists are on the server.
     */
    private fun persist() {
        val target = file ?: return
        val raw = runCatching {
            BiliJson.encodeToString(entries.toMap())
        }.getOrNull() ?: return
        if (raw.length > MAX_BYTES) {
            // Keep the most recently written handful of surfaces rather than growing forever.
            val keep = entries.keys.take(8).toSet()
            entries.keys.filterNot { it in keep }.forEach { entries.remove(it) }
            persist()
            return
        }
        val tmp = File(target.parentFile, "$FILE_NAME.tmp")
        runCatching {
            tmp.writeText(raw)
            if (!tmp.renameTo(target)) {
                target.writeText(raw)
                tmp.delete()
            }
        }.onFailure { Log.w(TAG, "failed to persist snapshot", it) }
    }
}
