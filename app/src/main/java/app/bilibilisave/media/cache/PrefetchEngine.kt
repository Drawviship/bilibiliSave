package app.bilibilisave.media.cache

import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import app.bilibilisave.core.model.Comment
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
        val existing = CachedMetaStore.get(job.bvid)
        if (existing != null) {
            // Metadata alone is not proof of a cache hit: the LRU evicts bytes but not our rows.
            // A byte-less row must be re-downloaded, otherwise the video is skipped forever and
            // the cache page keeps a ghost entry nobody can play.
            if (VodCache.isFullyCached(existing)) {
                Log.i(TAG, "already cached ${job.bvid}")
                return true
            }
            Log.i(TAG, "metadata without bytes, re-downloading ${job.bvid}")
            CachedMetaStore.remove(job.bvid)
        }
        // Both tracks stay protected until the metadata row is written; releasing after each
        // `downloadTrack` would leave the finished track unprotected while the other one downloads.
        val protectedKeys = ArrayList<String>(2)
        DownloadMeter.begin(job.title ?: job.bvid)
        try {
            val info = api.playUrl(job.bvid, job.cid)
            val video = VodCache.pickVideo(info)
            if (video == null) {
                Log.w(TAG, "no video track for ${job.bvid}")
                return false
            }
            val videoKey = VodCache.videoKey(job.bvid, job.cid, video.id)
            VodCache.protectKey(videoKey)
            protectedKeys += videoKey
            VodCache.downloadTrack(client, video.url, videoKey) { DownloadMeter.onBytes(it) }

            val audio = VodCache.pickAudio(info)
            val audioKey = audio?.let {
                VodCache.audioKey(job.bvid, job.cid, it.id).also { key ->
                    VodCache.protectKey(key)
                    protectedKeys += key
                    VodCache.downloadTrack(client, it.url, key) { DownloadMeter.onBytes(it) }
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
        } finally {
            DownloadMeter.end()
            VodCache.releaseKeys(protectedKeys)
        }
    }

    /**
     * Fills in comment pages that a previous prefetch failed to fetch, then continues the
     * reply backfill (`带 N 条回复` threads) left over from earlier prefetches.
     *
     * Roughly one in ten videos ended up with a cached description but no comments: the worker
     * fires view + page + several thread requests back to back and Bilibili starts throttling.
     * Small, bounded top-ups spread the retries over later runs.
     *
     * @param replyBudget requests a single run may spend on thread pages.
     */
    suspend fun backfillComments(
        api: BiliApi,
        limit: Int = 2,
        replyBudget: Int = MAX_REPLY_BACKFILL,
        deadlineMillis: Long = Long.MAX_VALUE,
    ): Int {
        if (!CommentStore.isInitialized()) return 0
        var done = 0
        for (meta in CachedMetaStore.all()) {
            if (done >= limit) break
            if (System.currentTimeMillis() >= deadlineMillis) break
            if (CommentStore.hasPage(meta.bvid, 1)) continue
            val aid = meta.aid.takeIf { it > 0 }
                ?: runCatching { api.videoDetail(meta.bvid).aid }.getOrNull()?.takeIf { it > 0 }
                ?: continue
            CachedMetaStore.updateAid(meta.bvid, aid)
            val feed = runCatching { api.comments(aid, page = 1) }.getOrNull() ?: continue
            CommentStore.writePage(meta.bvid, 1, feed.total, feed.comments)
            done++
        }

        // Reply pages: a hot thread can be 100+ replies and every prefetch is only allowed a
        // handful of requests, so the tail is completed across runs instead of being lost.
        val budget = intArrayOf(replyBudget)
        var replyPages = 0
        var scanned = 0
        for (meta in CachedMetaStore.all()) {
            if (budget[0] <= 0) break
            if (scanned >= MAX_REPLY_SCAN_VIDEOS) break
            if (System.currentTimeMillis() >= deadlineMillis) break
            if (meta.aid <= 0) continue
            val page = CommentStore.readPage(meta.bvid, 1) ?: continue
            if (page.comments.isEmpty()) continue
            scanned++
            for (comment in page.comments.sortedBy { it.count }) {
                if (budget[0] <= 0) break
                if (comment.count <= 0) continue
                replyPages += cacheThread(api, meta.bvid, meta.aid, comment, budget)
            }
        }
        if (done > 0 || replyPages > 0) {
            Log.i(TAG, "comments backfilled=$done replyPages=$replyPages")
        }
        return done + replyPages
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
     * Full length on purpose: danmaku are the cheapest part of a cached video (a few hundred
     * KB) and a "cached" video that goes silent in its second half is worse than one with no
     * comments at all. Capped at [MAX_SEGMENTS] (2h) so a 10h livestream replay cannot turn
     * into hundreds of requests.
     * Failures are swallowed on purpose: a video whose comments could not be fetched is still a
     * perfectly good cached video, and the prefetch job must not fail because of it.
     */
    private suspend fun prefetchDanmaku(
        api: BiliApi,
        cid: Long,
        durationSeconds: Long,
        maxNewSegments: Int = Int.MAX_VALUE,
        deadlineMillis: Long = Long.MAX_VALUE,
    ) {
        if (cid <= 0) return
        val segments = expectedSegments(durationSeconds)
        var fetched = 0
        for (index in 1..segments) {
            if (fetched >= maxNewSegments) break
            if (System.currentTimeMillis() >= deadlineMillis) break
            if (DanmakuStore.has(cid, index)) continue
            if (fetched > 0) delay(DANMAKU_REQUEST_GAP_MS)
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
    suspend fun backfillDanmaku(
        api: BiliApi,
        limit: Int = 3,
        deadlineMillis: Long = Long.MAX_VALUE,
    ): Int {
        if (!DanmakuStore.isInitialized()) return 0
        var done = 0
        for (meta in CachedMetaStore.all()) {
            if (done >= limit) break
            if (System.currentTimeMillis() >= deadlineMillis) break
            if (meta.cid <= 0) continue
            if (danmakuComplete(meta.cid, meta.duration)) continue
            // A backfill run may top up a long video, but not 20 segments per video at once.
            prefetchDanmaku(
                api = api,
                cid = meta.cid,
                durationSeconds = meta.duration,
                maxNewSegments = MAX_DANMAKU_BACKFILL_SEGMENTS,
                deadlineMillis = deadlineMillis,
            )
            done++
        }
        return done
    }

    /** Number of 6-minute segments the prefetcher wants for a given duration. */
    private fun expectedSegments(durationSeconds: Long): Int =
        if (durationSeconds > 0) {
            ((durationSeconds + SEGMENT_SECONDS - 1) / SEGMENT_SECONDS).toInt()
                .coerceAtMost(MAX_SEGMENTS)
        } else {
            DEFAULT_SEGMENTS
        }

    private fun danmakuComplete(cid: Long, durationSeconds: Long): Boolean {
        if (cid <= 0) return true
        for (index in 1..expectedSegments(durationSeconds)) {
            if (!DanmakuStore.has(cid, index)) return false
        }
        return true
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

        // Every reply page of each thread, not just the first: "共 N 条回复" must open to N
        // replies offline, and a single request often only covers the first 20. Requests are
        // budgeted because a hot section can have hundreds of threads — the remainder is
        // picked up by [backfillComments] on later worker runs.
        val budget = intArrayOf(MAX_INITIAL_REPLY_REQUESTS)
        var threads = 0
        var replyPages = 0
        // Smallest threads first: a 1-2 reply thread is complete after one request, which
        // maximises the number of fully cached threads within the same budget.
        for (comment in feed.comments.sortedBy { it.count }) {
            if (budget[0] <= 0) break
            if (comment.count <= 0) continue
            val spent = cacheThread(api, videoKey, oid, comment, budget)
            if (spent > 0) {
                threads++
                replyPages += spent
            }
        }

        Log.i(
            TAG,
            "comments $videoKey: page1=${feed.comments.size}/${feed.total} " +
                "threads=$threads replyPages=$replyPages",
        )
    }

    /**
     * Fetches every page of one thread's replies, spending from [budget] (a single-element
     * counter shared by the whole video). Stops early when the server returns an empty page,
     * when the thread is already complete on disk, or when the budget runs out.
     *
     * @return number of requests actually spent.
     */
    private suspend fun cacheThread(
        api: BiliApi,
        videoKey: String,
        oid: Long,
        root: Comment,
        budget: IntArray,
    ): Int {
        val pages = ((root.count + REPLIES_PER_PAGE - 1) / REPLIES_PER_PAGE)
            .coerceIn(1, MAX_REPLY_PAGES_PER_THREAD)
        var spent = 0
        for (page in 1..pages) {
            if (budget[0] <= 0) break
            if (CommentStore.hasReplies(videoKey, root.rpid, page)) continue
            delay(THREAD_REQUEST_GAP_MS)
            val replies = runCatching { api.commentReplies(oid, root.rpid, page, REPLIES_PER_PAGE) }
                .getOrNull() ?: break
            if (page == 1 && replies.comments.isEmpty() && root.count > 0) {
                // Bilibili answers the reply endpoint with an empty list while throttling; the
                // empty page is not stored (CommentStore drops it) and the next run retries.
                Log.w(TAG, "reply page empty for root=${root.rpid} count=${root.count}")
                break
            }
            CommentStore.writeReplies(videoKey, root.rpid, page, replies.total, replies.comments)
            budget[0]--
            spent++
            // The thread had fewer replies than its counter claimed.
            if (replies.comments.isEmpty()) break
        }
        return spent
    }

    /** First-page reply requests a single prefetch may spend. */
    private const val MAX_INITIAL_REPLY_REQUESTS = 6

    /** Reply requests a single backfill run may spend across all cached videos. */
    private const val MAX_REPLY_BACKFILL = 10

    /** Videos whose threads a single backfill run inspects (bounds the scan). */
    private const val MAX_REPLY_SCAN_VIDEOS = 8

    private const val REPLIES_PER_PAGE = 20

    /** Cap on pages of one thread; a "1000 reply" thread is not worth 50 requests. */
    private const val MAX_REPLY_PAGES_PER_THREAD = 10

    /** Gap between thread requests; back-to-back calls are what gets the worker throttled. */
    private const val THREAD_REQUEST_GAP_MS = 400L

    // A 2h video is 20 segments of 6 minutes; anything longer keeps its first 2h of danmaku.
    private const val SEGMENT_SECONDS = 360L
    private const val MAX_SEGMENTS = 20
    private const val DEFAULT_SEGMENTS = 2

    /** Gap between danmaku segment requests, same throttling reason as threads. */
    private const val DANMAKU_REQUEST_GAP_MS = 250L

    /** Segments one backfill run may add per video. */
    private const val MAX_DANMAKU_BACKFILL_SEGMENTS = 6
}
