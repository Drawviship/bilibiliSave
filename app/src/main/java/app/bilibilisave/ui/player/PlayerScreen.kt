package app.bilibilisave.ui.player

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.media.AudioManager
import android.net.Uri
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.mutableIntStateOf
import app.bilibilisave.core.model.Comment
import app.bilibilisave.core.model.VideoDetail
import app.bilibilisave.media.cache.CacheRetention
import app.bilibilisave.media.cache.CommentStore
import app.bilibilisave.media.cache.PlaybackGuard
import app.bilibilisave.media.cache.ThreadHintStore
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.runtime.key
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
import androidx.media3.common.PlaybackException
import androidx.media3.common.MediaMetadata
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
import app.bilibilisave.core.model.normalizeImageUrl
import app.bilibilisave.core.net.BiliApiException
import app.bilibilisave.di.ServiceLocator
import app.bilibilisave.media.cache.CachedMeta
import app.bilibilisave.media.cache.CachedMetaStore
import app.bilibilisave.media.cache.DanmakuStore
import app.bilibilisave.media.cache.VodCache
import app.bilibilisave.media.cache.WatchHistory
import app.bilibilisave.playback.PlaybackService
import app.bilibilisave.playback.PlaybackSession
import app.bilibilisave.ui.motion.LocalMotion
import app.bilibilisave.ui.motion.Motion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToLong

/** Fraction of the duration after which a video counts as "finished". */
private const val COMPLETE_RATIO = 0.9f

/** Log tag for playback diagnostics; the one thing to grep when a video will not open. */
private const val TAG_PLAYER = "PlayerScreen"

/** How often playback progress is written to [WatchHistory]. */
private const val PROGRESS_SAVE_INTERVAL_MS = 5000L

/** How often the on-screen clock refreshes. */
private const val UI_TICK_MS = 400L

/** Playback speed while the video area is long-pressed, matching the official app. */
private const val BOOST_SPEED = 3f

private const val MAX_DANMAKU_SEGMENTS = 20

/** Pages the player fetches on its own; the worker fills the rest from the background. */
private const val MAX_UI_REPLY_PAGES = 3

/**
 * Quality id used for the one automatic downgrade after a decoder failure.
 *
 * 64 is Bilibili's "720P" bucket, which every device with H.264 support can decode, and the
 * manifest lists it for essentially every video. It is a safety net, not a preference: nothing
 * else in the app asks for it.
 */
private const val FALLBACK_QN = 64

/**
 * How long a freshly prepared player may sit in `STATE_IDLE` before it counts as "did not open".
 *
 * `prepare()` leaves the player IDLE for a frame or two while the source is being resolved, so a
 * zero tolerance would paint an error over every video that is starting normally.
 */
private const val IDLE_ERROR_GRACE_MS = 2500L

@OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(
    video: FeedItem,
    onBack: () -> Unit,
    onOpenSpace: (mid: Long, name: String, face: String?) -> Unit = { _, _, _ -> },
    onOpenVideo: (FeedItem) -> Unit = {},
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val scope = rememberCoroutineScope()
    val view = LocalView.current

    val exoPlayer = remember(context) { PlaybackSession.player(context) }

    // This screen's identity on the process-wide player. Preparing a source claims it, leaving the
    // composition releases it — and only when this screen is still the owner does the release
    // stop playback. Without that, a navigation push raced: the incoming screen prepared its
    // video, then the outgoing screen's `onDispose` stopped it, leaving a black picture with no
    // error and no retry. See PlaybackSession.claim/releaseOwnership.
    val ownerToken = remember(video.videoKey) { "player-${video.videoKey}-${System.nanoTime()}" }

    // Position observed while *this* screen owned the player. `onDispose` writes it to history
    // instead of reading the player, which by then may already be playing the next video.
    var lastOwnedPosition by remember { mutableLongStateOf(0L) }
    // When the current source was handed to the player, used to tell "still preparing" from
    // "the player gave up without an error".
    var playbackStartedAt by remember { mutableLongStateOf(System.currentTimeMillis()) }
    // Decoder failures get exactly one automatic downgrade; a broken pair of tracks must not
    // turn into an endless reload loop.
    var autoDowngradeTried by remember { mutableStateOf(false) }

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
    // Danmaku shielding rules, loaded once and kept in composition state so the settings sheet can
    // edit them without re-reading SharedPreferences on every recomposition.
    var danmakuFilter by remember { mutableStateOf(ServiceLocator.settings.danmakuFilter) }
    var showDanmakuSheet by remember { mutableStateOf(false) }
    var danmakuItems by remember { mutableStateOf<List<DanmakuElem>>(emptyList()) }
    var danmakuFromCache by remember { mutableStateOf(false) }

    var qualities by remember { mutableStateOf<List<String>>(emptyList()) }
    var qualityIds by remember { mutableStateOf<List<Int>>(emptyList()) }
    var selectedQualityIndex by remember { mutableStateOf(0) }
    // The quality id actually installed, as opposed to the one the menu highlights. They differ
    // when the server answers with a lower rendition than requested (not logged in, no 4K rights),
    // and the switch logic must compare against what is really playing.
    var playingQualityId by remember { mutableIntStateOf(0) }
    var currentPlayInfo by remember { mutableStateOf<PlayInfo?>(null) }

    var gestureHint by remember { mutableStateOf<String?>(null) }
    var pendingDelete by remember { mutableStateOf(false) }
    var deleteDone by remember { mutableStateOf(false) }

    // Double-tap feedback: a glyph that expands and fades out over the picture. `pulseToken` is
    // the trigger (bumped on every double tap) and `pulseGlyph` is what that tap will do, because
    // `isPlaying` still holds the pre-tap value when the animation starts.
    val motion = LocalMotion.current
    var pulseToken by remember { mutableIntStateOf(0) }
    var pulseGlyph by remember { mutableStateOf("▶") }
    val pulseProgress = remember { Animatable(0f) }
    LaunchedEffect(pulseToken) {
        if (pulseToken == 0) return@LaunchedEffect
        pulseProgress.snapTo(0f)
        pulseProgress.animateTo(1f, animationSpec = tween(380, easing = Motion.Eased))
    }

    // True aspect ratio of the video (width / height), or null until the manifest/detail tells
    // us. It drives the player container shape and whether "fullscreen" means "rotate to
    // landscape" or "fill the screen upright"; guessing 16:9 up front made vertical uploads flip
    // to landscape and back once the real ratio arrived.
    var videoAspect by remember { mutableStateOf<Float?>(null) }
    // Usually `video.cid`, but feed entries coming from an uploader space have none and it is
    // resolved from the view payload on first load.
    var resolvedCid by remember(video.videoKey) { mutableLongStateOf(video.cid) }
    val isVerticalVideo = videoAspect?.let { it < 1f } == true
    var isBuffering by remember { mutableStateOf(false) }
    // True while a long-press is holding playback at 3x.
    var boosting by remember { mutableStateOf(false) }
    // The PlayerView currently drawing the video. Held so `onDispose` can unbind it: leaving a
    // stale surface attached to the shared player is how the next screen ended up with no picture.
    var surfaceOwner by remember { mutableStateOf<PlayerView?>(null) }
    // True while *this* screen drives the process-wide player. The surface is bound only then, so
    // during a push transition the outgoing screen's view cannot steal the output back from the
    // incoming one (Compose keeps recomposing it until the exit animation finishes).
    var owningPlayback by remember { mutableStateOf(false) }

    // --- below-the-video panes -----------------------------------------------------------
    var selectedTab by remember { mutableStateOf(PlayerTab.INTRO) }
    var detail by remember { mutableStateOf<VideoDetail?>(null) }
    var detailLoading by remember { mutableStateOf(false) }

    // --- related videos (bottom of the intro pane) ----------------------------------------
    // Network-only by design: the list is not part of the offline cache. A failure is shown as
    // one quiet line under the heading, never as an error card — the intro must stay readable
    // offline, and "no suggestions" is not a failure the user can act on.
    var related by remember { mutableStateOf<List<FeedItem>>(emptyList()) }
    var relatedLoading by remember { mutableStateOf(false) }
    var relatedMessage by remember { mutableStateOf<String?>(null) }

    // --- multi-part uploads ---------------------------------------------------------------
    // `pages` comes from the view payload; feed cards only know the first part's cid. The picker
    // is hidden for single-part videos, which is the overwhelming majority.
    val pages = remember(detail) { detail?.pages.orEmpty().filter { it.cid > 0 } }
    var selectedPage by remember(video.videoKey) { mutableIntStateOf(0) }
    var showPagePicker by remember { mutableStateOf(false) }
    LaunchedEffect(pages, resolvedCid) {
        if (pages.isNotEmpty()) {
            val index = pages.indexOfFirst { it.cid == resolvedCid }
            if (index >= 0 && index != selectedPage) selectedPage = index
        }
    }
    val pageLabel = if (pages.size > 1) "P${selectedPage + 1}/${pages.size}" else null
    val openPagePicker: (() -> Unit)? = if (pages.size > 1) {
        { showPagePicker = true }
    } else {
        null
    }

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

    /** Transient sentence above the comment list when a like could not be submitted. */
    var commentNotice by remember { mutableStateOf<String?>(null) }
    /**
     * Tap ordering per comment, used to ignore a stale like response. Deliberately a plain `HashMap`
     * and not snapshot state: nothing on screen reads it, it only decides which coroutine may
     * roll back.
     */
    val likeSeq = remember { HashMap<Long, Int>() }

    LaunchedEffect(commentNotice) {
        if (commentNotice == null) return@LaunchedEffect
        delay(2800)
        commentNotice = null
    }

    // Shared with the pager so the tab strip and a horizontal swipe stay in sync, and with the
    // stage-collapse logic below. The intro pane gets its own state for the same reason: it is
    // scrollable too, and its scroll position has to collapse the video stage like the comments do.
    val commentListState = rememberLazyListState()
    val introListState = rememberLazyListState()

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
    // Overlay chrome moves by a fixed 12dp, not a fraction of its own height: sliding a 90dp bar
    // by half of it made the controls look like they were flying in from off-screen.
    val controlOffsetPx = with(density) { 12.dp.roundToPx() }

    // Auto-delete only happens once playback is over: removing bytes from under a running
    // decoder would abort the stream the user is still watching.
    //
    // This effect is declared *before* the ownership/guard effect below on purpose. Compose
    // disposes effects in reverse declaration order, so declaring it first means the player is
    // released before these bytes are removed. It used to be declared last, which made the delete
    // run while `CacheDataSource` still held the same files open — hundreds of megabytes removed
    // on the main thread with the handle live.
    DisposableEffect(Unit) {
        onDispose {
            if (pendingDelete && !deleteDone && ServiceLocator.settings.deleteAfterWatch) {
                deleteDone = true
                val meta = CachedMetaStore.get(videoKey) ?: return@onDispose
                CoroutineScope(Dispatchers.IO).launch {
                    // The ownership effect has already run by now, so nothing is reading these
                    // bytes any more.
                    VodCache.removeCached(meta)
                }
            }
        }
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
            // Leaving the screen must not lose the playhead. Pushing an uploader space on top of the
            // player disposes this composable and rebuilds it on return; without a flush here the
            // rebuilt player resumes from the last 5s progress tick, or from zero when the user
            // leaves within five seconds.
            //
            // The position comes from the last tick *this* screen recorded, not from the player:
            // by the time this runs the player may already belong to the screen that replaced us,
            // and reading it then would write the next video's position into this video's history.
            val position = lastOwnedPosition
            val duration = exoPlayer.duration.takeIf { position > 0 && it > 0 } ?: durationMs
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
            }
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            if (previousLightStatusBars != null) {
                controller.isAppearanceLightStatusBars = previousLightStatusBars
            }
            // Stop playback only if this screen is still the one playing. A push composes the new
            // screen before this one is disposed, so the new screen has already claimed the player
            // and started its video; stopping here unconditionally is what produced an occasional
            // black screen with no error. The player itself is process-wide and is never released.
            val stoppedPlayback = PlaybackSession.releaseOwnership(ownerToken)
            // The counter must be decremented either way — a screen that lost the player still
            // stops being a foreground player.
            val lastPlayerGone = PlaybackGuard.exit()
            if (lastPlayerGone && stoppedPlayback) {
                // Nothing is playing any more: let the background filler resume. When another
                // player screen took over instead, prefetching must stay paused, or the worker
                // starts competing for bandwidth with the video that is just loading.
                ServiceLocator.ensureBackgroundFill()
            }
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            activity?.let { act ->
                WindowCompat.getInsetsController(act.window, act.window.decorView)
                    .show(WindowInsetsCompat.Type.systemBars())
            }
            // The media session describes this playback; it goes away with it. Only when nobody
            // else took the player over — a pushed screen owns its own playback and its own
            // notification, and stopping the service here would kill the one the user is watching.
            if (stoppedPlayback) PlaybackService.stop(context)
            // Ownership is gone either way: if another screen took over, this view must stop
            // redrawing the picture as soon as the exit animation ends.
            owningPlayback = false
        }
    }

    LaunchedEffect(isFullscreen, isVerticalVideo) {
        // A vertical upload stays vertical: rotating it to landscape only adds black bars on
        // both sides and shrinks the picture. "Fullscreen" for those means filling the screen
        // upright, which the layout already does.
        //
        // While the ratio is still unknown nothing is requested at all. Requesting landscape
        // first thing and correcting to portrait when the detail arrived is what made the
        // player visibly flip; leaving the orientation alone from the start has no such jolt.
        val requested = when {
            !isFullscreen -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            videoAspect == null -> null
            isVerticalVideo -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            else -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        if (requested != null) activity?.requestedOrientation = requested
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

    // Background playback: keep the stream running when the app leaves the foreground. The old
    // behaviour paused on ON_STOP because there was no service; now MediaSessionService owns the
    // notification and playback continues (and can be paused from the shade).

    BackHandler {
        if (isFullscreen) isFullscreen = false else onBack()
    }

    // --- playback ------------------------------------------------------------------------
    // MediaSession metadata: what the notification and the lock screen show while playback
    // continues in the background. Artwork is best-effort; the title and uploader are the part
    // that actually matters.
    val mediaMetadata = remember(video.videoKey) {
        MediaMetadata.Builder()
            .setTitle(video.title)
            .setArtist(video.owner?.name)
            .apply {
                video.cover?.takeIf { it.isNotBlank() }?.let {
                    setArtworkUri(Uri.parse(normalizeImageUrl(it)))
                }
            }
            .build()
    }

    // The playback state machine lives in PlaybackController: resolving the manifest, preferring a
    // complete offline copy, claiming ownership of the process-wide player and describing failures.
    // Keeping it out of the composable is what makes cancellation, stale results and ownership
    // auditable; the screen only renders the result.
    val controller = remember(video.videoKey, mediaMetadata) {
        PlaybackController(
            context = context.applicationContext,
            player = exoPlayer,
            video = video,
            ownerToken = ownerToken,
            mediaMetadata = mediaMetadata,
        )
    }

    suspend fun load(qn: Int, seekToMs: Long?, autoPlay: Boolean, cid: Long) {
        isLoading = true
        errorText = null
        // No `finally` here on purpose: a cancelled (superseded) load must not clear `isLoading`,
        // because the newer attempt has already set it and is still working. Clearing it early
        // showed a black picture with no "正在解析播放地址" overlay while the newer load ran.
        val result = try {
            controller.load(qn = qn, seekToMs = seekToMs, autoPlay = autoPlay, cid = cid)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        }
        if (result.error != null) {
            isLoading = false
            errorText = result.error
            return
        }
        // A result with nothing in it means a newer attempt superseded this one; touching the
        // state here would overwrite the newer attempt's menu and labels.
        if (result.qualities.isEmpty() && result.qualityIds.isEmpty() && result.info == null && !result.fromCache) {
            return
        }
        isLoading = false
        playingFromCache = result.fromCache
        currentPlayInfo = result.info
        qualities = result.qualities
        qualityIds = result.qualityIds
        selectedQualityIndex = result.selectedQualityIndex
        playingQualityId = result.installedQualityId
        owningPlayback = PlaybackSession.isOwner(ownerToken)
        playbackStartedAt = System.currentTimeMillis()
        if (result.startedAtMs > 0) lastOwnedPosition = result.startedAtMs
        // Re-apply the chosen speed after every (re)load: `prepare()` on a fresh source resets the
        // speed to 1x, so switching quality or part used to silently drop the user's 1.5x.
        exoPlayer.setPlaybackSpeed(speed)
    }

    suspend fun retryLoad() {
        autoDowngradeTried = false
        load(
            qn = 127,
            seekToMs = lastOwnedPosition.takeIf { it > 0 },
            autoPlay = true,
            cid = resolvedCid,
        )
    }

    /**
     * Switches to another part of a multi-part upload.
     *
     * The outgoing part's position is written to history first, then the source is replaced and
     * reloaded from zero: resuming at the old part's timestamp would drop the user in the middle
     * of the new one.
     */
    fun switchPage(index: Int) {
        val page = pages.getOrNull(index) ?: return
        if (page.cid <= 0) return
        showPagePicker = false
        if (page.cid == resolvedCid) return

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
        }
        selectedPage = index
        resolvedCid = page.cid
        playingFromCache = false
        errorText = null
        // A part switch is a new video: the decoder-failure downgrade counter applies per part.
        autoDowngradeTried = false
        danmakuItems = emptyList()
        danmakuFromCache = false
        // No `exoPlayer.stop()` here: `load()` installs a new source, and calling stop() first put
        // the player in IDLE while this screen still owned it — the ticker then reported "播放器没能
        // 打开这个视频" for the second the manifest took to arrive.
        owningPlayback = false
        scope.launch {
            load(qn = 127, seekToMs = 0, autoPlay = true, cid = page.cid)
        }
    }

    // Feed items from the uploader space carry no cid (the list endpoint does not return it),
    // so resolve it from the view payload before asking for a playback manifest.
    LaunchedEffect(videoKey, video.cid, reloadKey) {
        if (resolvedCid <= 0) {
            isLoading = true
            val payload = runCatching { ServiceLocator.api.videoDetail(videoKey) }.getOrNull()
            val cid = payload?.pages?.firstOrNull()?.cid ?: 0L
            if (cid > 0) resolvedCid = cid
            payload?.dimension?.let { dim ->
                if (dim.width > 0 && dim.height > 0) {
                    videoAspect = dim.width.toFloat() / dim.height
                }
            }
            // The detail payload is used by the 简介 pane as well; handing it over here avoids a
            // second identical `view` request in the same second. Player + detail + related +
            // comments + danmaku all fire on entry, and the extra request only adds pressure to a
            // rate limit whose symptom reaches the user as "this video will not open".
            payload?.let { fresh ->
                detail = fresh
                withContext(Dispatchers.IO) { CommentStore.writeDetail(videoKey, fresh) }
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
        // Metadata rows are keyed by video, not by part: without the cid check the danmaku
        // loader would read another part's duration and decide "this part is cached" from the
        // wrong entry.
        val cachedForPart = CachedMetaStore.get(videoKey)?.takeIf { it.cid == cid }
        val durationSec = video.durationSeconds.takeIf { it > 0 }
            ?: cachedForPart?.duration?.takeIf { it > 0 }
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
        val offlineOnly = cachedForPart?.let { meta ->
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
                    // Threads that show up on page 2+ are never in the first page's prefetch
                    // budget; remember them so the background worker completes their replies.
                    ThreadHintStore.add(videoKey, commentOid, feed.comments)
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
                // Same page size as the prefetcher: asking for the default 10 stored a half page
                // as page 1, and the "加载更多" path (ps=20, pn=2) then started at reply 21 —
                // replies 11-20 were never fetched by anyone.
                ServiceLocator.api.commentReplies(commentOid, comment.rpid, pageSize = CommentStore.PAGE_SIZE)
            }.getOrNull()
            if (feed != null) {
                val merged = LinkedHashMap<Long, Comment>()
                cached.forEach { merged[it.rpid] = it }
                feed.comments.forEach { merged[it.rpid] = it }
                if (expandedThread == comment.rpid) threadReplies = merged.values.toList()
                withContext(Dispatchers.IO) {
                    CommentStore.writeReplies(videoKey, comment.rpid, 1, feed.total, feed.comments)
                    // Opening a thread is a strong signal it matters: queue it for the worker so
                    // the remaining pages are filled even if the user leaves before they finish.
                    ThreadHintStore.add(videoKey, commentOid, listOf(comment.copy(count = feed.total)))
                }
            }
            threadLoading = false

            // Quietly complete the remaining pages so the next open (often offline) is whole.
            // Only with a network: offline each request would sit out its full timeout for nothing.
            if (!ServiceLocator.isOnline()) return@launch
            val pages = ((comment.count + CommentStore.PAGE_SIZE - 1) / CommentStore.PAGE_SIZE)
                .coerceIn(1, MAX_UI_REPLY_PAGES)
            for (page in 2..pages) {
                val cachedPage = withContext(Dispatchers.IO) {
                    // A half page (stored with the old default ps=10) must be refetched, not
                    // treated as complete, or replies 11-20 stay missing forever.
                    CommentStore.hasFullReplies(
                        videoKey,
                        comment.rpid,
                        page,
                        comment.count,
                        CommentStore.PAGE_SIZE,
                    )
                }
                if (cachedPage) continue
                val more = runCatching {
                    ServiceLocator.api.commentReplies(commentOid, comment.rpid, page, CommentStore.PAGE_SIZE)
                }.getOrNull() ?: break
                withContext(Dispatchers.IO) {
                    CommentStore.writeReplies(videoKey, comment.rpid, page, more.total, more.comments)
                    ThreadHintStore.add(videoKey, commentOid, listOf(comment.copy(count = more.total)))
                }
                if (more.comments.isEmpty()) break
            }
        }
    }

    /**
     * Applies a like/unlike to every list that may be showing [rpid] — the page of threads and the
     * expanded thread's replies — moving the count by one at the same time.
     *
     * The lists live *here*, not in the rows: a row is a `LazyColumn` item, so `remember`-ing the
     * state inside it loses the like as soon as the comment scrolls out of view (exactly the trap
     * that made video 点赞 impossible to cancel). Both lists are updated because one comment appears
     * in one of them, and we do not want to guess which.
     */
    fun applyCommentLike(rpid: Long, liked: Boolean) {
        fun List<Comment>.updated(): List<Comment> = map { comment ->
            if (comment.rpid != rpid || comment.isLiked == liked) return@map comment
            comment.copy(
                action = if (liked) comment.action or 1 else comment.action and 1.inv(),
                like = (comment.like + if (liked) 1 else -1).coerceAtLeast(0),
            )
        }
        comments = comments.updated()
        threadReplies = threadReplies.updated()
    }

    /**
     * 点赞 / 取消点赞 for a comment.
     *
     * Optimistic, like the video action bar: the thumb answers the finger, and the request carries
     * the explicit target (`action=1` / `action=0`) rather than "toggle". A per-comment sequence
     * number makes only the newest tap able to roll back, so a rapid like → unlike settles on the
     * last intent instead of letting the first failure undo the second tap.
     *
     * Returns false when the tap was refused locally (not logged in, offline, no aid): the caller
     * uses that to decide whether to play the celebration animation.
     */
    fun toggleCommentLike(comment: Comment): Boolean {
        val target = !comment.isLiked
        when {
            // The csrf cookie, not the cached profile: `postForm` needs exactly this token, and
            // `AccountStore` is filled asynchronously on a cold start — checking the profile would
            // tell a logged-in user "请先登录" during the first second after launch.
            ServiceLocator.cookieJar["bili_jct"].isNullOrBlank() -> {
                commentNotice = "请先登录后再点赞"
                return false
            }

            !ServiceLocator.isOnline() -> {
                commentNotice = "当前没有网络，点赞没有提交"
                return false
            }

            commentOid <= 0 -> {
                commentNotice = "缺少视频信息，暂时无法点赞"
                return false
            }
        }
        val seq = (likeSeq[comment.rpid] ?: 0) + 1
        likeSeq[comment.rpid] = seq
        commentNotice = null
        applyCommentLike(comment.rpid, target)
        scope.launch {
            runCatching { ServiceLocator.api.likeComment(commentOid, comment.rpid, target) }
                .onFailure { error ->
                    // A newer tap owns this comment now; it will settle the state itself.
                    if (likeSeq[comment.rpid] != seq) return@onFailure
                    applyCommentLike(comment.rpid, !target)
                    commentNotice = when {
                        error is BiliApiException && error.isLoginRequired -> "登录已失效，请重新登录"
                        error is BiliApiException && error.isRiskControlled ->
                            "被风控拦截（${error.code}）"

                        !ServiceLocator.isOnline() -> "当前没有网络，点赞没有提交"
                        else -> "点赞失败，请重试"
                    }
                }
        }
        return true
    }

    // Description: cached copy first so an offline video still shows its 简介, then refreshed.
    //
    // Skipped when the cid-resolution effect already fetched the same payload (uploader-space
    // entries, and any video opened from a list endpoint that does not carry a cid): two identical
    // `view` calls in the same second are pure rate-limit pressure.
    LaunchedEffect(videoKey, reloadKey) {
        detailLoading = true
        withContext(Dispatchers.IO) { CommentStore.readDetail(videoKey) }?.let { cached ->
            detail = cached
            cached.dimension?.let { applyAspect(it.width, it.height) }
        }
        if (detail == null) {
            runCatching { ServiceLocator.api.videoDetail(videoKey) }
                .onSuccess { fresh ->
                    detail = fresh
                    fresh.dimension?.let { applyAspect(it.width, it.height) }
                    withContext(Dispatchers.IO) { CommentStore.writeDetail(videoKey, fresh) }
                }
                .onFailure { android.util.Log.w("PlayerDetail", "view failed for $videoKey", it) }
        }
        detailLoading = false
    }

    // Related videos under the intro pane. Skipped while offline: the request would sit out its
    // full timeout for a list that is deliberately not cached. `reloadKey` re-runs this when the
    // connection comes back, like the description and comments do.
    LaunchedEffect(videoKey, reloadKey) {
        relatedLoading = true
        relatedMessage = null
        if (!ServiceLocator.isOnline()) {
            relatedLoading = false
            if (related.isEmpty()) relatedMessage = "离线了，联网后显示相关推荐"
            return@LaunchedEffect
        }
        runCatching { ServiceLocator.api.relatedVideos(videoKey) }
            .onSuccess { list ->
                if (list.isEmpty()) {
                    relatedMessage = "没有相关推荐"
                } else {
                    related = list
                }
            }
            .onFailure {
                android.util.Log.w("PlayerRelated", "related failed for $videoKey", it)
                // Keep a previously loaded list on a refresh failure; only a cold failure shows
                // the note.
                if (related.isEmpty()) relatedMessage = "相关推荐加载失败"
            }
        relatedLoading = false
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
                ThreadHintStore.add(videoKey, oid, feed.comments)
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
                val position = exoPlayer.currentPosition.coerceAtLeast(0L)
                positionMs = position
                // Remembered for `onDispose`: by then the player may already be playing the video
                // the next screen opened, so reading `currentPosition` there would be wrong.
                if (PlaybackSession.isOwner(ownerToken) && position > 0) lastOwnedPosition = position
            }
            isPlaying = exoPlayer.isPlaying
            isBuffering = exoPlayer.playbackState == Player.STATE_BUFFERING
            // A source that produced no playable tracks ends up IDLE without ever raising an error,
            // which used to be a black screen with nothing on it and no way out. The grace period
            // matters: `prepare()` leaves the player in IDLE for a frame or two before it reaches
            // BUFFERING, and reporting that would paint an error over a video that is starting fine.
            if (isPlaying && errorText != null && !isBuffering) {
                // Playback recovered (or the error was transient): a stale red line under a
                // running video is worse than no line at all.
                errorText = null
            } else if (exoPlayer.playbackState == Player.STATE_IDLE &&
                // Only while this screen drives the player: during a push the outgoing screen is
                // still ticking, and the incoming video is legitimately IDLE for a moment.
                PlaybackSession.isOwner(ownerToken) &&
                !isLoading &&
                errorText == null &&
                System.currentTimeMillis() - playbackStartedAt > IDLE_ERROR_GRACE_MS
            ) {
                errorText = "播放器没能打开这个视频"
            }
        }
    }

    // Network-level playback failures (Wi-Fi dropped mid-stream) must reach the UI, otherwise the
    // player just sits on a frozen frame until the buffer runs dry.
    //
    // Every other error code is surfaced too; it used to be swallowed. A decoder init failure on a
    // rendition this device cannot decode, a container/parse failure and an HTTP 403 all looked
    // identical from the outside — a frozen black picture, no message, no retry.
    DisposableEffect(exoPlayer) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                // Playback has started: bring up the media session so the stream survives the app
                // going to the background and the notification can control it. Start is idempotent.
                if (isPlaying) PlaybackService.start(context)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                // A finished video stops with the controls still hidden (they auto-hide while
                // playing), so the user is left on a frozen last frame with no visible way to
                // replay. Bring them back.
                if (playbackState == Player.STATE_ENDED) {
                    controlsVisible = true
                    isPlaying = false
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                val networkRelated = error.errorCode ==
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                    error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
                    error.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED ||
                    error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
                if (networkRelated) {
                    NetworkMonitor.reportFailure()
                    errorText = "网络中断了，连接恢复后会自动继续"
                    return
                }
                val decoderFailed = error.errorCode ==
                    PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
                    error.errorCode == PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED ||
                    error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
                    error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES ||
                    error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED
                if (decoderFailed && !autoDowngradeTried) {
                    // Most likely the richest rendition (4K HEVC, Dolby Vision, AV1) has no decoder
                    // on this device. One automatic retry a few steps down beats an error the user
                    // cannot act on.
                    autoDowngradeTried = true
                    errorText = null
                    isLoading = true
                    scope.launch {
                        delay(80)
                        load(
                            qn = FALLBACK_QN,
                            seekToMs = lastOwnedPosition.takeIf { it > 0 },
                            autoPlay = true,
                            cid = resolvedCid,
                        )
                    }
                    return
                }
                errorText = when {
                    decoderFailed -> "这台设备无法解码该清晰度，点重试可换低清晰度"
                    error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ->
                        "视频地址已失效（CDN 拒绝访问）"
                    else -> "播放失败（${error.errorCode}）"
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

    // Auto-hide the controls while playing. `scrubbing` is part of the key and the guard: the
    // bottom bar holds the seek Slider, and hiding it mid-drag un-composes the Slider so its
    // `onValueChangeFinished` never fires. `scrubbing` then stayed true forever, and because the
    // position update is gated on `!scrubbing` the progress bar froze at the drag target while the
    // video kept playing.
    LaunchedEffect(controlsVisible, isPlaying, scrubbing) {
        if (controlsVisible && isPlaying && !scrubbing) {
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

    // Scrolling the visible pane pulls the video stage down to a 16:9 footprint, which is what
    // Bilibili does on vertical uploads: reading the intro or the comments while still watching.
    // The visible pane's own scroll state decides, so switching tabs restores whichever collapse
    // that list implies (a tab left mid-scroll stays collapsed after a swipe).
    val stageCollapse by remember {
        derivedStateOf {
            val state = if (selectedTab == PlayerTab.COMMENTS) commentListState else introListState
            if (state.firstVisibleItemIndex > 0) {
                1f
            } else {
                (state.firstVisibleItemScrollOffset / 260f).coerceIn(0f, 1f)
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
                isVerticalVideo -> (maxWidth / (videoAspect ?: DEFAULT_ASPECT)).coerceAtMost(maxHeight * 0.62f)
                else -> maxWidth / DEFAULT_ASPECT
            }
            val compactHeight = (maxWidth / DEFAULT_ASPECT).coerceAtMost(maxHeight * 0.62f)
            val stageHeight = if (!fullscreenActive && isVerticalVideo) {
                lerp(fullHeight, compactHeight, stageCollapse)
            } else {
                fullHeight
            }
            Box(modifier = Modifier.fillMaxWidth().height(stageHeight)) {
            // The surface has to follow `player` *and* be handed over cleanly. During a
            // push transition two player screens exist at once and both of these views were
            // attached to the same ExoPlayer; whichever bound last owned the output, and when the
            // outgoing one was disposed it tore its surface down under the incoming one — a black
            // picture. Re-attaching on every recomposition plus detaching on dispose keeps at most
            // one surface bound, and the newest screen always wins.
            DisposableEffect(exoPlayer) {
                onDispose {
                    val view = surfaceOwner
                    if (view != null) {
                        // Unbind only if this view still drives the player: during a transition the
                        // incoming screen may already have bound its own, and clearing here would
                        // blank the picture the user is now watching.
                        if (view.player === exoPlayer && !PlaybackSession.isOwner(ownerToken)) {
                            view.player = null
                        }
                    }
                }
            }
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        useController = false
                        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                        setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                        surfaceOwner = this
                        // Only bind if this screen actually owns playback; binding a player that
                        // another screen drives makes a second surface fight for the decoder.
                        if (owningPlayback) player = exoPlayer
                    }
                },
                update = { playerView ->
                    surfaceOwner = playerView
                    // Follow ownership, not just existence: the surface is bound when this screen
                    // starts its own playback and released when another screen takes over.
                    val shouldBind = owningPlayback && PlaybackSession.isOwner(ownerToken)
                    if (shouldBind && playerView.player == null) {
                        playerView.player = exoPlayer
                    } else if (!shouldBind && playerView.player != null) {
                        playerView.player = null
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )

            // Filtered once per list/config change, not per frame: the overlay draws from this.
            // `key(danmakuFilter)` rebuilds the overlay (and its lane partition) when the rules
            // change, because the partition only ever appends and would keep drawing comments the
            // new filter rejects.
            val visibleDanmaku = remember(danmakuItems, danmakuFilter) {
                danmakuFilter.apply(danmakuItems)
            }
            key(danmakuFilter) {
                DanmakuOverlay(
                    items = visibleDanmaku,
                    positionProvider = { exoPlayer.currentPosition },
                    enabled = danmakuEnabled,
                    // Paused/buffering: the overlay stops redrawing every frame. It used to keep the
                    // canvas spinning at the display refresh rate with a frozen picture.
                    isPlaying = isPlaying,
                    topInsetPx = 0f,
                )
            }

            // Gesture surface sits below the controls so buttons still win the touch.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(videoKey) {
                        detectTapGestures(
                            onTap = { controlsVisible = !controlsVisible },
                            onDoubleTap = {
                                if (exoPlayer.isPlaying) {
                                    exoPlayer.pause()
                                    pulseGlyph = "❚❚"
                                } else {
                                    exoPlayer.play()
                                    pulseGlyph = "▶"
                                }
                                pulseToken++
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
                        var pendingX = 0f
                        var pendingY = 0f
                        var seekStartMs = 0L
                        var dragStartX = 0f
                        // A gesture decides what it is only after it moved past twice the touch
                        // slop. Locking on the first move meant a one-pixel horizontal jitter while
                        // adjusting volume switched the gesture to seek and jumped the video.
                        val slop = viewConfiguration.touchSlop * 2f
                        detectDragGestures(
                            onDragStart = { offset ->
                                mode = GestureMode.NONE
                                accumulatedX = 0f
                                pendingX = 0f
                                pendingY = 0f
                                seekStartMs = exoPlayer.currentPosition
                                dragStartX = offset.x
                            },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                if (mode == GestureMode.NONE) {
                                    pendingX += dragAmount.x
                                    pendingY += dragAmount.y
                                    if (abs(pendingX) <= slop && abs(pendingY) <= slop) {
                                        return@detectDragGestures
                                    }
                                    mode = when {
                                        // Horizontal must be clearly dominant, not merely larger:
                                        // a diagonal drag is almost always volume/brightness.
                                        abs(pendingX) > abs(pendingY) * 2f -> GestureMode.SEEK
                                        dragStartX < size.width / 2f -> GestureMode.BRIGHTNESS
                                        else -> GestureMode.VOLUME
                                    }
                                    controlsVisible = true
                                    // The pre-slop movement is deliberately not applied: at most a
                                    // few dp, and applying it makes brightness/volume jump on a tap
                                    // that barely moved.
                                    if (mode != GestureMode.SEEK) return@detectDragGestures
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
            OverlayVisibility(
                visible = isLoading || isBuffering,
                enter = fadeIn(motion.tweenSpec(Motion.Standard)) +
                    scaleIn(motion.tweenSpec(Motion.Standard, easing = Motion.Decelerate), initialScale = 0.94f),
                exit = fadeOut(motion.tweenSpec(Motion.Quick)) +
                    scaleOut(motion.tweenSpec(Motion.Quick, easing = Motion.Accelerate), targetScale = 0.94f),
                modifier = Modifier.align(Alignment.Center),
            ) {
                PlayerLoadingOverlay(
                    text = when {
                        !online -> "网络已断开，等待恢复…"
                        isLoading -> "正在解析播放地址…"
                        else -> "缓冲中…"
                    },
                    modifier = Modifier,
                )
            }

            // The hint is a value that changes every frame while dragging, so only its
            // visibility is animated — wrapping the text itself in a transition would restart an
            // animation on every pointer event.
            OverlayVisibility(
                visible = gestureHint != null,
                enter = fadeIn(motion.tweenSpec(Motion.Quick)) +
                    scaleIn(motion.tweenSpec(Motion.Quick, easing = Motion.Decelerate), initialScale = 0.96f),
                exit = fadeOut(motion.tweenSpec(Motion.Quick)) +
                    scaleOut(motion.tweenSpec(Motion.Quick, easing = Motion.Accelerate), targetScale = 0.98f),
                modifier = Modifier.align(Alignment.Center),
            ) {
                GestureHint(text = gestureHint.orEmpty(), modifier = Modifier)
            }

            // Double-tap play/pause feedback: the glyph pops and fades where the finger landed.
            // Read inside `graphicsLayer` so the 460ms animation only invalidates the layer.
            if (pulseToken > 0) {
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .graphicsLayer {
                            val progress = pulseProgress.value
                            alpha = (1f - progress * progress).coerceIn(0f, 1f)
                            val scale = 0.72f + progress * 0.55f
                            scaleX = scale
                            scaleY = scale
                        }
                        .size(88.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.32f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(text = pulseGlyph, color = Color.White, fontSize = 26.sp)
                }
            }

            // Long-press boost indicator: a pulsing pill in the top-right corner instead of a
            // bubble over the middle of the picture.
            OverlayVisibility(
                visible = boosting,
                enter = fadeIn(motion.tweenSpec(Motion.Quick)) +
                    slideInVertically(motion.tweenSpec(Motion.Quick, easing = Motion.Decelerate)) { -controlOffsetPx },
                exit = fadeOut(motion.tweenSpec(Motion.Quick)) +
                    slideOutVertically(motion.tweenSpec(Motion.Quick, easing = Motion.Accelerate)) { -controlOffsetPx },
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 10.dp),
            ) {
                BoostBadge(modifier = Modifier)
            }

            // Controls fade and slide against the picture edge instead of switching on. The top bar
            // and the bottom bar are separate animations so each moves towards its own edge; a
            // single cross-fade of the whole overlay made the scrubber appear to jump.
            OverlayVisibility(
                visible = controlsVisible,
                enter = fadeIn(motion.tweenSpec(Motion.Quick)) +
                    slideInVertically(motion.tweenSpec(Motion.Quick, easing = Motion.Decelerate)) { -controlOffsetPx },
                exit = fadeOut(motion.tweenSpec(Motion.Standard, easing = Motion.Eased)) +
                    slideOutVertically(motion.tweenSpec(Motion.Standard, easing = Motion.Accelerate)) { -controlOffsetPx },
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
            ) {
                PlayerTopBar(
                    title = video.title.orEmpty(),
                    onBack = { if (isFullscreen) isFullscreen = false else onBack() },
                    pageLabel = pageLabel,
                    onOpenPages = openPagePicker,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            OverlayVisibility(
                visible = controlsVisible,
                enter = fadeIn(motion.tweenSpec(Motion.Quick)) +
                    slideInVertically(motion.tweenSpec(Motion.Quick, easing = Motion.Decelerate)) { controlOffsetPx },
                exit = fadeOut(motion.tweenSpec(Motion.Standard, easing = Motion.Eased)) +
                    slideOutVertically(motion.tweenSpec(Motion.Standard, easing = Motion.Accelerate)) { controlOffsetPx },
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
            ) {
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
                        // `play()` from ENDED does nothing: the player stays on the last frame and
                        // the button looks broken. Restarting from the beginning is what the user
                        // means by "press play" on a finished video.
                        if (exoPlayer.playbackState == Player.STATE_ENDED) exoPlayer.seekTo(0)
                        if (exoPlayer.isPlaying) exoPlayer.pause() else exoPlayer.play()
                        controlsVisible = true
                    },
                    onToggleDanmaku = {
                        danmakuEnabled = !danmakuEnabled
                        ServiceLocator.settings.danmakuEnabled = danmakuEnabled
                    },
                    onOpenDanmakuSettings = { showDanmakuSheet = true },
                    onToggleFullscreen = { isFullscreen = !isFullscreen },
                    onSelectQuality = { index ->
                        val qn = qualityIds.getOrNull(index)
                        // Compare against the quality that is actually playing, not the one the
                        // server echoed: with the selection fixed, `info.quality` can differ from
                        // the requested qn, and comparing to it made a real switch look like a
                        // no-op (or triggered a pointless reload).
                        if (qn != null && qn != playingQualityId) {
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
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            // Landscape / fullscreen: the danmaku settings live in a translucent panel docked to
            // the right edge, over the video, instead of a dialog window that would black out the
            // picture. Tapping the video closes it.
            if (showDanmakuSheet && fullscreenActive) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) { detectTapGestures { showDanmakuSheet = false } },
                )
            }
            OverlayVisibility(
                visible = showDanmakuSheet && fullscreenActive,
                enter = fadeIn(motion.tweenSpec(Motion.Quick)) +
                    slideInHorizontally(
                        motion.tweenSpec(Motion.Standard, easing = Motion.Decelerate),
                    ) { it },
                exit = fadeOut(motion.tweenSpec(Motion.Quick)) +
                    slideOutHorizontally(
                        motion.tweenSpec(Motion.Standard, easing = Motion.Accelerate),
                    ) { it },
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .fillMaxWidth(0.46f)
                    .widthIn(max = 400.dp),
            ) {
                DanmakuSettingsPanel(
                    filter = danmakuFilter,
                    onFilterChange = {
                        danmakuFilter = it
                        ServiceLocator.settings.danmakuFilter = it
                    },
                    onDismiss = { showDanmakuSheet = false },
                    modifier = Modifier.fillMaxSize(),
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
                        related = related,
                        relatedLoading = relatedLoading,
                        relatedMessage = relatedMessage,
                        listState = introListState,
                        onOpenSpace = onOpenSpace,
                        onOpenVideo = onOpenVideo,
                        onRetryPlayback = {
                            // A cold failure used to be a dead end: the only way out was leaving
                            // the screen and opening the video again. Retrying re-resolves the
                            // manifest (a fresh signed URL) and clears the decoder-downgrade flag.
                            autoDowngradeTried = false
                            scope.launch {
                                load(
                                    qn = 127,
                                    seekToMs = lastOwnedPosition.takeIf { it > 0 },
                                    autoPlay = true,
                                    cid = resolvedCid,
                                )
                            }
                        },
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
                        onToggleLike = { toggleCommentLike(it) },
                        notice = commentNotice,
                    )
                }
            }
        }
    }

    if (showPagePicker && pages.size > 1) {
        PagePickerDialog(
            pages = pages,
            selectedIndex = selectedPage,
            onSelect = { switchPage(it) },
            onDismiss = { showPagePicker = false },
        )
    }

    if (showDanmakuSheet) {
        BackHandler { showDanmakuSheet = false }
    }

    // Portrait: a dialog. In landscape the panel is drawn inside the player surface instead.
    if (showDanmakuSheet && !fullscreenActive) {
        DanmakuSettingsDialog(
            filter = danmakuFilter,
            onFilterChange = {
                danmakuFilter = it
                ServiceLocator.settings.danmakuFilter = it
            },
            onDismiss = { showDanmakuSheet = false },
        )
    }
}

private enum class GestureMode { NONE, SEEK, BRIGHTNESS, VOLUME }

/** Layout fallback used until the real aspect ratio is known. */
private val DEFAULT_ASPECT = 16f / 9f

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

/**
 * Plain `AnimatedVisibility` for overlays drawn inside the player's Box.
 *
 * The player layout is `Column → Box`, so `ColumnScope` sits among the implicit receivers and the
 * scoped overload of `AnimatedVisibility` wins resolution even though the current receiver is the
 * Box (where `Modifier.align` only makes sense). Inside a plain composable the scoped overloads are
 * not in scope at all, so this wrapper always resolves to the non-scoped one.
 */
@Composable
private fun OverlayVisibility(
    visible: Boolean,
    modifier: Modifier = Modifier,
    enter: EnterTransition = fadeIn(),
    exit: ExitTransition = fadeOut(),
    content: @Composable () -> Unit,
) {
    androidx.compose.animation.AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = enter,
        exit = exit,
    ) {
        content()
    }
}
