package app.bilibilisave.media.cache

import android.content.Context
import android.util.Log
import java.io.File

/**
 * On-disk cache for danmaku segments.
 *
 * The whole point of this app is that a cached video is usable **offline**, and a cached video
 * without its comments is not the same video. Segments are stored as the raw protobuf bytes the
 * API returns (`/x/v2/dm/wbi/web/seg.so`), one file per 6-minute span, so playback never has to
 * touch the network and the existing decoder can be reused unchanged.
 *
 * Files are named `{cid}_{segment}.bin` — `cid` alone is the only identifier the danmaku endpoint
 * needs (`pid` is optional; verified against the live endpoint).
 */
object DanmakuStore {

    private const val TAG = "DanmakuStore"
    private const val DIR_NAME = "danmaku"

    @Volatile
    private var dir: File? = null

    fun init(context: Context) {
        if (dir != null) return
        synchronized(this) {
            if (dir != null) return
            val root = File(context.applicationContext.filesDir, DIR_NAME)
            if (!root.exists()) root.mkdirs()
            dir = root
        }
    }

    fun isInitialized(): Boolean = dir != null

    private fun fileFor(cid: Long, segment: Int): File? =
        dir?.let { File(it, "${cid}_$segment.bin") }

    fun has(cid: Long, segment: Int): Boolean = fileFor(cid, segment)?.exists() == true

    /** Returns the stored bytes, or null when this segment was never fetched. */
    fun read(cid: Long, segment: Int): ByteArray? {
        val file = fileFor(cid, segment) ?: return null
        if (!file.exists()) return null
        return runCatching { file.readBytes() }.getOrNull()
    }

    /**
     * Stores a segment. An empty payload is written too: it records "this span has no comments"
     * so the player does not re-request it on every open.
     */
    fun write(cid: Long, segment: Int, bytes: ByteArray) {
        val file = fileFor(cid, segment) ?: return
        runCatching {
            file.parentFile?.mkdirs()
            file.writeBytes(bytes)
        }.onFailure { Log.w(TAG, "write failed ${file.name}", it) }
    }

    /** Deletes every stored segment of one video. */
    fun removeFor(cid: Long) {
        val root = dir ?: return
        runCatching {
            root.listFiles { file -> file.name.startsWith("${cid}_") }
                ?.forEach { it.delete() }
        }
    }

    fun clear() {
        runCatching { dir?.listFiles()?.forEach { it.delete() } }
    }

    /** Total bytes used by cached danmaku; surfaced on the cache screen. */
    fun totalBytes(): Long =
        runCatching { dir?.listFiles()?.sumOf { it.length() } ?: 0L }.getOrDefault(0L)

    /** Bytes on disk for one video's segments. */
    fun sizeFor(cid: Long): Long {
        val root = dir ?: return 0L
        if (cid <= 0) return 0L
        return runCatching {
            root.listFiles { file -> file.name.startsWith("${cid}_") }?.sumOf { it.length() } ?: 0L
        }.getOrDefault(0L)
    }

    fun count(): Int = runCatching { dir?.listFiles()?.size ?: 0 }.getOrDefault(0)
}
