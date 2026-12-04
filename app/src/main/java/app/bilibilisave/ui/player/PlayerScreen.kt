package app.bilibilisave.ui.player

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.media.AudioManager
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.mutableIntStateOf
import app.bilibilisave.core.model.Comment
import app.bilibilisave.core.model.VideoDetail
import app.bilibilisave.media.cache.CacheRetention
import app.bilibilisave.media.cache.CommentStore
import app.bilibilisave.media.cache.PlaybackGuard
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import app.bilibilisave.core.net.NetworkMonitor
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.unit.lerp
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import app.bilibilisave.core.model.DanmakuElem
import app.bilibilisave.core.model.DanmakuParser
import app.bilibilisave.core.model.FeedItem
import app.bilibilisave.core.model.PlayInfo
import app.bilibilisave.core.model.formatCount
import app.bilibilisave.di.ServiceLocator
import app.bilibilisave.media.cache.CachedMetaStore
import app.bilibilisave.media.cache.DanmakuStore
import app.bilibilisave.media.cache.VodCache
import app.bilibilisave.media.cache.WatchHistory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToLong

/** Fraction of the duration after which a video counts as "finished". */
private const val COMPLETE_RATIO = 0.9f

/** How often playback progress is written to [WatchHistory]. */
private const val PROGRESS_SAVE_INTERVAL_MS = 5000L

/** How often the on-screen clock refreshes. */
private const val UI_TICK_MS = 400L

/** 400ms ticks: 20 of them is ~8s of a player that has data to fetch and cannot get it. */
private const val STUCK_TICKS = 20

/** Playback speed while the video area is long-pressed, matching the official app. */
private const val BOOST_SPEED = 3f

/** Resume only when the saved position is meaningfully into the video. */
private const val RESUME_MIN_MS = 5000L

private const val MAX_DANMAKU_SEGMENTS = 20

/** Reply page size used when completing a thread from the player. */
private const val REPLIES_PER_PAGE = 20

/** Pages the player fetches on its own; the worker fills the rest from the background. */
private const val MAX_UI_REPLY_PAGES = 3

@OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(
    video: FeedItem,
    onBack: () -> Unit,
    onOpenSpace: (mid: Long, name: String, face: String?) -> Unit = { _, _, _ -> },
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val scope = rememberCoroutineScope()
    val view = LocalView.current

    val exoPlayer = remember {
        ExoPlayer.Builder(context).build().apply {
            playWhenReady = true
            repeatMode = Player.REPEAT_MODE_OFF
        }
    }

    var isFullscreen by remember { mutableStateOf(false) }
    var isLoading by remember { mutableStateOf(true) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var playingFromCache by remember { mutableStateOf(false) }

    var controlsVisible by remember { mutableStateOf(true) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var isPlaying by remember { mutableStateOf(true) }
    var scrubbing by remember { mutableStateOf(false) }
    var scrubTargetMs by remember { mutableLongStateOf(0L) }

    var speed by remember { mutableFloatStateOf(1f) }
    var danmakuEnabled by remember { mutableStateOf(ServiceLocator.settings.danmakuEnabled) }
    var danmakuItems by remember { mutableStateOf<List<DanmakuElem>>(emptyList()) }
    var danmakuFromCache by remember { mutableStateOf(false) }

    var qualities by remember { mutableStateOf<List<String>>(emptyList()) }
    var qualityIds by remember { mutableStateOf<List<Int>>(emptyList()) }
    var selectedQualityIndex by remember { mutableStateOf(0) }
    var currentPlayInfo by remember { mutableStateOf<PlayInfo?>(null) }

    var gestureHint by remember { mutableStateOf<String?>(null) }
    var pendingDelete by remember { mutableStateOf(false) }
    var deleteDone by remember { mutableStateOf(false) }

    // True aspect ratio of the video (width / height). Drives the player container shape and
    // whether "fullscreen" means "rotate to landscape" or "fill the screen upright".
    var videoAspect by remember { mutableFloatStateOf(16f / 9f) }
    // Usually `video.cid`, but feed entries coming from an uploader space have none and it is
    // resolved from the view payload on first load.
    var resolvedCid by remember(video.videoKey) { mutableLongStateOf(video.cid) }
    val isVerticalVideo = videoAspect < 1f
    var isBuffering by remember { mutableStateOf(false) }
    val bufferingTicks = remember { intArrayOf(0) }
    // True while a long-press is holding playback at 3x.
    var boosting by remember { mutableStateOf(false) }

    // --- below-the-video panes -----------------------------------------------------------
    var selectedTab by remember { mutableStateOf(PlayerTab.INTRO) }
    var detail by remember { mutableStateOf<VideoDetail?>(null) }
    var detailLoading by remember { mutableStateOf(false) }

    var comments by remember { mutableStateOf<List<Comment>>(emptyList()) }
    var commentTotal by remember { mutableIntStateOf(0) }
    var commentPage by remember { mutableIntStateOf(0) }
    var commentsLoading by remember { mutableStateOf(true) }
    var commentsLoadingMore by remember { mutableStateOf(false) }
    var commentsFromCache by remember { mutableStateOf(false) }
    var commentError by remember { mutableStateOf<String?>(null) }

    var expandedThread by remember { mutableLongStateOf(0L) }
    var threadReplies by remember { mutableStateOf<List<Comment>>(emptyList()) }
    var threadLoading by remember { mutableStateOf(false) }

    // Shared with the pager so the tab strip and a horizontal swipe stay in sync, and with the
    // stage-collapse logic below.
    val commentListState = rememberLazyListState()

    val videoKey = video.videoKey
    // Comments are addressed by aid; feed items carry it for the App source, and for BV-only
    // items it arrives with the detail payload.
    val commentOid = remember(detail, video.id) { detail?.aid?.takeIf { it > 0 } ?: video.id }

    // Coming back online re-runs whatever could not load offline (简介, comments) without the
    // user having to leave and re-enter the screen.
    val online by NetworkMonitor.online.collectAsState()
    var reloadKey by remember { mutableIntStateOf(0) }
    var lastOnline by remember { mutableStateOf(online) }
    LaunchedEffect(online) {
        if (online && !lastOnline) reloadKey++
        lastOnline = online
    }

    // The player draws edge-to-edge, so the status bar and the punch-hole camera sit on top of
    // the window. The layout reserves a matching black strip above the video instead of drawing
    // content underneath them.
    val density = LocalDensity.current
    val topSystemInsetPx = with(density) {
        maxOf(
            WindowInsets.statusBars.getTop(this),
            WindowInsets.displayCutout.getTop(this),
        ).toFloat()
    }

    // The strip above the video is black, so the status bar icons must switch to light for the
    // duration of this screen and go back to the theme's dark icons afterwards.
    //
    // This is also where background prefetching is paused for the duration of the screen.
    DisposableEffect(Unit) {
        activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        PlaybackGuard.enter()
        val controller = activity?.let {
            WindowCompat.getInsetsController(it.window, it.window.decorView)
        }
        val previousLightStatusBars = controller?.isAppearanceLightStatusBars
        controller?.isAppearanceLightStatusBars = false
        onDispose {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            if (previousLightStatusBars != null) {
                controller.isAppearanceLightStatusBars = previousLightStatusBars
            }
            if (PlaybackGuard.exit()) {
                ServiceLocator.ensureBackgroundFill()
            }
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            activity?.let { act ->
                WindowCompat.getInsetsController(act.window, act.window.decorView)
                    .show(WindowInsetsCompat.Type.systemBars())
            }
            exoPlayer.release()
        }
    }

    LaunchedEffect(isFullscreen, isVerticalVideo) {
        // A vertical upload stays vertical: rotating it to landscape only adds black bars on
        // both sides and shrinks the picture. "Fullscreen" for those means filling the screen
        // upright, which the layout already does.
        activity?.requestedOrientation = when {
            !isFullscreen -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            isVerticalVideo -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            else -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        val controller = activity?.let {
            WindowCompat.getInsetsController(it.window, it.window.decorView)
        }
        if (isFullscreen) {
            controller?.hide(WindowInsetsCompat.Type.systemBars())
            controller?.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } else {
            controller?.show(WindowInsetsCompat.Type.systemBars())
        }
        controlsVisible = true
    }

    // Pause when the app goes to the background; there is no background-playback service yet.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> if (exoPlayer.isPlaying) exoPlayer.pause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    BackHandler {
        if (isFullscreen) isFullscreen = false else onBack()
    }

    // --- playback ------------------------------------------------------------------------
    suspend fun load(qn: Int, seekToMs: Long?, autoPlay: Boolean, cid: Long) {
        if (cid <= 0) {
            isLoading = false
            errorText = "缺少 cid，无法解析播放地址"
            return
        }
        isLoading = true
        errorText = null

        // A complete cache hit needs no network at all. Asking for a fresh `playurl` first made
        // offline playback wait for a connect timeout before falling back to the local copy —
        // which is exactly the "cached videos open slowly when offline" symptom.
        val cachedMeta = CachedMetaStore.get(videoKey)
        val canPlayLocal = cachedMeta != null && qn == 127 &&
            withContext(Dispatchers.IO) { VodCache.isFullyCached(cachedMeta) }
        if (cachedMeta != null && canPlayLocal) {
            val localSource = VodCache.buildMediaSourceFromMeta(cachedMeta, ServiceLocator.httpClient)
            if (localSource != null) {
                exoPlayer.setMediaSource(localSource)
                exoPlayer.prepare()
                val resumeAt = seekToMs ?: resumePositionMs(videoKey, cachedMeta.duration * 1000)
                if (resumeAt > 0) exoPlayer.seekTo(resumeAt)
                exoPlayer.setPlaybackSpeed(speed)
                exoPlayer.playWhenReady = autoPlay
                playingFromCache = true
                isLoading = false
                WatchHistory.markWatched(
                    videoKey,
                    progressMs = 0,
                    durationMs = video.durationSeconds * 1000,
                )
                return
            }
        }

        runCatching { ServiceLocator.api.playUrl(videoKey, cid, qn) }
            .onSuccess { info ->
                currentPlayInfo = info
                qualities = info.acceptDescription
                qualityIds = info.acceptQuality
                val index = info.acceptQuality.indexOf(info.quality)
                if (index >= 0) selectedQualityIndex = index

                val source = VodCache.buildMediaSource(
                    info = info,
                    client = ServiceLocator.httpClient,
                    bvid = videoKey,
                    cid = cid,
                )
                if (source == null) {
                    errorText = "没有可用的播放地址（可能需要登录或该视频受限）"
                } else {
                    exoPlayer.setMediaSource(source)
                    exoPlayer.prepare()
                    val resumeAt = seekToMs ?: resumePositionMs(videoKey, info.timelength)
                    if (resumeAt > 0) exoPlayer.seekTo(resumeAt)
                    exoPlayer.setPlaybackSpeed(speed)
                    exoPlayer.playWhenReady = autoPlay
                }
                isLoading = false
                WatchHistory.markWatched(videoKey, progressMs = 0, durationMs = video.durationSeconds * 1000)
            }
            .onFailure { error ->
                // Offline / API failure: fall back to persisted metadata. A complete cache hit
                // never touches the network, which is what makes airplane-mode playback work.
                val meta = CachedMetaStore.get(videoKey)
                val cachedSource = meta?.let {
                    VodCache.buildMediaSourceFromMeta(it, ServiceLocator.httpClient)
                }
                if (cachedSource != null) {
                    exoPlayer.setMediaSource(cachedSource)
                    exoPlayer.prepare()
                    val resumeAt = seekToMs
                        ?: resumePositionMs(videoKey, meta.duration * 1000)
                    if (resumeAt > 0) exoPlayer.seekTo(resumeAt)
                    exoPlayer.setPlaybackSpeed(speed)
                    exoPlayer.playWhenReady = autoPlay
                    playingFromCache = true
                } else {
                    errorText = if (!ServiceLocator.isOnline(context)) {
                        "当前没有网络，而这个视频没有缓存"
                    } else {
                        error.message ?: "播放地址获取失败"
                    }
                }
                isLoading = false
            }
    }

    // Feed items from the uploader space carry no cid (the list endpoint does not return it),
    // so resolve it from the view payload before asking for a playback manifest.
    LaunchedEffect(videoKey, video.cid, reloadKey) {
        if (resolvedCid <= 0) {
            isLoading = true
            val detail = runCatching { ServiceLocator.api.videoDetail(videoKey) }.getOrNull()
            val cid = detail?.pages?.firstOrNull()?.cid ?: 0L
            if (cid > 0) resolvedCid = cid
            detail?.dimension?.let { dim ->
                if (dim.width > 0 && dim.height > 0) {
                    videoAspect = dim.width.toFloat() / dim.height
                }
            }
        }
        // `reloadKey > 0` means the network just came back. Only retry when the previous attempt
        // actually failed — reloading a video that is already playing would restart the stream
        // for nothing.
        if (reloadKey > 0 && errorText == null && !isBuffering) return@LaunchedEffect
        load(qn = 127, seekToMs = null, autoPlay = true, cid = resolvedCid)
    }

    // Danmaku: prefer the on-disk copy written by the prefetcher, so a cached video plays with
    // its comments even in airplane mode. Segments are 6 minutes each.
    //
    // Every segment is read, fetched and parsed on Dispatchers.IO. A densely commented video has
    // thousands of entries, and doing that work on the main thread is what made opening a cached
    // video feel slow once danmaku caching was added.
    LaunchedEffect(videoKey, resolvedCid) {
        val cid = resolvedCid
        if (cid <= 0) return@LaunchedEffect
        val durationSec = video.durationSeconds.takeIf { it > 0 }
            ?: CachedMetaStore.get(videoKey)?.duration?.takeIf { it > 0 }
            ?: currentPlayInfo?.timelength?.div(1000)
            ?: 0L
        val segments = if (durationSec > 0) {
            ((durationSec + 359) / 360).toInt().coerceIn(1, MAX_DANMAKU_SEGMENTS)
        } else {
            2
        }
        val collected = ArrayList<DanmakuElem>()
        // When the video itself is fully cached we are on the offline path: never block on a
        // danmaku request that would just sit in a connect timeout. Whatever the prefetcher
        // stored is what the user gets.
        val offlineOnly = CachedMetaStore.get(videoKey)?.let { meta ->
            withContext(Dispatchers.IO) { VodCache.isFullyCached(meta) }
        } == true
        for (index in 1..segments) {
            val result = withContext(Dispatchers.IO) {
                val onDisk = DanmakuStore.has(cid, index)
                val bytes = when {
                    onDisk -> DanmakuStore.read(cid, index)
                    offlineOnly -> null
                    else -> runCatching {
                        ServiceLocator.api.danmakuSegment(cid, video.id, index)
                    }.onSuccess {
                        DanmakuStore.write(cid, index, it)
                    }.getOrNull()
                }
                val parsed = if (bytes != null && bytes.isNotEmpty()) {
                    DanmakuParser.parse(bytes)
                } else {
                    emptyList()
                }
                onDisk to parsed
            }
            if (result.second.isNotEmpty()) {
                collected += result.second
                danmakuItems = collected.toList()
                if (result.first) danmakuFromCache = true
            }
        }
    }

    // --- 简介 + 评论 -----------------------------------------------------------------------

    fun applyAspect(width: Int, height: Int) {
        if (width > 0 && height > 0) videoAspect = width.toFloat() / height
    }

    fun loadMoreComments() {
        if (commentsLoading || commentsLoadingMore || commentOid <= 0) return
        val next = commentPage + 1
        scope.launch {
            commentsLoadingMore = true
            val feed = runCatching { ServiceLocator.api.comments(commentOid, next) }.getOrNull()
            if (feed != null && feed.comments.isNotEmpty()) {
                comments = comments + feed.comments
                commentTotal = feed.total
                commentPage = next
                withContext(Dispatchers.IO) {
                    CommentStore.writePage(videoKey, next, feed.total, feed.comments)
                }
            }
            commentsLoadingMore = false
        }
    }

    fun toggleThread(comment: Comment) {
        if (expandedThread == comment.rpid) {
            expandedThread = 0L
            threadReplies = emptyList()
            return
        }
        expandedThread = comment.rpid
        threadReplies = emptyList()
        threadLoading = true
        scope.launch {
            // Every cached reply page, not just page 1: the prefetcher stores the whole thread,
            // and an offline open must show all of it.
            val cached = withContext(Dispatchers.IO) {
                CommentStore.readAllReplies(videoKey, comment.rpid)
            }
            if (cached.isNotEmpty() && expandedThread == comment.rpid) threadReplies = cached
            val feed = runCatching {
                ServiceLocator.api.commentReplies(commentOid, comment.rpid)
            }.getOrNull()
            if (feed != null) {
                val merged = LinkedHashMap<Long, Comment>()
                cached.forEach { merged[it.rpid] = it }
                feed.comments.forEach { merged[it.rpid] = it }
                if (expandedThread == comment.rpid) threadReplies = merged.values.toList()
                withContext(Dispatchers.IO) {
                    CommentStore.writeReplies(videoKey, comment.rpid, 1, feed.total, feed.comments)
                }
            }
            threadLoading = false

            // Quietly complete the remaining pages so the next open (often offline) is whole.
            // Only with a network: offline each request would sit out its full timeout for nothing.
            if (!ServiceLocator.isOnline()) return@launch
            val pages = ((comment.count + REPLIES_PER_PAGE - 1) / REPLIES_PER_PAGE)
                .coerceIn(1, MAX_UI_REPLY_PAGES)
            for (page in 2..pages) {
                val cachedPage = withContext(Dispatchers.IO) {
                    CommentStore.hasReplies(videoKey, comment.rpid, page)
                }
                if (cachedPage) continue
                val more = runCatching {
                    ServiceLocator.api.commentReplies(commentOid, comment.rpid, page, REPLIES_PER_PAGE)
                }.getOrNull() ?: break
                withContext(Dispatchers.IO) {
                    CommentStore.writeReplies(videoKey, comment.rpid, page, more.total, more.comments)
                }
                if (more.comments.isEmpty()) break
            }
        }
    }

    // Description: cached copy first so an offline video still shows its 简介, then refreshed.
    LaunchedEffect(videoKey, reloadKey) {
        detailLoading = true
        withContext(Dispatchers.IO) { CommentStore.readDetail(videoKey) }?.let { cached ->
            detail = cached
            cached.dimension?.let { applyAspect(it.width, it.height) }
        }
        runCatching { ServiceLocator.api.videoDetail(videoKey) }
            .onSuccess { fresh ->
                detail = fresh
                fresh.dimension?.let { applyAspect(it.width, it.height) }
                withContext(Dispatchers.IO) { CommentStore.writeDetail(videoKey, fresh) }
            }
            .onFailure { android.util.Log.w("PlayerDetail", "view failed for $videoKey", it) }
        detailLoading = false
    }

    // Comments: cached page 1 immediately, then the network replaces it; more pages on demand.
    LaunchedEffect(videoKey, commentOid, reloadKey) {
        // Cache first: it is keyed by `videoKey`, so it works even when the aid is unknown
        // (BV-keyed cache entries used to dead-end on "缺少 aid" without ever reading the file).
        withContext(Dispatchers.IO) { CommentStore.readPage(videoKey, 1) }?.let { cached ->
            comments = cached.comments
            commentTotal = cached.total
            commentPage = 1
            commentsFromCache = true
        }
        commentsLoading = comments.isEmpty()

        val oid = commentOid
        if (oid <= 0) {
            commentsLoading = false
            if (comments.isEmpty()) {
                commentError = if (!online) {
                    "离线了，这个视频的评论没有缓存"
                } else {
                    "拿不到这个视频的编号（aid），评论暂时看不了"
                }
            }
            return@LaunchedEffect
        }
        val feed = runCatching { ServiceLocator.api.comments(oid, 1) }.getOrNull()
        if (feed != null) {
            comments = feed.comments
            commentTotal = feed.total
            commentPage = 1
            commentsFromCache = false
            commentError = null
            withContext(Dispatchers.IO) {
                CommentStore.writePage(videoKey, 1, feed.total, feed.comments)
            }
        } else if (comments.isEmpty()) {
            commentError = "评论加载失败，检查网络后重试"
        }
        commentsLoading = false
    }

    // --- UI ticker -----------------------------------------------------------------------
    LaunchedEffect(Unit) {
        while (true) {
            delay(UI_TICK_MS)
            if (!scrubbing) {
                val duration = exoPlayer.duration
                if (duration > 0) durationMs = duration
                positionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
            }
            isPlaying = exoPlayer.isPlaying
            isBuffering = exoPlayer.playbackState == Player.STATE_BUFFERING
            // A buffering player with no data is the only symptom of "Wi-Fi dropped while
            // watching": no request is in flight, so nothing fails and nothing would notice.
            // After ~8s stuck, treat it as an outage and start probing.
            if (isBuffering) {
                bufferingTicks[0]++
                if (bufferingTicks[0] == STUCK_TICKS) NetworkMonitor.reportFailure()
            } else {
                bufferingTicks[0] = 0
            }
        }
    }

    // Network-level playback failures (Wi-Fi dropped mid-stream) must reach the UI, otherwise the
    // player just sits on a frozen frame until the buffer runs dry.
    DisposableEffect(exoPlayer) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                val networkRelated = error.errorCode ==
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                    error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
                    error.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED ||
                    error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
                if (networkRelated) {
                    NetworkMonitor.reportFailure()
                    errorText = "网络中断了，连接恢复后会自动继续"
                }
            }
        }
        exoPlayer.addListener(listener)
        onDispose { exoPlayer.removeListener(listener) }
    }

    // Progress persistence + completion bookkeeping + Bilibili heartbeat.
    val heartbeatTicks = remember { intArrayOf(0) }
    val playbackStartTs = remember(videoKey) { System.currentTimeMillis() / 1000 }
    LaunchedEffect(Unit) {
        while (true) {
            delay(PROGRESS_SAVE_INTERVAL_MS)
            val duration = exoPlayer.duration
            val position = exoPlayer.currentPosition
            if (duration > 0 && position > 0) {
                WatchHistory.markWatched(
                    bvid = videoKey,
                    progressMs = position,
                    durationMs = duration,
                    title = video.title,
                    cover = video.cover,
                    upName = video.owner?.name,
                    cid = resolvedCid,
                )
                // Playing a cached video is a stronger signal than seeing it in the feed:
                // retention must not release it as "unseen" while the user is watching.
                CacheRetention.notePlayed(videoKey)
                // Every ~30s, tell Bilibili where we are — this is what puts the video in the
                // account's history with the right resume point.
                heartbeatTicks[0]++
                if (heartbeatTicks[0] % 6 == 0 && online && resolvedCid > 0) {
                    scope.launch {
                        ServiceLocator.api.reportProgress(
                            aid = commentOid,
                            bvid = video.bvid,
                            cid = resolvedCid,
                            playedSeconds = position / 1000,
                            startTsSeconds = playbackStartTs,
                        )
                    }
                }
                if (position >= duration * COMPLETE_RATIO && !pendingDelete) {
                    pendingDelete = true
                }
            }
        }
    }

    // Auto-delete only happens once playback is over: removing bytes from under a running
    // decoder would abort the stream the user is still watching.
    DisposableEffect(Unit) {
        onDispose {
            if (pendingDelete && !deleteDone && ServiceLocator.settings.deleteAfterWatch) {
                deleteDone = true
                CachedMetaStore.get(videoKey)?.let { VodCache.removeCached(it) }
            }
        }
    }

    // Auto-hide the controls while playing.
    LaunchedEffect(controlsVisible, isPlaying) {
        if (controlsVisible && isPlaying) {
            delay(4500)
            controlsVisible = false
        }
    }

    LaunchedEffect(gestureHint) {
        if (gestureHint != null) {
            delay(900)
            gestureHint = null
        }
    }

    // --- layout --------------------------------------------------------------------------
    val fullscreenActive = isFullscreen

    // Scrolling the comment list pulls the video stage down to a 16:9 footprint, which is what
    // Bilibili does on vertical uploads: reading comments and watching at the same time.
    val stageCollapse by remember(commentListState) {
        derivedStateOf {
            if (selectedTab != PlayerTab.COMMENTS) return@derivedStateOf 0f
            if (commentListState.firstVisibleItemIndex > 0) {
                1f
            } else {
                (commentListState.firstVisibleItemScrollOffset / 260f).coerceIn(0f, 1f)
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        // The status bar and the punch-hole camera get their own black strip above the video.
        // The video keeps a clean rectangle below it: nothing is hidden behind the cutout, and
        // the strip is the same black as the player so it reads as part of the video.
        if (!fullscreenActive) {
            Spacer(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(with(density) { topSystemInsetPx.toDp() })
                    .background(Color.Black),
            )
        }

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color.Black),
        ) {
            // Vertical uploads get a vertical stage instead of a letterboxed 16:9 one, capped so
            // the panes below still fit. Horizontal uploads stay on 16:9.
            val fullHeight = when {
                fullscreenActive -> maxHeight
                isVerticalVideo -> (maxWidth / videoAspect).coerceAtMost(maxHeight * 0.62f)
                else -> maxWidth / (16f / 9f)
            }
            val compactHeight = (maxWidth / (16f / 9f)).coerceAtMost(maxHeight * 0.62f)
            val stageHeight = if (!fullscreenActive && isVerticalVideo) {
                lerp(fullHeight, compactHeight, stageCollapse)
            } else {
                fullHeight
            }
            Box(modifier = Modifier.fillMaxWidth().height(stageHeight)) {
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        player = exoPlayer
                        useController = false
                        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                        setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                    }
                },
                update = { playerView -> playerView.player = exoPlayer },
                modifier = Modifier.fillMaxSize(),
            )

            DanmakuOverlay(
                items = danmakuItems,
                positionProvider = { exoPlayer.currentPosition },
                enabled = danmakuEnabled,
                topInsetPx = 0f,
            )

            // Gesture surface sits below the controls so buttons still win the touch.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(videoKey) {
                        detectTapGestures(
                            onTap = { controlsVisible = !controlsVisible },
                            onDoubleTap = {
                                if (exoPlayer.isPlaying) exoPlayer.pause() else exoPlayer.play()
                                controlsVisible = true
                            },
                            // Long-press = temporary 3x playback, like the official app. `onPress`
                            // runs for every gesture and awaits release, so it is where the
                            // restore happens — `onLongPress` alone has no "finger lifted" event.
                            onLongPress = {
                                boosting = true
                                exoPlayer.setPlaybackSpeed(BOOST_SPEED)
                            },
                            onPress = {
                                tryAwaitRelease()
                                if (boosting) {
                                    boosting = false
                                    exoPlayer.setPlaybackSpeed(speed)
                                }
                            },
                        )
                    }
                    .pointerInput(videoKey) {
                        var mode = GestureMode.NONE
                        var accumulatedX = 0f
                        var seekStartMs = 0L
                        var dragStartX = 0f
                        detectDragGestures(
                            onDragStart = { offset ->
                                mode = GestureMode.NONE
                                accumulatedX = 0f
                                seekStartMs = exoPlayer.currentPosition
                                dragStartX = offset.x
                            },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                if (mode == GestureMode.NONE) {
                                    mode = if (abs(dragAmount.x) > abs(dragAmount.y)) {
                                        GestureMode.SEEK
                                    } else if (dragStartX < size.width / 2f) {
                                        GestureMode.BRIGHTNESS
                                    } else {
                                        GestureMode.VOLUME
                                    }
                                    controlsVisible = true
                                }
                                when (mode) {
                                    GestureMode.SEEK -> {
                                        accumulatedX += dragAmount.x
                                        val range = exoPlayer.duration.coerceAtLeast(1L)
                                        val deltaMs = accumulatedX / size.width * range * 1.3f
                                        val target = (seekStartMs + deltaMs.toLong())
                                            .coerceIn(0L, range)
                                        scrubTargetMs = target
                                        gestureHint =
                                            "${formatPlayTime(target)} / ${formatPlayTime(range)}"
                                    }

                                    // Brightness and volume are applied incrementally: each drag
                                    // event carries its own delta, so no running total is needed.
                                    GestureMode.BRIGHTNESS -> {
                                        applyBrightness(activity, -dragAmount.y / size.height * 1.2f)
                                        gestureHint = "亮度 ${brightnessPercent(activity)}%"
                                    }

                                    GestureMode.VOLUME -> {
                                        applyVolume(context, -dragAmount.y / size.height * 1.2f)
                                        gestureHint = "音量 ${volumePercent(context)}%"
                                    }

                                    GestureMode.NONE -> Unit
                                }
                            },
                            onDragEnd = {
                                if (mode == GestureMode.SEEK) {
                                    exoPlayer.seekTo(scrubTargetMs)
                                    positionMs = scrubTargetMs
                                }
                                mode = GestureMode.NONE
                            },
                            onDragCancel = { mode = GestureMode.NONE },
                        )
                    },
            )

            // A player that shows nothing while it buffers reads as "frozen". Show what is
            // happening: resolving the manifest vs. waiting for the decoder to have data.
            if (isLoading || isBuffering) {
                PlayerLoadingOverlay(
                    text = when {
                        !online -> "网络已断开，等待恢复…"
                        isLoading -> "正在解析播放地址…"
                        else -> "缓冲中…"
                    },
                    modifier = Modifier.align(Alignment.Center),
                )
            }

            gestureHint?.let { hint ->
                GestureHint(text = hint, modifier = Modifier.align(Alignment.Center))
            }

            // Long-press boost indicator: a pulsing pill in the top-right corner instead of a
            // bubble over the middle of the picture.
            if (boosting) {
                BoostBadge(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 10.dp),
                )
            }

            if (controlsVisible) {
                PlayerTopBar(
                    title = video.title.orEmpty(),
                    onBack = { if (isFullscreen) isFullscreen = false else onBack() },
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        // Portrait already sits below the status bar strip; landscape fullscreen
                        // keeps the punch-hole on one side and still needs the inset.
                        .then(
                            if (isFullscreen) {
                                Modifier.windowInsetsPadding(WindowInsets.displayCutout)
                            } else {
                                Modifier
                            },
                        ),
                )
                PlayerBottomBar(
                    isPlaying = isPlaying,
                    positionMs = if (scrubbing) scrubTargetMs else positionMs,
                    durationMs = durationMs,
                    isFullscreen = isFullscreen,
                    danmakuEnabled = danmakuEnabled,
                    qualityLabel = qualities.getOrNull(selectedQualityIndex).orEmpty(),
                    speed = speed,
                    qualities = qualities,
                    selectedQualityIndex = selectedQualityIndex,
                    onScrub = { fraction ->
                        scrubbing = true
                        val duration = durationMs.coerceAtLeast(1L)
                        scrubTargetMs = (fraction * duration).roundToLong()
                        // The old "拖动以跳转" line stole a whole row from the control bar;
                        // the same information goes to the centre hint bubble instead.
                        gestureHint = "${formatPlayTime(scrubTargetMs)} / ${formatPlayTime(duration)}"
                    },
                    onScrubEnd = {
                        exoPlayer.seekTo(scrubTargetMs)
                        positionMs = scrubTargetMs
                        scrubbing = false
                    },
                    onPlayPause = {
                        if (exoPlayer.isPlaying) exoPlayer.pause() else exoPlayer.play()
                        controlsVisible = true
                    },
                    onToggleDanmaku = {
                        danmakuEnabled = !danmakuEnabled
                        ServiceLocator.settings.danmakuEnabled = danmakuEnabled
                    },
                    onToggleFullscreen = { isFullscreen = !isFullscreen },
                    onSelectQuality = { index ->
                        val qn = qualityIds.getOrNull(index)
                        if (qn != null && qn != currentPlayInfo?.quality) {
                            selectedQualityIndex = index
                            val resumeAt = exoPlayer.currentPosition
                            val wasPlaying = exoPlayer.isPlaying
                            scope.launch { load(qn, seekToMs = resumeAt, autoPlay = wasPlaying, cid = resolvedCid) }
                        }
                    },
                    onSelectSpeed = { value ->
                        speed = value
                        exoPlayer.setPlaybackSpeed(value)
                    },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        // Landscape fullscreen keeps the punch-hole on one side; the bar has to
                        // stay out of it.
                        .then(
                            if (isFullscreen) {
                                Modifier.windowInsetsPadding(WindowInsets.displayCutout)
                            } else {
                                Modifier
                            },
                        ),
                )
            }
            }
        }

        if (!fullscreenActive) {
            val pagerState = rememberPagerState(pageCount = { PlayerTab.entries.size })
            VideoTabRow(
                selected = selectedTab,
                commentCount = if (commentTotal > 0) commentTotal else comments.size,
                onSelect = { tab ->
                    selectedTab = tab
                    scope.launch { pagerState.animateScrollToPage(tab.ordinal) }
                },
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))

            // One-way sync only: the pager is the source of truth while swiping, and tapping a
            // tab scrolls it. Driving `animateScrollToPage` from `selectedTab` as well made the
            // two fight each other and left the pager stranded between pages.
            LaunchedEffect(pagerState) {
                snapshotFlow { pagerState.currentPage }.collect { page ->
                    val tab = PlayerTab.entries.getOrNull(page) ?: return@collect
                    if (tab != selectedTab) selectedTab = tab
                }
            }

            HorizontalPager(
                state = pagerState,
                modifier = Modifier.weight(1f),
            ) { page ->
                when (PlayerTab.entries.getOrNull(page) ?: PlayerTab.INTRO) {
                    PlayerTab.INTRO -> IntroPane(
                        video = video,
                        detail = detail,
                        detailLoading = detailLoading,
                        danmakuCount = danmakuItems.size,
                        danmakuFromCache = danmakuFromCache,
                        playingFromCache = playingFromCache,
                        errorText = errorText,
                        onOpenSpace = onOpenSpace,
                    )

                    PlayerTab.COMMENTS -> CommentPane(
                        listState = commentListState,
                        comments = comments,
                        total = commentTotal,
                        loading = commentsLoading,
                        loadingMore = commentsLoadingMore,
                        fromCache = commentsFromCache,
                        error = commentError,
                        hasMore = commentTotal > comments.size,
                        onLoadMore = { loadMoreComments() },
                        onOpenThread = { toggleThread(it) },
                        expandedThread = expandedThread,
                        threadReplies = threadReplies,
                        threadLoading = threadLoading,
                    )
                }
            }
        }
    }
}

private enum class GestureMode { NONE, SEEK, BRIGHTNESS, VOLUME }

/**
 * Resume position for a fresh playback: the saved progress, but only when it is meaningfully
 * into the video and not already at the end (a finished video should restart).
 */
private fun resumePositionMs(videoKey: String, durationMs: Long): Long {
    val saved = WatchHistory.get(videoKey) ?: return 0L
    val duration = durationMs.takeIf { it > 0 } ?: saved.durationMs
    if (saved.progressMs < RESUME_MIN_MS) return 0L
    if (duration > 0 && saved.progressMs >= duration * 0.95f) return 0L
    return saved.progressMs
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private fun applyBrightness(activity: Activity?, delta: Float) {
    val window = activity?.window ?: return
    val attributes = window.attributes
    val current = if (attributes.screenBrightness < 0f) 0.5f else attributes.screenBrightness
    val next = (current + delta).coerceIn(0.02f, 1f)
    window.attributes = attributes.apply { screenBrightness = next }
}

private fun brightnessPercent(activity: Activity?): Int {
    val attributes = activity?.window?.attributes ?: return 0
    val current = if (attributes.screenBrightness < 0f) 0.5f else attributes.screenBrightness
    return (current.coerceIn(0f, 1f) * 100).toInt()
}

private fun applyVolume(context: Context, delta: Float) {
    val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
    val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
    val current = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
    val next = (current + delta * max).toInt().coerceIn(0, max)
    if (next != current) {
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, next, 0)
    }
}

private fun volumePercent(context: Context): Int {
    val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return 0
    val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
    return audio.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / max
}
