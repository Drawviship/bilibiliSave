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
import app.bilibilisave.core.model.FeedItem
import java.util.concurrent.TimeUnit

/**
 * Entry point for the recommendation-driven cache. Called from the feed after every page load.
 *
 * The actual download runs in [PrefetchWorker] so it survives the UI process and respects
 * network constraints (unmetered only when the user asks for it).
 */
@OptIn(UnstableApi::class)
object PrefetchScheduler {

    private const val TAG = "PrefetchScheduler"
    const val WORK_NAME = "bilibiliSave-prefetch"

    /** Stop background filling at this fraction of the quota. */
    private const val FILL_RATIO = 0.9

    fun submit(context: Context, items: List<FeedItem>) {
        if (!VodCache.isInitialized()) return
        val settings = CacheSettings.get(context)
        if (!settings.autoPrefetch) {
            Log.i(TAG, "auto prefetch disabled")
            return
        }
        PrefetchQueue.submit(
            context = context,
            items = items,
            limit = settings.prefetchCount,
            maxDurationSeconds = settings.maxDurationMinutes * 60L,
            source = settings.feedSource.storageValue,
        )
        val queued = PrefetchQueue.pendingCount(context)
        val underQuota = VodCache.sizeBytes() < settings.quotaBytes * FILL_RATIO
        Log.i(TAG, "queued=$queued underQuota=$underQuota")
        // Schedule even with an empty queue: the worker refills from the feed itself while the
        // disk quota is not yet near full.
        if (queued > 0 || underQuota) schedule(context, settings.wifiOnly)
    }

    /** Starts background filling if it is not already scheduled. */
    fun ensureScheduled(context: Context) {
        if (!VodCache.isInitialized()) return
        val settings = CacheSettings.get(context)
        if (VodCache.sizeBytes() >= settings.quotaBytes * FILL_RATIO) return
        WorkManager.getInstance(context).enqueueUniqueWork(
            WORK_NAME,
            ExistingWorkPolicy.KEEP,
            buildRequest(settings.wifiOnly),
        )
    }

    /** Schedules (or replaces) the background worker. */
    fun schedule(context: Context, wifiOnly: Boolean = CacheSettings.get(context).wifiOnly) {
        WorkManager.getInstance(context).enqueueUniqueWork(
            WORK_NAME,
            // REPLACE, not APPEND_OR_REPLACE: appending inherits the previous chain's
            // exponential backoff, which pushed new queue items minutes into the future.
            ExistingWorkPolicy.REPLACE,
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
