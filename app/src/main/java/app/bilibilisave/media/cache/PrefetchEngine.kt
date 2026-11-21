package app.bilibilisave.media.cache

import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import app.bilibilisave.core.model.FeedItem
import app.bilibilisave.core.net.BiliApiException
import app.bilibilisave.data.BiliApi
import okhttp3.OkHttpClient

/**
 * Downloads one queued video into [VodCache] and records its metadata.
 *
 * Shared by the WorkManager worker (background) so there is a single code path for
 * "resolve playurl -> download both DASH tracks -> persist metadata".
 */
@OptIn(UnstableApi::class)
object PrefetchEngine {

    private const val TAG = "PrefetchEngine"

    /** Returns true when the video is fully cached and metadata was written. */
    suspend fun prefetchOne(job: PrefetchJob, api: BiliApi, client: OkHttpClient): Boolean {
        if (!VodCache.isInitialized()) return false
        if (CachedMetaStore.get(job.bvid) != null) {
            Log.i(TAG, "already cached ${job.bvid}")
            return true
        }
        try {
            val info = api.playUrl(job.bvid, job.cid)
            val video = VodCache.pickVideo(info)
            if (video == null) {
                Log.w(TAG, "no video track for ${job.bvid}")
                return false
            }
            val videoKey = VodCache.videoKey(job.bvid, job.cid, video.id)
            VodCache.downloadTrack(client, video.url, videoKey)

            val audio = VodCache.pickAudio(info)
            val audioKey = audio?.let {
                VodCache.audioKey(job.bvid, job.cid, it.id).also { key ->
                    VodCache.downloadTrack(client, it.url, key)
                }
            }

            CachedMetaStore.save(
                CachedMeta(
                    bvid = job.bvid,
                    cid = job.cid,
                    title = job.title,
                    cover = job.cover,
                    upName = job.upName,
                    // The app feed has no duration; fall back to what playurl reports.
                    duration = if (job.duration > 0) job.duration else info.timelength / 1000,
                    videoUrl = video.url,
                    videoKey = videoKey,
                    audioUrl = audio?.url,
                    audioKey = audioKey,
                    qualityId = video.id,
                    height = video.height,
                    savedAt = System.currentTimeMillis(),
                ),
            )
            Log.i(TAG, "prefetched ${job.bvid}/${job.cid} (${video.height}p, ${video.codecs})")
            return true
        } catch (e: BiliApiException) {
            Log.w(TAG, "api error ${e.code} for ${job.bvid}: ${e.rawMessage}")
            return false
        } catch (e: Exception) {
            Log.w(TAG, "failed ${job.bvid}: ${e.message}")
            return false
        }
    }

    /** Builds a queue job from a feed card. */
    fun FeedItem.toJob(priority: Int): PrefetchJob? {
        val id = bvid ?: return null
        if (cid <= 0) return null
        return PrefetchJob(
            bvid = id,
            cid = cid,
            title = title,
            cover = cover,
            upName = owner?.name,
            duration = durationSeconds,
            priority = priority,
            enqueuedAt = System.currentTimeMillis(),
        )
    }
}
