package app.bilibilisave.media.cache

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.bilibilisave.core.model.FeedSource
import app.bilibilisave.di.ServiceLocator

/**
 * Runs the prefetch queue outside the UI lifecycle.
 *
 * The worker is bounded (items and wall clock) because WorkManager gives roughly 10 minutes;
 * if work remains it returns `retry()` so the system re-schedules the remainder. Returning
 * `failure()` is avoided on purpose: a single dead video must not poison the whole queue.
 *
 * When the queue drains but the disk quota is not yet near full, the worker pulls another page
 * of the active feed itself. Without this the cache simply stops at whatever the user happened
 * to scroll past — which looks like "it stopped at 3.8 GB".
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
        var refills = 0

        // A video is playing: do not compete with it for bandwidth or for the media cache.
        if (PlaybackGuard.isActive) {
            Log.i(TAG, "foreground playback active, deferring prefetch")
            return Result.retry()
        }

        // Videos cached before danmaku caching existed still need their comments.
        runCatching { PrefetchEngine.backfillDanmaku(ServiceLocator.api, MAX_DANMAKU_BACKFILL) }
            .onSuccess { if (it > 0) Log.i(TAG, "danmaku backfilled=$it") }
        runCatching { PrefetchEngine.backfillComments(ServiceLocator.api, MAX_COMMENT_BACKFILL) }

        while (!isStopped &&
            processed < MAX_PER_RUN &&
            System.currentTimeMillis() - startedAt < MAX_RUN_MILLIS
        ) {
            // Re-checked every iteration: the user can open the player at any moment.
            if (PlaybackGuard.isActive) {
                Log.i(TAG, "foreground playback started, pausing prefetch after $processed items")
                return Result.retry()
            }
            val job = PrefetchQueue.next(applicationContext)
            if (job == null) {
                if (refills >= MAX_REFILLS || !needsMore(ServiceLocator.settings.quotaBytes)) break
                if (!refill()) break
                refills++
                continue
            }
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
        val moreToCache = needsMore(ServiceLocator.settings.quotaBytes)
        return if (remaining > 0 || moreToCache) Result.retry() else Result.success()
    }

    /** True while the cache is below [REFILL_RATIO] of the quota. */
    private fun needsMore(quotaBytes: Long): Boolean {
        if (!VodCache.isInitialized()) return false
        return VodCache.sizeBytes() < quotaBytes * REFILL_RATIO
    }

    /** Pulls one more page of the active feed and queues it. False when nothing new was added. */
    private suspend fun refill(): Boolean {
        val settings = ServiceLocator.settings
        val source = settings.feedSource
        val prefs = applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val key = "cursor_${source.storageValue}"
        var cursor = prefs.getInt(key, 1)

        val page = runCatching {
            when (source) {
                FeedSource.PC -> ServiceLocator.api.recommendPc(cursor)
                FeedSource.APP -> ServiceLocator.api.recommendApp(cursor)
            }
        }.getOrDefault(emptyList())

        if (page.isEmpty()) {
            // Feed exhausted or rate limited: restart from the first page and stop this round.
            prefs.edit().putInt(key, 1).apply()
            Log.i(TAG, "refill found nothing, cursor reset")
            return false
        }

        prefs.edit().putInt(key, cursor + 1).apply()
        PrefetchQueue.submit(
            context = applicationContext,
            items = page,
            limit = settings.prefetchCount,
            maxDurationSeconds = settings.maxDurationMinutes * 60L,
            source = source.storageValue,
        )
        val queued = PrefetchQueue.pendingCount(applicationContext)
        Log.i(TAG, "refill cursor=$cursor page=${page.size} queued=$queued")
        return queued > 0
    }

    companion object {
        private const val TAG = "PrefetchWorker"
        const val KEY_DONE = "done"
        const val KEY_PENDING = "pending"
        private const val PREFS = "bili_prefetch_refill"

        /** Keeps a single run comfortably below WorkManager's execution window. */
        private const val MAX_PER_RUN = 4
        private const val MAX_RUN_MILLIS = 8 * 60 * 1000L

        /** How many feed pages one worker run may pull on its own. */
        private const val MAX_REFILLS = 3

        /** Treat 90% of the quota as "full enough, stop background filling". */
        private const val REFILL_RATIO = 0.9

        /** Videos per worker run whose missing danmaku gets backfilled. */
        private const val MAX_DANMAKU_BACKFILL = 3

        /** Comment pages per worker run that get retried after a throttled prefetch. */
        private const val MAX_COMMENT_BACKFILL = 3
    }
}
