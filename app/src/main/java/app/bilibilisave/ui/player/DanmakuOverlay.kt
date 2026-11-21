package app.bilibilisave.ui.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
import app.bilibilisave.core.model.DanmakuElem

/** How long a scrolling comment takes to cross the screen. */
private const val SCROLL_DURATION_MS = 8000L

/** How long a top/bottom pinned comment stays. */
private const val PINNED_DURATION_MS = 4500L

/** Fraction of the usable player height taken by scrolling comments. */
private const val SCROLL_AREA_RATIO = 0.9f

private const val LANE_SPACING_RATIO = 1.35f

/** Fraction of the player height left free at the top (keeps comments off the control bar). */
private const val TOP_INSET_RATIO = 0.07f

/**
 * Danmaku renderer.
 *
 * Rather than a third-party danmaku view, this draws directly on a Compose canvas driven by
 * [withFrameNanos], reading the player position through [positionProvider]. That keeps the
 * comments exactly in sync with the decoder clock (including after seeks), which a
 * time-based animation system cannot guarantee.
 *
 * Only scrolling (mode 1-3/6) and pinned top/bottom (5/4) comments are drawn; advanced,
 * scripted and BAS comments would each need their own engine.
 */
@Composable
fun DanmakuOverlay(
    items: List<DanmakuElem>,
    positionProvider: () -> Long,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    /**
     * Height of the system status bar / display cutout in pixels. The video is drawn under them
     * (immersive), so the first lane has to start below them or comments vanish behind the
     * punch-hole camera.
     */
    topInsetPx: Float = 0f,
) {
    if (!enabled || items.isEmpty()) return

    val measurer = rememberTextMeasurer(cacheSize = 512)
    val densityScale = LocalDensity.current.density
    var positionMs by remember { mutableLongStateOf(0L) }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val widthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val heightPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        // Keep the first lane clear of the status bar / punch-hole, the same way Bilibili
        // offsets its own danmaku layer instead of drawing at y = 0.
        val topInset = maxOf(topInsetPx, heightPx * TOP_INSET_RATIO)

        // Lane assignment only needs a rough text width, so an estimate keeps it O(n) and lets
        // the actual measurement happen lazily during drawing (cached inside the measurer).
        val prepared = remember(items, widthPx, heightPx, topInset) {
            assignLanes(items, widthPx, heightPx, densityScale, topInset)
        }

        LaunchedEffect(items) {
            while (true) {
                withFrameNanos { }
                positionMs = positionProvider()
            }
        }

        val now = positionMs
        Canvas(modifier = Modifier.fillMaxSize()) {
            // Only walk the comments inside the current time window. A densely commented video
            // has thousands of entries; iterating all of them every frame is what made playback
            // stutter once cached videos started loading their full danmaku set.
            val from = lowerBound(prepared, now - WINDOW_MS)
            val to = lowerBound(prepared, now + 1L)
            for (index in from until to) {
                val entry = prepared[index]
                val elapsed = now - entry.elem.progressMs
                if (elapsed < 0) continue

                if (entry.isPinned) {
                    if (elapsed > PINNED_DURATION_MS) continue
                    val layout = measure(measurer, entry.elem, entry.textSizeSp)
                    val x = (widthPx - layout.size.width) / 2f
                    val y = if (entry.elem.isTop) {
                        topInset + entry.lane * entry.laneHeightPx
                    } else {
                        heightPx - (entry.lane + 1) * entry.laneHeightPx
                    }
                    drawComment(layout, x, y)
                } else {
                    if (elapsed > SCROLL_DURATION_MS) continue
                    val layout = measure(measurer, entry.elem, entry.textSizeSp)
                    val travel = widthPx + layout.size.width
                    val progress = elapsed.toFloat() / SCROLL_DURATION_MS
                    val x = widthPx - progress * travel
                    val y = topInset + entry.lane * entry.laneHeightPx
                    if (x + layout.size.width < 0f) continue
                    drawComment(layout, x, y)
                }
            }
        }
    }
}

/** Draws with a cheap 1px black outline so light-coloured comments stay readable on video. */
private fun DrawScope.drawComment(layout: TextLayoutResult, x: Float, y: Float) {
    val outline = Color.Black.copy(alpha = 0.75f)
    val r = 1.2f
    drawText(layout, color = outline, topLeft = Offset(x - r, y))
    drawText(layout, color = outline, topLeft = Offset(x + r, y))
    drawText(layout, color = outline, topLeft = Offset(x, y - r))
    drawText(layout, color = outline, topLeft = Offset(x, y + r))
    drawText(layout, topLeft = Offset(x, y))
}

private fun measure(measurer: TextMeasurer, elem: DanmakuElem, textSizeSp: Float): TextLayoutResult =
    measurer.measure(
        text = AnnotatedString(elem.content),
        style = TextStyle(
            fontSize = textSizeSp.sp,
            fontWeight = FontWeight.Medium,
            color = Color(0xFF000000L.toInt() or (elem.color and 0xFFFFFF)),
        ),
    )

private class PreparedComment(
    val elem: DanmakuElem,
    val lane: Int,
    val laneHeightPx: Float,
    val textSizeSp: Float,
) {
    val isPinned: Boolean get() = elem.isTop || elem.isBottom
}

/** Anything older than a full scroll duration can no longer be on screen. */
private val WINDOW_MS = maxOf(SCROLL_DURATION_MS, PINNED_DURATION_MS)

/**
 * First index whose `progressMs >= timeMs`. [list] is sorted by `progressMs`, so this turns the
 * per-frame draw into a bounded slice instead of a full scan.
 */
private fun lowerBound(list: List<PreparedComment>, timeMs: Long): Int {
    var low = 0
    var high = list.size
    while (low < high) {
        val mid = (low + high) ushr 1
        if (list[mid].elem.progressMs < timeMs) low = mid + 1 else high = mid
    }
    return low
}

/**
 * One horizontal track of scrolling comments.
 *
 * The "is it free again" test is the classic no-overshoot condition: a new comment must not
 * catch up with the previous one before *that* one leaves the screen. With a fixed screen width
 * `W`, duration `T`, previous width `w1` and new width `w2`, the previous comment needs
 * `T * w2 / (W + w1)` milliseconds of head start. Using the *new* width in the numerator is what
 * stops long comments from rear-ending short ones (a constant gap cannot).
 */
private class Lane {
    private var lastStartMs = Long.MIN_VALUE
    private var lastWidthPx = 0f

    fun freeAt(newWidthPx: Float, screenWidthPx: Float, durationMs: Long): Long {
        if (lastWidthPx <= 0f) return Long.MIN_VALUE
        val needed = durationMs * newWidthPx / (screenWidthPx + lastWidthPx)
        return lastStartMs + needed.toLong()
    }

    fun occupy(startMs: Long, widthPx: Float) {
        lastStartMs = startMs
        lastWidthPx = widthPx
    }
}

/**
 * Greedy lane packing: every comment takes the first lane it cannot collide in, and is dropped
 * when all lanes are busy. Dropping is deliberate — a densely commented video has thousands of
 * entries, and stacking them on top of each other is unreadable.
 */
private fun assignLanes(
    items: List<DanmakuElem>,
    widthPx: Float,
    heightPx: Float,
    densityScale: Float,
    topInsetPx: Float,
): List<PreparedComment> {
    val renderable = items.filter { it.isRenderable }.sortedBy { it.progressMs }
    if (renderable.isEmpty()) return emptyList()

    val baseTextSp = BASE_TEXT_SP
    val baseTextPx = baseTextSp * densityScale
    val laneHeightPx = baseTextPx * LANE_SPACING_RATIO

    val usableHeight = (heightPx - topInsetPx).coerceAtLeast(laneHeightPx)
    val scrollLaneCount = ((usableHeight * SCROLL_AREA_RATIO) / laneHeightPx)
        .toInt()
        .coerceIn(1, 18)
    val pinnedLaneCount = 4

    val scrollLanes = Array(scrollLaneCount) { Lane() }
    val topFreeAt = LongArray(pinnedLaneCount) { Long.MIN_VALUE }
    val bottomFreeAt = LongArray(pinnedLaneCount) { Long.MIN_VALUE }

    val result = ArrayList<PreparedComment>(renderable.size)

    for (elem in renderable) {
        val textSizeSp = baseTextSp * (elem.fontSize.coerceIn(18, 36) / 25f)
        if (elem.isScrolling) {
            // Rough width estimate: CJK glyphs are ~1em wide, latin ~0.55em.
            val estimatedWidth = estimateWidth(elem.content, textSizeSp * densityScale)
            val lane = scrollLanes.indexOfFirst {
                it.freeAt(estimatedWidth, widthPx, SCROLL_DURATION_MS) <= elem.progressMs
            }
            if (lane < 0) continue
            scrollLanes[lane].occupy(elem.progressMs, estimatedWidth)
            result += PreparedComment(elem, lane, laneHeightPx, textSizeSp)
        } else {
            val freeAt = if (elem.isTop) topFreeAt else bottomFreeAt
            val lane = freeAt.indexOfFirst { it <= elem.progressMs }
            if (lane < 0) continue
            freeAt[lane] = elem.progressMs + PINNED_DURATION_MS
            result += PreparedComment(elem, lane, laneHeightPx, textSizeSp)
        }
    }
    return result
}

private fun estimateWidth(content: String, textSizePx: Float): Float {
    var width = 0f
    for (ch in content) {
        width += if (ch.code > 0x2E80) textSizePx else textSizePx * 0.55f
    }
    return width
}

/**
 * Base danmaku font size in sp. 12sp at 1080p is roughly the 26-30px Bilibili uses; going larger
 * cuts the number of lanes enough that dense videos turn into a wall of dropped comments.
 */
private const val BASE_TEXT_SP = 12f
