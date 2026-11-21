package app.bilibilisave.ui.history

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import app.bilibilisave.core.model.Owner
import app.bilibilisave.core.model.formatDuration
import app.bilibilisave.media.cache.WatchHistory
import app.bilibilisave.media.cache.WatchRecord
import coil3.compose.AsyncImage
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Local watch history.
 *
 * Deliberately local: the server-side list is also updated (via the heartbeat in the player), but
 * reading it back would require another paginated API and would break offline. Each row carries a
 * snapshot of the card so it renders without any network at all.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(onOpenVideo: (FeedItem) -> Unit = {}) {
    var refresh by remember { mutableIntStateOf(0) }
    val records = remember(refresh) { WatchHistory.recent() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("历史记录", fontWeight = FontWeight.Bold) },
                actions = {
                    if (records.isNotEmpty()) {
                        TextButton(onClick = {
                            WatchHistory.clear()
                            refresh++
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
        if (records.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = innerPadding.calculateTopPadding()),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "还没有观看记录。看过的视频会出现在这里，并同步到 B 站账号。",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(32.dp),
                )
            }
            return@Scaffold
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = innerPadding.calculateTopPadding()),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(records, key = { it.bvid }) { record ->
                HistoryRow(
                    record = record,
                    onClick = {
                        onOpenVideo(record.toFeedItem())
                        // Bump the timestamp so the list stays ordered by recency.
                        refresh++
                    },
                )
            }
        }
    }
}

@Composable
private fun HistoryRow(record: WatchRecord, onClick: () -> Unit) {
    Row(modifier = Modifier.clickable(onClick = onClick)) {
        Box(
            modifier = Modifier
                .size(width = 132.dp, height = 76.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            AsyncImage(
                model = record.cover,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            if (record.durationMs > 0) {
                // Resume indicator: a thin bar along the bottom of the thumbnail.
                LinearProgressIndicator(
                    progress = { record.fraction },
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
                text = record.title ?: record.bvid,
                color = MaterialTheme.colorScheme.onBackground,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = record.upName.orEmpty(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 11.sp,
                modifier = Modifier.padding(top = 2.dp),
            )
            Text(
                text = buildString {
                    if (record.progressMs > 0) {
                        append("看到 ${formatDuration(record.progressMs / 1000)}")
                        if (record.durationMs > 0) {
                            append(" / ${formatDuration(record.durationMs / 1000)}")
                        }
                        append(" · ")
                    }
                    append(formatWhen(record.watchedAt))
                },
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

private val timeFormat = SimpleDateFormat("MM-dd HH:mm", Locale.CHINA)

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
