package app.bilibilisave.media.cache

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import app.bilibilisave.core.model.Comment
import app.bilibilisave.core.net.BiliJson
import kotlinx.serialization.Serializable

/**
 * Threads whose replies still have to be cached.
 *
 * The prefetcher only ever sees comment page 1 of a video and may only spend a handful of
 * requests per video, so two kinds of thread were never completed: hot threads that the budget
 * reaches last, and threads that only show up once the user pages past comment page 1. Both the
 * prefetcher and the player record such threads here; [PrefetchEngine.backfillComments] drains
 * the list a few requests at a time on later worker runs.
 *
 * The list is intentionally small and self-expiring: it is a work list, not a cache. Entries that
 * are already complete on disk are never added, and stale entries are dropped after a week.
 */
object ThreadHintStore {

    private const val TAG = "ThreadHintStore"
    private const val PREFS = "bili_thread_hints"
    private const val KEY = "hints"

    /** Upper bound on the work list; oldest entries are dropped first. */
    private const val MAX_HINTS = 400

    /** A hint that keeps failing is not worth chasing forever. */
    private const val EXPIRE_MS = 7L * 24 * 60 * 60 * 1000

    @Serializable
    data class Hint(
        val videoKey: String,
        val oid: Long,
        val rpid: Long,
        val count: Int,
        val addedAt: Long,
    )

    private var prefs: SharedPreferences? = null
    private val lock = Any()

    fun init(context: Context) {
        if (prefs != null) return
        synchronized(this) {
            if (prefs != null) return
            prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        }
    }

    fun isInitialized(): Boolean = prefs != null

    /**
     * Records the threads of [comments] that still have replies to cache.
     *
     * Cheap and idempotent: a thread that is already complete on disk is skipped, and re-adding an
     * existing hint only refreshes it. Callers pass whatever comment page they just loaded, which
     * is what makes the "user paged past comment page 1" case work at all.
     */
    fun add(videoKey: String, oid: Long, comments: List<Comment>) {
        if (!isInitialized() || oid <= 0) return
        if (!CommentStore.isInitialized()) return
        val now = System.currentTimeMillis()
        val fresh = comments.asSequence()
            .filter { it.rpid > 0 && it.count > 0 }
            .filterNot { CommentStore.threadComplete(videoKey, it.rpid, it.count) }
            .map { Hint(videoKey, oid, it.rpid, it.count, now) }
            .toList()
        if (fresh.isEmpty()) return
        synchronized(lock) {
            val merged = LinkedHashMap<String, Hint>()
            load().forEach { if (now - it.addedAt < EXPIRE_MS) merged[key(it)] = it }
            fresh.forEach { merged[key(it)] = it }
            val trimmed = merged.values.sortedBy { it.addedAt }.takeLast(MAX_HINTS)
            save(trimmed)
            Log.i(TAG, "hints +${fresh.size} total=${trimmed.size}")
        }
    }

    /** Oldest hints first so no video starves, at most [limit] entries. */
    fun next(limit: Int): List<Hint> = synchronized(lock) {
        val now = System.currentTimeMillis()
        load().filter { now - it.addedAt < EXPIRE_MS }
            .sortedBy { it.addedAt }
            .take(limit.coerceAtLeast(0))
    }

    fun remove(hint: Hint) {
        if (!isInitialized()) return
        synchronized(lock) {
            save(load().filterNot { key(it) == key(hint) })
        }
    }

    fun size(): Int = synchronized(lock) { load().size }

    fun clear() {
        if (!isInitialized()) return
        synchronized(lock) { save(emptyList()) }
    }

    private fun key(hint: Hint): String = "${hint.videoKey}/${hint.rpid}"

    private fun load(): List<Hint> {
        val raw = prefs?.getString(KEY, null) ?: return emptyList()
        return runCatching { BiliJson.decodeFromString<List<Hint>>(raw) }
            .onFailure { Log.w(TAG, "read failed", it) }
            .getOrElse { emptyList() }
    }

    private fun save(list: List<Hint>) {
        val raw = runCatching { BiliJson.encodeToString(list.toList()) }.getOrNull() ?: return
        prefs?.edit()?.putString(KEY, raw)?.apply()
    }
}
