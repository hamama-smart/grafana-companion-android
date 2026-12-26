package io.github.yogevm15.grafana.ui.nav

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.ui.unit.LayoutDirection

/** Material's transition patterns between screens. */
object Motion {
    private const val DURATION = 300
    private const val FADE_OUT = 90
    private const val DISTANCE = 0.08f
    private val emphasized = CubicBezierEasing(0.2f, 0f, 0f, 1f)

    /** Shared axis: deeper into something. */
    fun forward(direction: LayoutDirection) = sharedAxis(if (direction == LayoutDirection.Ltr) 1 else -1)

    /** Shared axis: back out of it. */
    fun backward(direction: LayoutDirection) = sharedAxis(if (direction == LayoutDirection.Ltr) -1 else 1)

    private fun sharedAxis(sign: Int): ContentTransform =
        (slideInHorizontally(tween(DURATION, easing = emphasized)) { (it * DISTANCE).toInt() * sign } +
            fadeIn(tween(DURATION - FADE_OUT, FADE_OUT, LinearEasing))) togetherWith
            (slideOutHorizontally(tween(DURATION, easing = emphasized)) { -(it * DISTANCE).toInt() * sign } +
                fadeOut(tween(FADE_OUT, easing = LinearEasing)))

    /** Between places that have no order, such as tabs. */
    fun fadeThrough(): ContentTransform =
        (fadeIn(tween(DURATION - FADE_OUT, FADE_OUT)) + scaleIn(tween(DURATION - FADE_OUT, FADE_OUT, emphasized), initialScale = 0.96f)) togetherWith
            fadeOut(tween(FADE_OUT))

    /** Follows the finger during a back gesture. */
    fun predictiveBack(): ContentTransform =
        fadeIn(tween(DURATION)) togetherWith (scaleOut(tween(DURATION), targetScale = 0.9f) + fadeOut(tween(DURATION, easing = LinearEasing)))
}
