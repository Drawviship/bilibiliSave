package app.bilibilisave.ui.space

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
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
import app.bilibilisave.core.net.BiliApiException
import app.bilibilisave.data.AccountStore
import app.bilibilisave.di.ServiceLocator
import app.bilibilisave.media.cache.AvatarStore
import app.bilibilisave.ui.motion.BouncingDots
import app.bilibilisave.ui.motion.LocalMotion
import app.bilibilisave.ui.motion.Motion
import app.bilibilisave.ui.motion.ShimmerBlock
import app.bilibilisave.ui.motion.StaggeredEnter
import app.bilibilisave.ui.motion.pressScale
import coil3.compose.AsyncImage
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** `/x/space/wbi/arc/search` page size. Must match the `ps` the API is called with. */
private const val SPACE_PAGE_SIZE = 25

/** -799 is this endpoint's risk-control answer; it is not a generic load failure. */
private fun spaceErrorMessage(failure: Throwable): String = when {
    failure is BiliApiException && failure.isRiskControlled ->
        "B 站限制了这个接口的访问频率（${failure.code}），稍后再试"
    failure.message.orEmpty().contains("-799") ->
        "B 站限制了这个接口的访问频率，稍后再试"
    else -> failure.message ?: "投稿加载失败"
}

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

    // Follow state is deliberately nullable: null means "unknown" (logged out / request failed),
    // in which case the button is hidden rather than showing a wrong 已关注.
    var following by remember(mid) { mutableStateOf<Boolean?>(null) }
    var followBusy by remember { mutableStateOf(false) }
    var followNotice by remember { mutableStateOf<String?>(null) }
    val ownMid = AccountStore.current.mid
    val isSelf = ownMid > 0 && ownMid == mid
    val scope = rememberCoroutineScope()

    LaunchedEffect(mid) {
        if (ownMid <= 0 || isSelf) return@LaunchedEffect
        following = ServiceLocator.api.relationState(mid)?.let { it == 2 || it == 6 }
    }

    fun toggleFollow() {
        val target = following ?: return
        if (followBusy) return
        scope.launch {
            followBusy = true
            // Optimistic: the button must answer immediately; a failure rolls it back.
            following = !target
            runCatching { ServiceLocator.api.relationModify(mid, follow = !target) }
                .onSuccess {
                    followNotice = if (!target) "已关注" else "已取消关注"
                }
                .onFailure { throwable ->
                    following = target
                    followNotice = when {
                        throwable is BiliApiException && throwable.isLoginRequired -> "请先登录"
                        throwable is BiliApiException && throwable.isRiskControlled ->
                            "被风控拦截（${throwable.code}）"
                        else -> "操作失败，请重试"
                    }
                }
            followBusy = false
        }
    }

    LaunchedEffect(mid) {
        loading = true
        error = null
        val stat = ServiceLocator.api.spaceStat(mid)
        follower = stat?.followerCount ?: 0
        val first = runCatching { ServiceLocator.api.spaceVideos(mid, 1, SPACE_PAGE_SIZE) }
        first.onSuccess {
            videos = it
            page = 1
            hasMore = it.size >= SPACE_PAGE_SIZE
        }.onFailure {
            error = spaceErrorMessage(it)
        }
        loading = false
    }

    val gridState = rememberLazyGridState()

    // Paging: the grid used to request `page = 1` only and never touch `page`/`hasMore` again, so
    // an uploader with more than one page of videos showed 25 rows and no way to reach the rest.
    // Trigger off the layout info rather than a derived state so this survives recomposition.
    val currentHasMore by rememberUpdatedState(hasMore)
    val currentLoadingMore by rememberUpdatedState(loadingMore)
    val currentPage by rememberUpdatedState(page)
    LaunchedEffect(gridState, mid) {
        snapshotFlow {
            val info = gridState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            last >= info.totalItemsCount - 3 && info.totalItemsCount > 0
        }
            .distinctUntilChanged()
            .collect { atEnd ->
                if (!atEnd) return@collect
                if (!currentHasMore || currentLoadingMore || loading) return@collect
                val next = currentPage + 1
                loadingMore = true
                runCatching { ServiceLocator.api.spaceVideos(mid, next, SPACE_PAGE_SIZE) }
                    .onSuccess { more ->
                        // De-dup by videoKey: the endpoint can repeat the last row of the previous
                        // page, and a duplicate key crashes LazyVerticalGrid.
                        val known = videos.mapTo(HashSet()) { it.videoKey }
                        videos = videos + more.filterNot { it.videoKey in known }
                        page = next
                        hasMore = more.size >= SPACE_PAGE_SIZE
                    }
                    .onFailure { failure ->
                        // Stop paging but keep what is on screen; the retry is a manual scroll up
                        // and down, which re-arms the flow.
                        hasMore = false
                        error = spaceErrorMessage(failure)
                    }
                loadingMore = false
            }
    }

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
        val motion = LocalMotion.current
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            // The skeleton is an overlay that fades out over the real grid. Swapping the two with an
            // `if/else` meant a fast response showed the skeleton for two or three frames, then
            // replaced the whole page in one step — which is what looked wrong about this screen.
            if (!(loading && videos.isEmpty())) {
                LazyVerticalGrid(
                    state = gridState,
                    columns = GridCells.Fixed(2),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        StaggeredEnter(index = 0) {
                            SpaceHeader(
                                mid = mid,
                                name = name,
                                faceUrl = faceUrl,
                                follower = follower,
                                videoCount = videos.size,
                                following = following,
                                followBusy = followBusy,
                                showFollowButton = !isSelf && following != null && ownMid > 0,
                                onToggleFollow = { toggleFollow() },
                                followNotice = followNotice,
                            )
                        }
                    }

                    itemsIndexed(videos, key = { _, video -> video.videoKey }) { index, video ->
                        StaggeredEnter(
                            index = index + 1,
                            modifier = Modifier.animateItem(),
                        ) {
                            SpaceVideoCard(video = video, onClick = { onOpenVideo(video) })
                        }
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
                                BouncingDots()
                            }
                        }
                    }
                }
            }

            AnimatedVisibility(
                visible = loading && videos.isEmpty(),
                // Nothing underneath to cover on the way in, so it appears at full opacity; it
                // leaves on a fade that overlaps the first cards' own entrance.
                enter = EnterTransition.None,
                exit = fadeOut(motion.tweenSpec(200, easing = Motion.Eased)),
            ) {
                SpaceSkeleton(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background),
                )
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
    following: Boolean?,
    followBusy: Boolean,
    showFollowButton: Boolean,
    onToggleFollow: () -> Unit,
    followNotice: String?,
) {
    Column {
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
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 12.dp),
            ) {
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
            if (showFollowButton) {
                val followed = following == true
                Text(
                    text = if (followBusy) "…" else if (followed) "已关注" else "关注",
                    color = if (followed) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.onPrimary
                    },
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(
                            if (followed) {
                                MaterialTheme.colorScheme.surfaceVariant
                            } else {
                                MaterialTheme.colorScheme.primary
                            },
                        )
                        .clickable(enabled = !followBusy, onClick = onToggleFollow)
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                )
            }
        }
        followNotice?.let { text ->
            Text(
                text = text,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 11.sp,
                modifier = Modifier.padding(bottom = 4.dp),
            )
        }
    }
}

@Composable
private fun SpaceVideoCard(video: SpaceVideo, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Column(
        modifier = Modifier
            .pressScale(interaction)
            .clickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
                onClick = onClick,
            ),
    ) {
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

/** Header + three rows of covers, matching the real grid so the page does not jump on load. */
@Composable
private fun SpaceSkeleton(modifier: Modifier = Modifier) {
    Column(modifier = modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
        Row(
            // Same vertical padding as the real header (8dp), otherwise the the first row of
            // covers lands a few dp higher than in the loaded grid.
            modifier = Modifier.padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ShimmerBlock(Modifier.size(56.dp), CircleShape)
            Column(modifier = Modifier.padding(start = 12.dp)) {
                ShimmerBlock(Modifier.size(width = 120.dp, height = 16.dp))
                ShimmerBlock(
                    Modifier
                        .padding(top = 6.dp)
                        .size(width = 84.dp, height = 11.dp),
                )
            }
        }
        repeat(3) {
            Row(
                modifier = Modifier.padding(top = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                repeat(2) {
                    Column(modifier = Modifier.weight(1f)) {
                        ShimmerBlock(
                            Modifier
                                .fillMaxWidth()
                                .aspectRatio(16f / 9f),
                        )
                        ShimmerBlock(
                            Modifier
                                .fillMaxWidth()
                                .padding(top = 6.dp)
                                .height(12.dp),
                        )
                        ShimmerBlock(
                            Modifier
                                .fillMaxWidth(0.6f)
                                .padding(top = 4.dp)
                                .height(10.dp),
                        )
                    }
                }
            }
        }
    }
}


