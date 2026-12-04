package app.bilibilisave.ui.motion

import android.provider.Settings
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/**
 * Timing and easing tokens for the whole app.
 *
 * Values follow Material 3's motion tokens (short/medium/long expressed in effect vs. spatial
 * durations) rather than being invented per call site: the point of a token set is that every
 * screen moves at the same rhythm, so switching tabs, opening a video and expanding a reply thread
 * feel like one product. The curves are the standard emphasized decelerate/accelerate pair —
 * whatever enters the screen decelerates into place, whatever leaves accelerates away.
 */
object Motion {
    /** 90ms — press/ripple-scale feedback that must read as instant. */
    const val Tap = 90

    /** 105ms — exits and the "out" half of a fade-through. */
    const val Quick = 105

    /** 210ms — the "in" half of a fade-through, and the default for content fading in. */
    const val Standard = 210

    /** 280ms — expanding/collapsing a block of content. */
    const val Expand = 280

    /** 300ms — full-screen navigation transitions (Material's baseline for page changes). */
    const val Page = 300

    /** Standard emphasized decelerate: fast start, long soft landing. */
    val StandardEasing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

    /** Symmetric ease for in-place fades. */
    val Eased = CubicBezierEasing(0.4f, 0f, 0.2f, 1f)

    /** For things arriving from an edge. */
    val Decelerate = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)

    /** For things leaving towards an edge. */
    val Accelerate = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)

    /** Deliberate overshoot; only for press/release feedback, never for content. */
    val Overshoot = CubicBezierEasing(0.34f, 1.56f, 0.64f, 1f)
}

/**
 * Resolved motion policy for the current composition.
 *
 * Two inputs feed it: the user's in-app switch (设置 → 界面动画) and Android's global animator
 * duration scale. The latter is what "remove animations" accessibility settings and developer
 * options set to 0; Compose animations do not honour it on their own, so every duration here is
 * multiplied by [scale] and collapses to zero when it is 0.
 */
@Immutable
data class MotionSpec(
    val enabled: Boolean = true,
    val scale: Float = 1f,
) {
    /** False when animations are switched off in-app or by the system. */
    val animated: Boolean get() = enabled && scale > 0f

    /** Duration in milliseconds, clamped to something that still reads as a state change. */
    fun duration(base: Int): Int =
        if (!animated) 0 else (base * scale).toInt().coerceIn(MIN_DURATION_MS, MAX_DURATION_MS)

    fun delay(base: Int): Int = if (!animated) 0 else (base * scale).toInt()

    fun <T> tweenSpec(
        base: Int,
        delay: Int = 0,
        easing: Easing = Motion.StandardEasing,
    ): TweenSpec<T> = tween(
        durationMillis = duration(base),
        delayMillis = delay(delay),
        easing = easing,
    )

    /**
     * Stagger step for list entrances. Capped in the callers (only the first screenful is
     * staggered) so a long list does not take a second to finish animating in.
     */
    fun stagger(index: Int, stepMs: Int = 28, maxSteps: Int = 14): Int =
        if (!animated) 0 else delay((index.coerceAtMost(maxSteps) * stepMs))

    private companion object {
        const val MIN_DURATION_MS = 40
        const val MAX_DURATION_MS = 2400
    }
}

private val DefaultMotion = MotionSpec()

/** The ambient motion policy; provided once by [MotionProvider] at the app root. */
val LocalMotion = compositionLocalOf { DefaultMotion }

/**
 * Android's animator duration scale. `0` means the user asked for no animations at all.
 *
 * Read once, synchronously, on first composition: the value decides whether the very first frame
 * animates, so deferring it to a `LaunchedEffect` would start an entrance and then cancel it. One
 * binder read is cheap enough for that; a change mid-session is picked up the next time the
 * activity is created, same as any other system setting.
 */
@Composable
fun rememberSystemAnimationScale(): Float {
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            )
        }.getOrDefault(1f).coerceIn(0f, 10f)
    }
}

/**
 * Provides [LocalMotion] for everything below.
 *
 * [enabled] is the user's in-app preference; the system animator scale is folded in here so no
 * call site has to think about it.
 */
@Composable
fun MotionProvider(
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    val systemScale = rememberSystemAnimationScale()
    val spec = remember(enabled, systemScale) {
        MotionSpec(enabled = enabled, scale = systemScale)
    }
    CompositionLocalProvider(LocalMotion provides spec, content = content)
}
