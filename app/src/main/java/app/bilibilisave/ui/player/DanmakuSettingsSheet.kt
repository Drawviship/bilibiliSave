package app.bilibilisave.ui.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.bilibilisave.core.model.DanmakuFilter
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Danmaku settings, shaped like the official player's 弹幕设置 sheet.
 *
 * The "屏蔽等级" slider is the quality-weight filter: Bilibili scores every danmaku 0-10 on the
 * server (content/semantics, what its own 智能云屏蔽 uses) and the API ships that score. It is not
 * the sender's account level — that is never sent — so the copy here talks about 弹幕等级/质量分
 * instead of "Lv6 users".
 *
 * The sheet edits a local copy and only pushes changes on release / after a short idle, because a
 * filter change re-filters tens of thousands of comments and dragging a slider must not do that
 * on every pixel.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DanmakuSettingsSheet(
    visible: Boolean,
    enabled: Boolean,
    filter: DanmakuFilter,
    onEnabledChange: (Boolean) -> Unit,
    onFilterChange: (DanmakuFilter) -> Unit,
    onDismiss: () -> Unit,
) {
    if (!visible) return

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val hide: () -> Unit = {
        scope.launch { sheetState.hide() }.invokeOnCompletion {
            if (!sheetState.isVisible) onDismiss()
        }
    }

    // The slider edits locally and commits on release; `remember(filter.minWeight)` re-syncs it
    // when the value changes from outside (e.g. the sheet is reopened after a reset).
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

    ModalBottomSheet(
        onDismissRequest = hide,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "弹幕设置",
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("显示弹幕", fontSize = 14.sp)
                    Text(
                        text = "关闭后不绘制弹幕层",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = enabled, onCheckedChange = onEnabledChange)
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))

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
                    label = { Text("滚动弹幕", fontSize = 12.sp) },
                )
                FilterChip(
                    selected = filter.hideTop,
                    onClick = { onFilterChange(filter.copy(hideTop = !filter.hideTop)) },
                    label = { Text("顶部弹幕", fontSize = 12.sp) },
                )
                FilterChip(
                    selected = filter.hideBottom,
                    onClick = { onFilterChange(filter.copy(hideBottom = !filter.hideBottom)) },
                    label = { Text("底部弹幕", fontSize = 12.sp) },
                )
            }

            Text("关键词屏蔽", fontSize = 14.sp)
            OutlinedTextField(
                value = keywordText,
                onValueChange = { keywordText = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("用逗号分隔，命中即屏蔽", fontSize = 12.sp) },
                textStyle = MaterialTheme.typography.bodyMedium,
                shape = RoundedCornerShape(10.dp),
                minLines = 1,
                maxLines = 3,
                singleLine = false,
            )
            Text(
                text = "例如：剧透, 打call。修改后自动生效。",
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
