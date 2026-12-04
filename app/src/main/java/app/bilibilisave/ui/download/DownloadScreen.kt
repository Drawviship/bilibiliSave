package app.bilibilisave.ui.download

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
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
import androidx.compose.material3.IconButton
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
import app.bilibilisave.media.cache.DownloadMeter
import app.bilibilisave.media.cache.PrefetchJob
import app.bilibilisave.media.cache.PrefetchQueue
import app.bilibilisave.media.cache.PrefetchScheduler
import app.bilibilisave.media.cache.VodCache
import app.bilibilisave.ui.formatBytes
import app.bilibilisave.ui.motion.LocalMotion
import app.bilibilisave.ui.motion.Motion
import app.bilibilisave.ui.motion.StaggeredEnter
import app.bilibilisave.ui.rememberDownloadSpeed
import kotlinx.coroutines.delay

/**
 * The download queue, deliberately kept out of the cache page.
 *
 * The cache page is a *library*: every row in it is a complete, playable copy on disk. A queued
 * video has no bytes yet, so mixing the two made "缓存" claim items that could not be opened
 * offline. This screen owns everything that is not finished yet: what is downloading now, what is
 * waiting behind it, and how much of the quota the library plus the queue already occupies.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadScreen(onBack: () -> Unit) {
    BackHandler(onBack = onBack)

    val context = LocalContext.current
    val settings = ServiceLocator.settings
    val speed = rememberDownloadSpeed()

    var jobs by remember { mutableStateOf(PrefetchQueue.all(context)) }
    var usedBytes by remember { mutableLongStateOf(VodCache.sizeBytes()) }
    var quotaBytes by remember { mutableLongStateOf(settings.quotaBytes) }
    var autoPrefetch by remember { mutableStateOf(settings.autoPrefetch) }
    var wifiOnly by remember { mutableStateOf(settings.wifiOnly) }
    var downloadThreads by remember { mutableIntStateOf(settings.downloadThreads) }
    var confirmClear by remember { mutableStateOf(false) }
    // Bumped after every explicit action so the "starting" state shows up immediately instead of
    // waiting for the next 2s poll.
    var actionTick by remember { mutableIntStateOf(0) }

    fun reload() {
        jobs = PrefetchQueue.all(context)
        usedBytes = VodCache.sizeBytes()
        quotaBytes = settings.quotaBytes
        autoPrefetch = settings.autoPrefetch
        wifiOnly = settings.wifiOnly
        downloadThreads = settings.downloadThreads
    }

    LaunchedEffect(actionTick) {
        reload()
        while (true) {
            delay(2000)
            reload()
        }
    }

    val quotaFraction =
        if (quotaBytes > 0) (usedBytes.toFloat() / quotaBytes).coerceIn(0f, 1f) else 0f
    val motion = LocalMotion.current
    val animatedQuotaFraction by animateFloatAsState(
        targetValue = quotaFraction,
        animationSpec = motion.tweenSpec(450, easing = Motion.Eased),
        label = "downloadQuotaFraction",
    )
    val animatedTrackFraction by animateFloatAsState(
        targetValue = speed.fraction,
        animationSpec = motion.tweenSpec(450, easing = Motion.Eased),
        label = "downloadTrackFraction",
    )

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("下载", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Text("←", fontSize = 20.sp, color = MaterialTheme.colorScheme.onBackground)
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
                // Top inset only: the cache page pushes this screen above its own NavigationBar.
                .padding(top = innerPadding.calculateTopPadding()),
        ) {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val statusText = when {
                        speed.active -> "正在下载"
                        jobs.isNotEmpty() -> "等待开始"
                        else -> "空闲"
                    }
                    // Rolling the status vertically reads as "the state changed" instead of the
                    // word being swapped in place between two polls.
                    AnimatedContent(
                        targetState = statusText,
                        transitionSpec = {
                            (slideInVertically(
                                animationSpec = motion.tweenSpec(Motion.Standard, easing = Motion.Decelerate),
                            ) { height -> height / 2 } + fadeIn(motion.tweenSpec(Motion.Standard)))
                                .togetherWith(
                                    slideOutVertically(
                                        animationSpec = motion.tweenSpec(Motion.Quick, easing = Motion.Accelerate),
                                    ) { height -> -height / 2 } + fadeOut(motion.tweenSpec(Motion.Quick)),
                                )
                        },
                        label = "downloadStatus",
                    ) { text ->
                        Text(
                            text = text,
                            color = MaterialTheme.colorScheme.onBackground,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Text(
                        text = if (speed.active) speed.text else "↓ 0 B/s",
                        color = if (speed.active) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        fontSize = 13.sp,
                    )
                }
                if (speed.active) {
                    Text(
                        text = DownloadMeter.currentTitle.orEmpty().take(40),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                    // "12.3 MB / 48.0 MB · 4 线程": lets the user see whether the extra
                    // connections actually pay off before touching the setting.
                    Text(
                        text = buildString {
                            speed.progressText?.let {
                                append(it)
                                append(" · ")
                            }
                            append("$downloadThreads 线程")
                        },
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                    if (speed.progressText != null) {
                        LinearProgressIndicator(
                            progress = { animatedTrackFraction },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 6.dp)
                                .clip(RoundedCornerShape(4.dp)),
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                Text(
                    text = buildString {
                        append("队列 ${jobs.size} 条")
                        append(" · 已用 ${formatBytes(usedBytes)} / ${formatBytes(quotaBytes)}")
                        if (jobs.isNotEmpty() && !speed.active) append(" · 尚未开始")
                    },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(top = 6.dp),
                )
                LinearProgressIndicator(
                    progress = { animatedQuotaFraction },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                        .clip(RoundedCornerShape(4.dp)),
                )
                if (!autoPrefetch) {
                    Text(
                        text = "自动预缓存已关闭：这里的队列只在你点「开始下载」时处理。",
                        color = MaterialTheme.colorScheme.error,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                } else if (wifiOnly) {
                    Text(
                        text = "仅 Wi-Fi 下载：移动网络下任务会等待。",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }

            // Explicit weight on the container, not on the LazyColumn (see AGENTS.md).
            Box(modifier = Modifier.weight(1f)) {
                if (jobs.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = "没有等待下载的内容。\n下载队列变少时，后台会按剩余空间自动补充；" +
                                "缓存页只显示已经下载完成的视频。",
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
                        itemsIndexed(jobs, key = { _, job -> "job_${job.bvid}" }) { index, job ->
                            StaggeredEnter(
                                index = index,
                                // Cancelling a job shrinks the list instead of snapping it.
                                modifier = Modifier.animateItem(
                                    fadeInSpec = null,
                                    fadeOutSpec = androidx.compose.animation.core.tween(160),
                                    placementSpec = androidx.compose.animation.core.spring(
                                        stiffness = androidx.compose.animation.core.Spring.StiffnessMediumLow,
                                    ),
                                ),
                            ) {
                                QueuedRow(
                                    job = job,
                                    position = index,
                                    onCancel = {
                                        PrefetchQueue.remove(context, job.bvid)
                                        actionTick++
                                    },
                                )
                            }
                        }
                    }
                }
            }

            // Manual kick: with autoPrefetch off nothing ever schedules the worker, and even with
            // it on the user may want the queue to move now instead of on the next feed refresh.
            AnimatedVisibility(
                visible = jobs.isNotEmpty() && !speed.active,
                enter = expandVertically(motion.tweenSpec(Motion.Expand)) + fadeIn(motion.tweenSpec(Motion.Standard)),
                exit = shrinkVertically(motion.tweenSpec(Motion.Standard)) + fadeOut(motion.tweenSpec(Motion.Quick)),
            ) {
                TextButton(
                    onClick = {
                        PrefetchScheduler.schedule(context)
                        actionTick++
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 2.dp),
                ) {
                    Text("开始下载", color = MaterialTheme.colorScheme.primary)
                }
            }

            AnimatedVisibility(
                visible = jobs.isNotEmpty(),
                enter = expandVertically(motion.tweenSpec(Motion.Expand)) + fadeIn(motion.tweenSpec(Motion.Standard)),
                exit = shrinkVertically(motion.tweenSpec(Motion.Standard)) + fadeOut(motion.tweenSpec(Motion.Quick)),
            ) {
                TextButton(
                    onClick = { confirmClear = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 2.dp),
                ) {
                    Text("清空下载队列", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("清空下载队列？") },
            text = {
                Text("将停止当前下载并丢弃 ${jobs.size} 条排队中的视频；已经下载完成的缓存不受影响。")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        PrefetchScheduler.cancel(context)
                        confirmClear = false
                        actionTick++
                    },
                ) { Text("清空", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text("取消") }
            },
        )
    }
}

/**
 * A queued/retrying video. It has no bytes yet, so the row shows the queue position rather than a
 * size, and offers a cancel action that removes it from the work queue.
 */
@Composable
private fun QueuedRow(
    job: PrefetchJob,
    position: Int,
    onCancel: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(width = 120.dp, height = 68.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            AsyncImage(
                model = job.cover,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 10.dp),
        ) {
            Text(
                text = job.title.orEmpty(),
                color = MaterialTheme.colorScheme.onBackground,
                fontSize = 13.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = buildString {
                    if (job.attempts > 0) {
                        append("重试中（第 ").append(job.attempts + 1).append(" 次）")
                    } else {
                        append("等待下载")
                    }
                    append(" · 第 ").append(position + 1).append(" 位")
                    if (job.duration > 0) append(" · ").append(formatDuration(job.duration))
                    if (!job.upName.isNullOrBlank()) append(" · ").append(job.upName)
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 11.sp,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        TextButton(onClick = onCancel) {
            Text("取消", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
        }
    }
}
