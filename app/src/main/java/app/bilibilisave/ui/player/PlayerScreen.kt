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

/** Resume only when the saved position is meaningfully into the video. */
private const val RESUME_MIN_MS = 5000L

private const val MAX_DANMAKU_SEGMENTS = 4

@OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(
    video: FeedItem,
    onBack: () -> Unit,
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

    val videoKey = video.videoKey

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
    DisposableEffect(Unit) {
        activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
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
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            activity?.let { act ->
                WindowCompat.getInsetsController(act.window, act.window.decorView)
                    .show(WindowInsetsCompat.Type.systemBars())
            }
            exoPlayer.release()
        }
    }

    LaunchedEffect(isFullscreen) {
        activity?.requestedOrientation = if (isFullscreen) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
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
    suspend fun load(qn: Int, seekToMs: Long?, autoPlay: Boolean) {
        if (video.cid <= 0) {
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

        runCatching { ServiceLocator.api.playUrl(videoKey, video.cid, qn) }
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
                    cid = video.cid,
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
                    errorText = error.message ?: "播放地址获取失败"
                }
                isLoading = false
            }
    }

    LaunchedEffect(videoKey, video.cid) {
        load(qn = 127, seekToMs = null, autoPlay = true)
    }

    // Danmaku: prefer the on-disk copy written by the prefetcher, so a cached video plays with
    // its comments even in airplane mode. Segments are 6 minutes each.
    //
    // Every segment is read, fetched and parsed on Dispatchers.IO. A densely commented video has
    // thousands of entries, and doing that work on the main thread is what made opening a cached
    // video feel slow once danmaku caching was added.
    LaunchedEffect(videoKey, video.cid) {
        if (video.cid <= 0) return@LaunchedEffect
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
                val onDisk = DanmakuStore.has(video.cid, index)
                val bytes = when {
                    onDisk -> DanmakuStore.read(video.cid, index)
                    offlineOnly -> null
                    else -> runCatching {
                        ServiceLocator.api.danmakuSegment(video.cid, video.id, index)
                    }.onSuccess {
                        DanmakuStore.write(video.cid, index, it)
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
        }
    }

    // Progress persistence + completion bookkeeping.
    LaunchedEffect(Unit) {
        while (true) {
            delay(PROGRESS_SAVE_INTERVAL_MS)
            val duration = exoPlayer.duration
            val position = exoPlayer.currentPosition
            if (duration > 0 && position > 0) {
                WatchHistory.markWatched(videoKey, progressMs = position, durationMs = duration)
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

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        // The status bar and the punch-hole camera get their own black strip above the video.
        // The video keeps a clean 16:9 rectangle below it: nothing is hidden behind the cutout,
        // and the strip is the same black as the player so it reads as part of the video.
        if (!fullscreenActive) {
            Spacer(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(with(density) { topSystemInsetPx.toDp() })
                    .background(Color.Black),
            )
        }

        Box(
            modifier = if (fullscreenActive) {
                Modifier.fillMaxSize()
            } else {
                Modifier.fillMaxWidth().aspectRatio(16f / 9f)
            }.background(Color.Black),
        ) {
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

            if (isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center),
                    color = Color(0xFF00AEEC),
                )
            }

            gestureHint?.let { hint ->
                GestureHint(text = hint, modifier = Modifier.align(Alignment.Center))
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
                            scope.launch { load(qn, seekToMs = resumeAt, autoPlay = wasPlaying) }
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

        if (!fullscreenActive) {
            InfoPanel(
                video = video,
                playingFromCache = playingFromCache,
                errorText = errorText,
                danmakuCount = danmakuItems.size,
                danmakuFromCache = danmakuFromCache,
            )
        }
    }
}

/**
 * Everything below the video, kept tight on purpose.
 *
 * Bilibili's own player puts a single tab row under the video; there is no room here for a
 * three-line header plus a paragraph of gesture instructions, which is what previously pushed
 * the page into a wall of empty space.
 */
@Composable
private fun InfoPanel(
    video: FeedItem,
    playingFromCache: Boolean,
    errorText: String?,
    danmakuCount: Int,
    danmakuFromCache: Boolean,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(
            text = video.title.orEmpty(),
            color = MaterialTheme.colorScheme.onBackground,
            fontSize = 15.sp,
            lineHeight = 20.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )

        Row(
            modifier = Modifier.padding(top = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = video.owner?.name.orEmpty(),
                color = MaterialTheme.colorScheme.primary,
                fontSize = 12.sp,
            )
            val views = video.stat?.view ?: 0
            if (views > 0) {
                Text(
                    text = " · ${formatCount(views)}播放",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp,
                )
            }
        }

        HorizontalDivider(
            modifier = Modifier.padding(top = 10.dp),
            color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f),
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatChip(if (danmakuCount > 0) "弹幕 ${formatCount(danmakuCount.toLong())}" else "无弹幕")
            if (playingFromCache) {
                // "Playing from cache" is not the same as "offline": the cache is preferred even
                // when a network is available, because it starts instantly.
                StatChip(if (danmakuFromCache) "离线可看" else "本地缓存")
            }
        }

        errorText?.let { message ->
            Text(
                text = message,
                color = MaterialTheme.colorScheme.error,
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 10.dp),
            )
        }

        Text(
            text = "手势：左半屏上下滑调亮度 · 右半屏调音量 · 横滑拖进度 · 双击暂停",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 10.sp,
            modifier = Modifier.padding(top = 14.dp, bottom = 16.dp),
        )
    }
}

@Composable
private fun StatChip(text: String) {
    Text(
        text = text,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontSize = 10.sp,
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
            .padding(horizontal = 6.dp, vertical = 3.dp),
    )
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
