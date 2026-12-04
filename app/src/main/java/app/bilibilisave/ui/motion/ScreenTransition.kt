package app.bilibilisave.ui.motion

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.ui.unit.IntOffset

/**
 * Navigation transitions, following Material's motion recipes instead of a hand-tuned
 * "slide + fade + scale" stack.
 *
 * The earlier version moved the incoming screen 18% of the width, faded the outgoing one out over
 * 150ms and scaled both. That combination is what read as janky: the outgoing screen went
 * transparent long before it had moved anywhere, so the window background showed through, and
 * scaling a whole screen resamples its text. The two recipes below are the ones Material actually
 * ships for this job.
 */

/**
 * Push: shared-axis style horizontal slide.
 *
 * The incoming screen travels a full width, the outgoing one only a third of it, both with the
 * same duration and curve, so the two layers stay geared together. There is deliberately no fade:
 * the incoming screen is opaque and covers the outgoing one, so nothing can show through and no
 * mismatched fade timing can produce a flash.
 */
fun pushTransition(motion: MotionSpec): ContentTransform {
    val spec = motion.tweenSpec<IntOffset>(Motion.Page, easing = Motion.Decelerate)
    val enter = slideInHorizontally(animationSpec = spec) { width -> width }
    val exit = slideOutHorizontally(animationSpec = spec) { width -> -width / 3 }
    return (enter togetherWith exit).apply { targetContentZIndex = 1f }
}

/**
 * Back: the mirror of [pushTransition].
 *
 * The screen being dismissed slides out a full width while the one underneath comes back from a
 * third of the width — the reverse of how they arrived, which is what makes "back" read as undo.
 */
fun popTransition(motion: MotionSpec): ContentTransform {
    val spec = motion.tweenSpec<IntOffset>(Motion.Page, easing = Motion.Decelerate)
    val enter = slideInHorizontally(animationSpec = spec) { width -> -width / 3 }
    val exit = slideOutHorizontally(animationSpec = spec) { width -> width }
    // While leaving, the dismissed screen stays on top so it slides over the returning one
    // instead of vanishing underneath it.
    return (enter togetherWith exit).apply { targetContentZIndex = 0f }
}

/**
 * Material fade-through.
 *
 * The outgoing content is fully faded out (105ms) before the incoming one starts (90ms in, 195ms
 * to finish), so the two never overlap. That "no overlap" property is exactly why this is used for
 * bottom-tab switches: sliding tabs sideways moves the page content while the navigation bar stays
 * put, which reads as the content wobbling.
 */
fun fadeThrough(motion: MotionSpec): ContentTransform {
    val enter = fadeIn(
        motion.tweenSpec<Float>(FADE_THROUGH_IN, delay = FADE_THROUGH_OVERLAP, easing = Motion.Decelerate),
    )
    val exit = fadeOut(
        motion.tweenSpec<Float>(FADE_THROUGH_OUT, easing = Motion.Accelerate),
    )
    return enter togetherWith exit
}

/** Material fade-through timing: 105ms out, 90ms overlap, 195ms in (≈300ms total). */
private const val FADE_THROUGH_OUT = 105
private const val FADE_THROUGH_OVERLAP = 90
private const val FADE_THROUGH_IN = 195
