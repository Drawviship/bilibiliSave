package app.bilibilisave.ui.cache

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.foundation.lazy.itemsIndexed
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
import app.bilibilisave.media.cache.CommentStore
import app.bilibilisave.media.cache.DanmakuStore
import app.bilibilisave.media.cache.PrefetchQueue
import app.bilibilisave.media.cache.VodCache
import app.bilibilisave.media.cache.WatchHistory
import app.bilibilisave.ui.formatBytes
import app.bilibilisave.ui.formatDate
import app.bilibilisave.ui.motion.LocalMotion
import app.bilibilisave.ui.motion.Motion
import app.bilibilisave.ui.motion.StaggeredEnter
import app.bilibilisave.ui.rememberDownloadSpeed
import kotlinx.coroutines.delay

/**
 * The cache is a *watch-ahead* library, not a mirror of the feed: it splits into 待看 / 已看 so
 * the list never just repeats what the user already consumed.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CacheManagerScreen(
    onOpenVideo: (CachedMeta) -> Unit = {},
    onOpenDownloads: () -> Unit = {},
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
    // Only metadata whose bytes are complete may show up here: the page is a library of playable
    // copies, and the queue (waiting / partially downloaded videos) lives on its own screen.
    var completeKeys by remember { mutableStateOf(metas.map { it.bvid }.toSet()) }
    // The download entry only needs a count; the queue rows themselves belong to DownloadScreen.
    var queued by remember { mutableIntStateOf(PrefetchQueue.pendingCount(context)) }
    // Comment/danmaku footprint per entry, resolved off the main thread: each value is a directory
    // listing of the sidecar stores, which is far too slow for 200+ rows on recomposition.
    var extras by remember { mutableStateOf<Map<String, Extras>>(emptyMap()) }
    var sidecarBytes by remember { mutableLongStateOf(0L) }
    // Real reclaimable bytes (unreferenced keys), not "total - meta sizes": the latter counts the
    // partial bytes of downloads in flight, which are protected and cannot be freed.
    var reclaimable by remember { mutableLongStateOf(VodCache.reclaimableBytes()) }

    fun reload() {
        val all = CachedMetaStore.all()
        metas = all
        totalBytes = VodCache.sizeBytes()
        queued = PrefetchQueue.pendingCount(context)
        reclaimable = VodCache.reclaimableBytes()
    }

    LaunchedEffect(metas) {
        if (metas.isEmpty()) {
            completeKeys = emptySet()
            extras = emptyMap()
            sidecarBytes = 0L
        } else {
            withContext(Dispatchers.IO) {
                // A metadata entry can exist while one of its two tracks is missing (an aborted
                // download, or an evictor pass that only took the audio bytes). Listing it would
                // put an unplayable row in a page that promises offline playback, so only fully
                // cached entries are shown; `reconcile()` deletes the leftovers.
                completeKeys = metas.filter { VodCache.isFullyCached(it) }.map { it.bvid }.toSet()
                extras = metas.associate { meta ->
                    meta.bvid to Extras(
                        comments = CommentStore.sizeFor(meta.bvid),
                        danmaku = DanmakuStore.sizeFor(meta.cid),
                    )
                }
                sidecarBytes = CommentStore.totalBytes() + DanmakuStore.totalBytes()
            }
        }
    }

    // The worker writes metadata only after a video finishes, so poll while this screen is
    // visible; otherwise a video being downloaded looks like it vanished.
    //
    // The LRU evicts bytes behind our back and playback writes bytes no metadata references.
    // Reconcile on entry and periodically from here so the rows on screen always match the disk:
    // a video whose bytes are gone must not stay listed as playable, and unreachable bytes must
    // not inflate "已用" until someone presses a cleanup button.
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { VodCache.reconcile() }
        reload()
        var ticks = 0
        while (true) {
            delay(2000)
            ticks++
            if (ticks % 5 == 0) {
                withContext(Dispatchers.IO) { VodCache.reconcile() }
            }
            reload()
        }
    }

    val completeMetas = remember(metas, completeKeys) { metas.filter { it.bvid in completeKeys } }
    val pending = remember(completeMetas) {
        completeMetas.filterNot { WatchHistory.isCompleted(it.bvid) }
    }
    val watched = remember(completeMetas) {
        completeMetas.filter { WatchHistory.isCompleted(it.bvid) }
    }
    val quotaBytes = ServiceLocator.settings.quotaBytes
    val downloadSpeed = rememberDownloadSpeed()
    val motion = LocalMotion.current

    // The poll only reports whole percentages every 2s; animating between them turns a stepping
    // bar into a bar that fills while the download runs.
    val usedFraction = if (quotaBytes > 0) {
        (totalBytes.toFloat() / quotaBytes).coerceIn(0f, 1f)
    } else {
        0f
    }
    val animatedUsedFraction by animateFloatAsState(
        targetValue = usedFraction,
        animationSpec = motion.tweenSpec(450, easing = Motion.Eased),
        label = "cacheUsedFraction",
    )

    val base = if (showWatched) watched else pending
    // Sizes are resolved once per data change instead of inside the comparator: sorting 100 items
    // by `metaSizeBytes` means O(n log n) Media3 index lookups per pass.
    val sizeMap = remember(completeMetas) {
        completeMetas.associate { it.bvid to VodCache.metaSizeBytes(it) }
    }
    val sorted = remember(base, sortBySize, sizeMap, showWatched) {
        when {
            sortBySize -> base.sortedByDescending { sizeMap[it.bvid] ?: 0L }
            // 待看 is a watch-ahead queue: the video that has been sitting longest is the one to
            // watch next, so oldest first. 已看完 is a log, so newest first.
            showWatched -> base.sortedByDescending { it.savedAt }
            else -> base.sortedBy { it.savedAt }
        }
    }
    val watchedBytes = remember(watched, sizeMap) { watched.sumOf { sizeMap[it.bvid] ?: 0L } }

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
                        text = buildString {
                            append("待看 ${pending.size} · 已看完 ${watched.size}")
                            // What the watched pile still costs: with deleteAfterWatch off those
                            // bytes stay on disk, and the user should see the price.
                            if (watchedBytes > 0) append(" · ${formatBytes(watchedBytes)}")
                        },
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 13.sp,
                    )
                }
                LinearProgressIndicator(
                    progress = { animatedUsedFraction },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                        .clip(RoundedCornerShape(4.dp)),
                )
                Text(
                    text = buildString {
                        append("只列已下载完成、可离线播放的视频；看到 90% 以上算已看")
                        if (ServiceLocator.settings.deleteAfterWatch) append("，届时自动释放磁盘")
                        if (sidecarBytes > 0) {
                            append("。评论与弹幕 ${formatBytes(sidecarBytes)}（随视频一起离线可用）")
                        }
                    },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(top = 6.dp),
                )

                // One-line entry to the download queue. The cache page deliberately stopped
                // listing videos that are still downloading — mixing "waiting" rows into a page of
                // playable copies made it claim things that could not be opened offline.
                AnimatedVisibility(
                    visible = queued > 0 || downloadSpeed.active,
                    enter = expandVertically(
                        animationSpec = motion.tweenSpec(Motion.Expand, easing = Motion.Decelerate),
                        expandFrom = Alignment.Top,
                    ) + fadeIn(motion.tweenSpec(Motion.Standard)),
                    exit = shrinkVertically(
                        animationSpec = motion.tweenSpec(Motion.Standard, easing = Motion.Accelerate),
                        shrinkTowards = Alignment.Top,
                    ) + fadeOut(motion.tweenSpec(Motion.Quick)),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
                            .clickable(onClick = onOpenDownloads)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (downloadSpeed.active) {
                                    "正在下载 ${downloadSpeed.text}"
                                } else {
                                    "等待下载 $queued 条"
                                },
                                color = MaterialTheme.colorScheme.onBackground,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = "下载队列在单独页面管理",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 10.sp,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                        }
                        Text(
                            text = "查看 ›",
                            color = MaterialTheme.colorScheme.primary,
                            fontSize = 12.sp,
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = !showWatched,
                    onClick = { showWatched = false },
                    label = { Text("待看 ${pending.size}") },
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
                            "暂无待看缓存。下载队列变少时，后台会按剩余空间自动补充。"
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
                    itemsIndexed(sorted, key = { _, meta -> meta.bvid }) { index, meta ->
                        StaggeredEnter(
                            index = index,
                            // Deleting a row (or switching 待看/已看完) reflows the list instead of
                            // teleporting the remaining rows; the entrance is faded in by
                            // StaggeredEnter, so placement + fade-out is all this needs.
                            modifier = Modifier.animateItem(
                                fadeInSpec = null,
                                fadeOutSpec = androidx.compose.animation.core.tween(160),
                                placementSpec = androidx.compose.animation.core.spring(
                                    stiffness = androidx.compose.animation.core.Spring.StiffnessMediumLow,
                                ),
                            ),
                        ) {
                            CachedRow(
                                meta = meta,
                                watched = showWatched,
                                extras = extras[meta.bvid],
                                onClick = { onOpenVideo(meta) },
                                onDelete = {
                                    // Deleting a track removes files and index rows; on a slow device
                                    // that is visible as a frozen tap on the main thread.
                                    scope.launch {
                                        withContext(Dispatchers.IO) { VodCache.removeCached(meta) }
                                        reload()
                                    }
                                },
                            )
                        }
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

            // Reclaims data the cache page cannot reach: entries whose bytes the evictor removed,
            // and keys no cache entry points at. Downloads in flight are protected, so they are
            // not counted here — the hint only appears when there is something to free.
            AnimatedVisibility(
                visible = reclaimable > 8L * 1024 * 1024,
                enter = expandVertically(
                    animationSpec = motion.tweenSpec(Motion.Expand, easing = Motion.Decelerate),
                ) + fadeIn(motion.tweenSpec(Motion.Standard)),
                exit = shrinkVertically(
                    animationSpec = motion.tweenSpec(Motion.Standard, easing = Motion.Accelerate),
                ) + fadeOut(motion.tweenSpec(Motion.Quick)),
            ) {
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
                        "清理失效数据（可释放 ${formatBytes(reclaimable)}）",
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
                        // `clearAllCached` also sweeps the danmaku/comment sidecars — a multi-GB
                        // delete loop must not run between the tap and the next frame.
                        scope.launch {
                            withContext(Dispatchers.IO) { VodCache.clearAllCached() }
                            confirmClear = false
                            reload()
                        }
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
    extras: Extras?,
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
                    if (extras != null) {
                        if (extras.comments > 0) append(" · 评论 ").append(formatBytes(extras.comments))
                        if (extras.danmaku > 0) append(" · 弹幕 ").append(formatBytes(extras.danmaku))
                    }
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

/** Sidecar (comment + danmaku) footprint of one cached video. */
private data class Extras(val comments: Long, val danmaku: Long)

