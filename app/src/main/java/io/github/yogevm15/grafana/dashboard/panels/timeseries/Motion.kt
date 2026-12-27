package io.github.yogevm15.grafana.dashboard.panels.timeseries

import androidx.compose.animation.core.Animatable
import androidx.compose.ui.geometry.Offset
import kotlin.math.abs

/** Moves and stretches what was laid out for one stretch of time or values to where it is in another one. */
internal class Shift(val scaleX: Float, val x: Float, val scaleY: Float, val y: Float) {
    fun x(at: Float) = at * scaleX + x
    fun y(at: Float) = at * scaleY + y
    fun of(at: Offset) = Offset(x(at.x), y(at.y))

    /** Part of the way to staying in place; 1 is all of it. */
    fun rest(progress: Float) = Shift(scaleX + (1 - scaleX) * progress, x * (1 - progress), scaleY + (1 - scaleY) * progress, y * (1 - progress))

    /** This one first, then [next]. */
    fun then(next: Shift) = Shift(scaleX * next.scaleX, x * next.scaleX + next.x, scaleY * next.scaleY, y * next.scaleY + next.y)

    companion object {
        val None = Shift(1f, 0f, 1f, 0f)

        /** From pixels in [of] to those of the same time and value in [onto]. */
        fun between(of: ChartLayout, onto: ChartLayout): Shift {
            if (of === onto) return None
            val a = of.plot
            val b = onto.plot
            val span = onto.to - onto.from
            val scaleX = ((of.to - of.from) / span * b.width / a.width).toFloat()
            val x = b.left + ((of.from - onto.from) / span * b.width).toFloat() - a.left * scaleX
            // Several axes move in different ways, which can't be shown by moving the chart as a whole.
            val from = of.scales.values.singleOrNull()
            val to = onto.scales.values.singleOrNull()?.takeIf {
                from != null && it.kind == from.kind && of.scales.keys == onto.scales.keys && it.length > 0 && from.length > 0
            }
            val stretch = if (from != null && to != null) from.length / to.length else 1.0
            val lift = if (from != null && to != null) (from.start - to.start) / to.length else 0.0
            val scaleY = (b.height / a.height * stretch).toFloat()
            val y = b.bottom - b.height * lift.toFloat() - a.bottom * scaleY
            return if (scaleX.isFinite() && x.isFinite() && scaleY.isFinite() && y.isFinite()) Shift(scaleX, x, scaleY, y) else None
        }
    }
}

/**
 * How a chart gets from what it showed to new data: it glides along the time and value axes when both have much in common, as after
 * a refresh, and else fades in.
 */
internal class Motion private constructor(private val start: Shift, private val fades: Boolean, isDone: Boolean) {
    val progress = Animatable(if (isDone) 1f else 0f)
    val shift: Shift get() = progress.value.let { if (it >= 1f) Shift.None else start.rest(it) }
    val alpha: Float get() = if (fades) progress.value else 1f

    companion object {
        fun between(before: ChartLayout?, now: ChartLayout): Motion {
            if (before == null || before === now) return Motion(Shift.None, fades = false, isDone = true)
            val start = Shift.between(now, before)
            val middle = now.plot.center
            val isNear = abs(start.scaleX - 1) < 0.4f && start.scaleY in 0.3f..3f &&
                abs(start.x(middle.x) - middle.x) < now.plot.width * 0.6f && abs(start.y(middle.y) - middle.y) < now.plot.height
            return Motion(if (isNear) start else Shift.None, fades = !isNear, isDone = false)
        }
    }
}
