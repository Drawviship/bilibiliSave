package app.bilibilisave.ui.player

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.media.AudioManager
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
    val configuration = LocalConfiguration.current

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
    var bufferedMs by remember { mutableLongStateOf(0L) }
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

    // --- orientation / system bars / keep-screen-on -------------------------------------
    DisposableEffect(Unit) {
        activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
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
                    val resumeAt = seekToMs ?: resumePositionMs(videoKey, info)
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
                    val resumeAt = seekToMs ?: (WatchHistory.get(videoKey)?.progressMs ?: 0L)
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
        for (index in 1..segments) {
            val fromDisk = DanmakuStore.has(video.cid, index)
            val cached = if (fromDisk) {
                DanmakuStore.read(video.cid, index)
            } else {
                runCatching { ServiceLocator.api.danmakuSegment(video.cid, video.id, index) }
                    .onSuccess { DanmakuStore.write(video.cid, index, it) }
                    .getOrNull()
            }
            if (cached != null && cached.isNotEmpty()) {
                collected += DanmakuParser.parse(cached)
                if (fromDisk) danmakuFromCache = true
            }
            if (index == 1) danmakuItems = collected.toList()
        }
        danmakuItems = collected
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
            bufferedMs = exoPlayer.bufferedPosition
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
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val fullscreenActive = isFullscreen

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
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
                    modifier = Modifier.align(Alignment.TopCenter),
                )
                PlayerBottomBar(
                    isPlaying = isPlaying,
                    positionMs = if (scrubbing) scrubTargetMs else positionMs,
                    durationMs = durationMs,
                    bufferedMs = bufferedMs,
                    isFullscreen = isFullscreen,
                    danmakuEnabled = danmakuEnabled,
                    qualityLabel = qualities.getOrNull(selectedQualityIndex).orEmpty(),
                    speed = speed,
                    qualities = qualities,
                    selectedQualityIndex = selectedQualityIndex,
                    scrubbing = scrubbing,
                    onScrub = { fraction ->
                        scrubbing = true
                        val duration = durationMs.coerceAtLeast(1L)
                        scrubTargetMs = (fraction * duration).roundToLong()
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
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
        }

        if (!fullscreenActive) {
            InfoPanel(
                video = video,
                playingFromCache = playingFromCache,
                errorText = errorText,
                isLandscape = isLandscape,
                danmakuCount = danmakuItems.size,
                danmakuFromCache = danmakuFromCache,
            )
        }
    }
}

@Composable
private fun InfoPanel(
    video: FeedItem,
    playingFromCache: Boolean,
    errorText: String?,
    isLandscape: Boolean,
    danmakuCount: Int,
    danmakuFromCache: Boolean,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(
            text = video.title.orEmpty(),
            color = MaterialTheme.colorScheme.onBackground,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
        )

        Row(
            modifier = Modifier.padding(top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = video.owner?.name.orEmpty(),
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.bodyMedium,
            )
            val views = video.stat?.view ?: 0
            if (views > 0) {
                Text(
                    text = " · ${formatCount(views)}播放",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                )
            }
            val danmaku = video.stat?.danmaku ?: 0
            if (danmaku > 0) {
                Text(
                    text = " · ${formatCount(danmaku)}弹幕",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                )
            }
        }

        errorText?.let { message ->
            Text(
                text = message,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 16.dp),
            )
        }

        if (playingFromCache) {
            Text(
                text = "离线播放：正在读取本地缓存",
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 12.dp),
            )
        }

        Text(
            text = if (danmakuCount > 0) {
                "弹幕 ${formatCount(danmakuCount.toLong())} 条" +
                    if (danmakuFromCache) "（已缓存，可离线）" else ""
            } else {
                "暂无弹幕"
            },
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(top = 8.dp),
        )

        if (isLandscape) {
            Text(
                text = "横屏进入全屏播放",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 11.sp,
                modifier = Modifier.padding(top = 8.dp),
            )
        }

        Text(
            text = "手势：左右半屏上下滑分别调亮度和音量，横向滑动拖进度；单击显隐控制栏，双击暂停/继续。",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(top = 20.dp),
        )
    }
}

private enum class GestureMode { NONE, SEEK, BRIGHTNESS, VOLUME }

/**
 * Resume position for a fresh playback: the saved progress, but only when it is meaningfully
 * into the video and not already at the end (a finished video should restart).
 */
private fun resumePositionMs(videoKey: String, info: PlayInfo): Long {
    val saved = WatchHistory.get(videoKey) ?: return 0L
    val duration = info.timelength.takeIf { it > 0 } ?: saved.durationMs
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
