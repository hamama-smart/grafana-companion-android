package io.github.yogevm15.grafana.dashboard.panels.stat

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isUnspecified
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils
import io.github.yogevm15.grafana.dashboard.field.ReducedValue
import io.github.yogevm15.grafana.dashboard.field.namedColor
import io.github.yogevm15.grafana.dashboard.model.ThresholdStep
import io.github.yogevm15.grafana.dashboard.model.Thresholds
import kotlin.math.max
import kotlin.math.min

internal fun contrast(a: Color, b: Color): Float {
    val x = a.luminance()
    val y = b.luminance()
    return (max(x, y) + 0.05f) / (min(x, y) + 0.05f)
}

/** The color with its hue turned by [hue] degrees and its lightness moved by [light], -1 to 1. */
internal fun Color.shifted(hue: Float = 0f, light: Float = 0f): Color {
    val hsl = FloatArray(3)
    ColorUtils.colorToHSL(copy(alpha = 1f).toArgb(), hsl)
    // A gray has no hue to turn.
    if (hsl[1] > 0.05f) hsl[0] = (hsl[0] + hue + 360f) % 360f
    hsl[2] = (hsl[2] + light).coerceIn(0f, 1f)
    return Color(ColorUtils.HSLToColor(hsl)).copy(alpha = alpha)
}

/** The color itself, or a darker or lighter shade of it that can be read on [background]. Yellow on white can't. */
internal fun Color.readableOn(background: Color, ratio: Float = 3f): Color {
    if (contrast(this, background) >= ratio) return this
    val step = if (background.luminance() > 0.18f) -0.03f else 0.03f
    var shade = this
    repeat(30) {
        shade = shade.shifted(light = step)
        if (contrast(shade, background) >= ratio) return shade
    }
    return shade
}

/** Black or white text, whichever can be read on this color. White wins when both can. */
internal fun Color.content(): Color = if (contrast(Color.White, this) >= 3.4f) Color.White else Color(0xE6000000)

/** Something to paint with: "transparent" and unknown colors don't show. */
internal fun Color.visibleOr(other: Color): Color = if (isUnspecified || alpha < 0.05f) other else copy(alpha = 1f)

internal class Scale(val min: Double, val max: Double) {
    fun fraction(v: Double): Float = if (v.isNaN()) 0f else ((v - min) / (max - min)).toFloat().coerceIn(0f, 1f)
    fun at(fraction: Float): Double = min + (max - min) * fraction
}

/** From the field's min to its max. Never empty. */
internal fun ReducedValue.scale(): Scale {
    val config = field.config
    val low = config.min?.takeIf { it.isFinite() } ?: 0.0
    val high = config.max?.takeIf { it.isFinite() } ?: if (config.unit == "percentunit") 1.0 else 100.0
    return when {
        high > low -> Scale(low, high)
        high < low -> Scale(high, low)
        low == 0.0 -> Scale(0.0, 1.0)
        else -> Scale(low - 0.1 * kotlin.math.abs(low), low + 0.1 * kotlin.math.abs(low))
    }
}

private val DefaultThresholds = Thresholds(false, listOf(ThresholdStep(Double.NEGATIVE_INFINITY, "green"), ThresholdStep(80.0, "red")))

/** A stretch of a scale in the color of its threshold, 0 to 1. */
internal class Band(val start: Float, val end: Float, val color: Color, /** Where it starts, null for the first one. */ val value: Double?)

internal fun ReducedValue.bands(isDark: Boolean): List<Band> {
    val scale = scale()
    val thresholds = field.config.thresholds?.takeIf { it.steps.isNotEmpty() } ?: DefaultThresholds
    val starts = thresholds.steps.map { if (thresholds.isPercentage) scale.at((it.value / 100).toFloat()) else it.value }
    return thresholds.steps.indices.mapNotNull { i ->
        val start = scale.fraction(starts[i])
        val end = if (i == starts.lastIndex) 1f else scale.fraction(starts[i + 1])
        if (end <= start) null else Band(start, end, namedColor(thresholds.steps[i].color, isDark), starts[i].takeIf { it > scale.min })
    }
}

/** What the colors along a scale mean. */
internal enum class ColorKind { THRESHOLDS, CONTINUOUS, PLAIN }

internal val ReducedValue.colorKind: ColorKind
    get() = field.config.color?.mode.let {
        when {
            it == null || it == "thresholds" -> ColorKind.THRESHOLDS
            it.startsWith("continuous") -> ColorKind.CONTINUOUS
            else -> ColorKind.PLAIN
        }
    }

/** The color along the whole scale, at least two stops from 0 to 1. [color] is that of the value. */
internal fun ReducedValue.gradient(color: Color, isDark: Boolean): List<Pair<Float, Color>> {
    // A single color gets deeper or lighter towards the start, and is itself where the value is.
    val at = scale().fraction(value.numeric).coerceIn(0.05f, 1f)
    val plain = listOf(0f to if (isDark) color.shifted(-8f, -0.14f) else color.shifted(8f, 0.14f), at to color, 1f to color)
    return when (colorKind) {
        ColorKind.PLAIN -> plain
        ColorKind.CONTINUOUS -> scale().let { scale -> List(9) { i -> i / 8f to field.display(scale.at(i / 8f)).color.visibleOr(color) } }
        ColorKind.THRESHOLDS -> bands(isDark).let { bands ->
            if (bands.size < 2) plain else bands.map { it.start to it.color.visibleOr(color) } + (1f to bands.last().color.visibleOr(color))
        }
    }
}

internal fun List<Pair<Float, Color>>.colorAt(fraction: Float): Color {
    val next = indexOfFirst { it.first >= fraction }
    if (next < 0) return last().second
    if (next == 0) return first().second
    val (a, from) = get(next - 1)
    val (b, to) = get(next)
    return if (b <= a) to else lerp(from, to, (fraction - a) / (b - a))
}
