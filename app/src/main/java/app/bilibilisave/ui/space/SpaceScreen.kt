package app.bilibilisave.ui.space

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.bilibilisave.core.model.Owner
import app.bilibilisave.core.model.SpaceVideo
import app.bilibilisave.core.model.formatCount
import app.bilibilisave.di.ServiceLocator
import app.bilibilisave.media.cache.AvatarStore
import coil3.compose.AsyncImage

/**
 * An uploader's space: avatar, follower count and their video grid.
 *
 * The list endpoint is behind Bilibili's risk control (`-799` on a bare request), so a failure is
 * surfaced as a plain message rather than an empty page — the cached avatar and name still show.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpaceScreen(
    mid: Long,
    name: String,
    faceUrl: String?,
    onBack: () -> Unit,
    onOpenVideo: (SpaceVideo) -> Unit,
) {
    // Without this the system back button falls through to the Activity and exits the app.
    BackHandler(onBack = onBack)

    var videos by remember { mutableStateOf<List<SpaceVideo>>(emptyList()) }
    var follower by remember { mutableStateOf(0L) }
    var loading by remember { mutableStateOf(true) }
    var loadingMore by remember { mutableStateOf(false) }
    var page by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    var hasMore by remember { mutableStateOf(true) }

    LaunchedEffect(mid) {
        loading = true
        error = null
        val stat = ServiceLocator.api.spaceStat(mid)
        follower = stat?.followerCount ?: 0
        val first = runCatching { ServiceLocator.api.spaceVideos(mid, 1) }
        first.onSuccess {
            videos = it
            page = 1
            hasMore = it.size >= 20
        }.onFailure {
            error = if (it.message.orEmpty().contains("-799")) {
                "B 站限制了这个接口的访问频率，稍后再试"
            } else {
                it.message ?: "投稿加载失败"
            }
        }
        loading = false
    }


    val gridState = rememberLazyGridState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = name.ifBlank { "个人空间" },
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Text("←", fontSize = 20.sp, color = MaterialTheme.colorScheme.onBackground)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onBackground,
                ),
            )
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            if (loading && videos.isEmpty()) {
                CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center),
                    color = MaterialTheme.colorScheme.primary,
                )
            } else {
                LazyVerticalGrid(
                    state = gridState,
                    columns = GridCells.Fixed(2),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        SpaceHeader(
                            mid = mid,
                            name = name,
                            faceUrl = faceUrl,
                            follower = follower,
                            videoCount = videos.size,
                        )
                    }

                    items(videos, key = { it.videoKey }) { video ->
                        SpaceVideoCard(video = video, onClick = { onOpenVideo(video) })
                    }

                    if (error != null) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Text(
                                text = error ?: "",
                                color = MaterialTheme.colorScheme.error,
                                fontSize = 12.sp,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                            )
                        }
                    }

                    if (videos.isEmpty() && error == null && !loading) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Text(
                                text = "这个 UP 主还没有投稿",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 12.sp,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                            )
                        }
                    }

                    if (loadingMore) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SpaceHeader(
    mid: Long,
    name: String,
    faceUrl: String?,
    follower: Long,
    videoCount: Int,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val cachedAvatar = remember(mid) { AvatarStore.read(mid) }
        AsyncImage(
            model = cachedAvatar ?: faceUrl,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(56.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceVariant),
        )
        Column(modifier = Modifier.padding(start = 12.dp)) {
            Text(
                text = name.ifBlank { "UP 主" },
                color = MaterialTheme.colorScheme.onBackground,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(modifier = Modifier.padding(top = 4.dp)) {
                if (follower > 0) {
                    Text(
                        text = "${formatCount(follower)}粉丝",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.sp,
                    )
                }
                if (videoCount > 0) {
                    Text(
                        text = " · 已加载 $videoCount 个投稿",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.sp,
                    )
                }
            }
        }
    }
}

@Composable
private fun SpaceVideoCard(video: SpaceVideo, onClick: () -> Unit) {
    Column(modifier = Modifier.clickable(onClick = onClick)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            AsyncImage(
                model = video.cover,
                contentDescription = video.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            if (video.length.isNotBlank()) {
                Text(
                    text = video.length,
                    color = androidx.compose.ui.graphics.Color.White,
                    fontSize = 11.sp,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(6.dp)
                        .background(
                            androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.6f),
                            RoundedCornerShape(4.dp),
                        )
                        .padding(horizontal = 4.dp, vertical = 1.dp),
                )
            }
        }
        Text(
            text = video.title,
            color = MaterialTheme.colorScheme.onBackground,
            fontSize = 13.sp,
            lineHeight = 17.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp),
        )
        if (video.play > 0) {
            Text(
                text = "${formatCount(video.play)}播放",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 11.sp,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

/** Converts a space entry into the feed model so the player can open it unchanged. */
fun SpaceVideo.toFeedItem(): app.bilibilisave.core.model.FeedItem =
    app.bilibilisave.core.model.FeedItem(
        id = aid,
        bvid = bvid.takeIf { it.isNotBlank() },
        title = title,
        pic = pic,
        duration = parseClock(length),
        owner = Owner(mid = 0, name = null),
    )

private fun parseClock(text: String): Long {
    val parts = text.split(':')
    return when (parts.size) {
        2 -> (parts[0].toLongOrNull() ?: 0) * 60 + (parts[1].toLongOrNull() ?: 0)
        3 -> (parts[0].toLongOrNull() ?: 0) * 3600 +
            (parts[1].toLongOrNull() ?: 0) * 60 +
            (parts[2].toLongOrNull() ?: 0)
        else -> 0
    }
}


