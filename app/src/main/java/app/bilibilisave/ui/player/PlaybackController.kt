package app.bilibilisave.ui.player

import android.content.Context
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import app.bilibilisave.core.model.PlayInfo
import app.bilibilisave.core.model.FeedItem
import app.bilibilisave.core.net.BiliApiException
import app.bilibilisave.di.ServiceLocator
import app.bilibilisave.media.DecodableQualities
import app.bilibilisave.media.cache.CachedMeta
import app.bilibilisave.media.cache.CachedMetaStore
import app.bilibilisave.media.cache.VodCache
import app.bilibilisave.media.cache.WatchHistory
import app.bilibilisave.playback.PlaybackSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Everything that turns "a video the user tapped" into a prepared player.
 *
 * Deliberately outside the composable: resolving a manifest, deciding between the network and the
 * offline copy, choosing a decodable rendition and installing a `MediaSource` are all *state
 * machine* decisions. They used to live inline in `PlayerScreen.load()` where they were impossible
 * to reason about — the surrounding Compose scope made cancellation, stale results and ownership
 * look like UI concerns, which is exactly how the "occasionally black screen" bugs below happened.
 *
 * What this class guarantees, and why each part exists:
 *
 *  - **Ownership**: installing a source claims the process-wide player for [ownerToken]. A screen
 *    that has been replaced can no longer stop playback, because [PlaybackSession] ignores its
 *    release. (Without this, a navigation push prepared the new video and then the outgoing
 *    screen's `onDispose` stopped it: black picture, no error, no retry.)
 *  - **Generations**: every [load] bumps a counter and drops its own result if a newer attempt
 *    started meanwhile. A slow `playurl` could otherwise land after a quality/part switch and
 *    install the old rendition over the new one.
 *  - **Cancellation is not failure**: a cancelled coroutine means "the user left", not "the request
 *    failed", so it is rethrown instead of running the offline-fallback path.
 *  - **Complete-cache-only offline play**: a cache row is used without the network only when
 *    [VodCache.isFullyCached] says its bytes are actually all there. A half-written row used to be
 *    handed straight to `prepare()`, which guarantees a black screen.
 *
 * All of this is main-thread state except the blocking cache/IO checks, which hop to [Dispatchers.IO].
 */
@OptIn(UnstableApi::class)
class PlaybackController(
    private val context: Context,
    private val player: ExoPlayer,
    private val video: FeedItem,
    private val ownerToken: String,
    private val mediaMetadata: MediaMetadata,
) {

    /** What the UI should render after a load attempt. */
    data class LoadResult(
        /** True when the offline copy is playing (no network involved). */
        val fromCache: Boolean = false,
        /** Non-null means "show this and offer 重试". */
        val error: String? = null,
        /** Quality menu to show, already filtered to decodable renditions. */
        val qualities: List<String> = emptyList(),
        val qualityIds: List<Int> = emptyList(),
        val selectedQualityIndex: Int = 0,
        /** The manifest, when one was fetched (needed for quality-dependent state). */
        val info: PlayInfo? = null,
        /** Position playback resumed at, for the progress controller. */
        val startedAtMs: Long = 0L,
        /**
         * Quality id actually installed.
         *
         * Not necessarily the one requested: the server downgrades when the account is not
         * entitled, and the device filter can drop the requested rendition. The quality switch
         * compares against this, so clicking the entry that is genuinely playing is a no-op while
         * clicking anything else really switches.
         */
        val installedQualityId: Int = 0,
    )

    private var generation = 0

    /** True while no newer [load] has started. */
    private fun isCurrent(token: Int) = token == generation

    /**
     * Resolves and installs a source.
     *
     * @param qn requested quality id; `127` means "best available".
     * @param seekToMs explicit resume position, or null to use the saved history position.
     * @param autoPlay whether playback should start immediately.
     */
    suspend fun load(qn: Int, seekToMs: Long?, autoPlay: Boolean, cid: Long): LoadResult {
        if (cid <= 0) {
            return LoadResult(error = "缺少 cid，无法解析播放地址")
        }
        val token = ++generation

        // Offline copy first: a complete hit needs no network at all. Asking for a fresh manifest
        // before checking is what used to make offline playback sit out a connect timeout.
        val cachedMeta = CachedMetaStore.get(video.videoKey)?.takeIf { it.cid == cid }
        if (cachedMeta != null && qn == 127) {
            val complete = withContext(Dispatchers.IO) { VodCache.isFullyCached(cachedMeta) }
            if (complete) {
                val localSource = VodCache.buildMediaSourceFromMeta(
                    cachedMeta,
                    ServiceLocator.mediaClient,
                    metadata = mediaMetadata,
                )
                if (localSource != null) {
                    if (!isCurrent(token)) return LoadResult()
                    val resumeAt = seekToMs ?: resumePositionMs(video.videoKey, cachedMeta.duration * 1000)
                    install(localSource, resumeAt, autoPlay)
                    recordOpened(durationMs = cachedMeta.duration * 1000, cid = cachedMeta.cid)
                    return LoadResult(
                        fromCache = true,
                        // The cache holds exactly one rendition, so the menu must describe what is
                        // actually playing instead of the last quality the network offered.
                        qualities = listOf(cachedQualityLabel(cachedMeta)),
                        qualityIds = emptyList(),
                        selectedQualityIndex = 0,
                        startedAtMs = resumeAt,
                        installedQualityId = cachedMeta.qualityId,
                    )
                }
            }
        }

        val info = try {
            ServiceLocator.api.playUrl(video.videoKey, cid, qn)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return fallbackToCache(e, cid, seekToMs, autoPlay, qn, token)
        }
        if (!isCurrent(token)) return LoadResult()

        val source = VodCache.buildMediaSource(
            info = info,
            client = ServiceLocator.mediaClient,
            bvid = video.videoKey,
            cid = cid,
            metadata = mediaMetadata,
            requestedQuality = qn,
        )
        if (source == null) {
            return LoadResult(error = "没有可用的播放地址（可能需要登录或该视频受限）", info = info)
        }
        val resumeAt = seekToMs ?: resumePositionMs(video.videoKey, info.timelength)
        install(source, resumeAt, autoPlay)
        recordOpened(
            durationMs = info.timelength.takeIf { it > 0 }
                ?: (video.durationSeconds * 1000).takeIf { it > 0 }
                ?: 0L,
            cid = cid,
        )

        val menu = DecodableQualities.of(info)
        val ids = menu.ids.ifEmpty { info.acceptQuality }
        val labels = menu.labels.ifEmpty { info.acceptDescription }
        // What actually went into the source: the requested rendition when the manifest has it,
        // otherwise whatever pickDashVideo fell back to.
        val installed = VodCache.pickVideo(info, qn)?.id ?: info.quality
        return LoadResult(
            fromCache = false,
            qualities = labels,
            qualityIds = ids,
            selectedQualityIndex = ids.indexOf(installed).coerceAtLeast(0),
            info = info,
            startedAtMs = resumeAt,
            installedQualityId = installed,
        )
    }

    /**
     * Installs [source] and takes ownership of the player.
     *
     * Ownership is claimed here rather than when the screen is created: the *last* screen to
     * install a source is the one that owns playback, which is what makes a navigation push behave.
     */
    fun install(source: MediaSource, resumeAt: Long, autoPlay: Boolean) {
        PlaybackSession.claim(ownerToken)
        player.setMediaSource(source)
        player.prepare()
        if (resumeAt > 0) player.seekTo(resumeAt)
        player.playWhenReady = autoPlay
    }

    /**
     * Fallback when the manifest request failed: play the local copy if there is a complete one.
     *
     * The error messages are the ones a user can act on. The old code surfaced `error.message`,
     * which for a risk-control reply is the word "0" — the single most common complaint about
     * videos that "will not open" with no explanation.
     */
    private suspend fun fallbackToCache(
        error: Exception,
        cid: Long,
        seekToMs: Long?,
        autoPlay: Boolean,
        qn: Int,
        token: Int,
    ): LoadResult {
        Log.w(TAG, "playurl failed for ${video.videoKey} qn=$qn: $error")
        val meta = CachedMetaStore.get(video.videoKey)?.takeIf { it.cid == cid }
        val complete = meta != null && withContext(Dispatchers.IO) { VodCache.isFullyCached(meta) }
        val cachedSource = meta?.takeIf { complete }?.let {
            VodCache.buildMediaSourceFromMeta(
                it,
                ServiceLocator.mediaClient,
                metadata = mediaMetadata,
            )
        }
        if (!isCurrent(token)) return LoadResult()
        if (cachedSource != null && meta != null) {
            val resumeAt = seekToMs ?: resumePositionMs(video.videoKey, meta.duration * 1000)
            install(cachedSource, resumeAt, autoPlay)
            recordOpened(durationMs = meta.duration * 1000, cid = meta.cid)
            return LoadResult(
                fromCache = true,
                qualities = listOf(cachedQualityLabel(meta)),
                qualityIds = emptyList(),
                startedAtMs = resumeAt,
                installedQualityId = meta.qualityId,
            )
        }
        // A row whose bytes are incomplete must not stay on the cache page pretending to be
        // playable: it is exactly what makes "cached" videos fail to open.
        if (meta != null && !complete) {
            withContext(Dispatchers.IO) { VodCache.removeCached(meta) }
        }
        return LoadResult(error = describe(error, meta != null && !complete))
    }

    private fun describe(error: Exception, droppedIncomplete: Boolean): String = when {
        !ServiceLocator.isOnline(context) -> "当前没有网络，而这个视频没有缓存"
        droppedIncomplete -> "缓存不完整，已清理；联网后重新缓存即可播放"
        error is BiliApiException && error.isRiskControlled ->
            "请求被 B 站风控拦截（${error.code}），请稍后重试"
        error is BiliApiException && error.isLoginRequired -> "该视频需要登录才能播放"
        error is BiliApiException && error.code != 0 -> "播放失败（${error.code}），请稍后重试"
        else -> error.message?.takeIf { it.isNotBlank() } ?: "播放地址获取失败"
    }

    /** Writes the "opened" record that drives history and the watch-ahead queue. */
    private fun recordOpened(durationMs: Long, cid: Long) {
        WatchHistory.markWatched(
            video.videoKey,
            progressMs = 0,
            durationMs = durationMs,
            title = video.title,
            cover = video.cover,
            upName = video.owner?.name,
            cid = cid,
            opened = true,
        )
    }

    private companion object {
        const val TAG = "PlaybackCtrl"
    }
}

/** Resume position for a fresh playback, honouring "finished videos restart". */
internal fun resumePositionMs(videoKey: String, durationMs: Long): Long {
    val saved = WatchHistory.get(videoKey) ?: return 0L
    val duration = durationMs.takeIf { it > 0 } ?: saved.durationMs
    if (saved.progressMs < RESUME_MIN_MS) return 0L
    if (duration > 0 && saved.progressMs >= duration * 0.95f) return 0L
    return saved.progressMs
}

/** Label for the single rendition a cached video holds. */
internal fun cachedQualityLabel(meta: CachedMeta): String = when {
    meta.height >= 2160 -> "4K（已缓存）"
    meta.height >= 1440 -> "2K（已缓存）"
    meta.height >= 1080 -> "1080P（已缓存）"
    meta.height >= 720 -> "720P（已缓存）"
    meta.height >= 480 -> "480P（已缓存）"
    meta.height > 0 -> "${meta.height}P（已缓存）"
    else -> "已缓存"
}

/** Resume only when the saved position is meaningfully into the video. */
private const val RESUME_MIN_MS = 5000L
