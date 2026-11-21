package app.bilibilisave.media.cache

import android.content.Context
import android.util.Log
import app.bilibilisave.core.model.Comment
import app.bilibilisave.core.model.CommentFeed
import app.bilibilisave.core.model.VideoDetail
import app.bilibilisave.core.net.BiliJson
import kotlinx.serialization.Serializable
import java.io.File

/**
 * On-disk cache for the "简介" payload and the comment threads.
 *
 * Same reasoning as [DanmakuStore]: a cached video should be usable offline, and the description
 * plus the first page of comments are part of what makes a video page feel complete. Comments are
 * stored as JSON, one file per page, keyed by the stable `videoKey`.
 *
 * Writes are best-effort: losing a comment cache is never a reason to fail anything.
 */
object CommentStore {

    private const val TAG = "CommentStore"
    private const val DIR_NAME = "comments"

    @Volatile
    private var dir: File? = null

    /**
     * Hard cap for this directory. `0` disables comment caching. Set from [CacheSettings] so the
     * video quota and the comment quota stay independent knobs in the UI.
     */
    @Volatile
    var quotaBytes: Long = 50L * 1024 * 1024

    fun init(context: Context, quotaBytes: Long = this.quotaBytes) {
        this.quotaBytes = quotaBytes
        if (dir != null) return
        synchronized(this) {
            if (dir != null) return
            val root = File(context.applicationContext.filesDir, DIR_NAME)
            if (!root.exists()) root.mkdirs()
            dir = root
        }
    }

    /** True when caching is enabled by the quota setting. */
    private fun enabled(): Boolean = dir != null && quotaBytes > 0

    fun isInitialized(): Boolean = dir != null

    @Serializable
    data class Page(
        val detail: VideoDetail? = null,
        val comments: List<Comment> = emptyList(),
        val total: Int = 0,
        val page: Int = 1,
        val savedAt: Long = 0,
    )

    private fun fileFor(key: String, name: String): File? =
        dir?.let { File(it, "${sanitize(key)}_$name.json") }

    private fun sanitize(key: String): String =
        key.replace(Regex("[^A-Za-z0-9]"), "_").take(48)

    // --- detail ---------------------------------------------------------------------------

    fun readDetail(key: String): VideoDetail? =
        readFile(fileFor(key, "detail"))?.detail

    fun writeDetail(key: String, detail: VideoDetail) {
        writeFile(fileFor(key, "detail"), Page(detail = detail, savedAt = now()))
    }

    // --- comment pages --------------------------------------------------------------------

    fun readPage(key: String, page: Int): CommentFeed? =
        readFile(fileFor(key, "p$page"))?.let { data ->
            CommentFeed(comments = data.comments, total = data.total, page = page, fromCache = true)
        }

    fun hasPage(key: String, page: Int = 1): Boolean =
        fileFor(key, "p$page")?.exists() == true

    /**
     * Stores a page. Empty pages are written too: they record "this video has no comments" so the
     * prefetcher does not retry it forever.
     */
    fun writePage(key: String, page: Int, total: Int, comments: List<Comment>) {
        writeFile(
            fileFor(key, "p$page"),
            Page(comments = comments, total = total, page = page, savedAt = now()),
        )
    }

    // --- replies inside a thread ----------------------------------------------------------

    fun hasReplies(key: String, root: Long, page: Int = 1): Boolean =
        fileFor(key, "r${root}_p$page")?.exists() == true

    fun readReplies(key: String, root: Long, page: Int = 1): CommentFeed? =
        readFile(fileFor(key, "r${root}_p$page"))?.let { data ->
            CommentFeed(comments = data.comments, total = data.total, page = page, fromCache = true)
        }

    fun writeReplies(key: String, root: Long, page: Int, total: Int, comments: List<Comment>) {
        writeFile(
            fileFor(key, "r${root}_p$page"),
            Page(comments = comments, total = total, page = page, savedAt = now()),
        )
    }

    // --- housekeeping ---------------------------------------------------------------------

    /** Deletes the description and every comment file of one video. */
    fun removeFor(key: String) {
        val root = dir ?: return
        val prefix = "${sanitize(key)}_"
        runCatching { root.listFiles { f -> f.name.startsWith(prefix) }?.forEach { it.delete() } }
    }

    fun clear() {
        runCatching { dir?.listFiles()?.forEach { it.delete() } }
    }

    fun totalBytes(): Long =
        runCatching { dir?.listFiles()?.sumOf { it.length() } ?: 0L }.getOrDefault(0L)

    fun hasAny(key: String): Boolean {
        val root = dir ?: return false
        val prefix = "${sanitize(key)}_"
        return runCatching {
            root.listFiles { f -> f.name.startsWith(prefix) }?.isNotEmpty() ?: false
        }.getOrDefault(false)
    }

    // --- internals ------------------------------------------------------------------------

    private fun readFile(file: File?): Page? {
        if (file == null || !file.exists()) return null
        return runCatching {
            BiliJson.decodeFromString<Page>(file.readText())
        }.onFailure { Log.w(TAG, "read failed ${file.name}", it) }.getOrNull()
    }

    private fun writeFile(file: File?, page: Page) {
        if (file == null) return
        if (!enabled()) return
        runCatching {
            file.parentFile?.mkdirs()
            file.writeText(BiliJson.encodeToString(Page.serializer(), page))
        }.onFailure { Log.w(TAG, "write failed ${file.name}", it) }
        trimToQuota()
    }

    /**
     * Evicts the oldest files until the directory fits in [quotaBytes].
     *
     * Ordering by modification time approximates LRU: a page that was just written (or re-read
     * and refreshed) has the newest stamp. Runs after every write, so the directory never grows
     * past the cap by more than one file.
     */
    private fun trimToQuota() {
        val root = dir ?: return
        runCatching {
            val files = root.listFiles()?.sortedBy { it.lastModified() } ?: return
            var total = files.sumOf { it.length() }
            for (file in files) {
                if (total <= quotaBytes) break
                val size = file.length()
                if (file.delete()) total -= size
            }
        }
    }

    private fun now(): Long = System.currentTimeMillis()
}
