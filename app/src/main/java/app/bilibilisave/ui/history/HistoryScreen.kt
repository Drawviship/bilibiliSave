package app.bilibilisave.ui.history

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import app.bilibilisave.core.model.FeedItem
import app.bilibilisave.core.model.HistoryItem
import app.bilibilisave.core.model.Owner
import app.bilibilisave.core.model.formatDuration
import app.bilibilisave.core.net.BiliApiException
import app.bilibilisave.di.ServiceLocator
import app.bilibilisave.media.cache.WatchHistory
import app.bilibilisave.media.cache.WatchRecord
import app.bilibilisave.ui.motion.BouncingDots
import app.bilibilisave.ui.motion.LocalMotion
import app.bilibilisave.ui.motion.Motion
import app.bilibilisave.ui.motion.ShimmerBlock
import app.bilibilisave.ui.motion.StaggeredEnter
import app.bilibilisave.ui.motion.pressScale
import coil3.compose.AsyncImage
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Watch history.
 *
 * The account list from `/x/web-interface/history/cursor` is the primary source — that is the
 * same history the Bilibili app shows, including videos watched elsewhere. The local records are
 * the fallback whenever it cannot be loaded (offline, logged out, throttled), and they are the
 * only view that works with no network because each row keeps a snapshot of the card.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(onOpenVideo: (FeedItem) -> Unit = {}) {
    var localRecords by remember { mutableStateOf(WatchHistory.recent()) }
    var remoteItems by remember { mutableStateOf<List<HistoryItem>>(emptyList()) }
    var usingRemote by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var loadingMore by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    // `/x/web-interface/history/cursor` pages by cursor, not by page number.
    var cursorMax by remember { mutableLongStateOf(0L) }
    var cursorViewAt by remember { mutableLongStateOf(0L) }
    var endReached by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        runCatching { ServiceLocator.api.remoteHistory() }
            .onSuccess { data ->
                remoteItems = data.list
                cursorMax = data.cursor?.max ?: 0L
                cursorViewAt = data.cursor?.viewAt ?: 0L
                endReached = data.list.isEmpty()
                usingRemote = data.list.isNotEmpty()
                notice = if (data.list.isEmpty() && localRecords.isNotEmpty()) {
                    "账号历史为空，显示本机记录"
                } else {
                    null
                }
            }
            .onFailure { e ->
                usingRemote = false
                localRecords = WatchHistory.recent()
                notice = when {
                    e is BiliApiException && e.isLoginRequired -> "未登录，显示本机记录"
                    !ServiceLocator.isOnline() -> "离线，显示本机记录"
                    else -> "账号历史暂时取不到，显示本机记录"
                }
            }
        loading = false
    }

    fun loadMore() {
        if (loading || loadingMore || endReached || !usingRemote) return
        scope.launch {
            loadingMore = true
            runCatching { ServiceLocator.api.remoteHistory(cursorMax, cursorViewAt) }
                .onSuccess { data ->
                    val cursor = data.cursor
                    // A null/empty cursor is the server's "no more pages". Leaving `endReached`
                    // false made the list request the same page again; appending it twice also
                    // duplicated LazyColumn keys ("Key was already used" crash).
                    if (data.list.isEmpty() || cursor == null) endReached = true
                    if (data.list.isNotEmpty()) {
                        val known = remoteItems.mapTo(HashSet()) {
                            it.videoKey.ifBlank { it.title }
                        }
                        val fresh = data.list.filter { known.add(it.videoKey.ifBlank { it.title }) }
                        remoteItems = remoteItems + fresh
                        cursor?.max?.let { cursorMax = it }
                        cursor?.viewAt?.let { cursorViewAt = it }
                    }
                    if (notice?.startsWith("翻页失败") == true) notice = null
                }
                .onFailure { e ->
                    // Swallowing this made a failed page look identical to the end of the list:
                    // the spinner disappeared, nothing moved, and the user had no idea whether
                    // to keep scrolling or to retry.
                    notice = if (e is BiliApiException && e.isRiskControlled) {
                        "翻页失败（${e.code} 风控），稍后再试"
                    } else {
                        "翻页失败：${e.message ?: "网络不可用"}"
                    }
                }
            loadingMore = false
        }
    }

    val showEmpty = if (usingRemote) remoteItems.isEmpty() else localRecords.isEmpty()
    val motion = LocalMotion.current

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("历史记录", fontWeight = FontWeight.Bold) },
                actions = {
                    if (!usingRemote && localRecords.isNotEmpty()) {
                        TextButton(onClick = {
                            WatchHistory.clear()
                            localRecords = emptyList()
                        }) {
                            Text("清空", color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onBackground,
                ),
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = innerPadding.calculateTopPadding()),
        ) {
            AnimatedVisibility(
                visible = notice != null,
                enter = expandVertically(motion.tweenSpec(Motion.Standard)) +
                    fadeIn(motion.tweenSpec(Motion.Standard)),
                exit = shrinkVertically(motion.tweenSpec(Motion.Quick)) +
                    fadeOut(motion.tweenSpec(Motion.Quick)),
            ) {
                Text(
                    text = notice.orEmpty(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }

            when {
                loading -> HistorySkeleton(modifier = Modifier.fillMaxSize())

                showEmpty -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = if (usingRemote) {
                            "账号里还没有观看记录"
                        } else {
                            "还没有观看记录。看过的视频会出现在这里，并同步到 B 站账号。"
                        },
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(32.dp),
                    )
                }

                !usingRemote -> LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    itemsIndexed(localRecords, key = { _, record -> record.bvid }) { index, record ->
                        StaggeredEnter(index = index, modifier = Modifier.animateItem()) {
                            HistoryRow(
                                cover = record.cover,
                                title = record.title ?: record.bvid,
                                subtitle = record.upName.orEmpty(),
                                fraction = record.fraction,
                                progressText = buildString {
                                    if (record.progressMs > 0) {
                                        append("看到 ${formatDuration(record.progressMs / 1000)}")
                                        if (record.durationMs > 0) {
                                            append(" / ${formatDuration(record.durationMs / 1000)}")
                                        }
                                        append(" · ")
                                    }
                                    append(formatWhen(record.watchedAt))
                                },
                                onClick = {
                                    onOpenVideo(record.toFeedItem())
                                    localRecords = WatchHistory.recent()
                                },
                            )
                        }
                    }
                }

                else -> {
                    val listState = rememberLazyListState()
                    val shouldLoadMore by remember {
                        derivedStateOf {
                            val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
                            !endReached && last >= remoteItems.lastIndex - 2
                        }
                    }
                    LaunchedEffect(shouldLoadMore) {
                        if (shouldLoadMore) loadMore()
                    }
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    itemsIndexed(
                        remoteItems,
                        key = { _, item -> item.videoKey.ifBlank { item.title } },
                    ) { index, item ->
                        StaggeredEnter(index = index, modifier = Modifier.animateItem()) {
                            HistoryRow(
                                cover = item.coverUrl,
                                title = item.title,
                                subtitle = item.authorName,
                                fraction = item.fraction,
                                progressText = buildString {
                                    when {
                                        item.progress < 0 -> append("已看完")
                                        item.progressSeconds > 0 ->
                                            append("看到 ${formatDuration(item.progressSeconds)}")
                                        else -> append("未开始")
                                    }
                                    if (item.duration > 0) {
                                        append(" / ${formatDuration(item.duration)}")
                                    }
                                    append(" · ")
                                    append(formatWhen(item.viewAt * 1000))
                                },
                                badge = item.unsupportedLabel,
                                // Live rooms and bangumi episodes have no archive aid; see
                                // HistoryItem.playable. Passing null disables the row instead of
                                // opening an unrelated video.
                                onClick = if (item.playable) {
                                    { onOpenVideo(item.toFeedItem()) }
                                } else {
                                    null
                                },
                            )
                        }
                    }

                    if (loadingMore) {
                        item(key = "loading-more") {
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

                    if (endReached && remoteItems.size > 6) {
                        item(key = "end") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "没有更多了",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontSize = 10.sp,
                                )
                            }
                        }
                    }
                }
                }
            }
        }
    }
}

@Composable
private fun HistoryRow(
    cover: String?,
    title: String,
    subtitle: String,
    fraction: Float,
    progressText: String,
    /** Non-null for rows the player cannot open (live room, bangumi, article …). */
    badge: String? = null,
    onClick: (() -> Unit)?,
) {
    val interaction = remember { MutableInteractionSource() }
    val motion = LocalMotion.current
    val animatedFraction by animateFloatAsState(
        targetValue = fraction,
        animationSpec = motion.tweenSpec(420, easing = Motion.Eased),
        label = "historyProgress",
    )
    Row(
        modifier = Modifier
            .pressScale(interaction)
            .clickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
                // A live room or bangumi row has no archive aid; tapping it used to hand its
                // `oid` to the player, which either failed with 稿件不存在 or opened an unrelated
                // video. Those rows are now display-only, so the click target is disabled.
                enabled = onClick != null,
                onClick = { onClick?.invoke() },
            ),
    ) {
        Box(
            modifier = Modifier
                .size(width = 132.dp, height = 76.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            AsyncImage(
                model = cover,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            if (fraction > 0f) {
                LinearProgressIndicator(
                    progress = { animatedFraction },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(2.dp),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant,
                )
            }
        }
        Column(modifier = Modifier.padding(start = 10.dp)) {
            Text(
                text = title,
                color = MaterialTheme.colorScheme.onBackground,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 11.sp,
                modifier = Modifier.padding(top = 2.dp),
            )
            if (badge != null) {
                Text(
                    text = badge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 9.sp,
                    modifier = Modifier
                        .padding(top = 3.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                )
            }
            Text(
                text = progressText,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 10.sp,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

/** Converts a stored record back into the model the player consumes. */
private fun WatchRecord.toFeedItem(): FeedItem = FeedItem(
    id = bvid.removePrefix("av").toLongOrNull() ?: 0L,
    bvid = bvid.takeIf { !it.startsWith("av") },
    cid = cid,
    title = title,
    pic = cover,
    duration = durationMs / 1000,
    owner = upName?.let { Owner(name = it) },
)

private fun HistoryItem.toFeedItem(): FeedItem = FeedItem(
    id = aid,
    bvid = bvid,
    cid = cid,
    title = title,
    pic = cover,
    duration = duration,
    owner = Owner(mid = authorMid, name = authorName),
)

private val timeFormat = SimpleDateFormat("MM-dd HH:mm", Locale.CHINA)

/** Same shape as a real history row, so the list does not jump when the data lands. */
@Composable
private fun HistorySkeleton(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        repeat(6) {
            Row {
                ShimmerBlock(Modifier.size(width = 132.dp, height = 76.dp))
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 10.dp),
                ) {
                    ShimmerBlock(Modifier.fillMaxWidth().height(13.dp))
                    ShimmerBlock(Modifier.fillMaxWidth(0.7f).padding(top = 8.dp).height(13.dp))
                    ShimmerBlock(Modifier.fillMaxWidth(0.45f).padding(top = 8.dp).height(10.dp))
                }
            }
        }
    }
}

private fun formatWhen(watchedAt: Long): String {
    if (watchedAt <= 0) return ""
    val minutes = (System.currentTimeMillis() - watchedAt) / 60_000
    return when {
        minutes < 1 -> "刚刚"
        minutes < 60 -> "${minutes} 分钟前"
        minutes < 60 * 24 -> "${minutes / 60} 小时前"
        else -> timeFormat.format(Date(watchedAt))
    }
}
