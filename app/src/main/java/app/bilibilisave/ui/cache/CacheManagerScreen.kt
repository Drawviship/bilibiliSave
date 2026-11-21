package app.bilibilisave.ui.cache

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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import app.bilibilisave.core.model.formatDuration
import app.bilibilisave.di.ServiceLocator
import app.bilibilisave.media.cache.CachedMeta
import app.bilibilisave.media.cache.CachedMetaStore
import app.bilibilisave.media.cache.DanmakuStore
import app.bilibilisave.media.cache.PrefetchQueue
import app.bilibilisave.media.cache.VodCache
import app.bilibilisave.media.cache.WatchHistory
import app.bilibilisave.ui.formatBytes
import app.bilibilisave.ui.formatDate
import kotlinx.coroutines.delay

/**
 * The cache is a *watch-ahead* library, not a mirror of the feed: it splits into 待看 / 已看 so
 * the list never just repeats what the user already consumed.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CacheManagerScreen(
    onOpenVideo: (CachedMeta) -> Unit = {},
) {

    var sortBySize by remember { mutableStateOf(false) }
    var showWatched by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // State, not a tick counter. `CachedMetaStore.all()` returns a new list object every call, so
    // bumping a key every 2s used to force a full re-sort on each poll — and re-sorting by size
    // reads the cache index for every entry, which made the list visibly jump while anything was
    // downloading. Assigning a `List` uses structural equality, so an unchanged list recomposes
    // nothing.
    var metas by remember { mutableStateOf(CachedMetaStore.all()) }
    var totalBytes by remember { mutableLongStateOf(VodCache.sizeBytes()) }
    var queued by remember { mutableIntStateOf(PrefetchQueue.all(context).size) }

    fun reload() {
        metas = CachedMetaStore.all()
        totalBytes = VodCache.sizeBytes()
        queued = PrefetchQueue.all(context).size
    }

    // The worker writes metadata only after a video finishes, so poll while this screen is
    // visible; otherwise a video being downloaded looks like it vanished.
    LaunchedEffect(Unit) {
        while (true) {
            delay(2000)
            reload()
        }
    }

    val pending = remember(metas) { metas.filterNot { WatchHistory.isCompleted(it.bvid) } }
    val watched = remember(metas) { metas.filter { WatchHistory.isCompleted(it.bvid) } }
    val quotaBytes = ServiceLocator.settings.quotaBytes

    val base = if (showWatched) watched else pending
    // Sizes are resolved once per data change instead of inside the comparator: sorting 100 items
    // by `metaSizeBytes` means O(n log n) Media3 index lookups per pass.
    val sizeMap = remember(metas) { metas.associate { it.bvid to VodCache.metaSizeBytes(it) } }
    val validBytes = remember(sizeMap) { sizeMap.values.sum() }
    val sorted = remember(base, sortBySize, sizeMap) {
        if (sortBySize) {
            base.sortedByDescending { sizeMap[it.bvid] ?: 0L }
        } else {
            base.sortedByDescending { it.savedAt }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("缓存", fontWeight = FontWeight.Bold) },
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
                // Only the top inset: the app's own NavigationBar already sits below this screen
                // and covers the system gesture area, so applying the Scaffold's bottom inset
                // here added a second gap under the last button.
                .padding(top = innerPadding.calculateTopPadding()),
        ) {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "已用 ${formatBytes(totalBytes)} / ${formatBytes(quotaBytes)}",
                        color = MaterialTheme.colorScheme.onBackground,
                        fontSize = 14.sp,
                    )
                    Text(
                        text = "待看 ${pending.size} · 已看完 ${watched.size}",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 13.sp,
                    )
                }
                val fraction = if (quotaBytes > 0) (totalBytes.toFloat() / quotaBytes).coerceIn(0f, 1f) else 0f
                LinearProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                        .clip(RoundedCornerShape(4.dp)),
                )
                Text(
                    text = buildString {
                        append("只缓存还没看过的视频；看到 90% 以上算已看")
                        if (ServiceLocator.settings.deleteAfterWatch) append("，届时自动释放磁盘")
                        if (queued > 0) append("。后台还有 $queued 条待下载")
                        val danmakuBytes = DanmakuStore.totalBytes()
                        if (danmakuBytes > 0) {
                            append("。其中弹幕 ${formatBytes(danmakuBytes)}（随视频一起离线可用）")
                        }
                    },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }

            Row(
                modifier = Modifier.padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = !showWatched,
                    onClick = { showWatched = false },
                    label = { Text("待看 ${pending.size}" + if (queued > 0) " (+$queued)" else "") },
                )
                FilterChip(
                    selected = showWatched,
                    onClick = { showWatched = true },
                    label = { Text("已看完 ${watched.size}") },
                )
                FilterChip(
                    selected = sortBySize,
                    onClick = { sortBySize = !sortBySize },
                    label = { Text("按大小") },
                )
            }

            // Explicit weight on the container, not on the LazyColumn: when it lived inside the
            // if/else the column collapsed to the height of its four rows and left the action
            // buttons floating in the middle of the screen.
            Box(modifier = Modifier.weight(1f)) {
            if (sorted.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = if (showWatched) {
                            "还没有看完的缓存。看到 90% 以上的视频会出现在这里。"
                        } else {
                            "暂无待看缓存。回到推荐页刷新，会预缓存你还没看过的前几条。"
                        },
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(32.dp),
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(sorted, key = { it.bvid }) { meta ->
                        CachedRow(
                            meta = meta,
                            watched = showWatched,
                            onClick = { onOpenVideo(meta) },
                            onDelete = {
                                VodCache.removeCached(meta)
                                reload()
                            },
                        )
                    }
                }
            }
            }

            // Actions live outside the weighted box so they stay pinned to the bottom of the
            // screen instead of floating wherever the list happens to end.
            TextButton(
                onClick = { confirmClear = true },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 2.dp),
            ) {
                Text("清空全部缓存", color = MaterialTheme.colorScheme.error)
            }

            // Reclaims data the cache page cannot reach: entries whose bytes the LRU evicted,
            // and keys no cache entry points at.
            if (validBytes < totalBytes - 64L * 1024 * 1024) {
                TextButton(
                    onClick = {
                        scope.launch {
                            withContext(Dispatchers.IO) { VodCache.purgeOrphans() }
                            reload()
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 4.dp),
                ) {
                    Text(
                        "清理失效数据（可释放 ${formatBytes(totalBytes - validBytes)}）",
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("清空全部缓存？") },
            text = { Text("将删除 ${formatBytes(totalBytes)} 的本地视频，已下载的无法离线播放。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        VodCache.clearAllCached()
                        confirmClear = false
                        reload()
                    },
                ) { Text("清空", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun CachedRow(
    meta: CachedMeta,
    watched: Boolean,
    onClick: () -> Unit,
    onDelete: () -> Unit,
) {
    val size = remember(meta.bvid) { VodCache.metaSizeBytes(meta) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(width = 120.dp, height = 68.dp)
                .clip(RoundedCornerShape(8.dp)),
        ) {
            AsyncImage(
                model = meta.cover,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            if (watched) {
                Text(
                    text = "已看完",
                    color = MaterialTheme.colorScheme.onPrimary,
                    fontSize = 9.sp,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(4.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.85f))
                        .padding(horizontal = 4.dp, vertical = 1.dp),
                )
            }
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 10.dp),
        ) {
            Text(
                text = meta.title.orEmpty(),
                color = MaterialTheme.colorScheme.onBackground,
                fontSize = 13.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = buildString {
                    append(formatBytes(size))
                    if (meta.duration > 0) append(" · ").append(formatDuration(meta.duration))
                    if (meta.height > 0) append(" · ").append("${meta.height}p")
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 11.sp,
                modifier = Modifier.padding(top = 4.dp),
            )
            Text(
                text = formatDate(meta.savedAt),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 10.sp,
            )
        }
        TextButton(onClick = onDelete) {
            Text("删除", color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
        }
    }
}
