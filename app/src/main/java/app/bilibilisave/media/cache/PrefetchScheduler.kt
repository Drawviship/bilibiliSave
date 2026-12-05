package app.bilibilisave.media.cache

import android.content.Context
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

/**
 * Entry point for the background cache. Called on app start and whenever the user browses the
 * feed — but the *content* is always chosen by [PrefetchWorker] from its own feed cursor, never
 * handed over by the 推荐 page: a cached copy of the cards already on screen is worthless.
 *
 * The actual download runs in [PrefetchWorker] so it survives the UI process and respects
 * network constraints (unmetered only when the user asks for it).
 */
@OptIn(UnstableApi::class)
object PrefetchScheduler {

    private const val TAG = "PrefetchScheduler"
    const val WORK_NAME = "bilibiliSave-prefetch"

    /**
     * Starts background filling if it is not already scheduled.
     *
     * Whether there is still room is decided by [PrefetchBudget], not by a fixed 90% watermark:
     * the old check refused to schedule anything once the cache crossed 90% of the quota, so a
     * queue that was already waiting — user-cancelled retries, a raised quota, a smaller video —
     * stayed in "等待下载" forever even though a few hundred MB were still free.
     *
     * A full cache does **not** end the story any more. The only sweep of stale entries used to
     * live at the top of [PrefetchWorker], and this method refused to schedule the worker once
     * there was no room — so a cache that filled up with videos which had since slid off the feed
     * could never clean itself: no run means no sweep, no sweep means no room, forever. The
     * prefetcher simply went quiet with nothing in the UI to explain it. Now a full quota with
     * something worth releasing still schedules the worker, which sweeps first and then downloads.
     *
     * @param force replace a work request that is currently waiting out a backoff. WorkManager
     *   keeps the delay of the *existing* request, so after one run has been retried a few times
     *   the unique work parks for minutes (`Minimum latency: +13m` in `dumpsys jobscheduler`) and
     *   `KEEP` makes every later enqueue a no-op — the queue then looks frozen. App start uses
     *   `force = true` to break out of that state once per process.
     */
    fun ensureScheduled(context: Context, force: Boolean = false) {
        if (!VodCache.isInitialized()) return
        val settings = CacheSettings.get(context)
        // The collection sources are independent of the feed switch: a user who only wants
        // "my favorites, offline" must not have to keep recommendation prefetching on.
        val anySourceEnabled = settings.autoPrefetch ||
            settings.prefetchFavorites ||
            settings.prefetchToView
        if (!anySourceEnabled) return
        val budget = PrefetchBudget.snapshot(context)
        if (!budget.hasRoom) {
            // No room to download — but if a sweep would free some, run the worker anyway so it
            // can do exactly that. `hasSweepable` walks metadata, not the disk, so this stays
            // cheap enough for a feed page load.
            val reclaimable = runCatching { CacheRetention.hasSweepable(context) }
                .getOrDefault(false)
            if (!reclaimable) {
                if (force) {
                    Log.i(TAG, "skip: full and nothing to release (${PrefetchBudget.describe(context)})")
                }
                return
            }
            Log.i(TAG, "full but sweepable, scheduling a cleanup run (${PrefetchBudget.describe(context)})")
        }
        enqueue(context, settings.wifiOnly, force)
    }

    /**
     * Schedules the background worker if it is not already queued.
     *
     * `KEEP`, not `REPLACE`: the app nudges this on start and on every feed page load, and
     * replacing the unique work cancels the download that is running right now — the log showed
     * the worker being interrupted and restarted once per page, so no video ever finished. The
     * worker re-reads [PrefetchQueue] between iterations, so work queued while it runs is picked
     * up anyway. A finished unique work is no longer enqueued, so `KEEP` still starts a fresh run.
     */
    fun schedule(context: Context, wifiOnly: Boolean = CacheSettings.get(context).wifiOnly) =
        enqueue(context, wifiOnly)

    private fun enqueue(context: Context, wifiOnly: Boolean, force: Boolean = false) {
        Log.i(TAG, "enqueue prefetch (wifiOnly=$wifiOnly force=$force)")
        WorkManager.getInstance(context).enqueueUniqueWork(
            WORK_NAME,
            if (force) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
            buildRequest(wifiOnly),
        )
    }

    private fun buildRequest(wifiOnly: Boolean) =
        OneTimeWorkRequestBuilder<PrefetchWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(
                        if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED,
                    )
                    .build(),
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()

    fun cancel(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
        PrefetchQueue.clear(context)
    }
}
