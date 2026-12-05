package app.bilibilisave.ui.space

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.bilibilisave.core.model.FollowingUser
import app.bilibilisave.core.net.BiliApiException
import app.bilibilisave.core.net.BiliJson
import app.bilibilisave.data.AccountStore
import app.bilibilisave.di.ServiceLocator
import app.bilibilisave.media.cache.AvatarStore
import app.bilibilisave.media.cache.CollectionSnapshot
import app.bilibilisave.ui.components.ListPlaceholder
import app.bilibilisave.ui.components.StatusPill
import app.bilibilisave.ui.motion.BouncingDots
import app.bilibilisave.ui.motion.StaggeredEnter
import coil3.compose.AsyncImage

/**
 * The uploaders this account follows.
 *
 * This is the replacement for a 动态 feed: the dynamic timeline is the most expensive and most
 * risk-controlled endpoint family Bilibili has, while "which uploaders do I follow, and what are
 * they posting" is already answered by the space page this list opens. It also gives the follow /
 * unfollow action a place to live — the button on the space page needs a list to come back to.
 */
@Composable
fun FollowingsScreen(
    onBack: () -> Unit,
    onOpenSpace: (mid: Long, name: String, face: String?) -> Unit,
    onOpenLogin: () -> Unit,
) {
    BackHandler(onBack = onBack)

    val account by AccountStore.account.collectAsState()
    val mid = account.mid
    val loggedIn = mid > 0

    var users by remember { mutableStateOf<List<FollowingUser>>(emptyList()) }
    var total by remember { mutableIntStateOf(0) }
    var page by remember { mutableIntStateOf(1) }
    var hasMore by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var loadingMore by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var fromSnapshot by remember { mutableStateOf(false) }
    var retryTick by remember { mutableIntStateOf(0) }

    val listState = rememberLazyListState()

    fun describe(throwable: Throwable): String = when {
        throwable is BiliApiException && throwable.isLoginRequired -> "未登录，请先扫码登录"
        throwable is BiliApiException && throwable.isRiskControlled ->
            "被风控拦截（${throwable.code}）"
        !ServiceLocator.isOnline() -> "离线"
        else -> "加载失败"
    }

    LaunchedEffect(mid, retryTick) {
        if (mid <= 0) return@LaunchedEffect
        loading = true
        error = null
        page = 1
        hasMore = false
        runCatching { ServiceLocator.api.followings(mid, page = 1) }
            .onSuccess { result ->
                users = result.users
                total = result.total
                page = result.page
                hasMore = result.hasMore
                fromSnapshot = false
                runCatching {
                    CollectionSnapshot.put("followings_$mid", BiliJson.encodeToString(result.users))
                }
            }
            .onFailure { throwable ->
                val raw = CollectionSnapshot.get("followings_$mid")
                val cached = raw?.let {
                    runCatching { BiliJson.decodeFromString<List<FollowingUser>>(it) }.getOrNull()
                }
                if (!cached.isNullOrEmpty()) {
                    users = cached
                    total = cached.size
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
        if (!shouldLoadMore || loadingMore || !hasMore || mid <= 0) return@LaunchedEffect
        loadingMore = true
        runCatching { ServiceLocator.api.followings(mid, page = page + 1) }
            .onSuccess { result ->
                users = users + result.users
                page = result.page
                hasMore = result.hasMore
            }
            .onFailure { error = describe(it) }
        loadingMore = false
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
                text = "关注的UP主",
                color = MaterialTheme.colorScheme.onBackground,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
            )
            Box(modifier = Modifier.weight(1f))
            if (fromSnapshot) StatusPill("离线快照", modifier = Modifier.padding(end = 6.dp))
            if (total > 0) StatusPill("$total 人")
        }

        when {
            !loggedIn -> ListPlaceholder(
                title = "登录后可查看关注的UP主",
                detail = "关注列表来自你的账号，需要先在设置里扫码登录",
                actionLabel = "去登录",
                onAction = onOpenLogin,
            )
            loading && users.isEmpty() -> Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) { BouncingDots() }
            error != null && users.isEmpty() -> ListPlaceholder(
                title = error ?: "加载失败",
                actionLabel = "重试",
                onAction = { retryTick++ },
            )
            users.isEmpty() -> ListPlaceholder(
                title = "还没有关注任何UP主",
                detail = "在空间页点「关注」后，这里会列出来",
            )
            else -> LazyColumn(
                state = listState,
                contentPadding = PaddingValues(vertical = 4.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                itemsIndexed(users, key = { _, user -> user.mid }) { index, user ->
                    StaggeredEnter(index = index) {
                        FollowingRow(user = user) { onOpenSpace(user.mid, user.name, user.face) }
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
    }
}

@Composable
private fun FollowingRow(user: FollowingUser, onClick: () -> Unit) {
    val cachedAvatar = remember(user.mid) { AvatarStore.read(user.mid) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AsyncImage(
            model = cachedAvatar ?: user.faceUrl,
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
                text = user.name.ifBlank { "UP 主" },
                color = MaterialTheme.colorScheme.onBackground,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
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
        Text(
            text = "›",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 16.sp,
            modifier = Modifier.padding(start = 8.dp),
        )
    }
}
