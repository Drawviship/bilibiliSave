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

    /**
     * The reply page size this app always requests.
     *
     * Bilibili defaults to 10. Using the default anywhere used to store a half page that the
     * "already cached" check happily accepted, so replies 11-20 of a thread were never fetched
     * by anyone. One constant, used by the prefetcher and the player alike, is what keeps the
     * pages addressable.
     */
    const val PAGE_SIZE = 20

    /** Reply pages one thread has, capped by the caller's own limit. */
    fun pagesFor(total: Int): Int = ((total + PAGE_SIZE - 1) / PAGE_SIZE).coerceAtLeast(1)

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

    /**
     * True when this thread page holds replies.
     *
     * An *empty* page counts as missing: older builds stored the empty answer of a throttled
     * reply request, and treating that as "done" kept the prefetcher (and the UI) from ever
     * retrying the thread.
     */
    fun hasReplies(key: String, root: Long, page: Int = 1): Boolean {
        val file = fileFor(key, "r${root}_p$page") ?: return false
        if (!file.exists()) return false
        return readFile(file)?.comments?.isNotEmpty() == true
    }

    fun readReplies(key: String, root: Long, page: Int = 1): CommentFeed? =
        readFile(fileFor(key, "r${root}_p$page"))?.let { data ->
            CommentFeed(comments = data.comments, total = data.total, page = page, fromCache = true)
        }

    /** How many replies page [page] should hold for a thread with [total] replies. */
    fun pageSizeFor(total: Int, page: Int, pageSize: Int): Int =
        (total - (page - 1) * pageSize).coerceIn(0, pageSize)

    /**
     * True when this thread page holds every reply the thread has on that page.
     *
     * A page fetched with the wrong page size is *not* complete: the player's first open asked for
     * the server default (10) while the prefetcher used 20, so page 1 could be a half page that
     * [hasReplies] called done — replies 11-20 were then never fetched, and the "加载更多" path
     * (ps=20, pn=2) started at reply 21. Treating a short page as missing makes the prefetcher
     * refill it instead.
     */
    fun hasFullReplies(key: String, root: Long, page: Int, total: Int, pageSize: Int): Boolean {
        val file = fileFor(key, "r${root}_p$page") ?: return false
        if (!file.exists()) return false
        val data = readFile(file) ?: return false
        if (data.comments.isEmpty()) return false
        val expected = pageSizeFor(if (total > 0) total else data.total, page, pageSize)
        return data.comments.size >= expected
    }

    /** True when every page of a thread (up to [maxPages]) is complete on disk. */
    fun threadComplete(key: String, root: Long, total: Int, maxPages: Int = 10): Boolean {
        if (total <= 0) return false
        val pages = pagesFor(total).coerceAtMost(maxPages.coerceAtLeast(1))
        for (page in 1..pages) {
            if (!hasFullReplies(key, root, page, total, PAGE_SIZE)) return false
        }
        return true
    }

    fun writeReplies(key: String, root: Long, page: Int, total: Int, comments: List<Comment>) {
        // An empty reply page is not information, it is a failed request: Bilibili answers the
        // reply endpoint with `replies: []` when it throttles us, and the root comment's `count`
        // still says there are replies. Storing that empty page made the cache page look like the
        // thread had nothing to show (and `readAllReplies` stopped at it), so it is dropped and
        // the next prefetch/backfill run retries the thread.
        if (comments.isEmpty()) return
        // Never overwrite a good page with a thinner one: the UI re-writes page 1 after fetching,
        // and a throttled response must not erase what offline playback already has.
        val existing = readReplies(key, root, page)
        if (existing != null && existing.comments.size > comments.size) return
        writeFile(
            fileFor(key, "r${root}_p$page"),
            Page(comments = comments, total = total, page = page, savedAt = now()),
        )
    }

    /**
     * Every cached reply page of one thread, concatenated in order.
     *
     * The prefetcher stores all pages of a thread (up to its budget), so the UI must show all
     * of them instead of re-reading page 1 only — otherwise a thread cached with three pages
     * still looked like "only the first 20 replies" offline.
     */
    fun readAllReplies(key: String, root: Long, maxPages: Int = 20): List<Comment> {
        val out = LinkedHashMap<Long, Comment>()
        for (page in 1..maxPages) {
            val file = fileFor(key, "r${root}_p$page")
            if (file == null || !file.exists()) break
            // An empty page in the middle is a stale failed fetch, not the end of the thread.
            val feed = readReplies(key, root, page) ?: continue
            feed.comments.forEach { out[it.rpid] = it }
        }
        return out.values.toList()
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

    /** Bytes on disk for one video's description, page-1 comments and reply pages. */
    fun sizeFor(key: String): Long {
        val root = dir ?: return 0L
        val prefix = "${sanitize(key)}_"
        return runCatching {
            root.listFiles { f -> f.name.startsWith(prefix) }?.sumOf { it.length() } ?: 0L
        }.getOrDefault(0L)
    }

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
     * Evicts whole videos until the directory fits in [quotaBytes].
     *
     * Ordering by modification time approximates LRU: a page that was just written (or re-read
     * and refreshed) has the newest stamp. Runs after every write, so the directory never grows
     * past the cap by more than one file.
     *
     * Eviction is per *video*, not per file. Deleting the oldest file alone could remove "page 1
     * of the comments" while leaving the thread pages of the same video behind, producing exactly
     * the half-cached state the UI cannot render — the thread then shows replies whose root
     * comment is gone. A video's description, comment pages and reply pages are all-or-nothing.
     */
    private fun trimToQuota() {
        runCatching { trimToQuotaNow() }
    }

    /**
     * Applies the current [quotaBytes] immediately.
     *
     * A quota that is merely stored takes effect on the next write, so shrinking the comment
     * budget in Settings freed nothing until the user happened to cache another video. Blocking
     * (walks the directory): call from IO. Also used by [trimToQuota] after every write.
     */
    fun trimToQuotaNow() {
        val root = dir ?: return
        runCatching {
            val files = root.listFiles()?.filter { it.isFile } ?: return
            // Group by videoKey; the greedy prefix keeps keys that contain '_' intact.
            val groups = files.groupBy { file ->
                KEYED_FILE.matchEntire(file.name)?.groupValues?.get(1) ?: file.name
            }
            var total = files.sumOf { it.length() }
            val oldestFirst = groups.entries.sortedBy { (_, group) ->
                group.maxOf { it.lastModified() }
            }
            for ((_, group) in oldestFirst) {
                if (total <= quotaBytes) break
                for (file in group) {
                    val size = file.length()
                    if (file.delete()) total -= size
                }
            }
        }
    }

    /**
     * `<sanitizedVideoKey>_<detail|pN|rRoot_pN>.json`
     *
     * The video key group is *non-greedy*. With a greedy `.*` the regex still matched, but it
     * consumed the reply marker too: `BV1xx411c7mD_r111_p1.json` produced the key
     * `BV1xx411c7mD_r111` instead of `BV1xx411c7mD`. Every reply page therefore landed in a
     * group of its own, so [trimToQuotaNow] — which exists precisely to delete a video's files
     * all-or-nothing — could delete the description and `p1` and leave the thread pages behind.
     * A video key cannot contain `_r<digits>_p<digits>` at the end, so the non-greedy prefix is
     * unambiguous.
     */
    private val KEYED_FILE = Regex("^(.*?)_(?:detail|p\\d+|r\\d+_p\\d+)\\.json$")

    private fun now(): Long = System.currentTimeMillis()
}
