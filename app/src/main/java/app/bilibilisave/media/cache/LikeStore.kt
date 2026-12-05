package app.bilibilisave.media.cache

import android.content.Context
import android.content.SharedPreferences
import android.util.Log

/**
 * Which videos this account has liked, mirrored locally.
 *
 * The action bar needs a source of truth for 点赞 that survives everything the UI does to it:
 *
 *  - `VideoActionBar` lives inside a `LazyColumn` item, so Compose disposes and recreates it
 *    whenever the intro pane scrolls it off screen. `remember { ... }` therefore loses its state —
 *    which made a liked video come back as "not liked" and the next tap send `like=1` again
 *    instead of `like=0`. From the user's side that is exactly "点赞无法取消".
 *  - `archive/relation` is the real authority, but it is a network call that can fail or return
 *    `-101`, and the button must not go blank while it is in flight.
 *
 * So this is a *cache* of the last known state, written after every successful toggle and
 * reconciled on read. It is intentionally tiny: a `Set<String>` of video keys, capped.
 *
 * Local-only and never uploaded: it mirrors an account fact that Bilibili already knows.
 */
object LikeStore {

    private const val TAG = "LikeStore"
    private const val PREFS = "bili_likes"
    private const val KEY_LIKED = "liked_v1"
    private const val KEY_FAVOURITED = "favourited_v1"

    /** Enough for a long session of browsing; oldest entries are dropped beyond this. */
    private const val MAX_ENTRIES = 500

    @Volatile
    private var prefs: SharedPreferences? = null

    /** Insertion order is the eviction order, so this is a LinkedHashSet, not a plain Set. */
    private val liked = java.util.Collections.synchronizedSet(LinkedHashSet<String>())

    /** Same shape as [liked], for the 收藏 star. */
    private val favourited = java.util.Collections.synchronizedSet(LinkedHashSet<String>())

    @Synchronized
    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = p
        p.getString(KEY_LIKED, null)
            ?.split('\u0001')
            ?.filter { it.isNotBlank() }
            ?.let { liked.addAll(it) }
        p.getString(KEY_FAVOURITED, null)
            ?.split('\u0001')
            ?.filter { it.isNotBlank() }
            ?.let { favourited.addAll(it) }
    }

    /** Last known liked state, or null when this video has never been toggled on this device. */
    fun isLiked(videoKey: String): Boolean? {
        if (videoKey.isBlank()) return null
        // A `null` return is meaningful: it means "ask the server", which is what the action bar
        // does on first open. Only an explicit like/unlike is recorded.
        return if (liked.contains(videoKey)) true else null
    }

    /** Records the outcome of a like/unlike. Called only after the server accepted it. */
    @Synchronized
    fun setLiked(videoKey: String, isLiked: Boolean) {
        if (videoKey.isBlank()) return
        if (isLiked) {
            liked.remove(videoKey)
            liked.add(videoKey)
        } else {
            liked.remove(videoKey)
        }
        while (liked.size > MAX_ENTRIES) {
            val oldest = liked.firstOrNull() ?: break
            liked.remove(oldest)
        }
        persist()
    }

    /** Applies an authoritative answer from `archive/relation`. */
    fun reconcile(videoKey: String, isLiked: Boolean) {
        val known = liked.contains(videoKey)
        if (known == isLiked) return
        setLiked(videoKey, isLiked)
    }

    // --- 收藏 mirror -----------------------------------------------------------------------
    //
    // Same problem as 点赞: the button state lived in `remember`, and a LazyColumn item that
    // scrolls out of view comes back with `favorited = false` — so the star could not be un-set
    // either. 收藏 is a much longer-lived fact than 点赞, so mirroring it is if anything more
    // correct.


    fun isFavourited(videoKey: String): Boolean =
        videoKey.isNotBlank() && favourited.contains(videoKey)

    @Synchronized
    fun setFavourited(videoKey: String, value: Boolean) {
        if (videoKey.isBlank()) return
        if (value) {
            favourited.remove(videoKey)
            favourited.add(videoKey)
        } else {
            favourited.remove(videoKey)
        }
        while (favourited.size > MAX_ENTRIES) {
            val oldest = favourited.firstOrNull() ?: break
            favourited.remove(oldest)
        }
        prefs?.edit()?.putString(KEY_FAVOURITED, favourited.joinToString("\u0001"))?.apply()
    }

    @Synchronized
    fun clear() {
        liked.clear()
        favourited.clear()
        prefs?.edit()?.remove(KEY_LIKED)?.remove(KEY_FAVOURITED)?.apply()
    }

    private fun persist() {
        val p = prefs ?: return
        runCatching {
            p.edit().putString(KEY_LIKED, liked.joinToString("\u0001")).apply()
        }.onFailure { Log.w(TAG, "failed to persist likes", it) }
    }
}
