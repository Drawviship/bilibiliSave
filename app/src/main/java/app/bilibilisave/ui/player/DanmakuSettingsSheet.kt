package app.bilibilisave.ui.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.bilibilisave.core.model.DanmakuFilter
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/**
 * The controls themselves, shared by the portrait dialog and the landscape side panel.
 *
 * Caller owns the height: this column only scrolls. The slider edits locally and commits on
 * release; a filter change re-filters tens of thousands of comments, which must not happen on
 * every pixel of a drag.
 *
 * The "屏蔽等级" slider is the quality-weight filter: Bilibili scores every danmaku 0-10 on the
 * server (content/semantics, what its own 智能云屏蔽 uses) and the API ships that score. It is not
 * the sender's account level — that is never sent — so the copy talks about 弹幕等级/质量分.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DanmakuSettingsContent(
    filter: DanmakuFilter,
    onFilterChange: (DanmakuFilter) -> Unit,
    modifier: Modifier = Modifier,
) {
    var level by remember(filter.minWeight) { mutableFloatStateOf(filter.minWeight.toFloat()) }
    var keywordText by remember { mutableStateOf(filter.keywords.joinToString(", ")) }
    // The keyword debounce must commit into the *current* filter, not the one captured when the
    // effect launched, or toggling a type chip while typing would be undone.
    val latestFilter by rememberUpdatedState(filter)

    LaunchedEffect(keywordText) {
        delay(450)
        val parsed = keywordText
            .split(',', '，', '\n', ';', '；')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (parsed != latestFilter.keywords) {
            onFilterChange(latestFilter.copy(keywords = parsed))
        }
    }

    Column(
        modifier = modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("屏蔽等级", fontSize = 14.sp)
        Text(
            text = "B 站给每条弹幕一个 0–10 的内容质量分（越高越不容易被折叠），" +
                "低于所选分的弹幕不显示。这是弹幕本身的分级，不是发送者账号等级。",
            fontSize = 11.sp,
            lineHeight = 16.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Slider(
                value = level,
                onValueChange = { level = it },
                valueRange = 0f..DanmakuFilter.MAX_WEIGHT.toFloat(),
                steps = DanmakuFilter.MAX_WEIGHT - 1,
                onValueChangeFinished = {
                    val next = level.roundToInt()
                    if (next != filter.minWeight) {
                        onFilterChange(filter.copy(minWeight = next))
                    }
                },
                modifier = Modifier.weight(1f),
            )
            Text(
                text = if (level.roundToInt() <= 0) "不屏蔽" else "≥ ${level.roundToInt()}",
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 8.dp),
            )
        }

        Text("屏蔽类型", fontSize = 14.sp)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = filter.hideScroll,
                onClick = { onFilterChange(filter.copy(hideScroll = !filter.hideScroll)) },
                label = { Text("滚动", fontSize = 12.sp) },
            )
            FilterChip(
                selected = filter.hideTop,
                onClick = { onFilterChange(filter.copy(hideTop = !filter.hideTop)) },
                label = { Text("顶部", fontSize = 12.sp) },
            )
            FilterChip(
                selected = filter.hideBottom,
                onClick = { onFilterChange(filter.copy(hideBottom = !filter.hideBottom)) },
                label = { Text("底部", fontSize = 12.sp) },
            )
        }

        Text("关键词屏蔽", fontSize = 14.sp)
        OutlinedTextField(
            value = keywordText,
            onValueChange = { keywordText = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("逗号分隔，命中即屏蔽", fontSize = 12.sp) },
            shape = RoundedCornerShape(10.dp),
            minLines = 1,
            maxLines = 3,
        )
        Text(
            text = "例如：剧透, 打call。修改后自动生效。",
            fontSize = 10.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * Portrait / non-fullscreen entry point: a dialog whose middle section scrolls.
 *
 * A dialog rather than `ModalBottomSheet` because the sheet stops at its partially-expanded height
 * on Material 3 1.5 (`skipPartiallyExpanded` is deprecated and no longer guarantees full height),
 * which put the lower controls below the window where they could not be tapped.
 */
@Composable
fun DanmakuSettingsDialog(
    filter: DanmakuFilter,
    onFilterChange: (DanmakuFilter) -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surface,
            contentColor = MaterialTheme.colorScheme.onSurface,
            tonalElevation = 6.dp,
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .widthIn(max = 440.dp)
                .fillMaxHeight(0.86f),
        ) {
            Column(modifier = Modifier.fillMaxHeight()) {
                Column(modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp)) {
                    Text("弹幕屏蔽设置", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Text(
                        text = "点「弹」只开关弹幕；点旁边的齿轮打开这里",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                DanmakuSettingsContent(
                    filter = filter,
                    onFilterChange = onFilterChange,
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("完成", fontWeight = FontWeight.Medium)
                    }
                }
            }
        }
    }
}

/**
 * Landscape / fullscreen entry point: a translucent panel docked to the right edge.
 *
 * A dialog window covers the whole video and leaves a black band on the left, which is exactly what
 * fullscreen playback does not want. This panel is drawn inside the player surface instead: the
 * video keeps playing on the left, the panel slides in from the right and only dims what is under
 * it (95% surface, so the picture still shows through).
 */
@Composable
fun DanmakuSettingsPanel(
    filter: DanmakuFilter,
    onFilterChange: (DanmakuFilter) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.95f),
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = 8.dp,
        shape = RoundedCornerShape(topStart = 16.dp, bottomStart = 16.dp),
        modifier = modifier,
    ) {
        Column(modifier = Modifier.fillMaxHeight()) {
            Column(modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp)) {
                Text("弹幕屏蔽设置", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Text(
                    text = "点「弹」开关弹幕；点齿轮打开这里",
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            DanmakuSettingsContent(
                filter = filter,
                onFilterChange = onFilterChange,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = onDismiss) {
                    Text("完成", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}
