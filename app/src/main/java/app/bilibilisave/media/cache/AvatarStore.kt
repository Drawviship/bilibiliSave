package app.bilibilisave.media.cache

import android.content.Context
import android.util.Log
import java.io.File

/**
 * Disk cache for uploader avatars.
 *
 * Comment avatars are deliberately *not* cached (pure decoration, thousands of files), but the
 * uploader's face is part of the video's identity and is cached so the offline player still shows
 * who made the thing. One small file per mid; no quota of its own — it is a handful of KB per
 * cached video.
 */
object AvatarStore {

    private const val TAG = "AvatarStore"
    private const val DIR_NAME = "up_avatars"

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

    fun fileFor(mid: Long): File? = if (mid <= 0) null else dir?.let { File(it, "$mid.img") }

    fun has(mid: Long): Boolean = fileFor(mid)?.exists() == true

    /** Local file when cached, otherwise null (caller falls back to the network URL). */
    fun read(mid: Long): File? {
        val file = fileFor(mid) ?: return null
        return if (file.exists() && file.length() > 0) file else null
    }

    fun write(mid: Long, bytes: ByteArray) {
        if (bytes.isEmpty()) return
        val file = fileFor(mid) ?: return
        runCatching {
            file.parentFile?.mkdirs()
            file.writeBytes(bytes)
        }.onFailure { Log.w(TAG, "write failed for $mid", it) }
    }

    fun removeFor(mid: Long) {
        runCatching { fileFor(mid)?.delete() }
    }

    fun clear() {
        runCatching { dir?.listFiles()?.forEach { it.delete() } }
    }

    fun totalBytes(): Long =
        runCatching { dir?.listFiles()?.sumOf { it.length() } ?: 0L }.getOrDefault(0L)
}
