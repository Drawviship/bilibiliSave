package app.bilibilisave.ui.search

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.bilibilisave.core.model.FeedItem
import app.bilibilisave.core.model.Hotword
import app.bilibilisave.core.model.SearchUser
import app.bilibilisave.core.model.formatCount
import app.bilibilisave.core.net.BiliApiException
import app.bilibilisave.data.SearchHistory
import app.bilibilisave.di.ServiceLocator
import app.bilibilisave.ui.components.ListPlaceholder
import app.bilibilisave.ui.components.VecIcon
import app.bilibilisave.ui.components.VecPaths
import app.bilibilisave.ui.components.VideoGridCard
import app.bilibilisave.ui.motion.BouncingDots
import app.bilibilisave.ui.motion.StaggeredEnter
import coil3.compose.AsyncImage
import kotlinx.coroutines.launch

/**
 * Search: the app's only active content entry.
 *
 * The layout follows the Bilibili web client: the field sits in the app bar, submitting turns the
 * screen into 视频 / UP主 results, and the landing state shows local history plus trending terms.
 * Results are network-only on purpose — search is a "find it now" surface, and what needs to
 * survive a restart is the history, not yesterday's result page.
 */
@Composable
fun SearchScreen(
    onBack: () -> Unit,
    onOpenVideo: (FeedItem) -> Unit,
    onOpenSpace: (mid: Long, name: String, face: String?) -> Unit,
) {
    BackHandler(onBack = onBack)

    var query by rememberSaveable { mutableStateOf("") }
    /** The keyword currently shown; null = landing state. */
    var submitted by rememberSaveable { mutableStateOf<String?>(null) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var retryTick by rememberSaveable { mutableIntStateOf(0) }

    var videos by remember { mutableStateOf<List<FeedItem>>(emptyList()) }
    var users by remember { mutableStateOf<List<SearchUser>>(emptyList()) }
    var videoPage by remember { mutableIntStateOf(1) }
    var userPage by remember { mutableIntStateOf(1) }
    var videoHasMore by remember { mutableStateOf(false) }
    var userHasMore by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var loadingMore by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var history by remember { mutableStateOf(SearchHistory.recent()) }
    var hotwords by remember { mutableStateOf<List<Hotword>>(emptyList()) }

    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val focusRequester = remember { FocusRequester() }
    val videoGridState = rememberLazyGridState()
    val userListState = rememberLazyListState()

    fun describe(throwable: Throwable): String = when {
        throwable is BiliApiException && throwable.isLoginRequired -> "需要登录后才能搜索"
        throwable is BiliApiException && throwable.isRiskControlled ->
            "被风控拦截（${throwable.code}），请稍后再试"
        !ServiceLocator.isOnline() -> "离线，搜索需要网络"
        else -> "搜索失败，请重试"
    }

    fun submit(raw: String) {
        val term = raw.trim()
        if (term.isEmpty()) return
        query = term
        submitted = term
        SearchHistory.record(term)
        history = SearchHistory.recent()
        keyboard?.hide()
    }

    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
        runCatching { hotwords = ServiceLocator.api.searchHotwords() }
    }

    // First page of the visible tab. Re-runs for a new keyword, a tab switch or a retry.
    LaunchedEffect(submitted, tab, retryTick) {
        val term = submitted ?: return@LaunchedEffect
        loading = true
        error = null
        if (tab == 0) {
            videos = emptyList()
            videoPage = 1
            videoHasMore = false
            runCatching { ServiceLocator.api.searchVideo(term, page = 1) }
                .onSuccess { page ->
                    videos = page.videos
                    videoPage = page.page
                    videoHasMore = page.hasMore
                }
                .onFailure { error = describe(it) }
        } else {
            users = emptyList()
            userPage = 1
            userHasMore = false
            runCatching { ServiceLocator.api.searchUser(term, page = 1) }
                .onSuccess { page ->
                    users = page.users
                    userPage = page.page
                    userHasMore = page.hasMore
                }
                .onFailure { error = describe(it) }
        }
        loading = false
    }

    fun loadMoreVideos() {
        val term = submitted ?: return
        if (loadingMore || !videoHasMore) return
        scope.launch {
            loadingMore = true
            runCatching { ServiceLocator.api.searchVideo(term, videoPage + 1) }
                .onSuccess { page ->
                    videos = videos + page.videos
                    videoPage = page.page
                    videoHasMore = page.hasMore
                }
                .onFailure { error = describe(it) }
            loadingMore = false
        }
    }

    fun loadMoreUsers() {
        val term = submitted ?: return
        if (loadingMore || !userHasMore) return
        scope.launch {
            loadingMore = true
            runCatching { ServiceLocator.api.searchUser(term, userPage + 1) }
                .onSuccess { page ->
                    users = users + page.users
                    userPage = page.page
                    userHasMore = page.hasMore
                }
                .onFailure { error = describe(it) }
            loadingMore = false
        }
    }

    val videoShouldLoadMore by remember {
        derivedStateOf {
            val info = videoGridState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            info.totalItemsCount > 0 && last >= info.totalItemsCount - 4
        }
    }
    LaunchedEffect(videoShouldLoadMore) {
        if (videoShouldLoadMore) loadMoreVideos()
    }

    val userShouldLoadMore by remember {
        derivedStateOf {
            val info = userListState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            info.totalItemsCount > 0 && last >= info.totalItemsCount - 3
        }
    }
    LaunchedEffect(userShouldLoadMore) {
        if (userShouldLoadMore) loadMoreUsers()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding(),
    ) {
        // Search bar row.
        //
        // A real search field: leading magnifier, rounded capsule, a clear "×" once there is text,
        // and a 取消 button that leaves the screen. The previous version put a bare `TextField` in
        // an app bar with a text "搜索" button beside it — no icon, square-ish corners, and the
        // button did nothing on a second tap, which is what made it feel unfinished.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(20.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f))
                    .padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                VecIcon(
                    pathData = VecPaths.SEARCH,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    size = 16.dp,
                )
                Spacer(Modifier.width(8.dp))
                Box(modifier = Modifier.weight(1f)) {
                    if (query.isEmpty()) {
                        Text(
                            text = "搜索视频、UP主",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 13.sp,
                        )
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            color = MaterialTheme.colorScheme.onSurface,
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { submit(query) }),
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(focusRequester),
                    )
                }
                if (query.isNotEmpty()) {
                    Text(
                        text = "✕",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 13.sp,
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable {
                                query = ""
                                focusRequester.requestFocus()
                            }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                    )
                }
            }
            Text(
                text = "取消",
                color = MaterialTheme.colorScheme.onBackground,
                fontSize = 13.sp,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onBack)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            )
        }

        if (submitted == null) {
            SearchLanding(
                history = history,
                hotwords = hotwords,
                onPick = { submit(it) },
                onClearHistory = {
                    SearchHistory.clear()
                    history = emptyList()
                },
            )
        } else {
            TabRow(
                selectedTabIndex = tab,
                containerColor = MaterialTheme.colorScheme.background,
            ) {
                Tab(
                    selected = tab == 0,
                    onClick = { tab = 0 },
                    text = { Text("视频", fontSize = 13.sp) },
                )
                Tab(
                    selected = tab == 1,
                    onClick = { tab = 1 },
                    text = { Text("UP主", fontSize = 13.sp) },
                )
            }
            Box(modifier = Modifier.fillMaxSize()) {
                when {
                    loading -> SearchLoading()
                    error != null -> ListPlaceholder(
                        title = error ?: "搜索失败",
                        actionLabel = "重试",
                        onAction = { retryTick++ },
                    )
                    tab == 0 && videos.isEmpty() ->
                        ListPlaceholder(title = "没有找到相关视频", detail = "换一个关键词试试")
                    tab == 0 -> LazyVerticalGrid(
                        state = videoGridState,
                        columns = GridCells.Fixed(2),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        gridItemsIndexed(videos, key = { _, item -> item.videoKey }) { index, item ->
                            StaggeredEnter(index = index) {
                                VideoGridCard(item = item, onClick = { onOpenVideo(item) })
                            }
                        }
                        if (loadingMore) {
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(16.dp),
                                    contentAlignment = Alignment.Center,
                                ) { BouncingDots() }
                            }
                        }
                    }
                    users.isEmpty() ->
                        ListPlaceholder(title = "没有找到相关UP主", detail = "换一个关键词试试")
                    else -> LazyColumn(
                        state = userListState,
                        contentPadding = PaddingValues(vertical = 4.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(users, key = { it.mid }) { user ->
                            UserRow(
                                user = user,
                                onClick = { onOpenSpace(user.mid, user.name, user.face) },
                            )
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
            }
        }
    }
}

@Composable
private fun SearchLanding(
    history: List<String>,
    hotwords: List<Hotword>,
    onPick: (String) -> Unit,
    onClearHistory: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
    ) {
        if (history.isNotEmpty()) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "搜索历史",
                        color = MaterialTheme.colorScheme.onBackground,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "清空",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(onClick = onClearHistory)
                            .padding(horizontal = 6.dp, vertical = 3.dp),
                    )
                }
            }
            items(history) { term ->
                Text(
                    text = term,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onPick(term) }
                        .padding(vertical = 9.dp),
                )
            }
            item {
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.padding(top = 8.dp, bottom = 12.dp),
                )
            }
        }

        if (hotwords.isNotEmpty()) {
            item {
                Text(
                    text = "bilibili热搜",
                    color = MaterialTheme.colorScheme.onBackground,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(bottom = 4.dp),
                )
            }
            itemsIndexed(hotwords) { index, word ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onPick(word.keyword) }
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "${index + 1}",
                        color = if (index < 3) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        fontSize = 12.sp,
                        fontWeight = if (index < 3) FontWeight.Bold else FontWeight.Normal,
                        modifier = Modifier.width(22.dp),
                    )
                    Text(
                        text = word.showName,
                        color = MaterialTheme.colorScheme.onBackground,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (word.heat > 0) {
                        Text(
                            text = formatCount(word.heat),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 10.sp,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun UserRow(user: SearchUser, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AsyncImage(
            model = user.face,
            contentDescription = user.name,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceVariant),
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 12.dp),
        ) {
            Text(
                text = user.name,
                color = MaterialTheme.colorScheme.onBackground,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = buildString {
                    append("${formatCount(user.fans)}粉丝")
                    if (user.videos > 0) append(" · ${formatCount(user.videos)}投稿")
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 11.sp,
                modifier = Modifier.padding(top = 2.dp),
            )
            if (user.sign.isNotBlank()) {
                Text(
                    text = user.sign,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}

@Composable
private fun SearchLoading() {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        BouncingDots()
    }
}
