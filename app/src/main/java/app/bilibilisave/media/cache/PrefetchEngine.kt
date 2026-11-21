package app.bilibilisave.media.cache

import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import app.bilibilisave.core.model.FeedItem
import app.bilibilisave.core.net.BiliApiException
import app.bilibilisave.data.BiliApi
import kotlinx.coroutines.delay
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

            // Cache the comments together with the bytes: a cached video must be watchable —
            // and feel complete — with no network at all.
            prefetchDanmaku(api, job.cid, job.duration.takeIf { it > 0 } ?: info.timelength / 1000)
            prefetchDetailAndComments(api, job.bvid)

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

    /**
     * Fills in comment pages that a previous prefetch failed to fetch.
     *
     * Roughly one in ten videos ended up with a cached description but no comments: the worker
     * fires view + page + several thread requests back to back and Bilibili starts throttling.
     * Small, bounded top-ups spread the retries over later runs.
     */
    suspend fun backfillComments(api: BiliApi, limit: Int = 2): Int {
        if (!CommentStore.isInitialized()) return 0
        var done = 0
        for (meta in CachedMetaStore.all()) {
            if (done >= limit) break
            if (CommentStore.hasPage(meta.bvid, 1)) continue
            val aid = meta.aid.takeIf { it > 0 }
                ?: runCatching { api.videoDetail(meta.bvid).aid }.getOrNull()?.takeIf { it > 0 }
                ?: continue
            CachedMetaStore.updateAid(meta.bvid, aid)
            val feed = runCatching { api.comments(aid, page = 1) }.getOrNull() ?: continue
            CommentStore.writePage(meta.bvid, 1, feed.total, feed.comments)
            done++
        }
        if (done > 0) Log.i(TAG, "comments backfilled=$done")
        return done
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

    /**
     * Downloads every 6-minute danmaku segment of a video, skipping spans already on disk.
     *
     * Failures are swallowed on purpose: a video whose comments could not be fetched is still a
     * perfectly good cached video, and the prefetch job must not fail because of it.
     */
    private suspend fun prefetchDanmaku(api: BiliApi, cid: Long, durationSeconds: Long) {
        if (cid <= 0) return
        val segments = if (durationSeconds > 0) {
            ((durationSeconds + SEGMENT_SECONDS - 1) / SEGMENT_SECONDS).toInt().coerceAtMost(MAX_SEGMENTS)
        } else {
            DEFAULT_SEGMENTS
        }
        var fetched = 0
        for (index in 1..segments) {
            if (DanmakuStore.has(cid, index)) continue
            val bytes = runCatching { api.danmakuSegment(cid, 0, index) }.getOrNull() ?: continue
            DanmakuStore.write(cid, index, bytes)
            fetched++
        }
        if (fetched > 0) Log.i(TAG, "danmaku $cid: $fetched/$segments segments cached")
    }

    /**
     * Brings already-cached videos up to date with danmaku.
     *
     * Those cached before danmaku caching existed (or whose comment fetch failed) would
     * otherwise stay comment-less forever, since [prefetchOne] skips anything already in
     * [CachedMetaStore]. Bounded per call so a single worker run cannot spend all its time here.
     */
    suspend fun backfillDanmaku(api: BiliApi, limit: Int = 3): Int {
        if (!DanmakuStore.isInitialized()) return 0
        var done = 0
        for (meta in CachedMetaStore.all()) {
            if (done >= limit) break
            if (meta.cid <= 0) continue
            if (DanmakuStore.has(meta.cid, 1)) continue
            prefetchDanmaku(api, meta.cid, meta.duration)
            done++
        }
        return done
    }

    /**
     * Caches the description and the first page of comments for a prefetched video.
     *
     * Comments are addressed by `aid`, which a `BV…` key does not carry, so this goes through the
     * view endpoint once and reuses the result for the 简介 pane as well.
     */
    private suspend fun prefetchDetailAndComments(api: BiliApi, videoKey: String) {
        val detail = runCatching { api.videoDetail(videoKey) }.getOrNull() ?: return
        CommentStore.writeDetail(videoKey, detail)

        // The uploader's face is part of the video's identity: keep it for offline playback.
        val owner = detail.owner
        if (owner != null && owner.mid > 0 && !AvatarStore.has(owner.mid)) {
            val face = owner.face?.takeIf { it.isNotBlank() }
            if (face != null) {
                val url = if (face.startsWith("//")) "https:$face" else face
                api.downloadImage(url)?.let { AvatarStore.write(owner.mid, it) }
            }
        }

        val oid = detail.aid.takeIf { it > 0 } ?: return
        // Remember the aid with the cache entry: offline, a BV-keyed video has no other way to
        // recover it and the comment tab would be unusable.
        CachedMetaStore.updateAid(videoKey, oid)
        val feed = runCatching { api.comments(oid, page = 1) }.getOrNull() ?: return
        CommentStore.writePage(videoKey, 1, feed.total, feed.comments)

        // First page of each popular thread, so "共 N 条回复" is usable offline too. Bounded:
        // a hot comment section can have hundreds of threads and caching them all would cost
        // more than the video itself.
        var threads = 0
        for (comment in feed.comments) {
            if (threads >= MAX_CACHED_THREADS) break
            if (comment.count <= 0) continue
            if (CommentStore.hasReplies(videoKey, comment.rpid)) continue
            delay(THREAD_REQUEST_GAP_MS)
            val replies = runCatching { api.commentReplies(oid, comment.rpid) }.getOrNull() ?: continue
            CommentStore.writeReplies(videoKey, comment.rpid, 1, replies.total, replies.comments)
            threads++
        }

        Log.i(
            TAG,
            "comments $videoKey: page1=${feed.comments.size}/${feed.total} threads=$threads",
        )
    }

    /** Threads whose first reply page is cached alongside the video. */
    private const val MAX_CACHED_THREADS = 3

    /** Gap between thread requests; back-to-back calls are what gets the worker throttled. */
    private const val THREAD_REQUEST_GAP_MS = 400L

    private const val SEGMENT_SECONDS = 360L
    private const val MAX_SEGMENTS = 4
    private const val DEFAULT_SEGMENTS = 2
}
