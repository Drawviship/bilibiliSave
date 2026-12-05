package app.bilibilisave.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.bilibilisave.core.net.BiliApiException
import app.bilibilisave.data.AccountStore
import app.bilibilisave.di.ServiceLocator
import app.bilibilisave.ui.components.VecIcon
import app.bilibilisave.ui.components.VecPaths
import kotlinx.coroutines.launch

/**
 * 关注 / 已关注 for the uploader of the open video.
 *
 * Deliberately sits on the uploader row rather than in the action bar: following is a *relation to
 * the author*, while like/coin/favorite/watch-later are *things done to this video*. Putting them
 * in one row made 关注 look like a sixth reaction and left it without an icon to match.
 *
 * Renders nothing when logged out, when the uploader is the viewer, or while the current relation
 * is unknown — a wrong 已关注 is worse than no button at all.
 */
@Composable
fun FollowButton(
    upMid: Long,
    modifier: Modifier = Modifier,
) {
    val account by AccountStore.account.collectAsState()
    val loggedIn = account.mid > 0
    if (!loggedIn || upMid <= 0 || upMid == account.mid) return

    var followed by remember(upMid) { mutableStateOf<Boolean?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(upMid, loggedIn) {
        followed = ServiceLocator.api.relationState(upMid)?.let { it == 2 || it == 6 }
    }

    // Unknown state: keep the row stable with an invisible placeholder instead of a jumping layout.
    if (followed == null) {
        Spacer(modifier.width(56.dp))
        return
    }

    val isFollowing = followed == true
    // Sized to sit on the uploader text's baseline, not above it: the name is 12sp, so the capsule
    // uses matching text, a 10dp glyph and 2dp vertical padding. The earlier 13dp glyph with 3dp
    // padding made the button taller than the line and it visually dominated the title.
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(
                if (isFollowing) {
                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                } else {
                    Color.Transparent
                },
            )
            .border(
                width = 0.8.dp,
                color = if (isFollowing) {
                    MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)
                } else {
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
                },
                shape = RoundedCornerShape(10.dp),
            )
            .clickable(enabled = !busy) {
                val target = !isFollowing
                scope.launch {
                    busy = true
                    followed = target
                    runCatching { ServiceLocator.api.relationModify(upMid, follow = target) }
                        .onFailure { throwable ->
                            followed = isFollowing
                            if (throwable is BiliApiException && throwable.isRiskControlled) {
                                // Surfaced by the caller's own notice line; nothing else to do.
                            }
                        }
                    busy = false
                }
            }
            .padding(horizontal = 7.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        VecIcon(
            pathData = if (isFollowing) VecPaths.CHECK else VecPaths.ADD,
            tint = if (isFollowing) {
                MaterialTheme.colorScheme.onSurfaceVariant
            } else {
                MaterialTheme.colorScheme.primary
            },
            size = 9.dp,
        )
        Spacer(modifier.width(2.dp))
        Text(
            text = if (busy) "…" else if (isFollowing) "已关注" else "关注",
            color = if (isFollowing) {
                MaterialTheme.colorScheme.onSurfaceVariant
            } else {
                MaterialTheme.colorScheme.primary
            },
            fontSize = 10.sp,
            lineHeight = 12.sp,
            fontWeight = FontWeight.Normal,
        )
    }
}
