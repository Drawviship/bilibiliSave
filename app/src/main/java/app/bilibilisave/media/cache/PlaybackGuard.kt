package app.bilibilisave.media.cache

import android.util.Log

/**
 * Tells the background prefetcher to stand down while something is playing.
 *
 * Prefetching and playback hit the same CDN and, more importantly, the same disk: a prefetch
 * download saturating the connection or the media cache is what makes a foreground video sit on
 * "缓冲中" for seconds. Foreground always wins — the queue simply waits.
 *
 * Deliberately just a flag with no scheduling logic: [PrefetchWorker] checks it between jobs, so
 * the worst case is one already-running download finishing.
 */
object PlaybackGuard {

    private const val TAG = "PlaybackGuard"

    @Volatile
    private var active = false

    /** True while a player screen is open (playing or paused — the user may resume any moment). */
    val isActive: Boolean get() = active

    fun enter() {
        active = true
        Log.i(TAG, "foreground playback started; background prefetch paused")
    }

    /**
     * @return true when the state actually changed, so the caller can re-schedule the worker.
     */
    fun exit(): Boolean {
        if (!active) return false
        active = false
        Log.i(TAG, "foreground playback ended; background prefetch may resume")
        return true
    }
}
