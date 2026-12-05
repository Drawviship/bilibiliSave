package app.bilibilisave.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Icons for the player action bar, the search field and the feed.
 *
 * Two kinds live here:
 *
 *  - 24×24 Material-style glyphs rendered from SVG path data ([VecIcon]) — the thumb, star and
 *    magnifier. `material-icons-extended` would be a several-megabyte dependency for four icons,
 *    and a hand-built `Path` for a thumbs-up comes out subtly wrong, so the exact path data is
 *    inlined instead.
 *  - Bilibili-shaped glyphs drawn as geometry ([CoinIcon], [ClockIcon]) — the coin in particular
 *    has a "¥" inside it in the official app, which no Material icon provides.
 */
/**
 * Renders 24-unit SVG path data, scaled to [size].
 *
 * [viewBox] is the side length of the coordinate system the path was authored in. Bilibili's own
 * glyphs are authored on 28 and 36-unit grids, so passing the source value is what keeps their
 * proportions exact — re-expressing a path by hand on a different grid is how icons end up subtly
 * misaligned.
 */
@Composable
fun VecIcon(
    pathData: String,
    tint: Color,
    size: Dp = 20.dp,
    modifier: Modifier = Modifier,
    viewBox: Float = 24f,
) {
    val path = remember(pathData) { PathParser().parsePathString(pathData).toPath() }
    Canvas(modifier = modifier.size(size)) {
        val factor = this.size.minDimension / viewBox
        scale(factor, factor, pivot = Offset.Zero) {
            drawPath(path, color = tint)
        }
    }
}
/**
 * The 投币 icon: Bilibili's own coin — a **solid disc** with the "B" knocked out of it.
 *
 * The source path from bilimiao2 is a single circle-with-B shape drawn in `evenOdd` fill mode: the
 * disc minus the letter. Filling it with the default non-zero rule turns the letter solid too, so
 * the icon reads as a blob — that was the bug. [VecIconEvenOdd] keeps the letter cut out.
 *
 * [active] is only a weaker/stronger tint: the official app shows the same solid coin either way,
 * and drawing an invented hollow variant is what made it not look like Bilibili's.
 */
@Composable
fun CoinIcon(
    tint: Color,
    size: Dp = 22.dp,
    modifier: Modifier = Modifier,
    filled: Boolean = false,
) {
    VecIconEvenOdd(
        pathData = BiliIcons.COIN,
        tint = if (filled) tint else tint.copy(alpha = 0.72f),
        size = size,
        modifier = modifier,
        viewBox = BiliIcons.COIN_VIEWBOX,
    )
}

/**
 * Renderer for glyphs whose outline cuts a hole in itself — Bilibili's coin is a disc with the "B"
 * knocked out.
 *
 * The fill rule is a property of the [androidx.compose.ui.graphics.Path], not of `drawPath`, so it
 * has to be set while parsing. Parsing with the default non-zero rule fills the "B" in as well and
 * the coin turns into a plain solid circle — exactly what it looked like before this.
 */
@Composable
fun VecIconEvenOdd(
    pathData: String,
    tint: Color,
    size: Dp = 20.dp,
    modifier: Modifier = Modifier,
    viewBox: Float = 24f,
) {
    val path = remember(pathData) {
        val parsed = PathParser().parsePathString(pathData).toPath()
        parsed.apply { fillType = PathFillType.EvenOdd }
    }
    Canvas(modifier = modifier.size(size)) {
        val factor = this.size.minDimension / viewBox
        scale(factor, factor, pivot = Offset.Zero) {
            drawPath(path = path, color = tint)
        }
    }
}

/** The 收藏 icon: Bilibili's four-pointed star. [filled] is the "already favorited" state. */
@Composable
fun FavouriteIcon(
    tint: Color,
    size: Dp = 22.dp,
    modifier: Modifier = Modifier,
    filled: Boolean = false,
) {
    VecIcon(
        pathData = BiliIcons.FAVOURITE,
        tint = if (filled) tint else tint.copy(alpha = 0.55f),
        size = size,
        modifier = modifier,
        viewBox = BiliIcons.FAVOURITE_VIEWBOX,
    )
}
/** The clock used by 稍后再看, with the hands as one continuous stroke. */
@Composable
fun ClockIcon(
    tint: Color,
    size: Dp = 20.dp,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier.size(size)) {
        val radius = this.size.minDimension / 2f
        val stroke = radius * 0.22f
        val center = center
        drawCircle(
            color = tint,
            radius = radius - stroke / 2f,
            style = Stroke(width = stroke),
        )
        drawLine(
            color = tint,
            start = center,
            end = Offset(center.x, center.y - radius * 0.42f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = tint,
            start = center,
            end = Offset(center.x + radius * 0.34f, center.y + radius * 0.12f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
    }
}

object VecPaths {
    /** `search` — magnifier for the feed's search field. */
    const val SEARCH =
        "M15.5 14h-.79l-.28-.27C15.41 12.59 16 11.11 16 9.5 16 5.91 13.09 3 9.5 3S3 5.91 " +
            "3 9.5 5.91 16 9.5 16c1.61 0 3.09-.59 4.23-1.57l.27.28v.79l5 4.99L20.49 19l-4.99-5zm-6 " +
            "0C7.01 14 5 11.99 5 9.5S7.01 5 9.5 5 14 7.01 14 9.5 11.99 14 9.5 14z"

    /** `check` — shown next to 已关注. */
    const val CHECK = "M9 16.17L4.83 12l-1.42 1.41L9 19 21 7l-1.41-1.41z"

    /** `add` — the "+" of the follow button. */
    const val ADD = "M19 13h-6v6h-2v-6H5v-2h6V5h2v6h6v2z"
}

/**
 * Bilibili's own toolbar glyphs, copied verbatim from the open-source **bilimiao2** client
 * (GPL-3.0, `bilimiao-compose/icons/BilimiaoIcons/Common/`), which mirrors the icon geometry of the
 * Bilibili web player.
 *
 * Using the real shapes matters more than it sounds: Material's thumb-up and Bilibili's differ in
 * the cuff, and a "coin" that is just a ring reads as a generic target. These are the three-连 icons
 * users already recognise.
 *
 * The paths are kept exactly as authored, with their source viewBox — see [VecIcon]'s `viewBox`.
 */
object BiliIcons {
    /** 投币 — circle with the "B" mark. Authored on a 28×28 grid. */
    const val COIN_VIEWBOX = 28f

    const val COIN =
        "M14.045 25.5454C7.69377 25.5454 2.54504 20.3967 2.54504 14.0454C2.54504 7.69413 7.69377 " +
            "2.54541 14.045 2.54541C20.3963 2.54541 25.545 7.69413 25.545 14.0454C25.545 17.0954 " +
            "24.3334 20.0205 22.1768 22.1771C20.0201 24.3338 17.095 25.5454 14.045 25.5454ZM9.66202 " +
            "6.81624H18.2761C18.825 6.81624 19.27 7.22183 19.27 7.72216C19.27 8.22248 18.825 " +
            "8.62807 18.2761 8.62807H14.95V10.2903C17.989 10.4444 20.3766 12.9487 20.3855 " +
            "15.9916V17.1995C20.3854 17.6997 19.9799 18.1052 19.4796 18.1052C18.9793 18.1052 " +
            "18.5738 17.6997 18.5737 17.1995V15.9916C18.5667 13.9478 16.9882 12.2535 14.95 " +
            "12.1022V20.5574C14.95 21.0577 14.5444 21.4633 14.0441 21.4633C13.5437 21.4633 " +
            "13.1382 21.0577 13.1382 20.5574V12.1022C11.1 12.2535 9.52148 13.9478 9.51448 " +
            "15.9916V17.1995C9.5144 17.6997 9.10883 18.1052 8.60856 18.1052C8.1083 18.1052 " +
            "7.70273 17.6997 7.70265 17.1995V15.9916C7.71158 12.9487 10.0992 10.4444 13.1382 " +
            "10.2903V8.62807H9.66202C9.11309 8.62807 8.66809 8.22248 8.66809 7.72216C8.66809 " +
            "7.22183 9.11309 6.81624 9.66202 6.81624Z"

    /** 点赞 — thumb with a cuff. Authored on a 36×36 grid. */
    const val LIKE_VIEWBOX = 36f

    const val LIKE =
        "M9.77234 30.8573V11.7471H7.54573C5.50932 11.7471 3.85742 13.3931 3.85742 15.425V27.1794" +
            "C3.85742 29.2112 5.50932 30.8573 7.54573 30.8573H9.77234ZM11.9902 30.8573V11.7054" +
            "C14.9897 10.627 16.6942 7.8853 17.1055 3.33591C17.2666 1.55463 18.9633 0.814421 " +
            "20.5803 1.59505C22.1847 2.36964 23.243 4.32583 23.243 6.93947C23.243 8.50265 23.0478 " +
            "10.1054 22.6582 11.7471H29.7324C31.7739 11.7471 33.4289 13.402 33.4289 15.4435C33.4289 " +
            "15.7416 33.3928 16.0386 33.3215 16.328L30.9883 25.7957C30.2558 28.7683 27.5894 " +
            "30.8573 24.528 30.8573H11.9911H11.9902Z"

    /** 收藏 — four-pointed star. Authored on a 28×28 grid. */
    const val FAVOURITE_VIEWBOX = 28f

    const val FAVOURITE =
        "M19.8071 9.26152C18.7438 9.09915 17.7624 8.36846 17.3534 7.39421L15.4723 3.4972C14.8998 " +
            "2.1982 13.1004 2.1982 12.4461 3.4972L10.6468 7.39421C10.1561 8.36846 9.25639 9.09915 " +
            "8.19315 9.26152L3.94016 9.91102C2.63155 10.0734 2.05904 11.6972 3.04049 " +
            "12.6714L6.23023 15.9189C6.96632 16.6496 7.29348 17.705 7.1299 18.7605L6.39381 " +
            "23.307C6.14844 24.6872 7.62063 25.6614 8.84745 25.0119L12.4461 23.0634C13.4276 " +
            "22.4951 14.6544 22.4951 15.6359 23.0634L19.2345 25.0119C20.4614 25.6614 21.8518 " +
            "24.6872 21.6882 23.307L20.8703 18.7605C20.7051 17.705 21.0339 16.6496 21.77 " +
            "15.9189L24.9597 12.6714C25.9412 11.6972 25.3687 10.0734 24.06 9.91102L19.8071 9.26152Z"
}


