package app.bilibilisave.ui.collection

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.bilibilisave.core.model.FavFolder
import app.bilibilisave.core.model.FavMedia
import app.bilibilisave.core.model.FeedItem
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
 * The account's favorite folders.
 *
 * Two levels in one screen: a horizontal folder strip on top and the selected folder's videos
 * below. That matches the actual question — "which folder did I put it in" — without pushing a
 * second page for a list that is usually a handful of entries long.
 *
 * Every successful load is snapshotted ([CollectionSnapshot]); when the request fails the last
 * snapshot is shown with a 离线快照 pill instead of an error, because a blank favorites page
 * offline is indistinguishable from "I have no favorites at all".
 */
@Composable
fun FavoritesScreen(
    onBack: () -> Unit,
    onOpenVideo: (FeedItem) -> Unit,
    onOpenLogin: () -> Unit,
) {
    BackHandler(onBack = onBack)

    val account by AccountStore.account.collectAsState()
    val mid = account.mid
    val loggedIn = mid > 0

    var folders by remember { mutableStateOf<List<FavFolder>>(emptyList()) }
    var selected by remember { mutableStateOf<FavFolder?>(null) }
    var items by remember { mutableStateOf<List<FavMedia>>(emptyList()) }
    var page by remember { mutableIntStateOf(1) }
    var hasMore by remember { mutableStateOf(false) }
    var loadingFolders by remember { mutableStateOf(false) }
    var loadingItems by remember { mutableStateOf(false) }
    var loadingMore by remember { mutableStateOf(false) }
    var folderError by remember { mutableStateOf<String?>(null) }
    var itemsError by remember { mutableStateOf<String?>(null) }
    var foldersFromSnapshot by remember { mutableStateOf(false) }
    var itemsFromSnapshot by remember { mutableStateOf(false) }
    var folderRetry by remember { mutableIntStateOf(0) }
    var itemsRetry by remember { mutableIntStateOf(0) }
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

    // Folder list, with the snapshot as the offline fallback.
    LaunchedEffect(mid, folderRetry) {
        if (mid <= 0) return@LaunchedEffect
        loadingFolders = true
        folderError = null
        runCatching { ServiceLocator.api.favFolders(mid) }
            .onSuccess { list ->
                folders = list
                foldersFromSnapshot = false
                if (list.isNotEmpty()) {
                    CollectionSnapshot.put("fav_folders_$mid", BiliJson.encodeToString(list))
                }
                if (selected == null || folders.none { it.id == selected?.id }) {
                    selected = list.firstOrNull { it.isDefault } ?: list.firstOrNull()
                }
            }
            .onFailure { throwable ->
                val raw = CollectionSnapshot.get("fav_folders_$mid")
                val cached = raw?.let {
                    runCatching { BiliJson.decodeFromString<List<FavFolder>>(it) }.getOrNull()
                }
                if (!cached.isNullOrEmpty()) {
                    folders = cached
                    foldersFromSnapshot = true
                    if (selected == null) {
                        selected = cached.firstOrNull { it.isDefault } ?: cached.firstOrNull()
                    }
                } else {
                    folderError = describe(throwable)
                }
            }
        loadingFolders = false
    }

    // Contents of the selected folder.
    LaunchedEffect(selected?.id, mid, itemsRetry) {
        val folder = selected ?: return@LaunchedEffect
        loadingItems = true
        itemsError = null
        page = 1
        hasMore = false
        items = emptyList()
        runCatching { ServiceLocator.api.favResources(folder.id, page = 1) }
            .onSuccess { result ->
                items = result.medias
                page = result.page
                hasMore = result.hasMore
                itemsFromSnapshot = false
                runCatching {
                    CollectionSnapshot.put(
                        "fav_page_${folder.id}",
                        BiliJson.encodeToString(result.medias),
                    )
                }
            }
            .onFailure { throwable ->
                val raw = CollectionSnapshot.get("fav_page_${folder.id}")
                val cached = raw?.let {
                    runCatching { BiliJson.decodeFromString<List<FavMedia>>(it) }.getOrNull()
                }
                if (!cached.isNullOrEmpty()) {
                    items = cached
                    itemsFromSnapshot = true
                } else {
                    itemsError = describe(throwable)
                }
            }
        loadingItems = false
    }

    val shouldLoadMore by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            info.totalItemsCount > 0 && last >= info.totalItemsCount - 4
        }
    }
    LaunchedEffect(shouldLoadMore) {
        val folder = selected ?: return@LaunchedEffect
        if (!shouldLoadMore || loadingMore || !hasMore) return@LaunchedEffect
        loadingMore = true
        runCatching { ServiceLocator.api.favResources(folder.id, page + 1) }
            .onSuccess { result ->
                items = items + result.medias
                page = result.page
                hasMore = result.hasMore
            }
            .onFailure { notice = describe(it) }
        loadingMore = false
    }

    fun unfavorite(media: FavMedia) {
        val folder = selected ?: return
        if (removing != null) return
        scope.launch {
            removing = media.id
            runCatching {
                ServiceLocator.api.favDeal(media.id, addIds = emptyList(), delIds = listOf(folder.id))
            }.onSuccess {
                items = items.filterNot { it.id == media.id }
                itemsError = null
                notice = "已从「${folder.title}」移除"
                runCatching {
                    CollectionSnapshot.put("fav_page_${folder.id}", BiliJson.encodeToString(items))
                }
            }.onFailure { notice = describe(it) }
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
                text = "收藏",
                color = MaterialTheme.colorScheme.onBackground,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
            )
            Box(modifier = Modifier.weight(1f))
            if (foldersFromSnapshot || itemsFromSnapshot) {
                StatusPill("离线快照", modifier = Modifier.padding(end = 6.dp))
            }
            if (folders.isNotEmpty()) {
                StatusPill("${folders.sumOf { it.mediaCount }} 条")
            }
        }

        when {
            !loggedIn -> ListPlaceholder(
                title = "登录后可查看收藏夹",
                detail = "收藏夹来自你的账号，需要先在设置里扫码登录",
                actionLabel = "去登录",
                onAction = onOpenLogin,
            )
            loadingFolders && folders.isEmpty() -> CenteredDots()
            folderError != null && folders.isEmpty() -> ListPlaceholder(
                title = folderError ?: "加载失败",
                detail = "收藏夹需要在线读取",
                actionLabel = "重试",
                onAction = { folderRetry++ },
            )
            folders.isEmpty() -> ListPlaceholder(
                title = "还没有收藏夹",
                detail = "在 B 站里收藏视频后，这里会列出来",
            )
            else -> {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(folders, key = { it.id }) { folder ->
                        val active = folder.id == selected?.id
                        Text(
                            text = "${folder.title} ${folder.mediaCount}",
                            color = if (active) {
                                MaterialTheme.colorScheme.onPrimary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            fontSize = 12.sp,
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(
                                    if (active) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.surfaceVariant
                                    },
                                )
                                .clickable { selected = folder }
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                }

                when {
                    loadingItems && items.isEmpty() -> CenteredDots()
                    itemsError != null -> ListPlaceholder(
                        title = itemsError ?: "加载失败",
                        actionLabel = "重试",
                        onAction = { itemsRetry++ },
                    )
                    items.isEmpty() -> ListPlaceholder(title = "这个收藏夹还是空的")
                    else -> LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        itemsIndexed(items, key = { _, media -> media.videoKey }) { index, media ->
                            StaggeredEnter(index = index) {
                                VideoRowCard(
                                    item = media.toFeedItem(),
                                    onClick = { onOpenVideo(media.toFeedItem()) },
                                    badge = formatFavDate(media.favTime),
                                    actionLabel = if (removing == media.id) "…" else "取消收藏",
                                    onAction = { unfavorite(media) },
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
                        if (!hasMore && items.isNotEmpty()) {
                            item {
                                Text(
                                    text = "没有更多了",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontSize = 11.sp,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 16.dp),
                                )
                            }
                        }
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

@Composable
internal fun CenteredDots() {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) { BouncingDots() }
}

private val favDateFormat = java.text.SimpleDateFormat("MM-dd", java.util.Locale.getDefault())

internal fun formatFavDate(epochSeconds: Long): String =
    if (epochSeconds <= 0) "" else "收藏于 ${favDateFormat.format(java.util.Date(epochSeconds * 1000))}"
