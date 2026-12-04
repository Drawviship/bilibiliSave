package app.bilibilisave.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.bilibilisave.core.model.Comment
import app.bilibilisave.core.model.FeedItem
import app.bilibilisave.core.model.VideoDetail
import app.bilibilisave.core.model.formatCount
import app.bilibilisave.media.cache.AvatarStore
import app.bilibilisave.ui.motion.BouncingDots
import app.bilibilisave.ui.motion.LocalMotion
import app.bilibilisave.ui.motion.Motion
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Which pane is showing under the video. */
enum class PlayerTab { INTRO, COMMENTS }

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

/** The "简介" pane: title, uploader, stats and the description text. */
@Composable
fun IntroPane(
    video: FeedItem,
    detail: VideoDetail?,
    detailLoading: Boolean,
    danmakuCount: Int,
    danmakuFromCache: Boolean,
    playingFromCache: Boolean,
    errorText: String?,
    modifier: Modifier = Modifier,
    onOpenSpace: (mid: Long, name: String, face: String?) -> Unit = { _, _, _ -> },
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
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
                modifier = if (upMid > 0) {
                    Modifier.clickable { onOpenSpace(upMid, upName, upFace) }
                } else {
                    Modifier
                },
            )
            val views = detail?.stat?.view ?: video.stat?.view ?: 0
            if (views > 0) {
                Text(
                    text = " · ${formatCount(views)}播放",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp,
                )
            }
            val publishedAt = detail?.pubdate ?: 0
            if (publishedAt > 0) {
                Text(
                    text = " · ${formatPublishDate(publishedAt)}",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp,
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            StatChip(if (danmakuCount > 0) "弹幕 ${formatCount(danmakuCount.toLong())}" else "无弹幕")
            if (playingFromCache) StatChip(if (danmakuFromCache) "离线可看" else "本地缓存")
            if (detailLoading) StatChip("简介加载中…")
        }

        errorText?.let { message ->
            Text(
                text = message,
                color = MaterialTheme.colorScheme.error,
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 10.dp),
            )
        }

        HorizontalDivider(
            modifier = Modifier.padding(top = 12.dp),
            color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f),
        )

        val description = detail?.desc?.trim().orEmpty()
        Text(
            text = when {
                description.isNotEmpty() -> description
                detailLoading -> "正在加载简介…"
                detail == null -> "简介没能加载（可能是离线且没有本地缓存）"
                else -> "这个视频没有简介"
            },
            color = if (description.isEmpty()) {
                MaterialTheme.colorScheme.onSurfaceVariant
            } else {
                MaterialTheme.colorScheme.onBackground
            },
            fontSize = 13.sp,
            lineHeight = 19.sp,
            modifier = Modifier.padding(top = 12.dp),
        )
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

    val shouldLoadMore by remember {
        derivedStateOf {
            val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            hasMore && last >= comments.lastIndex - 2
        }
    }
    androidx.compose.runtime.LaunchedEffect(shouldLoadMore) {
        if (shouldLoadMore) onLoadMore()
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
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CommentRow(
    comment: Comment,
    threadExpanded: Boolean,
    threadReplies: List<Comment>,
    threadLoading: Boolean,
    onOpenThread: () -> Unit,
) {
    // Avatars are not cached on disk (they are pure decoration and would bloat the comment
    // cache), so offline they simply fail. When that happens the slot is removed entirely
    // instead of leaving an empty grey circle behind.
    var avatarFailed by remember(comment.rpid) { mutableStateOf(false) }
    val motion = LocalMotion.current
    val bringIntoView = remember { BringIntoViewRequester() }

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
                if (comment.isUpLiked) {
                    Text(
                        text = "  UP主觉得很赞",
                        color = MaterialTheme.colorScheme.primary,
                        fontSize = 9.sp,
                    )
                }
            }

            Text(
                text = comment.message,
                color = MaterialTheme.colorScheme.onBackground,
                fontSize = 13.sp,
                lineHeight = 19.sp,
                modifier = Modifier.padding(top = 4.dp),
            )

            Row(
                modifier = Modifier.padding(top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = comment.timeText.ifBlank { formatPublishDate(comment.ctime) },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 10.sp,
                )
                if (comment.like > 0) {
                    Text(
                        text = "  ·  赞 ${formatCount(comment.like.toLong())}",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 10.sp,
                    )
                }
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
private fun ThreadReplies(replies: List<Comment>, loading: Boolean, emptySettled: Boolean) {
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
                ThreadReplyRow(reply = reply, lineColor = accentLine)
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
private fun ThreadReplyRow(reply: Comment, lineColor: Color) {
    var avatarFailed by remember(reply.rpid) { mutableStateOf(false) }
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
            Text(
                text = reply.message,
                color = MaterialTheme.colorScheme.onBackground,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                modifier = Modifier.padding(top = 2.dp),
            )
            Text(
                text = reply.timeText.ifBlank { formatPublishDate(reply.ctime) },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 9.sp,
                modifier = Modifier.padding(top = 2.dp),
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
