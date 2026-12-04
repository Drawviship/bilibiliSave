package app.bilibilisave.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.bilibilisave.media.cache.DownloadMeter
import app.bilibilisave.ui.motion.LocalMotion
import app.bilibilisave.ui.motion.Motion
import kotlinx.coroutines.delay

/** One sample of the prefetcher's throughput, polled while a screen is visible. */
data class DownloadSpeed(
    val active: Boolean,
    val bytesPerSecond: Long,
    val doneBytes: Long = 0L,
    val totalBytes: Long = 0L,
) {
    val text: String get() = formatSpeed(bytesPerSecond)

    /** "12.3 MB / 48.0 MB", or null while the track sizes are still unknown. */
    val progressText: String?
        get() = if (totalBytes <= 0L) null else "${formatBytes(doneBytes)} / ${formatBytes(totalBytes)}"

    val fraction: Float
        get() = if (totalBytes <= 0L) 0f else (doneBytes.toFloat() / totalBytes).coerceIn(0f, 1f)
}

/**
 * Polls [DownloadMeter] instead of being pushed a value from the worker: the worker lives in a
 * WorkManager thread with no reference to the composition, and a once-per-second read of two
 * volatile fields costs nothing next to a 1 MB/s download.
 */
@Composable
fun rememberDownloadSpeed(): DownloadSpeed {
    var active by remember { mutableStateOf(DownloadMeter.isActive) }
    var speed by remember { mutableLongStateOf(DownloadMeter.bytesPerSecond()) }
    var done by remember { mutableLongStateOf(0L) }
    var total by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        while (true) {
            active = DownloadMeter.isActive
            speed = DownloadMeter.bytesPerSecond()
            val progress = DownloadMeter.progress()
            done = progress?.doneBytes ?: 0L
            total = progress?.totalBytes ?: 0L
            delay(700)
        }
    }
    return DownloadSpeed(active, speed, done, total)
}

/**
 * Small "↓ 3.2 MB/s" pill. Renders nothing when the prefetcher is idle, so the feed header does
 * not reserve space for a value that is zero most of the time.
 */
@Composable
fun DownloadSpeedBadge(modifier: Modifier = Modifier) {
    val speed = rememberDownloadSpeed()
    val motion = LocalMotion.current
    // Animate in/out instead of adding and removing the pill: a badge that pops into the app bar
    // shifts the title next to it. Growing it from 80% makes the header reflow smoothly.
    AnimatedVisibility(
        visible = speed.active,
        enter = fadeIn(motion.tweenSpec(Motion.Quick)) +
            scaleIn(motion.tweenSpec(Motion.Standard, easing = Motion.Decelerate), initialScale = 0.8f),
        exit = fadeOut(motion.tweenSpec(Motion.Standard)) +
            scaleOut(motion.tweenSpec(Motion.Quick, easing = Motion.Accelerate), targetScale = 0.86f),
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier
                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(50))
                .padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "↓ ${speed.text}",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}
