package app.bilibilisave.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import coil3.compose.AsyncImage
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
    Column(
        modifier = modifier
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = text,
            color = if (active) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            fontSize = 14.sp,
            fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
        )
        Spacer(Modifier.height(4.dp))
        Box(
            modifier = Modifier
                .height(2.dp)
                .width(18.dp)
                .clip(RoundedCornerShape(1.dp))
                .background(if (active) MaterialTheme.colorScheme.primary else Color.Transparent),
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
                loading -> CircularProgressIndicator(
                    modifier = Modifier.size(24.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary,
                )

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
    Row(modifier = Modifier.padding(vertical = 8.dp)) {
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
                        text = if (threadExpanded) {
                            "  ·  收起回复"
                        } else {
                            "  ·  ${comment.threadEntryText.ifBlank { "共${comment.count}条回复" }}"
                        },
                        color = MaterialTheme.colorScheme.primary,
                        fontSize = 10.sp,
                        modifier = Modifier.clickable(onClick = onOpenThread),
                    )
                }
            }

            if (threadExpanded) {
                // Cached replies render immediately; the network refresh (or its failure, which can
                // take half a minute offline) must not hide what is already on disk.
                threadReplies.forEach { reply ->
                    ThreadReplyRow(reply)
                }
                if (threadLoading && threadReplies.isEmpty()) {
                    Text(
                        text = "加载回复中…",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 10.sp,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                } else if (!threadLoading && threadReplies.isEmpty()) {
                    // Saying nothing here reads as a broken button: the thread simply was not
                    // part of what the prefetcher managed to cache.
                    Text(
                        text = "回复未缓存，联网后可加载",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 10.sp,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ThreadReplyRow(reply: Comment) {
    var avatarFailed by remember(reply.rpid) { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
            .background(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.28f),
                shape = RoundedCornerShape(6.dp),
            )
            .padding(8.dp),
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
