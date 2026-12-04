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
import kotlinx.coroutines.delay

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
 * While paused the comments do not move, so the canvas only needs to refresh when the position
 * changed (seek, scrub). Ten refreshes a second keeps the picture correct without the per-frame
 * redraw that made a paused player burn CPU on 120 Hz screens.
 */
private const val PAUSED_REFRESH_MS = 100L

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
     * False while paused or buffering. The per-frame loop then degrades to a slow poll, because
     * nothing on screen is moving: the old unconditional loop kept invalidating the canvas at
     * the display refresh rate even with playback stopped.
     */
    isPlaying: Boolean = true,
    /**
     * Height of the system status bar / display cutout in pixels. The video is drawn under them
     * (immersive), so the first lane has to start below them or comments vanish behind the
     * punch-hole camera.
     */
    topInsetPx: Float = 0f,
) {
    if (!enabled || items.isEmpty()) return

    val measurer = rememberTextMeasurer(cacheSize = 1024)
    val densityScale = LocalDensity.current.density
    var positionMs by remember { mutableLongStateOf(0L) }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val widthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val heightPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        // Keep the first lane clear of the status bar / punch-hole, the same way Bilibili
        // offsets its own danmaku layer instead of drawing at y = 0.
        val topInset = maxOf(topInsetPx, heightPx * TOP_INSET_RATIO)

        // Lane packing is incremental. The player appends one six-minute segment at a time, and
        // re-packing (and re-sorting) every comment on each append was the visible hitch when a
        // new segment arrived: by minute ten that was tens of thousands of entries.
        val partition = remember(widthPx, heightPx, topInset, densityScale) {
            DanmakuPartition(widthPx, heightPx, densityScale, topInset)
        }
        // Mutating the remembered partition during composition is deliberate: it keeps the new
        // comments on the same frame they arrive, and sync() is a no-op for an unchanged list.
        val prepared = partition.sync(items)

        LaunchedEffect(isPlaying) {
            if (isPlaying) {
                while (true) {
                    withFrameNanos { }
                    positionMs = positionProvider()
                }
            } else {
                while (true) {
                    val next = positionProvider()
                    if (next != positionMs) positionMs = next
                    delay(PAUSED_REFRESH_MS)
                }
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

                // Text layout is the expensive part and a comment does not change, so each one is
                // measured at most once and reused for every frame it stays on screen.
                val layout = entry.layout
                    ?: measure(measurer, entry.elem, entry.textSizeSp).also { entry.layout = it }

                if (entry.isPinned) {
                    if (elapsed > PINNED_DURATION_MS) continue
                    val x = (widthPx - layout.size.width) / 2f
                    val y = if (entry.elem.isTop) {
                        topInset + entry.lane * entry.laneHeightPx
                    } else {
                        heightPx - (entry.lane + 1) * entry.laneHeightPx
                    }
                    drawComment(layout, x, y)
                } else {
                    if (elapsed > SCROLL_DURATION_MS) continue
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

    /** Lazily filled by the canvas the first time this comment becomes visible. */
    var layout: TextLayoutResult? = null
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
 * Incrementally maintained lane assignment for the current danmaku list.
 *
 * The player hands us a growing list (one segment appended at a time), so appending is the common
 * case and only a genuinely different list forces a rebuild. The source list is compared by
 * element identity, which is cheap and exact because segments are merged without copying entries.
 */
private class DanmakuPartition(
    private val widthPx: Float,
    private val heightPx: Float,
    private val densityScale: Float,
    private val topInsetPx: Float,
) {
    private val lanes = DanmakuLanes(widthPx, heightPx, densityScale, topInsetPx)
    private val prepared = ArrayList<PreparedComment>()
    private var source: List<DanmakuElem>? = null

    fun sync(items: List<DanmakuElem>): List<PreparedComment> {
        if (source === items) return prepared
        val previous = source
        source = items
        if (previous == null || !isExtension(previous, items) || !isChronologicalTail(items, previous.size)) {
            lanes.reset()
            prepared.clear()
            appendFrom(items, 0)
        } else {
            appendFrom(items, previous.size)
        }
        return prepared
    }

    private fun appendFrom(items: List<DanmakuElem>, from: Int) {
        if (from >= items.size) return
        val batch = items.subList(from, items.size)
            .filter { it.isRenderable }
            .sortedBy { it.progressMs }
        for (elem in batch) {
            lanes.assign(elem)?.let(prepared::add)
        }
    }

    /** True when [next] starts with the exact same element instances as [previous]. */
    private fun isExtension(previous: List<DanmakuElem>, next: List<DanmakuElem>): Boolean {
        if (next.size < previous.size) return false
        for (i in previous.indices) {
            if (previous[i] !== next[i]) return false
        }
        return true
    }

    /** True when the appended range cannot contain anything earlier than what we already placed. */
    private fun isChronologicalTail(items: List<DanmakuElem>, from: Int): Boolean {
        val last = prepared.lastOrNull()?.elem?.progressMs ?: return true
        val earliestNew = items.subList(from, items.size)
            .filter { it.isRenderable }
            .minOfOrNull { it.progressMs } ?: return true
        return earliestNew >= last
    }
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

    fun reset() {
        lastStartMs = Long.MIN_VALUE
        lastWidthPx = 0f
    }
}

/**
 * Greedy lane packing: every comment takes the first lane it cannot collide in, and is dropped
 * when all lanes are busy. Dropping is deliberate — a densely commented video has thousands of
 * entries, and stacking them on top of each other is unreadable.
 */
private class DanmakuLanes(
    private val widthPx: Float,
    heightPx: Float,
    private val densityScale: Float,
    topInsetPx: Float,
) {
    val laneHeightPx: Float

    private val scrollLanes: Array<Lane>
    private val topFreeAt: LongArray
    private val bottomFreeAt: LongArray

    init {
        val baseTextPx = BASE_TEXT_SP * densityScale
        laneHeightPx = baseTextPx * LANE_SPACING_RATIO

        val usableHeight = (heightPx - topInsetPx).coerceAtLeast(laneHeightPx)
        val scrollLaneCount = ((usableHeight * SCROLL_AREA_RATIO) / laneHeightPx)
            .toInt()
            .coerceIn(1, 18)
        scrollLanes = Array(scrollLaneCount) { Lane() }
        topFreeAt = LongArray(PINNED_LANE_COUNT) { Long.MIN_VALUE }
        bottomFreeAt = LongArray(PINNED_LANE_COUNT) { Long.MIN_VALUE }
    }

    fun reset() {
        scrollLanes.forEach { it.reset() }
        topFreeAt.fill(Long.MIN_VALUE)
        bottomFreeAt.fill(Long.MIN_VALUE)
    }

    fun assign(elem: DanmakuElem): PreparedComment? {
        val textSizeSp = BASE_TEXT_SP * (elem.fontSize.coerceIn(18, 36) / 25f)
        if (elem.isScrolling) {
            // Rough width estimate: CJK glyphs are ~1em wide, latin ~0.55em. Exact measurement
            // happens lazily in the canvas; lanes only need a stable approximation.
            val estimatedWidth = estimateWidth(elem.content, textSizeSp * densityScale)
            val lane = scrollLanes.indexOfFirst {
                it.freeAt(estimatedWidth, widthPx, SCROLL_DURATION_MS) <= elem.progressMs
            }
            if (lane < 0) return null
            scrollLanes[lane].occupy(elem.progressMs, estimatedWidth)
            return PreparedComment(elem, lane, laneHeightPx, textSizeSp)
        }
        val freeAt = if (elem.isTop) topFreeAt else bottomFreeAt
        val lane = freeAt.indexOfFirst { it <= elem.progressMs }
        if (lane < 0) return null
        freeAt[lane] = elem.progressMs + PINNED_DURATION_MS
        return PreparedComment(elem, lane, laneHeightPx, textSizeSp)
    }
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

/** Fixed number of lanes reserved for top/bottom pinned comments. */
private const val PINNED_LANE_COUNT = 4
