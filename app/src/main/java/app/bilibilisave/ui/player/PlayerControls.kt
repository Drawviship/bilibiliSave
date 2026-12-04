package app.bilibilisave.ui.player

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.bilibilisave.core.model.VideoPage
import app.bilibilisave.ui.motion.LocalMotion
import app.bilibilisave.ui.motion.Motion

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
 *
 * When the upload has several parts, [pageLabel] ("P2/5") is shown next to the title and
 * [onOpenPages] opens the picker.
 */
@Composable
fun PlayerTopBar(
    title: String,
    onBack: () -> Unit,
    pageLabel: String? = null,
    onOpenPages: (() -> Unit)? = null,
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
        if (pageLabel != null && onOpenPages != null) {
            Box(
                modifier = Modifier
                    .padding(end = 6.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color.White.copy(alpha = 0.18f))
                    .clickable(onClick = onOpenPages)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Text(pageLabel, color = Color.White, fontSize = 11.sp, maxLines = 1)
            }
        }
    }
}

/**
 * Multi-part picker: the parts of a multi-P upload, with the one that is playing highlighted.
 *
 * A dialog rather than an inline strip because a 30-part tutorial would otherwise push the video
 * off the screen.
 */
@Composable
fun PagePickerDialog(
    pages: List<VideoPage>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("共 ${pages.size} P") },
        text = {
            LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                itemsIndexed(pages, key = { index, page -> "${page.cid}_$index" }) { index, page ->
                    val selected = index == selectedIndex
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(6.dp))
                            .background(
                                if (selected) {
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                                } else {
                                    Color.Transparent
                                },
                            )
                            .clickable { onSelect(index) }
                            .padding(horizontal = 10.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "P${page.page.coerceAtLeast(index + 1)}",
                            color = if (selected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.width(40.dp),
                        )
                        Text(
                            text = page.part.ifBlank { "第 ${index + 1} P" },
                            color = if (selected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                            fontSize = 13.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = formatPlayTime(page.duration * 1000),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 11.sp,
                            modifier = Modifier.padding(start = 8.dp),
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        },
    )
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
    isFullscreen: Boolean,
    danmakuEnabled: Boolean,
    qualityLabel: String,
    speed: Float,
    qualities: List<String>,
    selectedQualityIndex: Int,
    onScrub: (Float) -> Unit,
    onScrubEnd: () -> Unit,
    onPlayPause: () -> Unit,
    onToggleDanmaku: () -> Unit,
    onOpenDanmakuSettings: () -> Unit,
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
            .padding(horizontal = 8.dp),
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
                .height(20.dp),
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlyphButton(
                glyph = if (isPlaying) PlayerGlyph.PAUSE else PlayerGlyph.PLAY,
                onClick = onPlayPause,
            )

            Text(
                text = "${formatPlayTime(positionMs)} / ${formatPlayTime(durationMs)}",
                color = Color.White.copy(alpha = 0.92f),
                fontSize = 11.sp,
                modifier = Modifier.padding(start = 2.dp),
            )

            Box(modifier = Modifier.weight(1f))

            // Tap toggles the layer, long-press opens the shielding sheet. Keeping the switch
            // and the settings in separate gestures is how the official player does it: a tap
            // should not cost a sheet round-trip just to mute the danmaku.
            // Two controls, two intents: the 弹/禁 pill toggles the layer, the gear next to it
            // opens the shielding sheet. Long-press on the pill is kept as a shortcut.
            ControlIcon(
                text = if (danmakuEnabled) "弹" else "禁",
                highlighted = danmakuEnabled,
                onClick = onToggleDanmaku,
                onLongClick = onOpenDanmakuSettings,
            )
            GlyphButton(
                glyph = PlayerGlyph.SETTINGS,
                onClick = onOpenDanmakuSettings,
            )

            SpeedMenu(current = speed, onSelect = onSelectSpeed)

            QualityMenu(
                label = qualityLabel.ifBlank { "清晰度" },
                options = qualities,
                selectedIndex = selectedQualityIndex,
                onSelect = onSelectQuality,
            )

            GlyphButton(
                glyph = if (isFullscreen) PlayerGlyph.EXIT_FULLSCREEN else PlayerGlyph.FULLSCREEN,
                onClick = onToggleFullscreen,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ControlIcon(
    text: String,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    highlighted: Boolean = false,
) {
    Box(
        modifier = Modifier
            .size(34.dp)
            .clip(CircleShape)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = if (highlighted) Color(0xFF00AEEC) else Color.White,
            fontSize = 14.sp,
        )
    }
}

/**
 * Player glyphs are drawn on a canvas instead of being text.
 *
 * `⏸` (U+23F8) and `▶` (U+25B6) fall into different Android fonts — the pause sign renders as a
 * coloured emoji square while play renders as a monochrome triangle, so the two buttons never
 * looked like a pair. Drawing both from the same 20dp box with the same fill and corner radius
 * makes them visually identical.
 */
private enum class PlayerGlyph { PLAY, PAUSE, FULLSCREEN, EXIT_FULLSCREEN, SETTINGS }

@Composable
private fun GlyphButton(
    glyph: PlayerGlyph,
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
        val tint = if (highlighted) ACCENT else Color.White
        Canvas(modifier = Modifier.size(20.dp)) {
            drawPlayerGlyph(glyph, tint)
        }
    }
}

private fun DrawScope.drawPlayerGlyph(glyph: PlayerGlyph, tint: Color) {
    val w = size.width
    val h = size.height
    when (glyph) {
        PlayerGlyph.PLAY -> {
            val path = Path().apply {
                moveTo(w * 0.30f, h * 0.14f)
                lineTo(w * 0.86f, h * 0.50f)
                lineTo(w * 0.30f, h * 0.86f)
                close()
            }
            drawPath(path, tint)
        }

        PlayerGlyph.PAUSE -> {
            val barWidth = w * 0.18f
            val corner = CornerRadius(barWidth * 0.34f)
            val top = h * 0.14f
            val barHeight = h * 0.72f
            // Two bars symmetric around the centre, with the same total width as the triangle.
            drawRoundRect(
                color = tint,
                topLeft = Offset(w * 0.26f, top),
                size = Size(barWidth, barHeight),
                cornerRadius = corner,
            )
            drawRoundRect(
                color = tint,
                topLeft = Offset(w * 0.56f, top),
                size = Size(barWidth, barHeight),
                cornerRadius = corner,
            )
        }

        PlayerGlyph.FULLSCREEN, PlayerGlyph.EXIT_FULLSCREEN -> {
            // Four corner brackets; "in" points outward (expand), "out" points inward.
            val arm = w * 0.26f
            val stroke = w * 0.11f
            val inset = w * 0.06f
            val near = inset
            val far = w - inset
            val dir = if (glyph == PlayerGlyph.FULLSCREEN) 1f else -1f
            val corners = listOf(
                // x, y, dx, dy
                floatArrayOf(near, near, 1f, 1f),
                floatArrayOf(far, near, -1f, 1f),
                floatArrayOf(near, far, 1f, -1f),
                floatArrayOf(far, far, -1f, -1f),
            )
            for (corner in corners) {
                val x = corner[0]
                val y = corner[1]
                val dx = corner[2] * dir
                val dy = corner[3] * dir
                drawLine(
                    color = tint,
                    start = Offset(x, y),
                    end = Offset(x + arm * dx, y),
                    strokeWidth = stroke,
                    cap = StrokeCap.Round,
                )
                drawLine(
                    color = tint,
                    start = Offset(x, y),
                    end = Offset(x, y + arm * dy),
                    strokeWidth = stroke,
                    cap = StrokeCap.Round,
                )
            }
        }

        PlayerGlyph.SETTINGS -> {
            // A gear drawn from eight teeth plus two rings: the material-icons artifact is not a
            // dependency of this app, and a text "⚙" falls into the emoji font (coloured, wrong
            // weight) on exactly the devices this player targets.
            val cx = w / 2f
            val cy = h / 2f
            val ring = w * 0.30f
            val toothWidth = w * 0.11f
            val toothHeight = w * 0.16f
            repeat(8) { index ->
                rotate(degrees = index * 45f, pivot = Offset(cx, cy)) {
                    drawRoundRect(
                        color = tint,
                        topLeft = Offset(cx - toothWidth / 2f, cy - ring - toothHeight * 0.62f),
                        size = Size(toothWidth, toothHeight),
                        cornerRadius = CornerRadius(toothWidth * 0.28f),
                    )
                }
            }
            drawCircle(
                color = tint,
                radius = ring,
                center = Offset(cx, cy),
                style = Stroke(width = w * 0.13f),
            )
            drawCircle(
                color = tint,
                radius = w * 0.13f,
                center = Offset(cx, cy),
            )
        }
    }
}

/** Bilibili's own accent blue. */
private val ACCENT = Color(0xFF00AEEC)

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

/**
 * Shown over the video while the manifest is resolving or the decoder has no data yet.
 *
 * Without this the player is just a black rectangle for however long the request takes, which
 * reads as "the app froze".
 */
@Composable
fun PlayerLoadingOverlay(text: String, modifier: Modifier = Modifier) {
    val motion = LocalMotion.current
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Color.Black.copy(alpha = 0.5f))
            .padding(horizontal = 18.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(22.dp),
            strokeWidth = 2.dp,
            color = ACCENT,
        )
        Spacer(Modifier.height(8.dp))
        // "解析播放地址" → "缓冲中" is a state change, not a new message arriving; cross-fading it
        // avoids the label blinking between the two on a slow network.
        Crossfade(
            targetState = text,
            animationSpec = motion.tweenSpec(Motion.Standard, easing = Motion.Eased),
            label = "loadingLabel",
        ) { label ->
            Text(text = label, color = Color.White.copy(alpha = 0.9f), fontSize = 11.sp)
        }
    }
}

/**
 * "3x 倍速" pill shown in the corner while a long-press boosts playback.
 *
 * The breathing scale lives inside `graphicsLayer` so the animation never triggers composition;
 * only the layer is re-evaluated each frame.
 */
@Composable
fun BoostBadge(modifier: Modifier = Modifier) {
    var phase by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        while (true) {
            withFrameNanos { }
            phase = (phase + 0.14f) % 6.2831855f
        }
    }
    val accent = MaterialTheme.colorScheme.primary
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(Color.Black.copy(alpha = 0.5f))
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The arrows chase each other instead of the whole pill scaling: motion stays inside the
        // badge, so nothing jumps around the picture.
        repeat(2) { index ->
            Text(
                text = "▶",
                color = accent,
                fontSize = 9.sp,
                modifier = Modifier.graphicsLayer {
                    val wave = kotlin.math.sin(phase + index * 1.1f)
                    alpha = 0.3f + 0.7f * ((wave + 1f) / 2f)
                },
            )
        }
        Spacer(Modifier.width(6.dp))
        Text(
            text = "3x 倍速",
            color = Color.White,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

/** Center hint used by the brightness/volume/seek gestures. */
@Composable
fun GestureHint(
    text: String,
    modifier: Modifier = Modifier,
) {    Box(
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
