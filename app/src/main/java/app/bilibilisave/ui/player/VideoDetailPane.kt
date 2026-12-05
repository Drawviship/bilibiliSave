package app.bilibilisave.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.bilibilisave.core.model.Comment
import app.bilibilisave.core.model.CommentPicture
import app.bilibilisave.core.model.FeedItem
import app.bilibilisave.core.model.VideoDetail
import app.bilibilisave.core.model.formatCount
import app.bilibilisave.core.model.formatDuration
import app.bilibilisave.media.cache.AvatarStore
import app.bilibilisave.ui.components.BiliIcons
import app.bilibilisave.ui.components.VecIcon
import app.bilibilisave.ui.motion.BouncingDots
import app.bilibilisave.ui.motion.LocalMotion
import app.bilibilisave.ui.motion.Motion
import app.bilibilisave.ui.motion.pressScale
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Which pane is showing under the video. */
enum class PlayerTab { INTRO, COMMENTS }

/** Text metrics of the description block; the collapsed box is exactly this many lines tall. */
private val DESCRIPTION_LINE_HEIGHT = 19.sp
private const val COLLAPSED_DESCRIPTION_LINES = 4

/**
 * The tab strip directly under the player — the same shape Bilibili uses: plain labels with an
 * underline for the active one, no Material `TabRow` chrome.
 */
@Composable
fun VideoTabRow(
    selected: PlayerTab,
    commentCount: Int,
    onSelect: (PlayerTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TabLabel(
            text = "简介",
            active = selected == PlayerTab.INTRO,
            onClick = { onSelect(PlayerTab.INTRO) },
        )
        TabLabel(
            text = if (commentCount > 0) "评论 ${formatCount(commentCount.toLong())}" else "评论",
            active = selected == PlayerTab.COMMENTS,
            onClick = { onSelect(PlayerTab.COMMENTS) },
            modifier = Modifier.padding(start = 16.dp),
        )
    }
}

@Composable
private fun TabLabel(
    text: String,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val motion = LocalMotion.current
    val tint by animateColorAsState(
        targetValue = if (active) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = motion.tweenSpec(Motion.Standard, easing = Motion.Eased),
        label = "tabTint",
    )
    // The underline grows out of the label instead of blinking in: the tab row is the only
    // navigation on the player, so the movement is what tells the user which pane is active.
    val underlineWidth by animateDpAsState(
        targetValue = if (active) 18.dp else 0.dp,
        animationSpec = motion.tweenSpec(Motion.Standard, easing = Motion.Decelerate),
        label = "tabUnderlineWidth",
    )
    val underlineAlpha by animateFloatAsState(
        targetValue = if (active) 1f else 0f,
        animationSpec = motion.tweenSpec(Motion.Standard, easing = Motion.Eased),
        label = "tabUnderlineAlpha",
    )
    Column(
        modifier = modifier
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = text,
            color = tint,
            fontSize = 14.sp,
            fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
        )
        Spacer(Modifier.height(4.dp))
        Box(
            modifier = Modifier
                .height(2.dp)
                .width(underlineWidth)
                .clip(RoundedCornerShape(1.dp))
                .background(MaterialTheme.colorScheme.primary.copy(alpha = underlineAlpha)),
        )
    }
}

/** The "简介" pane: title, uploader, stats, description, then the related-video list. */
@Composable
fun IntroPane(
    video: FeedItem,
    detail: VideoDetail?,
    detailLoading: Boolean,
    danmakuCount: Int,
    danmakuFromCache: Boolean,
    playingFromCache: Boolean,
    errorText: String?,
    related: List<FeedItem>,
    relatedLoading: Boolean,
    relatedMessage: String?,
    listState: LazyListState,
    modifier: Modifier = Modifier,
    onOpenSpace: (mid: Long, name: String, face: String?) -> Unit = { _, _, _ -> },
    onOpenVideo: (FeedItem) -> Unit = {},
    onRetryPlayback: () -> Unit = {},
) {
    // A `LazyColumn` instead of the old `Column`: the related list is appended below the
    // description, and with a plain Column everything past the fold was clipped and unreachable.
    // [listState] is owned by the player screen so scrolling this pane can collapse the video
    // stage exactly like the comment pane does on vertical uploads.
    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
    ) {
        item(key = "header") {
            IntroHeader(
                video = video,
                detail = detail,
                detailLoading = detailLoading,
                danmakuCount = danmakuCount,
                danmakuFromCache = danmakuFromCache,
                playingFromCache = playingFromCache,
                errorText = errorText,
                onOpenSpace = onOpenSpace,
                onRetryPlayback = onRetryPlayback,
            )
        }

        item(key = "related-title") {
            Text(
                text = "相关推荐",
                color = MaterialTheme.colorScheme.onBackground,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 20.dp, bottom = 2.dp),
            )
        }

        // One status line rather than a dedicated empty-state block: the heading is already on
        // screen, so loading / offline / no-suggestions differ only in what that line says.
        // `relatedMessage` carries both failure paths — the user reads them the same way: there
        // is nothing to suggest right now.
        if (relatedLoading || relatedMessage != null) {
            item(key = "related-status") {
                Row(
                    modifier = Modifier.padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (relatedLoading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(12.dp),
                            strokeWidth = 1.5.dp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(
                        text = if (relatedLoading) "正在加载相关推荐…" else relatedMessage.orEmpty(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.sp,
                    )
                }
            }
        }

        // The index is part of the key: the endpoint occasionally repeats a video, and a
        // duplicate key would crash the LazyColumn.
        itemsIndexed(related, key = { index, item -> "related_${item.videoKey}_$index" }) { _, item ->
            RelatedVideoRow(video = item, onClick = { onOpenVideo(item) })
        }
    }
}

/** Title / uploader / stats / description — everything above the related list. */
@Composable
private fun IntroHeader(
    video: FeedItem,
    detail: VideoDetail?,
    detailLoading: Boolean,
    danmakuCount: Int,
    danmakuFromCache: Boolean,
    playingFromCache: Boolean,
    errorText: String?,
    onOpenSpace: (mid: Long, name: String, face: String?) -> Unit,
    onRetryPlayback: () -> Unit,
) {
    Column {
        Text(
            text = detail?.title?.takeIf { it.isNotBlank() } ?: video.title.orEmpty(),
            color = MaterialTheme.colorScheme.onBackground,
            fontSize = 15.sp,
            lineHeight = 21.sp,
            fontWeight = FontWeight.Bold,
        )

        Row(
            modifier = Modifier.padding(top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val upName = detail?.owner?.name ?: video.owner?.name.orEmpty()
            val upMid = detail?.owner?.mid?.takeIf { it > 0 } ?: video.owner?.mid ?: 0L
            val upFace = detail?.owner?.face ?: video.owner?.face
            // The uploader's avatar is cached on disk by the prefetcher, so it is still there
            // when the video is played offline.
            val cachedUpAvatar = remember(upMid) {
                if (upMid > 0) AvatarStore.read(upMid) else null
            }
            if (upMid > 0) {
                AsyncImage(
                    model = cachedUpAvatar ?: upFace,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .clickable { onOpenSpace(upMid, upName, upFace) },
                )
                Spacer(Modifier.width(6.dp))
            }
            Text(
                text = upName,
                color = MaterialTheme.colorScheme.primary,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f, fill = false)
                    .then(
                        if (upMid > 0) {
                            Modifier.clickable { onOpenSpace(upMid, upName, upFace) }
                        } else {
                            Modifier
                        },
                    ),
            )
            // 关注 belongs to the author, not to the video's action bar: it is the one action
            // here that changes a *relationship*. It sits right after the name so it reads as
            // "this uploader — follow", the same place every other client puts it.
            if (upMid > 0) {
                Spacer(Modifier.width(8.dp))
                FollowButton(upMid = upMid)
            }
            val publishedAt = detail?.pubdate ?: 0
            if (publishedAt > 0) {
                Text(
                    text = " · ${formatPublishDate(publishedAt)}",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp,
                    maxLines = 1,
                )
            }
        }

        // 点赞 / 投币 / 收藏 / 稍后再看 for *this* video. Appears under the uploader row because
        // the intro pane is where the user looks after deciding the video is worth keeping.
        // 关注 is not in here: it is a relation to the uploader and lives on the row above.
        VideoActionBar(video = video, detail = detail)

        // Stats line: play count first, then danmaku and cache state.
        //
        // 播放量 used to sit on the uploader row, where it competed with the name and the date for
        // one line — and the 弹幕 chip was left alone on this row with nothing beside it. Both are
        // the same kind of fact (how much this video has been watched), so they belong together.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val views = detail?.stat?.view ?: video.stat?.view ?: 0
            if (views > 0) StatChip("${formatCount(views)}播放")
            StatChip(if (danmakuCount > 0) "弹幕 ${formatCount(danmakuCount.toLong())}" else "无弹幕")
            if (playingFromCache) StatChip(if (danmakuFromCache) "离线可看" else "本地缓存")
            if (detailLoading) StatChip("简介加载中…")
        }

        errorText?.let { message ->
            // The message is now a retry affordance, not a dead end: a failed manifest or a
            // dead CDN used to leave the user with a red sentence and no way forward except
            // leaving the screen and opening the video again.
            Row(
                modifier = Modifier
                    .padding(top = 10.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onRetryPlayback)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = message,
                    color = MaterialTheme.colorScheme.error,
                    fontSize = 12.sp,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = "重试",
                    color = MaterialTheme.colorScheme.primary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }

        HorizontalDivider(
            modifier = Modifier.padding(top = 12.dp),
            color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f),
        )

        val description = detail?.desc?.trim().orEmpty()
        val hasDescription = description.isNotEmpty()
        // Collapsed, the description is at most [COLLAPSED_DESCRIPTION_LINES] lines (a hard
        // height was wrong: a 3-line description left an empty line between the ellipsis and the
        // "展开" control, i.e. wasted screen space). Short descriptions simply take less room.
        var descExpanded by remember(detail?.aid) { mutableStateOf(false) }
        var descOverflow by remember(detail?.aid) { mutableStateOf(false) }
        Text(
            text = when {
                hasDescription -> description
                detailLoading -> "正在加载简介…"
                detail == null -> "简介没能加载（可能是离线且没有本地缓存）"
                else -> "这个视频没有简介"
            },
            color = if (hasDescription) {
                MaterialTheme.colorScheme.onBackground
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            fontSize = 13.sp,
            lineHeight = DESCRIPTION_LINE_HEIGHT,
            maxLines = if (descExpanded) Int.MAX_VALUE else COLLAPSED_DESCRIPTION_LINES,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { layout ->
                // Only the collapsed layout can be truncated. Keeping the flag once expanded is
                // what keeps the "收起" control on screen.
                if (!descExpanded) descOverflow = layout.hasVisualOverflow
            },
            modifier = Modifier.padding(top = 12.dp),
        )

        if (hasDescription && (descOverflow || descExpanded)) {
            // Tap target is the whole row, not the two characters: a bare 展开 was a ~20dp hit
            // area right under a large text block.
            Row(
                modifier = Modifier
                    .padding(top = 2.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .clickable { descExpanded = !descExpanded }
                    .padding(horizontal = 2.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (descExpanded) "收起" else "展开",
                    color = MaterialTheme.colorScheme.primary,
                    fontSize = 12.sp,
                )
            }
        }
    }
}

/**
 * One row under 相关推荐: cover with duration, two-line title, uploader and play count.
 *
 * A horizontal row instead of the feed's two-column card: this list is a footnote under the
 * description, and a grid would push the comments tab a full screen further down.
 */
@Composable
private fun RelatedVideoRow(video: FeedItem, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
    ) {
        Box(
            modifier = Modifier
                .width(112.dp)
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(6.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            AsyncImage(
                model = video.cover,
                contentDescription = video.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            val duration = formatDuration(video.durationSeconds)
            if (duration.isNotEmpty()) {
                Text(
                    text = duration,
                    color = Color.White,
                    fontSize = 10.sp,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(4.dp)
                        .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(3.dp))
                        .padding(horizontal = 3.dp, vertical = 1.dp),
                )
            }
        }

        Column(modifier = Modifier.padding(start = 10.dp).weight(1f)) {
            Text(
                text = video.title.orEmpty(),
                color = MaterialTheme.colorScheme.onBackground,
                fontSize = 13.sp,
                lineHeight = 17.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                modifier = Modifier.padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = video.owner?.name.orEmpty(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                val views = video.stat?.view ?: 0
                if (views > 0) {
                    Text(
                        text = " · ${formatCount(views)}播放",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.sp,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/**
 * The "评论" pane.
 *
 * Uses a `LazyColumn` (not the scrolling `Column` the intro pane uses) because a popular video
 * has hundreds of threads and every one of them would otherwise be composed up front.
 */
@Composable
fun CommentPane(
    listState: LazyListState,
    comments: List<Comment>,
    total: Int,
    loading: Boolean,
    loadingMore: Boolean,
    fromCache: Boolean,
    error: String?,
    hasMore: Boolean,
    onLoadMore: () -> Unit,
    onOpenThread: (Comment) -> Unit,
    expandedThread: Long,
    threadReplies: List<Comment>,
    threadLoading: Boolean,
    onToggleLike: (Comment) -> Boolean,
    /** Transient failure sentence ("请先登录", "当前没有网络", …); null when there is nothing to say. */
    notice: String?,
    modifier: Modifier = Modifier,
) {
    if (comments.isEmpty()) {
        Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            when {
                loading -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    BouncingDots(dotSize = 5.dp, spacing = 5.dp)
                    androidx.compose.material3.Text(
                        text = "正在加载评论",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(top = 10.dp),
                    )
                }

                error != null -> Text(
                    text = error,
                    color = MaterialTheme.colorScheme.error,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(24.dp),
                )

                else -> Text(
                    text = "还没有评论",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                )
            }
        }
        return
    }

    // `comments` / `hasMore` / `loadingMore` are plain parameters, so a `remember { derivedStateOf }`
    // would capture the values from the first composition forever: with an empty list on the first
    // frame `lastIndex` is -1, the predicate stays false, and scrolling to the bottom never asks
    // for page 2. Read them through `rememberUpdatedState` so the snapshot-flow below always sees
    // the current values, and drive it off the layout info instead of a derived state.
    val currentComments by rememberUpdatedState(comments)
    val currentHasMore by rememberUpdatedState(hasMore)
    val currentLoadingMore by rememberUpdatedState(loadingMore)
    val currentOnLoadMore by rememberUpdatedState(onLoadMore)

    // Full-screen picture viewer state. It lives in the comment pane — not in the player screen —
    // because the pictures belong to this list, and the dialog must disappear with it when the
    // user swipes over to 简介.
    var viewerPictures by remember { mutableStateOf<List<CommentPicture>>(emptyList()) }
    var viewerIndex by remember { mutableIntStateOf(0) }

    LaunchedEffect(listState) {
        snapshotFlow {
            val info = listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            val total = info.totalItemsCount
            // Near the end of what is currently laid out, and there is a row below to reveal.
            last >= total - 3 && total > 0
        }
            .distinctUntilChanged()
            .collect { atEnd ->
                if (!atEnd) return@collect
                // No-op while a page is already in flight, and once the last page has arrived:
                // `hasMore == false` means there is nothing left to fetch.
                if (!currentHasMore || currentLoadingMore) return@collect
                if (currentComments.isEmpty()) return@collect
                currentOnLoadMore()
            }
    }

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            start = 14.dp,
            end = 14.dp,
            top = 8.dp,
            bottom = 24.dp,
        ),
    ) {
        // Sticky, not a plain item: a failed like must be visible even when the user is deep in a
        // long comment list — it is the answer to a tap they just made, not a line to scroll back to.
        if (notice != null) {
            stickyHeader(key = "like-notice") {
                Text(
                    text = notice,
                    color = Color.White,
                    fontSize = 10.sp,
                    modifier = Modifier
                        .padding(bottom = 6.dp)
                        .clip(RoundedCornerShape(50))
                        .background(MaterialTheme.colorScheme.error.copy(alpha = 0.92f))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }

        if (fromCache) {
            item(key = "cache-notice") {
                Text(
                    text = "评论来自本地缓存（${formatCount(total.toLong())} 条），联网后自动更新",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 10.sp,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }
        }

        items(comments, key = { it.rpid }) { comment ->
            CommentRow(
                comment = comment,
                threadExpanded = expandedThread == comment.rpid,
                threadReplies = if (expandedThread == comment.rpid) threadReplies else emptyList(),
                threadLoading = expandedThread == comment.rpid && threadLoading,
                onOpenThread = { onOpenThread(comment) },
                onToggleLike = onToggleLike,
                onOpenImage = { pictures, index ->
                    viewerPictures = pictures
                    viewerIndex = index
                },
            )
        }

        if (loadingMore) {
            item(key = "loading-more") {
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

        if (!hasMore && comments.size > 8) {
            item(key = "end") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "没有更多评论了",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 10.sp,
                    )
                }
            }
        }
    }

    if (viewerPictures.isNotEmpty()) {
        CommentImageViewer(
            pictures = viewerPictures,
            initialIndex = viewerIndex,
            onDismiss = { viewerPictures = emptyList() },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CommentRow(
    comment: Comment,
    threadExpanded: Boolean,
    threadReplies: List<Comment>,
    threadLoading: Boolean,
    onOpenThread: () -> Unit,
    onToggleLike: (Comment) -> Boolean,
    onOpenImage: (pictures: List<CommentPicture>, index: Int) -> Unit,
) {
    // Avatars are not cached on disk (they are pure decoration and would bloat the comment
    // cache), so offline they simply fail. When that happens the slot is removed entirely
    // instead of leaving an empty grey circle behind.
    var avatarFailed by remember(comment.rpid) { mutableStateOf(false) }
    val motion = LocalMotion.current
    val bringIntoView = remember { BringIntoViewRequester() }
    // Entries without a source URL cannot be shown or saved; dropping them here keeps the
    // thumbnail index and the viewer's page index in sync.
    val pictures = remember(comment.rpid, comment.pictures) {
        comment.pictures.filter { !it.url.isNullOrBlank() }
    }

    // Freeze the thread's content while it is collapsing. The parent clears `threadReplies` as soon
    // as the thread is closed, and the exit animation keeps composing for another ~210ms — without
    // this snapshot the shrink played back the *empty* state, so a perfectly loaded thread flashed
    // "回复未缓存，联网后可加载" on its way out. Updating only while expanded means the last real
    // content is what the collapse animates.
    var shownReplies by remember(comment.rpid) { mutableStateOf(threadReplies) }
    var shownLoading by remember(comment.rpid) { mutableStateOf(threadLoading) }
    SideEffect {
        if (threadExpanded) {
            if (shownReplies !== threadReplies) shownReplies = threadReplies
            if (shownLoading != threadLoading) shownLoading = threadLoading
        }
    }

    // A thread that turns out to have nothing cached should say so *after* the load has failed,
    // not the instant the request comes back empty: offline the request fails fast, and the block
    // used to flip "loading dots" → "not cached" inside the expand animation, which read as a
    // warning flashing on an innocent tap.
    val shownRepliesEmpty = shownReplies.isEmpty()
    var emptySettled by remember(comment.rpid) { mutableStateOf(false) }
    LaunchedEffect(threadExpanded, shownLoading, shownRepliesEmpty) {
        if (threadExpanded && !shownLoading && shownRepliesEmpty) {
            delay(350)
            emptySettled = true
        } else {
            emptySettled = false
        }
    }

    // Opening a thread on a comment that sits near the bottom used to expand it below the fold,
    // so the tap looked like it did nothing. The scroll now happens *after* the expand animation
    // has finished: scrolling while the height is still growing fights the animation and is the
    // main reason the old expand felt unsettled.
    LaunchedEffect(threadExpanded) {
        if (!threadExpanded) return@LaunchedEffect
        delay(if (motion.animated) Motion.Expand.toLong() else 0L)
        runCatching { bringIntoView.bringIntoView() }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .bringIntoViewRequester(bringIntoView)
            .padding(vertical = 8.dp),
    ) {
        if (!avatarFailed) {
            CommentAvatar(
                url = comment.authorAvatar,
                size = 32.dp,
                onFail = { avatarFailed = true },
            )
        }
        Column(modifier = Modifier.padding(start = if (avatarFailed) 0.dp else 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = comment.authorName,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (comment.level > 0) {
                    Text(
                        text = " LV${comment.level}",
                        color = MaterialTheme.colorScheme.primary,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }

            val messageText = comment.message.trim()
            // Older payloads send the literal `[图片]` as the message of a picture-only comment;
            // printing it above the actual picture is pure noise.
            val showMessage =
                messageText.isNotEmpty() && !(pictures.isNotEmpty() && messageText == "[图片]")
            if (showMessage) {
                Text(
                    text = comment.message,
                    color = MaterialTheme.colorScheme.onBackground,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }

            if (pictures.isNotEmpty()) {
                CommentImageStrip(
                    pictures = pictures,
                    compact = false,
                    onOpen = { index -> onOpenImage(pictures, index) },
                )
            }

            Row(
                modifier = Modifier.padding(top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = comment.timeText.ifBlank { formatPublishDate(comment.ctime) },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 10.sp,
                )
                CommentLikeButton(
                    comment = comment,
                    compact = false,
                    onToggle = { onToggleLike(comment) },
                    modifier = Modifier.padding(start = 6.dp),
                )
                if (comment.count > 0) {
                    Text(
                        text = "  ·  ",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 10.sp,
                    )
                    // The same control both opens and closes the thread. Keeping the close action
                    // in the place the user tapped is what they expect; the bar at the bottom of a
                    // long thread is an extra convenience, not a replacement.
                    ThreadToggle(
                        count = comment.count,
                        entryText = comment.threadEntryText,
                        expanded = threadExpanded,
                        onClick = onOpenThread,
                    )
                }
                if (comment.isUpLiked) {
                    // Last on purpose: the tag is decoration, the thread toggle is the control, so
                    // an unusually long line clips the tag rather than an actionable button.
                    UpLikedTag(compact = false, modifier = Modifier.padding(start = 8.dp))
                }
            }

            AnimatedVisibility(
                visible = threadExpanded,
                enter = expandVertically(
                    animationSpec = motion.tweenSpec(Motion.Expand, easing = Motion.Decelerate),
                    expandFrom = Alignment.Top,
                ) + fadeIn(motion.tweenSpec(Motion.Standard, delay = 60, easing = Motion.Eased)),
                exit = shrinkVertically(
                    animationSpec = motion.tweenSpec(Motion.Standard, easing = Motion.Accelerate),
                    shrinkTowards = Alignment.Top,
                ) + fadeOut(motion.tweenSpec(Motion.Quick, easing = Motion.Eased)),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    // Cached replies render immediately; the network refresh (or its failure, which
                    // can take half a minute offline) must not hide what is already on disk.
                    ThreadReplies(
                        replies = shownReplies,
                        loading = shownLoading,
                        emptySettled = emptySettled,
                        onToggleLike = onToggleLike,
                        onOpenImage = onOpenImage,
                    )
                    CollapseThreadBar(onClick = onOpenThread)
                }
            }
        }
    }
}

/** "共 12 条回复 ›" / "收起回复 ⌃" — the tap target for opening and closing a thread. */
@Composable
private fun ThreadToggle(count: Int, entryText: String, expanded: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .defaultMinSize(minHeight = 26.dp)
            .clip(RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = if (expanded) {
                "收起回复"
            } else {
                entryText.ifBlank { "共${count}条回复" }
            },
            color = MaterialTheme.colorScheme.primary,
            fontSize = 10.sp,
        )
        Text(
            text = if (expanded) " ⌃" else " ›",
            color = MaterialTheme.colorScheme.primary,
            fontSize = 11.sp,
        )
    }
}

/** The explicit way back out of an expanded thread. */
@Composable
private fun CollapseThreadBar(onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
            .clip(RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "收起回复",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 10.sp,
        )
        Text(
            text = " ⌃",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 11.sp,
        )
    }
}

/**
 * The replies under a comment.
 *
 * A thin timeline on the left replaces the old per-row grey cards: the thread reads as one nested
 * block instead of a stack of unrelated bubbles, and the dots make it obvious where each reply
 * starts. No per-row entrance animation: the whole block already animates its height and fades in
 * as one, and staggering the rows on top of that made a 20-reply thread look like it was still
 * loading for half a second.
 */
@Composable
private fun ThreadReplies(
    replies: List<Comment>,
    loading: Boolean,
    emptySettled: Boolean,
    onToggleLike: (Comment) -> Boolean,
    onOpenImage: (pictures: List<CommentPicture>, index: Int) -> Unit,
) {
    val motion = LocalMotion.current
    val accentLine = MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)
    Column(modifier = Modifier.padding(top = 2.dp)) {
        if (replies.isEmpty()) {
            // Loading dots and "nothing cached" share one line and cross-fade. Hard-switching
            // between them was the other half of the flash: the dots vanished and a warning text
            // appeared in the same frame.
            Crossfade(
                targetState = loading || !emptySettled,
                animationSpec = motion.tweenSpec(Motion.Standard, easing = Motion.Eased),
                label = "threadEmpty",
                modifier = Modifier.padding(top = 8.dp, start = 2.dp),
            ) { isLoading ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (isLoading) {
                        BouncingDots(dotSize = 3.dp, spacing = 3.dp)
                        Text(
                            text = "正在加载回复",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 10.sp,
                            modifier = Modifier.padding(start = 8.dp),
                        )
                    } else {
                        // Saying nothing here reads as a broken button: the thread simply was not
                        // part of what the prefetcher managed to cache.
                        Text(
                            text = "暂无已缓存的回复，联网后会补齐",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 10.sp,
                        )
                    }
                }
            }
        } else {
            replies.forEach { reply ->
                ThreadReplyRow(
                    reply = reply,
                    lineColor = accentLine,
                    onToggleLike = onToggleLike,
                    onOpenImage = onOpenImage,
                )
            }

            if (loading) {
                Row(
                    modifier = Modifier.padding(top = 8.dp, start = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BouncingDots(dotSize = 3.dp, spacing = 3.dp)
                    Text(
                        text = "加载更多回复",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 10.sp,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ThreadReplyRow(
    reply: Comment,
    lineColor: Color,
    onToggleLike: (Comment) -> Boolean,
    onOpenImage: (pictures: List<CommentPicture>, index: Int) -> Unit,
) {
    var avatarFailed by remember(reply.rpid) { mutableStateOf(false) }
    val pictures = remember(reply.rpid, reply.pictures) {
        reply.pictures.filter { !it.url.isNullOrBlank() }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
            // One segment of the thread timeline per reply: line + start dot, drawn behind the
            // content so the rows line up without wrapping them in another Row/Box.
            .drawBehind {
                val x = 1.dp.toPx()
                val stroke = 1.5.dp.toPx()
                drawLine(
                    color = lineColor,
                    start = Offset(x, 0f),
                    end = Offset(x, size.height),
                    strokeWidth = stroke,
                )
                drawCircle(
                    color = lineColor,
                    radius = 2.5.dp.toPx(),
                    center = Offset(x, 12.dp.toPx()),
                )
            }
            .padding(start = 12.dp),
    ) {
        if (!avatarFailed) {
            CommentAvatar(
                url = reply.authorAvatar,
                size = 20.dp,
                onFail = { avatarFailed = true },
            )
        }
        Column(modifier = Modifier.padding(start = if (avatarFailed) 0.dp else 8.dp)) {
            Text(
                text = reply.authorName,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 10.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val messageText = reply.message.trim()
            val showMessage =
                messageText.isNotEmpty() && !(pictures.isNotEmpty() && messageText == "[图片]")
            if (showMessage) {
                Text(
                    text = reply.message,
                    color = MaterialTheme.colorScheme.onBackground,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            if (pictures.isNotEmpty()) {
                CommentImageStrip(
                    pictures = pictures,
                    compact = true,
                    onOpen = { index -> onOpenImage(pictures, index) },
                )
            }
            Row(
                modifier = Modifier.padding(top = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = reply.timeText.ifBlank { formatPublishDate(reply.ctime) },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 9.sp,
                )
                CommentLikeButton(
                    comment = reply,
                    compact = true,
                    onToggle = { onToggleLike(reply) },
                    modifier = Modifier.padding(start = 4.dp),
                )
                if (reply.isUpLiked) {
                    UpLikedTag(compact = true, modifier = Modifier.padding(start = 6.dp))
                }
            }
        }
    }
}

/**
 * "UP主觉得很赞" — the uploader's own approval of a comment, as a chip.
 *
 * It used to be a bare sentence after the nickname, which read as part of who wrote the comment and
 * competed with the level badge for that line. A chip next to the like count says what it is: a
 * badge about *this* comment, granted by the uploader (`up_action.like` from the server, and only
 * true for the comments they actually liked).
 */
@Composable
private fun UpLikedTag(compact: Boolean, modifier: Modifier = Modifier) {
    val accent = MaterialTheme.colorScheme.primary
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(accent.copy(alpha = 0.12f))
            .padding(horizontal = if (compact) 4.dp else 6.dp, vertical = 1.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        VecIcon(
            pathData = BiliIcons.LIKE,
            tint = accent,
            size = if (compact) 8.dp else 9.dp,
            viewBox = BiliIcons.LIKE_VIEWBOX,
        )
        Spacer(Modifier.width(2.dp))
        Text(
            text = "UP主觉得很赞",
            color = accent,
            fontSize = 9.sp,
            maxLines = 1,
        )
    }
}

/**
 * 点赞 control for one comment: the thumb plus its count, tinted and popped while liked.
 *
 * The *state* is [Comment.isLiked] / [Comment.like] from the parent list, not a `remember` here: a
 * comment row is a `LazyColumn` item, so local state is forgotten the moment the row scrolls out of
 * view — the exact trap that once made video 点赞 impossible to cancel. What is local is the
 * celebration only: [LikeBurst] is a one-shot animation that must not replay on recomposition, so
 * it is driven by a token that only a tap increments.
 */
@Composable
private fun CommentLikeButton(
    comment: Comment,
    compact: Boolean,
    onToggle: () -> Boolean,
    modifier: Modifier = Modifier,
) {
    val motion = LocalMotion.current
    val liked = comment.isLiked
    val interaction = remember { MutableInteractionSource() }
    var burstToken by remember(comment.rpid) { mutableIntStateOf(0) }
    val pop by animateFloatAsState(
        targetValue = if (liked) 1f else 0f,
        animationSpec = when {
            !motion.animated -> snap()
            // Overshoot only on the way in; unliking settles without bouncing, because a rebound
            // there reads as a glitch rather than as a reward.
            liked -> spring(dampingRatio = 0.42f, stiffness = Spring.StiffnessMedium)
            else -> motion.tweenSpec(Motion.Quick, easing = Motion.Accelerate)
        },
        label = "commentLikePop",
    )
    val iconSize = if (compact) 13.dp else 15.dp
    val tint = if (liked) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f)
    }
    Row(
        modifier = modifier
            .pressScale(interaction, pressedScale = 0.9f)
            .clip(RoundedCornerShape(50))
            .clickable(
                interactionSource = interaction,
                // No ripple: the thumb pops instead, and a ripple inside a 26dp box leaves a
                // grey smudge behind the glyph.
                indication = null,
            ) {
                // Only celebrate an accepted tap: a rejected one (logged out, offline) shows the
                // parent's notice instead, and a burst there would be a lie.
                if (onToggle() && !liked) burstToken++
            }
            .padding(horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            // 1.7× the icon: the burst particles need a little room outside the glyph, and drawing
            // them outside the layout bounds would run over the timestamp next to it.
            modifier = Modifier.size(iconSize * 1.7f),
            contentAlignment = Alignment.Center,
        ) {
            VecIcon(
                pathData = BiliIcons.LIKE,
                tint = tint,
                size = iconSize,
                viewBox = BiliIcons.LIKE_VIEWBOX,
                modifier = Modifier.graphicsLayer {
                    val scale = 1f + 0.45f * pop
                    scaleX = scale
                    scaleY = scale
                },
            )
            LikeBurst(
                token = burstToken,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.matchParentSize(),
            )
        }
        Text(
            // "赞" when nobody has liked it yet, so the control still reads as an action and not as
            // a broken counter at 0.
            text = if (comment.like > 0) formatCount(comment.like.toLong()) else "赞",
            color = tint,
            fontSize = if (compact) 9.sp else 10.sp,
            maxLines = 1,
        )
    }
}

/**
 * The like celebration: a ring plus six particles thrown outwards over ~[Motion.Expand].
 *
 * The progress is read *inside* the draw lambda, so each frame re-rasterises this small layer
 * instead of recomposing the comment row. [token] is bumped by a tap only — never by the state
 * merely becoming liked — otherwise refreshing the list from the server would replay it.
 */
@Composable
private fun LikeBurst(token: Int, color: Color, modifier: Modifier = Modifier) {
    val motion = LocalMotion.current
    val progress = remember { Animatable(1f) }
    LaunchedEffect(token) {
        if (token == 0 || !motion.animated) return@LaunchedEffect
        progress.snapTo(0f)
        progress.animateTo(1f, motion.tweenSpec(Motion.Expand, easing = Motion.Decelerate))
    }
    Canvas(modifier = modifier) {
        val fraction = progress.value
        if (fraction >= 1f) return@Canvas
        val fade = (1f - fraction).coerceIn(0f, 1f)
        val middle = center
        val reach = size.minDimension * 0.46f * fraction
        drawCircle(
            color = color.copy(alpha = 0.45f * fade),
            radius = size.minDimension * 0.2f + reach * 0.55f,
            style = Stroke(width = 1.dp.toPx()),
        )
        for (i in 0 until 6) {
            val angle = (i * 60.0 + 12.0) * PI / 180.0
            drawCircle(
                color = color.copy(alpha = 0.9f * fade),
                radius = 1.3.dp.toPx() * (1f - fraction * 0.5f),
                center = Offset(
                    x = middle.x + cos(angle).toFloat() * reach,
                    y = middle.y + sin(angle).toFloat() * reach,
                ),
            )
        }
    }
}

/**
 * Comment avatar.
 *
 * Disk caching is disabled on purpose: avatars are pure decoration and caching them would dwarf
 * the comment text itself. [onFail] lets the caller drop the slot, so an offline thread does not
 * render a column of empty grey circles.
 */
@Composable
private fun CommentAvatar(url: String?, size: Dp, onFail: () -> Unit) {
    if (url.isNullOrBlank()) {
        androidx.compose.runtime.LaunchedEffect(Unit) { onFail() }
        return
    }
    val context = LocalContext.current
    AsyncImage(
        model = ImageRequest.Builder(context)
            .data(url)
            .diskCachePolicy(CachePolicy.DISABLED)
            .build(),
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceVariant),
        onError = { onFail() },
    )
}

@Composable
fun StatChip(text: String) {    Text(
        text = text,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontSize = 10.sp,
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
            .padding(horizontal = 6.dp, vertical = 3.dp),
    )
}

private val dateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA)

private fun formatPublishDate(unixSeconds: Long): String {
    if (unixSeconds <= 0) return ""
    return dateFormat.format(Date(unixSeconds * 1000))
}
