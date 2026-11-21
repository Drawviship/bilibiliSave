package app.bilibilisave.media.cache

import android.content.Context
import android.content.SharedPreferences

/**
 * "Not interested" feedback.
 *
 * Two levels on purpose: blocking a single bvid is cheap and precise, blocking an uploader is
 * what actually means "similar content" for the recommender. Both are applied to the feed and,
 * more importantly, to the prefetcher so disliked material never costs disk or bandwidth.
 */
object DislikeStore {

    private const val KEY_VIDEOS = "blocked_videos"
    private const val KEY_UPLOADERS = "blocked_uploaders"

    @Volatile
    private var prefs: SharedPreferences? = null

    private val videos = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val uploaders = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()

    @Synchronized
    fun init(context: Context) {
        if (prefs != null) return
        val p = context.getSharedPreferences("bili_dislike", Context.MODE_PRIVATE)
        prefs = p
        p.getStringSet(KEY_VIDEOS, null)?.let(videos::addAll)
        p.getStringSet(KEY_UPLOADERS, null)?.forEach { it.toLongOrNull()?.let(uploaders::add) }
    }

    fun isBlocked(bvid: String?, mid: Long?): Boolean {
        if (bvid != null && videos.contains(bvid)) return true
        if (mid != null && uploaders.contains(mid)) return true
        return false
    }

    fun blockVideo(bvid: String) {
        videos.add(bvid)
        persist()
    }

    fun blockUploader(mid: Long) {
        if (mid > 0) {
            uploaders.add(mid)
            persist()
        }
    }

    fun unblock(bvid: String?, mid: Long?) {
        if (bvid != null) videos.remove(bvid)
        if (mid != null) uploaders.remove(mid)
        persist()
    }

    fun videoCount(): Int = videos.size

    fun uploaderCount(): Int = uploaders.size

    fun clear() {
        videos.clear()
        uploaders.clear()
        prefs?.edit()?.clear()?.apply()
    }

    private fun persist() {
        val p = prefs ?: return
        p.edit()
            .putStringSet(KEY_VIDEOS, HashSet(videos))
            .putStringSet(KEY_UPLOADERS, HashSet(uploaders.map { it.toString() }))
            .apply()
    }
}
