package app.bilibilisave.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Playback speeds offered in the player. */
val SPEED_OPTIONS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)

/** `mm:ss` under an hour, `h:mm:ss` above. */
fun formatPlayTime(ms: Long): String {
    if (ms <= 0) return "00:00"
    val total = ms / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}

/**
 * Top overlay: back button plus the title, on a gradient so it stays readable over bright video.
 */
@Composable
fun PlayerTopBar(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    listOf(Color.Black.copy(alpha = 0.55f), Color.Transparent),
                ),
            )
            .padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .clickable(onClick = onBack),
            contentAlignment = Alignment.Center,
        ) {
            Text("←", color = Color.White, fontSize = 18.sp)
        }
        Text(
            text = title,
            color = Color.White,
            fontSize = 13.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * Bottom overlay: scrubber, play/pause, danmaku, speed, quality and fullscreen.
 *
 * Drawn by hand instead of using `PlayerView`'s controller so it matches the rest of the UI and
 * so the danmaku layer can sit between the video and the controls.
 */
@Composable
fun PlayerBottomBar(
    isPlaying: Boolean,
    positionMs: Long,
    durationMs: Long,
    bufferedMs: Long,
    isFullscreen: Boolean,
    danmakuEnabled: Boolean,
    qualityLabel: String,
    speed: Float,
    qualities: List<String>,
    selectedQualityIndex: Int,
    scrubbing: Boolean,
    onScrub: (Float) -> Unit,
    onScrubEnd: () -> Unit,
    onPlayPause: () -> Unit,
    onToggleDanmaku: () -> Unit,
    onToggleFullscreen: () -> Unit,
    onSelectQuality: (Int) -> Unit,
    onSelectSpeed: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    listOf(Color.Transparent, Color.Black.copy(alpha = 0.72f)),
                ),
            )
            // Swallow taps on the bar's empty areas so they cannot fall through to the gesture
            // surface underneath and be mistaken for a double-tap (play/pause).
            .pointerInput(Unit) { detectTapGestures(onTap = {}) }
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        val safeDuration = durationMs.coerceAtLeast(1L)
        Slider(
            value = (positionMs.toFloat() / safeDuration).coerceIn(0f, 1f),
            onValueChange = onScrub,
            onValueChangeFinished = onScrubEnd,
            colors = SliderDefaults.colors(
                thumbColor = Color(0xFF00AEEC),
                activeTrackColor = Color(0xFF00AEEC),
                inactiveTrackColor = Color.White.copy(alpha = 0.32f),
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(24.dp),
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            ControlIcon(text = if (isPlaying) "⏸" else "▶", onClick = onPlayPause)

            Text(
                text = "${formatPlayTime(positionMs)} / ${formatPlayTime(durationMs)}",
                color = Color.White.copy(alpha = 0.9f),
                fontSize = 11.sp,
                modifier = Modifier.padding(horizontal = 4.dp),
            )

            Box(modifier = Modifier.weight(1f))

            ControlIcon(
                text = if (danmakuEnabled) "弹" else "禁",
                highlighted = danmakuEnabled,
                onClick = onToggleDanmaku,
            )

            SpeedMenu(current = speed, onSelect = onSelectSpeed)

            QualityMenu(
                label = qualityLabel.ifBlank { "清晰度" },
                options = qualities,
                selectedIndex = selectedQualityIndex,
                onSelect = onSelectQuality,
            )

            ControlIcon(
                text = if (isFullscreen) "⤡" else "⤢",
                onClick = onToggleFullscreen,
            )
        }

        if (scrubbing) {
            Text(
                text = "拖动以跳转 · ${formatPlayTime(positionMs)}",
                color = Color.White,
                fontSize = 11.sp,
                modifier = Modifier.padding(start = 4.dp, top = 2.dp),
            )
        } else if (bufferedMs > positionMs) {
            Text(
                text = "已缓冲 ${formatPlayTime(bufferedMs)}",
                color = Color.White.copy(alpha = 0.6f),
                fontSize = 10.sp,
                modifier = Modifier.padding(start = 4.dp, top = 2.dp),
            )
        }
    }
}

@Composable
private fun ControlIcon(
    text: String,
    onClick: () -> Unit,
    highlighted: Boolean = false,
) {
    Box(
        modifier = Modifier
            .size(34.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = if (highlighted) Color(0xFF00AEEC) else Color.White,
            fontSize = 14.sp,
        )
    }
}

@Composable
private fun SpeedMenu(current: Float, onSelect: (Float) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        Text(
            text = if (current == 1f) "倍速" else "${trimSpeed(current)}x",
            color = Color.White,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .clickable { expanded = true }
                .padding(horizontal = 10.dp, vertical = 8.dp),
        )
        if (expanded) {
            ChoiceDialog(
                title = "播放速度",
                options = SPEED_OPTIONS.map { if (it == 1f) "正常" else "${trimSpeed(it)}x" },
                selectedIndex = SPEED_OPTIONS.indexOf(current).coerceAtLeast(0),
                onDismiss = { expanded = false },
                onSelect = { index ->
                    expanded = false
                    onSelect(SPEED_OPTIONS[index])
                },
            )
        }
    }
}

@Composable
private fun QualityMenu(
    label: String,
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        Text(
            text = label,
            color = Color.White,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .clickable(enabled = options.isNotEmpty()) { expanded = true }
                .padding(horizontal = 10.dp, vertical = 8.dp),
        )
        if (expanded) {
            ChoiceDialog(
                title = "清晰度",
                options = options,
                selectedIndex = selectedIndex,
                onDismiss = { expanded = false },
                onSelect = { index ->
                    expanded = false
                    onSelect(index)
                },
            )
        }
    }
}

/**
 * A plain list dialog rather than a `DropdownMenu`.
 *
 * The anchored dropdown is fiddly inside a fullscreen video surface (it has to find a window
 * token, and any control-bar auto-hide removes the anchor mid-interaction). A dialog is stable,
 * has a large hit area, and matches what Bilibili's own player shows.
 */
@Composable
private fun ChoiceDialog(
    title: String,
    options: List<String>,
    selectedIndex: Int,
    onDismiss: () -> Unit,
    onSelect: (Int) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, fontSize = 15.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column {
                options.forEachIndexed { index, option ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onSelect(index) }
                            .padding(vertical = 10.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = option,
                            fontSize = 14.sp,
                            color = if (index == selectedIndex) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                            modifier = Modifier.weight(1f),
                        )
                        if (index == selectedIndex) {
                            Text("✓", color = MaterialTheme.colorScheme.primary, fontSize = 14.sp)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

/** Center hint used by the brightness/volume/seek gestures. */
@Composable
fun GestureHint(
    text: String,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(Color.Black.copy(alpha = 0.75f))
            .padding(horizontal = 16.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = text, color = Color.White, fontSize = 13.sp)
    }
}

private fun trimSpeed(value: Float): String =
    if (value == value.toInt().toFloat()) value.toInt().toString() else value.toString()
