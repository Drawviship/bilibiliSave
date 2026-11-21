package app.bilibilisave.media.cache

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.bilibilisave.di.ServiceLocator

/**
 * Runs the prefetch queue outside the UI lifecycle.
 *
 * The worker is bounded (items and wall clock) because WorkManager gives roughly 10 minutes;
 * if work remains it returns `retry()` so the system re-schedules the remainder. Returning
 * `failure()` is avoided on purpose: a single dead video must not poison the whole queue.
 */
class PrefetchWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        ServiceLocator.init(applicationContext)
        PrefetchQueue.init(applicationContext)

        val startedAt = System.currentTimeMillis()
        var processed = 0

        while (!isStopped &&
            processed < MAX_PER_RUN &&
            System.currentTimeMillis() - startedAt < MAX_RUN_MILLIS
        ) {
            val job = PrefetchQueue.next(applicationContext) ?: break
            val ok = PrefetchEngine.prefetchOne(job, ServiceLocator.api, ServiceLocator.httpClient)
            if (!ok) {
                PrefetchQueue.markFailed(applicationContext, job.bvid, "download failed")
            }
            processed++
            setProgress(
                workDataOf(
                    KEY_DONE to processed,
                    KEY_PENDING to PrefetchQueue.pendingCount(applicationContext),
                ),
            )
            Log.i(TAG, "worker processed=$processed bvid=${job.bvid} ok=$ok")
        }

        val remaining = PrefetchQueue.pendingCount(applicationContext)
        return if (remaining > 0) Result.retry() else Result.success()
    }

    companion object {
        private const val TAG = "PrefetchWorker"
        const val KEY_DONE = "done"
        const val KEY_PENDING = "pending"

        /** Keeps a single run comfortably below WorkManager's execution window. */
        private const val MAX_PER_RUN = 4
        private const val MAX_RUN_MILLIS = 8 * 60 * 1000L
    }
}
