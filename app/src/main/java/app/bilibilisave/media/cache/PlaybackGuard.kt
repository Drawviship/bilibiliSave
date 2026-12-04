package app.bilibilisave.media.cache

import android.util.Log
import java.util.concurrent.atomic.AtomicInteger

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

    /**
     * Number of live player screens, not a boolean: pushing an uploader space keeps the player
     * composed underneath, so two player instances can be alive at once. With a single flag the
     * first one to leave re-enabled prefetching while the other was still playing.
     */
    private val activeCount = AtomicInteger(0)

    /** True while a player screen is open (playing or paused — the user may resume any moment). */
    val isActive: Boolean get() = activeCount.get() > 0

    fun enter() {
        val count = activeCount.incrementAndGet()
        Log.i(TAG, "foreground playback started ($count active); background prefetch paused")
    }

    /**
     * @return true when this was the last player and prefetching may resume, so the caller can
     * re-schedule the worker.
     */
    fun exit(): Boolean {
        if (activeCount.decrementAndGet() > 0) return false
        // A double exit would drive the counter negative and keep prefetch paused forever.
        activeCount.compareAndSet(-1, 0)
        Log.i(TAG, "foreground playback ended; background prefetch may resume")
        return true
    }
}
