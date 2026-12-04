package app.bilibilisave.ui.motion

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.math.sin

/**
 * Press feedback for cards and rows.
 *
 * A 3% scale with a non-bouncy spring: any overshoot here reads as the card "rubber-banding"
 * under the finger, which is the most common way press feedback turns from crisp into cheap. The
 * scale is written inside `graphicsLayer`, so pressing re-rasters a layer instead of recomposing
 * the item.
 */
@Composable
fun Modifier.pressScale(
    interactionSource: InteractionSource,
    pressedScale: Float = 0.97f,
): Modifier {
    val motion = LocalMotion.current
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && motion.animated) pressedScale else 1f,
        animationSpec = if (!motion.animated) {
            snap()
        } else {
            // Down is a short tween (immediate response), up is a spring that settles without
            // crossing 1.0 — both feel like the surface itself moved.
            if (pressed) {
                motion.tweenSpec(Motion.Tap, easing = Motion.Accelerate)
            } else {
                spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium)
            }
        },
        label = "pressScale",
    )
    return graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/**
 * Fades + lifts its content into place once, offset by [index] so a screenful of rows cascades.
 *
 * Deliberately restrained: 10dp of travel, alpha and offset share one duration and one curve (two
 * different timings made each row look like it was floating separately), and only the first
 * [maxStaggered] items are staggered at all. Items past the cap appear immediately, which keeps
 * `loadMore` from re-animating half the grid.
 */
@Composable
fun StaggeredEnter(
    index: Int,
    modifier: Modifier = Modifier,
    distance: Dp = 10.dp,
    scaleFrom: Float = 1f,
    stepMs: Int = 18,
    maxStaggered: Int = 8,
    content: @Composable () -> Unit,
) {
    val motion = LocalMotion.current
    // `rememberSaveable` (not `remember`) is what keeps a card from re-playing its entrance every
    // time it scrolls out of the viewport and back: lazy layouts dispose the item's composition
    // but keep its saved state under the item key.
    var shown by rememberSaveable { mutableStateOf(!motion.animated) }

    LaunchedEffect(motion.animated) {
        if (shown) return@LaunchedEffect
        delay(motion.stagger(index, stepMs, maxStaggered).toLong())
        shown = true
    }

    val progress by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = motion.tweenSpec(Motion.Standard, easing = Motion.Decelerate),
        label = "enterProgress",
    )

    Box(
        modifier = modifier.graphicsLayer {
            alpha = progress
            translationY = (1f - progress) * distance.toPx()
            if (scaleFrom != 1f) {
                val scale = scaleFrom + (1f - scaleFrom) * progress
                scaleX = scale
                scaleY = scale
            }
        },
    ) {
        content()
    }
}

/**
 * A sweeping highlight for loading placeholders.
 *
 * Skeleton screens instead of a spinner: a two-column grid of grey blocks tells the user what is
 * coming (video covers plus two lines of title) and, unlike a centred spinner, does not make the
 * layout jump when the real content lands. The gradient travels inside `onDrawBehind`, so each
 * frame only invalidates the draw phase.
 */
@Composable
fun Modifier.shimmer(shape: Shape = RoundedCornerShape(8.dp)): Modifier = composed {
    val motion = LocalMotion.current
    val base = MaterialTheme.colorScheme.surfaceVariant
    val highlight = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f)

    if (!motion.animated) {
        background(base, shape)
    } else {
        val transition = rememberInfiniteTransition(label = "shimmer")
        val head by transition.animateFloat(
            initialValue = -0.5f,
            targetValue = 1.5f,
            animationSpec = infiniteRepeatable(
                animation = tween(
                    durationMillis = motion.duration(1250),
                    easing = LinearEasing,
                ),
            ),
            label = "shimmerHead",
        )
        clip(shape).drawWithCache {
            val width = size.width
            val band = width * 0.6f
            val colors = listOf(Color.Transparent, highlight, Color.Transparent)
            onDrawBehind {
                drawRect(base)
                drawRect(
                    brush = Brush.linearGradient(
                        colors = colors,
                        start = Offset(head * width - band, 0f),
                        end = Offset(head * width + band, 0f),
                    ),
                )
            }
        }
    }
}

/** A single shimmering placeholder block. */
@Composable
fun ShimmerBlock(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(8.dp),
) {
    Box(modifier = modifier.shimmer(shape))
}

/**
 * Three dots breathing in sequence — the "something is happening" mark used where a spinner would
 * be too heavy (inline reply loading, cache-page download notice).
 */
@Composable
fun BouncingDots(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
    dotSize: Dp = 4.dp,
    spacing: Dp = 4.dp,
) {
    val motion = LocalMotion.current
    var phase by remember { mutableFloatStateOf(0f) }

    if (!motion.animated) {
        Row(modifier, horizontalArrangement = Arrangement.spacedBy(spacing)) {
            repeat(3) { Box(Modifier.size(dotSize).background(color, CircleShape)) }
        }
        return
    }

    LaunchedEffect(Unit) {
        while (true) {
            withFrameNanos { }
            phase = (phase + 0.12f) % (2f * PI_F)
        }
    }

    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(spacing),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(3) { index ->
            Box(
                Modifier
                    .size(dotSize)
                    .graphicsLayer {
                        val wave = sin(phase + index * 0.85f)
                        translationY = -wave * 2.2.dp.toPx()
                        alpha = 0.35f + 0.65f * ((wave + 1f) / 2f)
                    }
                    .background(color, CircleShape),
            )
        }
    }
}

private const val PI_F = 6.2831855f
