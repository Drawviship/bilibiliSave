package app.bilibilisave.ui.player

import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import app.bilibilisave.core.model.FeedItem
import app.bilibilisave.core.model.formatCount
import app.bilibilisave.di.ServiceLocator
import app.bilibilisave.media.cache.CachedMetaStore
import app.bilibilisave.media.cache.VodCache
import app.bilibilisave.media.cache.WatchHistory
import kotlinx.coroutines.delay

private const val COMPLETE_RATIO = 0.9

@OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(
    video: FeedItem,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)

    val context = LocalContext.current
    val exoPlayer = remember {
        ExoPlayer.Builder(context).build().apply { playWhenReady = true }
    }

    var isLoading by remember { mutableStateOf(true) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var playingFromCache by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose { exoPlayer.release() }
    }

    // "Watched" means >=90% of the video, not merely opened. Only then may the auto-delete
    // policy release the cached copy.
    var completed by remember { mutableStateOf(false) }
    LaunchedEffect(video.videoKey) {
        while (true) {
            delay(1500)
            val duration = exoPlayer.duration
            val position = exoPlayer.currentPosition
            if (duration > 0 && position >= duration * COMPLETE_RATIO && !completed) {
                completed = true
                markCompleted(video.videoKey, duration)
            }
        }
    }

    LaunchedEffect(video.videoKey, video.cid) {
        val key = video.videoKey
        if (video.cid <= 0) {
            isLoading = false
            errorText = "缺少 cid，无法解析播放地址"
            return@LaunchedEffect
        }
        isLoading = true
        errorText = null
        runCatching { ServiceLocator.api.playUrl(key, video.cid) }
            .onSuccess { info ->
                val source = VodCache.buildMediaSource(
                    info = info,
                    client = ServiceLocator.httpClient,
                    bvid = key,
                    cid = video.cid,
                )
                if (source == null) {
                    errorText = "没有可用的播放地址（可能需要登录或该视频受限）"
                } else {
                    exoPlayer.setMediaSource(source)
                    exoPlayer.prepare()
                    exoPlayer.play()
                }
                isLoading = false
                // Opening a video marks it watched: the prefetcher is a watch-ahead queue, so it
                // must stop spending disk on things already consumed.
                markOpened(key, video)
            }
            .onFailure { error ->
                // Offline / API failure: fall back to persisted playback metadata. The CDN URLs
                // may be expired, but a complete cache hit means no network request is made.
                val meta = CachedMetaStore.get(key)
                val cachedSource = meta?.let {
                    VodCache.buildMediaSourceFromMeta(it, ServiceLocator.httpClient)
                }
                if (cachedSource != null) {
                    exoPlayer.setMediaSource(cachedSource)
                    exoPlayer.prepare()
                    exoPlayer.play()
                    playingFromCache = true
                    markOpened(key, video)
                } else {
                    errorText = error.message ?: "播放地址获取失败"
                }
                isLoading = false
            }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .background(Color.Black),
        ) {
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        player = exoPlayer
                        useController = true
                        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                        setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                    }
                },
                update = { view -> view.player = exoPlayer },
                modifier = Modifier.fillMaxSize(),
            )

            TextButton(
                onClick = onBack,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(4.dp),
            ) {
                Text("← 返回", color = Color.White)
            }

            if (isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center),
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }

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
                horizontalArrangement = Arrangement.spacedBy(12.dp),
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
                        text = "${formatCount(views)}播放",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                val danmaku = video.stat?.danmaku ?: 0
                if (danmaku > 0) {
                    Text(
                        text = "${formatCount(danmaku)}弹幕",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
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
                text = "接口与播放链路已打通；弹幕、清晰度切换、缓存与评论将在后续里程碑接入。",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 24.dp),
            )
        }
    }
}

/** Records that the video was opened; it does NOT free the cache yet. */
private fun markOpened(videoKey: String, video: FeedItem) {
    WatchHistory.markWatched(
        bvid = videoKey,
        progressMs = 0,
        durationMs = video.durationSeconds * 1000,
    )
}

/**
 * Only called once playback passes 90%: that is what "watched" means for the auto-delete policy.
 * Opening a video for a few seconds must never release its cached copy.
 */
private fun markCompleted(videoKey: String, durationMs: Long) {
    WatchHistory.markWatched(
        bvid = videoKey,
        progressMs = durationMs,
        durationMs = durationMs,
    )
    if (ServiceLocator.settings.deleteAfterWatch) {
        CachedMetaStore.get(videoKey)?.let { VodCache.removeCached(it) }
    }
}
