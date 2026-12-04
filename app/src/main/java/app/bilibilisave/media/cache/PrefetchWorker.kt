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

        Log.i(
            TAG,
            "start queue=${PrefetchQueue.pendingCount(applicationContext)} " +
                "bytes=${VodCache.sizeBytes()} quota=${ServiceLocator.settings.quotaBytes}",
        )

        // Drop ghosts before refilling: metadata whose bytes the evictor removed would otherwise
        // keep the cache "full" in the eyes of `needsMore` while nothing in those rows is playable.
        runCatching { VodCache.reconcile() }
            .onSuccess { if (it.changed) Log.i(TAG, "reconciled cache: $it") }
            .onFailure { Log.w(TAG, "reconcile failed", it) }

        // Release what slid off the feed before downloading anything new: otherwise the quota is
        // permanently full of yesterday's recommendations and today's cannot land.
        runCatching { CacheRetention.sweep(applicationContext) }
            .onSuccess { if (it > 0) Log.i(TAG, "retention sweep removed=$it") }
            .onFailure { Log.w(TAG, "retention sweep failed", it) }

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
                // Re-queue instead of dropping: `next()` already removed the job, and a transient
                // throttle would otherwise make the "等待下载" row vanish without a cached video.
                val requeued = PrefetchQueue.requeue(applicationContext, job, "download failed")
                Log.i(TAG, "download failed bvid=${job.bvid} attempt=${job.attempts + 1} requeued=$requeued")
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

        // Backfill runs *after* the visible work, and only with whatever wall clock is left.
        // It used to run first: a single long video can need twenty danmaku segments plus a
        // dozen reply pages, which stalled the queue for minutes while the cache screen showed
        // a list of "等待下载" rows that never moved.
        val deadline = startedAt + MAX_RUN_MILLIS - BACKFILL_RESERVE_MILLIS
        if (System.currentTimeMillis() < deadline) {
            runCatching { PrefetchEngine.backfillDanmaku(ServiceLocator.api, MAX_DANMAKU_BACKFILL, deadline) }
                .onSuccess { if (it > 0) Log.i(TAG, "danmaku backfilled=$it") }
                .onFailure { Log.w(TAG, "danmaku backfill failed", it) }
            runCatching {
                PrefetchEngine.backfillComments(ServiceLocator.api, MAX_COMMENT_BACKFILL, deadlineMillis = deadline)
            }.onSuccess { if (it > 0) Log.i(TAG, "comments backfilled=$it") }
        } else {
            Log.i(TAG, "backfill skipped: run budget exhausted")
        }

        val remaining = PrefetchQueue.pendingCount(applicationContext)
        Log.i(
            TAG,
            "done processed=$processed pending=$remaining " +
                "elapsed=${System.currentTimeMillis() - startedAt}ms",
        )
        // Retry only when real work is left. Returning `retry()` merely because the disk is below
        // its target quota makes WorkManager back off exponentially (30s → 60s → … → 15min), and
        // while the unique work waits, `KEEP` turns every new enqueue into a no-op — which is
        // exactly how a list of "等待下载" rows can sit forever. Filling continues on the next app
        // start or feed visit via `PrefetchScheduler.ensureScheduled`.
        return if (remaining > 0) Result.retry() else Result.success()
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
        // Start past the first pages on purpose: page 1 is exactly what the home screen shows,
        // and a worker that re-fetches it caches a duplicate of the visible feed instead of
        // content the user has not seen. Wraps back instead of restarting at 1.
        var cursor = prefs.getInt(key, REFILL_START_PAGE).coerceIn(REFILL_START_PAGE, REFILL_MAX_PAGE)

        val page = runCatching {
            when (source) {
                FeedSource.PC -> ServiceLocator.api.recommendPc(cursor)
                FeedSource.APP -> ServiceLocator.api.recommendApp(cursor)
            }
        }.getOrDefault(emptyList())

        if (page.isEmpty()) {
            // Feed exhausted or rate limited: restart from the start page and stop this round.
            prefs.edit().putInt(key, REFILL_START_PAGE).apply()
            Log.i(TAG, "refill found nothing, cursor reset")
            return false
        }

        prefs.edit().putInt(key, if (cursor >= REFILL_MAX_PAGE) REFILL_START_PAGE else cursor + 1).apply()
        // A page the worker pulled on its own is still part of the feed the user can scroll to,
        // so it renews retention too.
        CacheRetention.observeFeed(page.map { it.videoKey })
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

        /** Wall clock kept aside for the danmaku/comment backfill at the end of a run. */
        private const val BACKFILL_RESERVE_MILLIS = 60 * 1000L

        /** Treat 90% of the quota as "full enough, stop background filling". */
        private const val REFILL_RATIO = 0.9

        /**
         * First feed page the worker pulls on its own.
         *
         * Page 1 is the home screen the user is looking at; caching it would only duplicate the
         * visible feed. Starting at page 3 reaches content that is not on screen yet, and the
         * cursor wraps at [REFILL_MAX_PAGE] so long sessions keep seeing new pages.
         */
        private const val REFILL_START_PAGE = 3
        private const val REFILL_MAX_PAGE = 20

        /** Videos per worker run whose missing danmaku gets backfilled. */
        private const val MAX_DANMAKU_BACKFILL = 3

        /** Comment pages per worker run that get retried after a throttled prefetch. */
        private const val MAX_COMMENT_BACKFILL = 3
    }
}
