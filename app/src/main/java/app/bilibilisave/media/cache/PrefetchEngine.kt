package app.bilibilisave.media.cache

import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import app.bilibilisave.core.model.Comment
import app.bilibilisave.core.net.BiliApiException
import app.bilibilisave.data.BiliApi
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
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

    /**
     * Outcome of one prefetch attempt.
     *
     * This used to be a plain `Boolean`, which conflated three very different things. The worker
     * requeued on `false` and bumped `attempts`, so "the user opened the player and we politely
     * stepped aside" was recorded as a failure — two of those and `MAX_ATTEMPTS` dropped the video
     * from the queue entirely. A user who opens the player twice while browsing therefore silently
     * lost those queued videos forever, with only "download failed" in the log.
     *
     * [YIELDED] must not consume a retry: the download did not fail, it was deferred, and the
     * bytes already written are still valid for the next attempt.
     */
    enum class Outcome {
        /** Both tracks are on disk and the metadata row is written. */
        DONE,

        /**
         * Interrupted on purpose — playback started, or the worker was stopped. The job goes back
         * to the queue **without** burning an attempt.
         */
        YIELDED,

        /** A real failure (network, risk control, a truncated track). Consumes an attempt. */
        FAILED,

        /**
         * Bilibili answered `-352` / `-412`: the rest of this round will be rejected too.
         *
         * The video itself may already be cached (risk control often arrives during the optional
         * sidecar work), so this is not a failure of *this* job — it is a statement about the
         * round. The worker stops instead of firing `playurl` at every remaining video, which is
         * exactly the retry storm `AGENTS.md` forbids.
         */
        THROTTLED,
    }

    /**
     * Downloads one video and records its metadata.
     *
     * [threads] is the total number of connections the two tracks may open together: the video
     * gets `threads - 1` byte ranges in parallel and the audio one stream, so neither track waits
     * for the other. `1` keeps the old strictly sequential, one-connection-at-a-time path.
     */
    suspend fun prefetchOne(
        job: PrefetchJob,
        api: BiliApi,
        client: OkHttpClient,
        threads: Int = CacheSettings.DEFAULT_DOWNLOAD_THREADS,
        /**
         * Wall clock (epoch millis) after which the trailing danmaku/comment work is skipped.
         *
         * The two tracks themselves are not cut short — abandoning a download halfway only leaves
         * bytes that the next attempt has to re-verify — but the sidecars are optional, and a
         * 20-minute video used to spend minutes fetching 20 danmaku segments plus six reply
         * threads after the bytes were already on disk. That ate the whole 8-minute worker window,
         * so the queue drained one video per run.
         */
        deadlineMillis: Long = Long.MAX_VALUE,
    ): Outcome {
        if (!VodCache.isInitialized()) return Outcome.FAILED
        val existing = CachedMetaStore.get(job.bvid)
        if (existing != null) {
            // Metadata alone is not proof of a cache hit: the LRU evicts bytes but not our rows.
            // A byte-less row must be re-downloaded, otherwise the video is skipped forever and
            // the cache page keeps a ghost entry nobody can play.
            if (VodCache.isFullyCached(existing)) {
                Log.i(TAG, "already cached ${job.bvid}")
                return Outcome.DONE
            }
            Log.i(TAG, "metadata without bytes, re-downloading ${job.bvid}")
            CachedMetaStore.remove(job.bvid)
        }
        // Both tracks stay protected until the metadata row is written; releasing after each
        // track would leave the finished track unprotected while the other one downloads.
        val protectedKeys = ArrayList<String>(2)
        DownloadMeter.begin(job.title ?: job.bvid)
        val now = System.currentTimeMillis()
        try {
            // Favorites / watch-later list endpoints expose no cid, so collection jobs arrive with
            // cid = 0. Resolve it once here and use that value for every cache key: resolving it
            // later would leave the audio/video keys pointing at a different "video".
            var cid = job.cid
            if (cid <= 0) {
                cid = runCatching { api.videoDetail(job.bvid).pages.firstOrNull()?.cid ?: 0L }
                    .getOrDefault(0L)
                if (cid <= 0) {
                    Log.w(TAG, "cannot resolve cid for ${job.bvid}")
                    return Outcome.FAILED
                }
            }
            val info = api.playUrl(job.bvid, cid)
            val video = VodCache.pickVideo(info)
            if (video == null) {
                Log.w(TAG, "no video track for ${job.bvid}")
                return Outcome.FAILED
            }
            val videoKey = VodCache.videoKey(job.bvid, cid, video.id)
            VodCache.protectKey(videoKey)
            protectedKeys += videoKey

            val audio = VodCache.pickAudio(info)
            val audioKey = audio?.let {
                VodCache.audioKey(job.bvid, cid, it.id).also { key ->
                    VodCache.protectKey(key)
                    protectedKeys += key
                }
            }
            val audioUrl = audio?.preferredUrl

            // Ask both CDNs for their sizes at once: the total drives the progress line, and the
            // downloader uses the same probe to decide whether byte ranges are honoured at all.
            val (videoProbe, audioProbe) = coroutineScope {
                val videoJob = async { TrackDownloader.probe(client, video.preferredUrl) }
                val audioJob = audioUrl?.let { url -> async { TrackDownloader.probe(client, url) } }
                videoJob.await() to audioJob?.await()
            }
            // The audio size is part of the same line: a total that only covers the video would
            // hit 100% while the audio stream is still running.
            val totalBytes = when {
                videoProbe == null -> 0L
                audioKey != null && audioProbe == null -> 0L
                else -> videoProbe.totalBytes + (audioProbe?.totalBytes ?: 0L)
            }
            DownloadMeter.setTotal(totalBytes)
            DownloadMeter.setDone(
                VodCache.cachedSpanBytes(videoKey) +
                    (audioKey?.let { VodCache.cachedSpanBytes(it) } ?: 0L),
            )

            if (threads <= 1 || audioUrl == null || audioKey == null) {
                TrackDownloader.download(client, video.preferredUrl, videoKey, videoProbe, 1) {
                    DownloadMeter.onBytes(it)
                }
                if (audioUrl != null && audioKey != null) {
                    TrackDownloader.download(client, audioUrl, audioKey, audioProbe, 1) {
                        DownloadMeter.onBytes(it)
                    }
                }
            } else {
                coroutineScope {
                    val videoJob = async {
                        TrackDownloader.download(
                            client,
                            video.preferredUrl,
                            videoKey,
                            videoProbe,
                            parallelism = (threads - 1).coerceAtLeast(1),
                        ) { DownloadMeter.onBytes(it) }
                    }
                    val audioJob = async {
                        TrackDownloader.download(client, audioUrl, audioKey, audioProbe, 1) {
                            DownloadMeter.onBytes(it)
                        }
                    }
                    videoJob.await()
                    audioJob.await()
                }
            }

            CachedMetaStore.save(
                CachedMeta(
                    bvid = job.bvid,
                    cid = cid,
                    title = job.title,
                    cover = job.cover,
                    upName = job.upName,
                    // The app feed has no duration; fall back to what playurl reports.
                    duration = if (job.duration > 0) job.duration else info.timelength / 1000,
                    videoUrl = video.preferredUrl,
                    videoKey = videoKey,
                    audioUrl = audioUrl,
                    audioKey = audioKey,
                    qualityId = video.id,
                    height = video.height,
                    // Exact byte lengths from the probe: `isFullyCached` compares the cached byte
                    // count against these, which is what catches a track that was only partly
                    // written. Without them a half download still looked playable.
                    videoLength = videoProbe?.totalBytes ?: 0L,
                    audioLength = audioProbe?.totalBytes ?: 0L,
                    savedAt = now,
                    // The feed never showed this video, so without a `lastSeenAt` the retention
                    // sweep treated every deep-page prefetch as "slid off the feed" and deleted it
                    // after three refreshes. Downloading it *is* the user showing interest.
                    lastSeenAt = now,
                    // Stamp the layout this row was written with so a future field change can
                    // migrate it instead of having to clear the whole cache.
                    schemaVersion = CachedMetaStore.CURRENT_SCHEMA,
                ),
            )

            // Cache the comments together with the bytes: a cached video must be watchable —
            // and feel complete — with no network at all. Both steps are optional and bounded by
            // the caller's deadline; whatever is skipped is picked up by `backfillDanmaku` /
            // `backfillComments` on a later run, which is also where the request budget lives.
            if (System.currentTimeMillis() < deadlineMillis) {
                val ok = prefetchDanmaku(
                    api = api,
                    cid = cid,
                    durationSeconds = job.duration.takeIf { it > 0 } ?: info.timelength / 1000,
                    // A fresh prefetch does not have to land all 20 segments in one go: the
                    // remaining ones are picked up by `backfillDanmaku`, which is explicitly
                    // bounded. Spending the whole worker window on danmaku is what left the queue
                    // showing "等待下载" for minutes.
                    maxNewSegments = MAX_INITIAL_DANMAKU_SEGMENTS,
                    deadlineMillis = deadlineMillis,
                )
                // Throttled or offline: the comments below would hit the same wall, and the video
                // is already cached — the missing sidecars are picked up by a later run.
                if (!ok) {
                    Log.i(TAG, "danmaku stopped early for ${job.bvid}; skipping comments too")
                    return Outcome.THROTTLED
                }
            } else {
                Log.i(TAG, "deadline hit before danmaku ${job.bvid}")
            }
            if (System.currentTimeMillis() < deadlineMillis) {
                val ok = prefetchDetailAndComments(api, job.bvid, deadlineMillis)
                if (!ok) {
                    // Risk control: the bytes and metadata are already written, so this video is
                    // cached — but the round has to stop here rather than hammer the next video.
                    Log.i(TAG, "comments stopped early for ${job.bvid} (throttled or offline)")
                    return Outcome.THROTTLED
                }
            } else {
                Log.i(TAG, "deadline hit before comments ${job.bvid}")
            }

            Log.i(TAG, "prefetched ${job.bvid}/$cid (${video.height}p, ${video.codecs})")
            return Outcome.DONE
        } catch (e: TrackDownloader.YieldToPlayback) {
            // Not a failure: the user started watching. The job returns to the queue untouched.
            Log.i(TAG, "paused for playback ${job.bvid}")
            return Outcome.YIELDED
        } catch (e: TrackDownloader.IncompleteTrack) {
            // Bytes stay on disk: the next attempt resumes and only refetches the gap. What must
            // not happen is a metadata row, which would advertise an unplayable "cached" video.
            Log.w(TAG, "incomplete download ${job.bvid}: ${e.message}")
            return Outcome.FAILED
        } catch (e: BiliApiException) {
            Log.w(TAG, "api error ${e.code} for ${job.bvid}: ${e.rawMessage}")
            return Outcome.FAILED
        } catch (e: kotlinx.coroutines.CancellationException) {
            // The worker was stopped (constraints lost, job cancelled, process going away). Like
            // playback yielding, this is not evidence that the video is undownloadable — but
            // unlike it, the coroutine must keep unwinding, so rethrow after noting the state.
            // Swallowing it here (the old `catch (e: Exception)`) turned a cancellation into a
            // failed attempt and could leave the caller's structured concurrency inconsistent.
            Log.i(TAG, "cancelled ${job.bvid}")
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "failed ${job.bvid}: ${e.message}")
            return Outcome.FAILED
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
        var hintsDone = 0
        // Threads recorded by the prefetcher (every thread of a cached comment page) and by the
        // player (threads the user opened). Oldest first so nothing starves. This is what makes
        // "threads that were not in the 6-request budget" reachable at all.
        for (hint in ThreadHintStore.next(MAX_REPLY_HINTS_PER_RUN)) {
            if (budget[0] <= 0) break
            if (System.currentTimeMillis() >= deadlineMillis) break
            hintsDone++
            val spent = cacheThread(
                api = api,
                videoKey = hint.videoKey,
                oid = hint.oid,
                root = Comment(rpid = hint.rpid, count = hint.count),
                budget = budget,
                maxPages = MAX_REPLY_PAGES_PER_HINT,
            )
            if (spent == null) {
                Log.w(TAG, "thread backfill stopped (throttled or offline)")
                break
            }
            replyPages += spent
            if (CommentStore.threadComplete(hint.videoKey, hint.rpid, hint.count)) {
                ThreadHintStore.remove(hint)
            }
        }

        // Fallback for caches written before the hint list existed: scan page-1 threads.
        var scanned = 0
        for (meta in CachedMetaStore.all()) {
            if (budget[0] <= 0) break
            if (scanned >= MAX_REPLY_SCAN_VIDEOS) break
            if (System.currentTimeMillis() >= deadlineMillis) break
            if (meta.aid <= 0) continue
            val page = CommentStore.readPage(meta.bvid, 1) ?: continue
            if (page.comments.isEmpty()) continue
            scanned++
            val threads = page.comments
                .filter { it.count > 0 && it.rpid > 0 }
                .sortedByDescending { it.count } // hot threads first; they are the ones still incomplete
            for (comment in threads) {
                if (budget[0] <= 0) break
                val spent = cacheThread(api, meta.bvid, meta.aid, comment, budget)
                if (spent == null) {
                    Log.w(TAG, "thread backfill stopped (throttled or offline)")
                    break
                }
                replyPages += spent
            }
        }
        if (done > 0 || replyPages > 0) {
            Log.i(TAG, "comments backfilled=$done replyPages=$replyPages hints=$hintsDone")
        }
        return done + replyPages
    }

    /**
     * Downloads every 6-minute danmaku segment of a video, skipping spans already on disk.
     *
     * Full length on purpose: danmaku are the cheapest part of a cached video (a few hundred
     * KB) and a "cached" video that goes silent in its second half is worse than one with no
     * comments at all. Capped at [MAX_SEGMENTS] (2h) so a 10h livestream replay cannot turn
     * into hundreds of requests.
     *
     * A failed segment does not fail the prefetch — a video whose danmaku could not be fetched is
     * still a perfectly good cached video. But risk control is **not** a per-segment failure: the
     * old code was `runCatching { … }.getOrNull() ?: continue`, which treated `-352` exactly like
     * a flaky segment and went on to request the remaining nineteen, each 250ms apart. That is the
     * "retry storm" `AGENTS.md` forbids, and it makes the next run start from a worse position.
     * The loop now stops on the first risk-control reply (and on a network failure, which will
     * not heal within this run either) and returns so the caller can end its round.
     */
    private suspend fun prefetchDanmaku(
        api: BiliApi,
        cid: Long,
        durationSeconds: Long,
        maxNewSegments: Int = Int.MAX_VALUE,
        deadlineMillis: Long = Long.MAX_VALUE,
    ): Boolean {
        if (cid <= 0) return true
        val segments = expectedSegments(durationSeconds)
        var fetched = 0
        for (index in 1..segments) {
            if (fetched >= maxNewSegments) break
            if (System.currentTimeMillis() >= deadlineMillis) break
            if (DanmakuStore.has(cid, index)) continue
            if (fetched > 0) delay(DANMAKU_REQUEST_GAP_MS)
            val bytes = try {
                api.danmakuSegment(cid, 0, index)
            } catch (e: BiliApiException) {
                Log.w(TAG, "danmaku segment rejected cid=$cid index=$index code=${e.code}")
                // Risk control applies to the whole round, not to one segment.
                if (e.isRiskControlled) return false
                continue
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: java.io.IOException) {
                Log.w(TAG, "danmaku segment network failure cid=$cid index=$index: ${e.message}")
                return false
            } catch (e: Exception) {
                Log.w(TAG, "danmaku segment failed cid=$cid index=$index: ${e.message}")
                continue
            }
            DanmakuStore.write(cid, index, bytes)
            fetched++
        }
        if (fetched > 0) Log.i(TAG, "danmaku $cid: $fetched/$segments segments cached")
        return true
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
            val ok = prefetchDanmaku(
                api = api,
                cid = meta.cid,
                durationSeconds = meta.duration,
                maxNewSegments = MAX_DANMAKU_BACKFILL_SEGMENTS,
                deadlineMillis = deadlineMillis,
            )
            // Risk control or a dead network ends the whole pass, not just this video: continuing
            // would fire the same rejected request at every remaining entry in the library.
            if (!ok) {
                Log.i(TAG, "danmaku backfill stopped early after $done")
                break
            }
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
    /**
     * Caches the description, the uploader avatar and the first comment page.
     *
     * @return false when the run should stop making requests (risk control or a dead network).
     *   Sidecars are optional — the bytes are already cached by this point — but `-352` is a
     *   statement about the whole round, so the caller must not carry on with the next video.
     *   The old code swallowed every failure here with `runCatching{}.getOrNull()`, which turned
     *   a throttled round into "one request per remaining video, all rejected".
     */
    private suspend fun prefetchDetailAndComments(
        api: BiliApi,
        videoKey: String,
        deadlineMillis: Long = Long.MAX_VALUE,
    ): Boolean {
        val detail = try {
            api.videoDetail(videoKey)
        } catch (e: BiliApiException) {
            Log.w(TAG, "detail rejected for $videoKey code=${e.code}")
            return !e.isRiskControlled
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "detail failed for $videoKey: ${e.message}")
            return true
        }
        CommentStore.writeDetail(videoKey, detail)

        // The uploader's face is part of the video's identity: keep it for offline playback.
        val owner = detail.owner
        if (owner != null && owner.mid > 0 && !AvatarStore.has(owner.mid)) {
            val face = owner.face?.takeIf { it.isNotBlank() }
            if (face != null) {
                val url = if (face.startsWith("//")) "https:$face" else face
                runCatching { api.downloadImage(url)?.let { AvatarStore.write(owner.mid, it) } }
            }
        }

        val oid = detail.aid.takeIf { it > 0 } ?: return true
        // Remember the aid with the cache entry: offline, a BV-keyed video has no other way to
        // recover it and the comment tab would be unusable.
        CachedMetaStore.updateAid(videoKey, oid)
        if (System.currentTimeMillis() >= deadlineMillis) return true
        val feed = try {
            api.comments(oid, page = 1)
        } catch (e: BiliApiException) {
            Log.w(TAG, "comment page rejected for $videoKey code=${e.code}")
            return !e.isRiskControlled
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "comment page failed for $videoKey: ${e.message}")
            return true
        }
        CommentStore.writePage(videoKey, 1, feed.total, feed.comments)

        // Every reply page of each thread, not just the first: "共 N 条回复" must open to N
        // replies offline, and a single request often only covers the first 20. Requests are
        // budgeted because a hot section can have hundreds of threads — the remainder is
        // picked up by [backfillComments] on later worker runs.
        //
        // Every thread is remembered in [ThreadHintStore], not only the ones this budget can
        // reach: backfill consumes the hint list, which is how a 100-reply thread eventually
        // becomes complete instead of waiting for a run that happens to give it 6 requests.
        //
        // The hint list is written before the deadline check: it is free (no request) and it is
        // what lets a later run finish the job this one had to abandon.
        ThreadHintStore.add(videoKey, oid, feed.comments)
        if (System.currentTimeMillis() >= deadlineMillis) {
            Log.i(TAG, "deadline hit after page1 $videoKey; thread pages deferred to backfill")
            return true
        }
        val budget = intArrayOf(MAX_INITIAL_REPLY_REQUESTS)
        val spent = cacheThreads(
            api = api,
            videoKey = videoKey,
            oid = oid,
            roots = feed.comments,
            budget = budget,
            maxPagesPerThread = MAX_INITIAL_REPLY_PAGES,
        )

        Log.i(
            TAG,
            "comments $videoKey: page1=${feed.comments.size}/${feed.total} replyPages=$spent",
        )
        // `cacheThreads` returns null once it has decided the round is over (throttled or
        // offline); the hint list keeps the unfinished threads for a later run either way.
        return spent != null
    }

    /**
     * Fills thread pages page-by-page across the threads of one video: round 1 gives every
     * thread its first page, round 2 its second page, and so on.
     *
     * The old per-thread loop (`thread 1: pages 1..N`, then `thread 2`) handed the whole 6-request
     * budget to the first couple of threads, so with hot (large) threads first almost no thread
     * was complete and the offline view of a thread showed only its first 20 replies. Going page
     * first means six requests produce six threads' first pages — the state the UI actually
     * needs — and the tail is finished by [backfillComments].
     *
     * Threads are ordered by reply count, hottest first: a 100-reply thread is the one the user
     * will open, while a 1-reply thread is already complete after one request anyway.
     *
     * @return requests spent, or `null` when the round must stop (risk control / offline). The
     *   null is what lets [prefetchDetailAndComments] report "throttled" upward instead of
     *   pretending a truncated cache is a finished one.
     */
    private suspend fun cacheThreads(
        api: BiliApi,
        videoKey: String,
        oid: Long,
        roots: List<Comment>,
        budget: IntArray,
        maxPagesPerThread: Int,
    ): Int? {
        val threads = roots
            .filter { it.rpid > 0 && it.count > 0 }
            .sortedByDescending { it.count }
            .take(MAX_REPLY_THREADS_PER_VIDEO)
        if (threads.isEmpty()) return 0
        var spent = 0
        for (page in 1..maxPagesPerThread) {
            if (budget[0] <= 0) break
            var fetchedThisRound = false
            for (root in threads) {
                if (budget[0] <= 0) break
                val pages = CommentStore.pagesFor(root.count)
                    .coerceAtMost(MAX_REPLY_PAGES_PER_THREAD)
                if (page > pages) continue
                if (CommentStore.hasFullReplies(videoKey, root.rpid, page, root.count, CommentStore.PAGE_SIZE)) {
                    continue
                }
                when (fetchThreadPage(api, videoKey, oid, root, page, budget)) {
                    ThreadFetch.FETCHED -> {
                        spent++
                        fetchedThisRound = true
                    }
                    ThreadFetch.SKIPPED -> Unit
                    ThreadFetch.STOP -> return null
                }
            }
            if (!fetchedThisRound) break
        }
        return spent
    }

    /** Outcome of one thread-page request. */
    private enum class ThreadFetch {
        /** Page stored and budget charged. */
        FETCHED,

        /** Request failed in a way worth retrying later; the thread is left incomplete. */
        SKIPPED,

        /**
         * Risk control (`-352`/`-412`) or a dead network: stop the whole run instead of spending
         * the remaining budget on requests that will be rejected the same way.
         */
        STOP,
    }

    /** Fetches and stores one page of one thread, charging [budget] only on success. */
    private suspend fun fetchThreadPage(
        api: BiliApi,
        videoKey: String,
        oid: Long,
        root: Comment,
        page: Int,
        budget: IntArray,
    ): ThreadFetch {
        if (budget[0] <= 0) return ThreadFetch.STOP
        delay(THREAD_REQUEST_GAP_MS)
        val replies = try {
            api.commentReplies(oid, root.rpid, page, CommentStore.PAGE_SIZE)
        } catch (e: BiliApiException) {
            // -352/-412 means throttling for the rest of the run; going on would just burn requests
            // and make the next run start from an even worse position.
            Log.w(TAG, "reply page rejected code=${e.code} root=${root.rpid}")
            return ThreadFetch.STOP
        } catch (e: java.io.IOException) {
            Log.w(TAG, "reply page network failure root=${root.rpid}: ${e.message}")
            return ThreadFetch.STOP
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "reply page failed root=${root.rpid}: ${e.message}")
            return ThreadFetch.SKIPPED
        }
        if (replies.comments.isEmpty()) {
            // Bilibili answers with an empty list while throttling; the empty page is not stored
            // (CommentStore drops it) and the next run retries the thread.
            Log.w(TAG, "reply page empty for root=${root.rpid} count=${root.count}")
            return ThreadFetch.STOP
        }
        CommentStore.writeReplies(videoKey, root.rpid, page, replies.total, replies.comments)
        budget[0]--
        return ThreadFetch.FETCHED
    }

    /**
     * Completes one thread's pages, spending from [budget].
     *
     * @return requests spent, or null when the run must stop (throttled / offline).
     */
    private suspend fun cacheThread(
        api: BiliApi,
        videoKey: String,
        oid: Long,
        root: Comment,
        budget: IntArray,
        maxPages: Int = MAX_REPLY_PAGES_PER_THREAD,
    ): Int? {
        val pages = CommentStore.pagesFor(root.count).coerceAtMost(maxPages)
        var spent = 0
        for (page in 1..pages) {
            if (budget[0] <= 0) break
            // A short page (fetched with the wrong page size earlier) counts as missing: refill it.
            if (CommentStore.hasFullReplies(videoKey, root.rpid, page, root.count, CommentStore.PAGE_SIZE)) {
                continue
            }
            when (fetchThreadPage(api, videoKey, oid, root, page, budget)) {
                ThreadFetch.FETCHED -> spent++
                ThreadFetch.SKIPPED -> Unit
                ThreadFetch.STOP -> return null
            }
        }
        return spent
    }

    /** First-page reply requests a single prefetch may spend. */
    private const val MAX_INITIAL_REPLY_REQUESTS = 8

    /** Reply pages one prefetch tries to reach, page-major across threads (rounds). */
    private const val MAX_INITIAL_REPLY_PAGES = 2

    /** Threads of one video considered by a prefetch; hot ones first, the rest wait for backfill. */
    private const val MAX_REPLY_THREADS_PER_VIDEO = 20

    /** Reply requests a single backfill run may spend across all cached videos. */
    private const val MAX_REPLY_BACKFILL = 10

    /** Videos whose threads a single backfill run inspects (bounds the scan). */
    private const val MAX_REPLY_SCAN_VIDEOS = 8

    /** Thread hints one backfill run consumes (each may cost several requests). */
    private const val MAX_REPLY_HINTS_PER_RUN = 4

    /** Pages per hinted thread in one backfill run; keeps a single hot thread from eating the run. */
    private const val MAX_REPLY_PAGES_PER_HINT = 2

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

    /**
     * Segments a fresh prefetch may add in one go.
     *
     * Deliberately the same order as the backfill budget rather than all 20: a 20-minute video
     * needs 4 segments, but a 2-hour one would spend 20 requests (plus the 250ms gaps) before the
     * worker even reached the comments. The rest is topped up by `backfillDanmaku` on later runs.
     */
    private const val MAX_INITIAL_DANMAKU_SEGMENTS = 6
}
