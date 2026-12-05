package app.bilibilisave.media.cache

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.bilibilisave.core.model.FeedSource
import app.bilibilisave.core.net.BiliApiException
import app.bilibilisave.di.ServiceLocator
import java.io.IOException

/**
 * Runs the prefetch queue outside the UI lifecycle.
 *
 * The worker is bounded (items and wall clock) because WorkManager gives roughly 10 minutes;
 * if work remains it returns `retry()` so the system re-schedules the remainder. Returning
 * `failure()` is avoided on purpose: a single dead video must not poison the whole queue.
 *
 * The queue is topped up only when it runs low, and the top-up size is capped by the *remaining
 * disk budget* ([PrefetchBudget]) and by how many items this run can still drain. The old policy
 * refilled a full page whenever the queue was empty and the cache was below 90% — so a refresh
 * could queue far more videos than the remaining space could hold, and a queue longer than one
 * run made the worker `retry()` every time (WorkManager backs off 30s → 60s → … → 15min).
 */
class PrefetchWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        ServiceLocator.init(applicationContext)
        PrefetchQueue.init(applicationContext)

        val startedAt = System.currentTimeMillis()
        val settings = ServiceLocator.settings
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
                "bytes=${VodCache.sizeBytes()} quota=${settings.quotaBytes} " +
                PrefetchBudget.describe(applicationContext),
        )

        // Drop ghosts before refilling: metadata whose bytes the evictor removed would otherwise
        // keep the cache "full" in the eyes of the budget while nothing in those rows is playable.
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

            // Re-read every iteration: each finished video moves bytes onto the disk, and the
            // average entry size sharpens as the library grows. Once nothing fits, downloading
            // more would only make the evictor delete an older video right after it completed.
            val budget = PrefetchBudget.snapshot(applicationContext)
            if (!budget.hasRoom) {
                Log.i(
                    TAG,
                    "no room left (${PrefetchBudget.describe(applicationContext)})",
                )
                // One more sweep, then give up. The entry that just finished downloading can be
                // the one that crosses the pressure line, and that same run has already done its
                // only sweep at the top — without this, "full" would be reported even though a
                // video that slid off the feed a moment ago is right there to release. If nothing
                // is sweepable, stop: `PrefetchScheduler` will not schedule again either, and
                // looping here would only burn the run's wall clock.
                val freed = runCatching { CacheRetention.sweep(applicationContext) }
                    .getOrDefault(0)
                if (freed > 0 && PrefetchBudget.snapshot(applicationContext).hasRoom) {
                    Log.i(TAG, "swept $freed stale entries; continuing")
                    continue
                }
                break
            }

            // Top up only when the queue runs low, and never beyond what this run can still
            // drain: a queue that outlives the run forces `retry()` and WorkManager's exponential
            // backoff, which is how "等待下载" rows used to sit still for fifteen minutes.
            val pendingNow = PrefetchQueue.pendingCount(applicationContext)
            if (pendingNow <= QUEUE_LOW_WATER && refills < MAX_REFILLS) {
                val room = MAX_PER_RUN - processed - pendingNow
                if (room > 0) {
                    refills++
                    val limit = minOf(settings.prefetchCount, budget.capacity, room, REFILL_BATCH_MAX)
                    if (limit > 0) {
                        // The account's own lists come first: they are explicit user intent,
                        // while the feed is a guess. Falling back to the feed keeps the queue
                        // moving when the opt-in sources are off, empty or fully cached already —
                        // but only when recommendation prefetching is actually enabled.
                        val collectionQueued = runCatching {
                            CollectionPrefetch.refill(applicationContext, ServiceLocator.api, limit)
                        }.getOrElse { 0 }
                        if (collectionQueued == 0 && settings.autoPrefetch) refill(limit)
                    }
                }
            }

            val job = PrefetchQueue.next(applicationContext) ?: break
            val outcome = PrefetchEngine.prefetchOne(
                job,
                ServiceLocator.api,
                ServiceLocator.mediaClient,
                // Read per job: changing the setting applies to the next video, no restart.
                threads = settings.downloadThreads,
                // Leave room for the trailing backfill pass, and do not let the optional sidecars
                // of one video consume the whole run.
                deadlineMillis = startedAt + MAX_RUN_MILLIS - BACKFILL_RESERVE_MILLIS,
            )
            when (outcome) {
                PrefetchEngine.Outcome.DONE -> Unit
                PrefetchEngine.Outcome.YIELDED -> {
                    // Playback started (or the run was cut short on purpose). Put the job back
                    // **without** consuming an attempt: it did not fail, and two of these used to
                    // exhaust `MAX_ATTEMPTS` and drop the video from the queue permanently.
                    val requeued = PrefetchQueue.requeue(
                        applicationContext,
                        job,
                        "deferred for playback",
                        consumeAttempt = false,
                    )
                    Log.i(TAG, "deferred bvid=${job.bvid} requeued=$requeued")
                    // Everything after this point competes with the player for the same bandwidth
                    // and the same SimpleCache, so stop the run instead of starting the next video.
                    break
                }
                PrefetchEngine.Outcome.FAILED -> {
                    // Re-queue instead of dropping: `next()` already removed the job, and a
                    // transient throttle would otherwise make the "等待下载" row vanish without a
                    // cached video.
                    val requeued = PrefetchQueue.requeue(applicationContext, job, "download failed")
                    Log.i(TAG, "download failed bvid=${job.bvid} attempt=${job.attempts + 1} requeued=$requeued")
                }
                PrefetchEngine.Outcome.THROTTLED -> {
                    // The video itself is fine (its bytes and row are written); the *round* is
                    // over. Requeueing it as a failure would be wrong, and continuing would fire
                    // the same rejected request at every remaining video.
                    PrefetchQueue.requeue(
                        applicationContext,
                        job,
                        "risk control",
                        consumeAttempt = false,
                    )
                    Log.w(TAG, "risk control hit, ending this round after $processed items")
                    processed++
                    break
                }
            }
            processed++
            setProgress(
                workDataOf(
                    KEY_DONE to processed,
                    KEY_PENDING to PrefetchQueue.pendingCount(applicationContext),
                ),
            )
            Log.i(TAG, "worker processed=$processed bvid=${job.bvid} outcome=$outcome")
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
        val budget = PrefetchBudget.snapshot(applicationContext)
        Log.i(
            TAG,
            "done processed=$processed pending=$remaining " +
                "elapsed=${System.currentTimeMillis() - startedAt}ms " +
                PrefetchBudget.describe(applicationContext),
        )
        // Retry only when real work is left *and* it can still fit. Returning `retry()` merely
        // because the disk is below its target quota makes WorkManager back off exponentially
        // (30s → 60s → … → 15min), and while the unique work waits, `KEEP` turns every new
        // enqueue into a no-op — which is exactly how a list of "等待下载" rows can sit forever.
        // A queue that no longer fits stays put until the user frees space; filling resumes on the
        // next app start or feed visit via `PrefetchScheduler.ensureScheduled`.
        return if (remaining > 0 && budget.hasRoom) Result.retry() else Result.success()
    }

    /**
     * Pulls one more page of the active feed and queues at most [limit] of its videos.
     *
     * False when nothing was added (feed unreachable, exhausted, or everything filtered out).
     */
    private suspend fun refill(limit: Int): Boolean {
        val settings = ServiceLocator.settings
        val source = settings.feedSource
        val prefs = applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val key = "cursor_${source.storageValue}"
        // The two feeds page differently. The web feed uses a page number, and the worker starts
        // past the first pages on purpose: page 1 is exactly what the home screen shows, and
        // re-fetching it caches a duplicate of the visible feed. The app feed's `idx` is a
        // descending cursor (see BiliApi.recommendApp): 0 means "newest", and the next cursor is
        // the last card's own idx, so there is no page number to clamp or wrap around.
        val appFeed = source == FeedSource.APP
        val cursor = if (appFeed) {
            prefs.getInt(key, 0).coerceAtLeast(0)
        } else {
            prefs.getInt(key, REFILL_START_PAGE).coerceIn(REFILL_START_PAGE, REFILL_MAX_PAGE)
        }

        // Only a transport failure means "the feed could not be reached right now". A risk-control
        // (`-352`) or other API error must not reset the cursor or be read as "no more videos":
        // that silently emptied the queue and restarted the crawl from page 3 every round.
        val fetched = try {
            when (source) {
                FeedSource.PC -> ServiceLocator.api.recommendPc(cursor) to
                    (if (cursor >= REFILL_MAX_PAGE) REFILL_START_PAGE else cursor + 1)
                FeedSource.APP -> {
                    val page = ServiceLocator.api.recommendApp(cursor)
                    // A null cursor means the response carried no idx; starting over at the
                    // newest cards beats re-requesting the same window forever.
                    page.items to (page.nextIdx ?: 0)
                }
            }
        } catch (e: IOException) {
            Log.w(TAG, "refill network failure cursor=$cursor", e)
            return false
        } catch (e: BiliApiException) {
            Log.w(TAG, "refill rejected by api ${e.code} cursor=$cursor")
            return false
        }
        val (page, nextCursor) = fetched

        if (page.isEmpty()) {
            // Feed exhausted or rate limited: restart from the start page and stop this round.
            prefs.edit().putInt(key, if (appFeed) 0 else REFILL_START_PAGE).apply()
            Log.i(TAG, "refill found nothing, cursor reset")
            return false
        }

        prefs.edit().putInt(key, nextCursor).apply()
        // A page the worker pulled on its own is still part of the feed the user can scroll to,
        // so it renews retention too.
        CacheRetention.observeFeed(page.map { it.videoKey })
        PrefetchQueue.submit(
            context = applicationContext,
            items = page,
            limit = limit,
            maxDurationSeconds = settings.maxDurationMinutes * 60L,
            source = source.storageValue,
        )
        val queued = PrefetchQueue.pendingCount(applicationContext)
        Log.i(TAG, "refill cursor=$cursor page=${page.size} limit=$limit queued=$queued")
        return queued > 0
    }

    companion object {
        private const val TAG = "PrefetchWorker"
        const val KEY_DONE = "done"
        const val KEY_PENDING = "pending"
        private const val PREFS = "bili_prefetch_refill"

        /**
         * Safety cap on videos per run; the wall clock is the real limit.
         *
         * Kept above [REFILL_BATCH_MAX] so a queue topped up mid-run can still be drained by the
         * same run instead of forcing a `retry()` with its exponential backoff.
         */
        private const val MAX_PER_RUN = 8
        private const val MAX_RUN_MILLIS = 8 * 60 * 1000L

        /** How many feed pages one worker run may pull on its own. */
        private const val MAX_REFILLS = 3

        /**
         * Refill when the queue drops to this many jobs.
         *
         * A low watermark (rather than "only when empty") keeps the downloader busy without
         * letting the queue turn into a wall of "等待下载" rows.
         */
        private const val QUEUE_LOW_WATER = 2

        /**
         * Most jobs a single refill may add.
         *
         * Small batches are the point: the queue is supposed to stay drainable within one run.
         * `prefetchCount` from the settings still caps it, as does the remaining disk budget.
         */
        private const val REFILL_BATCH_MAX = 4

        /** Wall clock kept aside for the danmaku/comment backfill at the end of a run. */
        private const val BACKFILL_RESERVE_MILLIS = 60 * 1000L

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
        private const val MAX_COMMENT_BACKFILL = 8
    }
}
