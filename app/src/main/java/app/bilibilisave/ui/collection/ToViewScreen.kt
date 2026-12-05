package app.bilibilisave.ui.collection

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.bilibilisave.core.model.FeedItem
import app.bilibilisave.core.model.ToViewItem
import app.bilibilisave.core.net.BiliApiException
import app.bilibilisave.core.net.BiliJson
import app.bilibilisave.data.AccountStore
import app.bilibilisave.di.ServiceLocator
import app.bilibilisave.media.cache.CollectionSnapshot
import app.bilibilisave.ui.components.ListPlaceholder
import app.bilibilisave.ui.components.StatusPill
import app.bilibilisave.ui.components.VideoRowCard
import app.bilibilisave.ui.motion.BouncingDots
import app.bilibilisave.ui.motion.StaggeredEnter
import kotlinx.coroutines.launch

/**
 * 稍后再看 — the user's own "watch this next" queue.
 *
 * Unlike favorites this list is short-lived (Bilibili caps it around 100 entries) and carries the
 * resume position, so each row shows the watched fraction and 已看完 state. It is also the second
 * prefetch source: with the setting on, these entries are what gets downloaded for the commute.
 */
@Composable
fun ToViewScreen(
    onBack: () -> Unit,
    onOpenVideo: (FeedItem) -> Unit,
    onOpenLogin: () -> Unit,
) {
    BackHandler(onBack = onBack)

    val account by AccountStore.account.collectAsState()
    val loggedIn = account.mid > 0

    var items by remember { mutableStateOf<List<ToViewItem>>(emptyList()) }
    var count by remember { mutableIntStateOf(0) }
    var page by remember { mutableIntStateOf(1) }
    var hasMore by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var loadingMore by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var fromSnapshot by remember { mutableStateOf(false) }
    var retryTick by remember { mutableIntStateOf(0) }
    var removing by remember { mutableStateOf<Long?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }

    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    fun describe(throwable: Throwable): String = when {
        throwable is BiliApiException && throwable.isLoginRequired -> "未登录，请先扫码登录"
        throwable is BiliApiException && throwable.isRiskControlled ->
            "被风控拦截（${throwable.code}）"
        !ServiceLocator.isOnline() -> "离线"
        else -> "加载失败"
    }

    LaunchedEffect(loggedIn, retryTick) {
        if (!loggedIn) return@LaunchedEffect
        loading = true
        error = null
        page = 1
        hasMore = false
        runCatching { ServiceLocator.api.toView(page = 1) }
            .onSuccess { result ->
                items = result.items
                count = result.count
                page = result.page
                hasMore = result.hasMore
                fromSnapshot = false
                runCatching { CollectionSnapshot.put("toview", BiliJson.encodeToString(result.items)) }
            }
            .onFailure { throwable ->
                val raw = CollectionSnapshot.get("toview")
                val cached = raw?.let {
                    runCatching { BiliJson.decodeFromString<List<ToViewItem>>(it) }.getOrNull()
                }
                if (!cached.isNullOrEmpty()) {
                    items = cached
                    count = cached.size
                    fromSnapshot = true
                } else {
                    error = describe(throwable)
                }
            }
        loading = false
    }

    val shouldLoadMore by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            info.totalItemsCount > 0 && last >= info.totalItemsCount - 4
        }
    }
    LaunchedEffect(shouldLoadMore) {
        if (!shouldLoadMore || loadingMore || !hasMore) return@LaunchedEffect
        loadingMore = true
        runCatching { ServiceLocator.api.toView(page = page + 1) }
            .onSuccess { result ->
                items = items + result.items
                page = result.page
                hasMore = result.hasMore
            }
            .onFailure { notice = describe(it) }
        loadingMore = false
    }

    fun remove(item: ToViewItem) {
        if (removing != null) return
        scope.launch {
            removing = item.aid
            runCatching { ServiceLocator.api.toViewRemove(item.aid) }
                .onSuccess {
                    items = items.filterNot { it.aid == item.aid }
                    count = (count - 1).coerceAtLeast(0)
                    notice = "已移出稍后再看"
                    runCatching { CollectionSnapshot.put("toview", BiliJson.encodeToString(items)) }
                }
                .onFailure { notice = describe(it) }
            removing = null
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "←",
                color = MaterialTheme.colorScheme.onBackground,
                fontSize = 18.sp,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onBack)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            )
            Text(
                text = "稍后再看",
                color = MaterialTheme.colorScheme.onBackground,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
            )
            Box(modifier = Modifier.weight(1f))
            if (fromSnapshot) StatusPill("离线快照", modifier = Modifier.padding(end = 6.dp))
            if (count > 0) StatusPill("$count 条")
        }

        when {
            !loggedIn -> ListPlaceholder(
                title = "登录后可查看稍后再看",
                detail = "这是账号里的列表，需要先在设置里扫码登录",
                actionLabel = "去登录",
                onAction = onOpenLogin,
            )
            loading && items.isEmpty() -> CenteredDots()
            error != null && items.isEmpty() -> ListPlaceholder(
                title = error ?: "加载失败",
                actionLabel = "重试",
                onAction = { retryTick++ },
            )
            items.isEmpty() -> ListPlaceholder(
                title = "稍后再看是空的",
                detail = "播放页点「稍后」即可加到这里",
            )
            else -> LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
            ) {
                itemsIndexed(items, key = { _, item -> item.videoKey }) { index, item ->
                    StaggeredEnter(index = index) {
                        VideoRowCard(
                            item = item.toFeedItem(),
                            onClick = { onOpenVideo(item.toFeedItem()) },
                            badge = watchedLabel(item),
                            progress = watchedFraction(item),
                            actionLabel = if (removing == item.aid) "…" else "移出",
                            onAction = { remove(item) },
                        )
                    }
                }
                if (loadingMore) {
                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            contentAlignment = Alignment.Center,
                        ) { BouncingDots() }
                    }
                }
            }
        }

        notice?.let { text ->
            Text(
                text = text,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 11.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
            )
        }
    }
}

/** `progress == -1` is Bilibili's "已看完" sentinel. */
private fun watchedFraction(item: ToViewItem): Float? = when {
    item.progress < 0 || item.duration <= 0 -> null
    item.progress <= 0 -> null
    else -> (item.progress.toFloat() / item.duration.toFloat()).coerceIn(0f, 1f)
}

private fun watchedLabel(item: ToViewItem): String? = when {
    item.progress < 0 -> "已看完"
    item.progress > 0 && item.duration > 0 ->
        "看到 ${(item.progress * 100 / item.duration).coerceIn(0, 100)}%"
    else -> null
}
