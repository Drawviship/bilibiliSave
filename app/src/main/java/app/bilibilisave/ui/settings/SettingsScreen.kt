package app.bilibilisave.ui.settings

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.bilibilisave.BuildConfig
import app.bilibilisave.core.model.Account
import app.bilibilisave.core.model.FeedSource
import app.bilibilisave.data.AccountStore
import app.bilibilisave.di.ServiceLocator
import app.bilibilisave.media.cache.CacheSettings
import app.bilibilisave.media.cache.DislikeStore
import app.bilibilisave.ui.formatBytes
import app.bilibilisave.ui.motion.LocalMotion
import app.bilibilisave.ui.motion.Motion
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onOpenLogin: () -> Unit = {},
    onOpenFavorites: () -> Unit = {},
    onOpenToView: () -> Unit = {},
    onOpenFollowings: () -> Unit = {},
) {
    val settings = ServiceLocator.settings
    val account by AccountStore.account.collectAsState()
    val scope = rememberCoroutineScope()
    var autoPrefetch by remember { mutableStateOf(settings.autoPrefetch) }
    var wifiOnly by remember { mutableStateOf(settings.wifiOnly) }
    var prefetchFavorites by remember { mutableStateOf(settings.prefetchFavorites) }
    var prefetchToView by remember { mutableStateOf(settings.prefetchToView) }
    var count by remember { mutableIntStateOf(settings.prefetchCount) }
    var maxDuration by remember { mutableIntStateOf(settings.maxDurationMinutes) }
    var downloadThreads by remember { mutableIntStateOf(settings.downloadThreads) }
    var quotaGb by remember { mutableIntStateOf(settings.quotaGb) }
    var commentMb by remember { mutableIntStateOf(settings.commentCacheMb) }
    var deleteAfterWatch by remember { mutableStateOf(settings.deleteAfterWatch) }
    var feedSource by remember { mutableStateOf(settings.feedSource) }
    var uiMotion by remember { mutableStateOf(settings.uiMotion) }
    var refreshTick by remember { mutableIntStateOf(0) }
    val motion = LocalMotion.current
    // Disk stats are read once per tick, off the main thread. They used to be computed inline
    // during composition: every recomposition (a switch, a chip, the account card) walked the
    // danmaku and comment directories with `length()` on each file.
    var usedBytes by remember { mutableLongStateOf(-1L) }
    var danmakuBytes by remember { mutableLongStateOf(0L) }
    var commentBytes by remember { mutableLongStateOf(0L) }

    LaunchedEffect(refreshTick) {
        withContext(Dispatchers.IO) {
            usedBytes = app.bilibilisave.media.cache.VodCache.sizeBytes()
            danmakuBytes = app.bilibilisave.media.cache.DanmakuStore.totalBytes()
            commentBytes = app.bilibilisave.media.cache.CommentStore.totalBytes()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("设置", fontWeight = FontWeight.Bold) },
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
                // Top inset only. The tab shell's NavigationBar already sits below this screen and
                // handles the system gesture bar, so applying the Scaffold's *bottom* inset here
                // took that space out of the scroll viewport a second time — the last rows could
                // be scrolled to the edge of the inset and then sat under it, untappable.
                .padding(top = innerPadding.calculateTopPadding())
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(top = 8.dp, bottom = 24.dp),
        ) {
            AccountCard(account = account, onOpenLogin = onOpenLogin, onLogout = {
                scope.launch {
                    ServiceLocator.logout()
                    refreshTick++
                }
            })

            HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))

            SectionTitle("我的内容")

            NavRow(
                title = "收藏夹",
                subtitle = "按收藏夹浏览、取消收藏；可在播放页直接收藏",
                onClick = onOpenFavorites,
            )
            NavRow(
                title = "稍后再看",
                subtitle = "账号里的待看清单，带观看进度",
                onClick = onOpenToView,
            )
            NavRow(
                title = "关注的UP主",
                subtitle = "关注的 UP 列表，点进空间看投稿、关注/取关",
                onClick = onOpenFollowings,
            )

            HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))

            SectionTitle("推荐流")

            OptionRow(
                title = "推荐流来源",
                subtitle = "PC 为网页端接口，移动端为 App 接口，内容与排序不同；切换后回到推荐页自动重载。后台缓存从这个源的第 3 页往后自己翻，不会复制首页那几屏",
                options = listOf("PC / 网页端", "移动端 App"),
                selectedIndex = if (feedSource == FeedSource.PC) 0 else 1,
                onSelect = { index ->
                    feedSource = if (index == 0) FeedSource.PC else FeedSource.APP
                    settings.feedSource = feedSource
                },
            )

            Crossfade(
                targetState = feedSource,
                animationSpec = motion.tweenSpec(Motion.Standard, easing = Motion.Eased),
                label = "feedSourceHint",
            ) { source ->
                Text(
                    text = if (source == FeedSource.PC) {
                        "当前：PC 端 /x/web-interface/wbi/index/top/feed/rcmd（WBI 签名）"
                    } else {
                        "当前：移动端 app.bilibili.com/x/v2/feed/index（appkey 签名，idx 游标）"
                    },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))

            SectionTitle("自动预缓存")

            SwitchRow(
                title = "推荐流自动预缓存",
                subtitle = "下载队列变少时，按剩余空间把新的推荐视频整条下载到本地；点开秒开、断网可看",
                checked = autoPrefetch,
                onCheckedChange = {
                    autoPrefetch = it
                    settings.autoPrefetch = it
                },
            )

            SwitchRow(
                title = "仅 Wi-Fi 预缓存",
                subtitle = "关闭后移动网络下也会预取，注意流量",
                checked = wifiOnly,
                onCheckedChange = {
                    wifiOnly = it
                    settings.wifiOnly = it
                },
            )

            SwitchRow(
                title = "自动缓存收藏夹",
                subtitle = "把收藏夹里的视频当作预取源，按收藏时间从新到旧下载；和推荐流共用同一份配额与预算。默认关闭",
                checked = prefetchFavorites,
                onCheckedChange = {
                    prefetchFavorites = it
                    settings.prefetchFavorites = it
                    ServiceLocator.ensureBackgroundFill()
                },
            )

            SwitchRow(
                title = "自动缓存稍后再看",
                subtitle = "把稍后再看里的视频当作预取源（已看过的也包含，方便重看）；和推荐流共用配额。默认关闭",
                checked = prefetchToView,
                onCheckedChange = {
                    prefetchToView = it
                    settings.prefetchToView = it
                    ServiceLocator.ensureBackgroundFill()
                },
            )

            SwitchRow(
                title = "看完自动删除缓存",
                subtitle = "播放到 90% 才视为看完，离开播放页时释放磁盘；关闭则移到「已看完」，手动清理",
                checked = deleteAfterWatch,
                onCheckedChange = {
                    deleteAfterWatch = it
                    settings.deleteAfterWatch = it
                },
            )

            OptionRow(
                title = "每次预取条数",
                subtitle = "下载队列变少时每次最多补充几条；实际还受剩余空间和单轮处理量限制",
                options = CacheSettings.COUNT_OPTIONS.map { "$it 条" },
                selectedIndex = CacheSettings.COUNT_OPTIONS.indexOf(count).coerceAtLeast(0),
                onSelect = { index ->
                    count = CacheSettings.COUNT_OPTIONS[index]
                    settings.prefetchCount = count
                },
            )

            OptionRow(
                title = "单条时长上限",
                subtitle = "超过该时长的视频不预取（太占空间）",
                options = CacheSettings.DURATION_OPTIONS.map { "$it 分钟" },
                selectedIndex = CacheSettings.DURATION_OPTIONS.indexOf(maxDuration).coerceAtLeast(0),
                onSelect = { index ->
                    maxDuration = CacheSettings.DURATION_OPTIONS[index]
                    settings.maxDurationMinutes = maxDuration
                },
            )

            OptionRow(
                title = "下载并发数",
                subtitle = "视频按 4MB 分段并发拉取，音频同时下载；1 = 单线程顺序。下一条视频生效",
                options = CacheSettings.THREAD_OPTIONS.map { if (it == 1) "单线程" else "$it 线程" },
                selectedIndex = CacheSettings.THREAD_OPTIONS.indexOf(downloadThreads).coerceAtLeast(0),
                onSelect = { index ->
                    downloadThreads = CacheSettings.THREAD_OPTIONS[index]
                    settings.downloadThreads = downloadThreads
                },
            )

            HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))

            SectionTitle("磁盘")

            OptionRow(
                title = "缓存配额",
                subtitle = "立即生效：缩小配额会马上淘汰最久未访问的缓存（缓存页按“待看”排序）",
                options = CacheSettings.QUOTA_OPTIONS.map { "$it GB" },
                selectedIndex = CacheSettings.QUOTA_OPTIONS.indexOf(quotaGb).coerceAtLeast(0),
                onSelect = { index ->
                    quotaGb = CacheSettings.QUOTA_OPTIONS[index]
                    settings.quotaGb = quotaGb
                    // Shrinking a multi-GB cache evicts entry by entry; never on the main thread.
                    scope.launch(Dispatchers.IO) {
                        app.bilibilisave.media.cache.VodCache.updateQuota(settings.quotaBytes)
                    }
                },
            )

            Text(
                text = "当前实际占用：" +
                    (if (usedBytes < 0) "…" else formatBytes(usedBytes)) +
                    "（弹幕 ${formatBytes(danmakuBytes)}）",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 8.dp),
            )

            OptionRow(
                title = "简介 / 评论缓存上限",
                subtitle = "评论按 JSON 存，一页约 20-40KB；超出后按最旧优先清理。选 0 则完全不缓存",
                options = CacheSettings.COMMENT_MB_OPTIONS.map {
                    if (it == 0) "关闭" else "$it MB"
                },
                selectedIndex = CacheSettings.COMMENT_MB_OPTIONS.indexOf(commentMb).coerceAtLeast(0),
                onSelect = { index ->
                    commentMb = CacheSettings.COMMENT_MB_OPTIONS[index]
                    settings.commentCacheMb = commentMb
                    app.bilibilisave.media.cache.CommentStore.quotaBytes = settings.commentCacheBytes
                    // Shrinking the budget must free space now, not on the next cached video.
                    scope.launch(Dispatchers.IO) {
                        app.bilibilisave.media.cache.CommentStore.trimToQuotaNow()
                        refreshTick++
                    }
                },
            )

            Text(
                text = "评论缓存占用：" +
                    (if (commentBytes < 0) "…" else formatBytes(commentBytes)),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 4.dp),
            )

            HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))

            SectionTitle("不感兴趣")

            InfoRow("已屏蔽视频", "${DislikeStore.videoCount()} 个")
            InfoRow("已屏蔽 UP 主", "${DislikeStore.uploaderCount()} 个")
            Text(
                text = "在推荐页长按任意卡片可屏蔽该视频或该 UP 主；被屏蔽的内容不会出现在推荐流，也不会被自动缓存。",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 11.sp,
                modifier = Modifier.padding(top = 4.dp),
            )
            TextButton(
                onClick = {
                    DislikeStore.clear()
                    refreshTick++
                },
            ) {
                Text("清空屏蔽列表", color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))

            SectionTitle("界面")

            SwitchRow(
                title = "界面动画",
                subtitle = "页面切换、列表入场、评论展开等过渡效果。关闭后所有界面直接切换；" +
                    "系统「移除动画」打开时同样会关闭",
                checked = uiMotion,
                onCheckedChange = {
                    uiMotion = it
                    settings.uiMotion = it
                },
            )

            HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))

            SectionTitle("关于")

            InfoRow("版本", "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            InfoRow("构建", BuildConfig.BUILD_STAMP)
            InfoRow("用途", "开源第三方客户端，仅供学习与个人使用")
            InfoRow("播放内核", "media3 / ExoPlayer")
            InfoRow("缓存方式", "SimpleCache + LRU（只存字节，URL 不持久化）")

            Text(
                text = "B 站接口与鉴权机制可能随时变化；遇到 -352 风控会直接报错，不做绕过。",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 11.sp,
                modifier = Modifier.padding(top = 16.dp, bottom = 24.dp),
            )
        }
    }
}

@Composable
private fun AccountCard(account: Account, onOpenLogin: () -> Unit, onLogout: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f),
                shape = RoundedCornerShape(12.dp),
            )
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (account.isLoggedIn) {
            AsyncImage(
                model = account.faceUrl,
                contentDescription = null,
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentScale = ContentScale.Crop,
            )
            Column(modifier = Modifier.weight(1f).padding(start = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = account.uname.ifBlank { "已登录" },
                        color = MaterialTheme.colorScheme.onBackground,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = " LV${account.level}",
                        color = MaterialTheme.colorScheme.primary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Text(
                    text = "UID ${account.mid}" + if (account.vip) " · 大会员" else "",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp,
                )
            }
            TextButton(onClick = onLogout) {
                Text("退出", color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
            }
        } else {
            Column(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text("未", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp)
            }
            Column(modifier = Modifier.weight(1f).padding(start = 12.dp)) {
                Text(
                    text = "未登录",
                    color = MaterialTheme.colorScheme.onBackground,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = "扫码后可看 1080P / 个性化推荐",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp,
                )
            }
            Button(onClick = onOpenLogin) { Text("扫码登录", fontSize = 12.sp) }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        color = MaterialTheme.colorScheme.primary,
        fontSize = 13.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(top = 8.dp, bottom = 6.dp),
    )
}

@Composable
private fun SwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = MaterialTheme.colorScheme.onBackground, fontSize = 14.sp)
            Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun OptionRow(
    title: String,
    subtitle: String,
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
) {
    Column(modifier = Modifier.padding(vertical = 8.dp)) {
        Text(title, color = MaterialTheme.colorScheme.onBackground, fontSize = 14.sp)
        Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
        Row(
            modifier = Modifier.padding(top = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            options.forEachIndexed { index, label ->
                FilterChip(
                    selected = index == selectedIndex,
                    onClick = { onSelect(index) },
                    label = { Text(label, fontSize = 12.sp) },
                )
            }
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
    ) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
        Text(
            value,
            color = MaterialTheme.colorScheme.onBackground,
            fontSize = 12.sp,
            modifier = Modifier.padding(start = 12.dp),
        )
    }
}

/** A settings row that opens another screen instead of flipping a value. */
@Composable
private fun NavRow(title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = MaterialTheme.colorScheme.onBackground, fontSize = 14.sp)
            Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
        }
        Text(
            text = "›",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 16.sp,
            modifier = Modifier.padding(start = 8.dp),
        )
    }
}
