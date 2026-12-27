package io.github.yogevm15.grafana.dashboard.panels.category

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.dashboard.chart.ValueScale
import io.github.yogevm15.grafana.dashboard.field.DisplayField
import io.github.yogevm15.grafana.dashboard.field.thresholdColors
import io.github.yogevm15.grafana.dashboard.field.thresholdLines
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import kotlin.math.max
import kotlin.math.min

/** How the bars of a series are filled. */
internal class Fill(field: DisplayField, val color: Color) {
    /** Grafana's default of 80 is meant as a plain, solid bar. */
    val opacity: Float = (field.config.custom.opt("fillOpacity").asDouble() ?: 80.0).let { if (it >= 80) 1f else (it / 100).coerceAtLeast(0.0).toFloat() }
    /** Bars that can be seen through need an edge, unless it was turned off. */
    val outline: Float = (field.config.custom.opt("lineWidth").asDouble() ?: 1.0).toFloat().coerceIn(0f, 10f)
    private val gradient = field.config.custom.text("gradientMode") ?: "none"
    private val mode = field.config.color?.mode.orEmpty()
    private val hasMappings = field.config.mappings.isNotEmpty()
    private val isByValue = field.isColoredByValue()
    private val display = field.display

    /** Colors along the value axis from [low] to [high], or null when every bar has one color. */
    fun brush(scale: ValueScale, low: Offset, high: Offset): Brush? {
        // Bars that get their color from a threshold or a mapping are plain.
        if (isByValue && (hasMappings || !mode.startsWith("continuous"))) return null
        val stops: List<Color> = when (gradient) {
            "opacity" -> listOf(color.copy(alpha = 0.12f), color)
            "hue" -> listOf(color.turned(-25f), color, color.turned(25f))
            "scheme" -> if (isByValue) List(24) { i -> display(scale.valueAt(i / 23f)).color.orElse(color) } else return null
            else -> return null
        }
        return Brush.linearGradient(stops.map { it.copy(alpha = it.alpha * opacity) }, low, high)
    }

    fun solid(color: Color) = color.copy(alpha = color.alpha * opacity)
}

private fun Color.turned(degrees: Float): Color {
    val hsv = FloatArray(3).also { android.graphics.Color.colorToHSV(toArgb(), it) }
    return Color.hsv((hsv[0] + degrees).mod(360f), hsv[1], hsv[2])
}

internal fun Color.orElse(other: Color) = if (this == Color.Unspecified) other else this

/** Whether values of this field can differ in color, by thresholds, mappings or a scale. */
internal fun DisplayField.isColoredByValue(): Boolean = config.mappings.isNotEmpty() || display(1.0).isColorByValue

/** Draws bars with round ends, without making new objects for every one of them. */
internal class BarPainter {
    private val path = Path()

    /** [isUp] tells which end is the round one: the one with the higher value. [round] is 0 for a plain one. */
    fun DrawScope.bar(rect: Rect, isVertical: Boolean, isUp: Boolean, round: Float, brush: Brush?, color: Color, outline: Color, outlineWidth: Float, alpha: Float) {
        if (rect.width <= 0f || rect.height <= 0f) return
        val radius = min(round, if (isVertical) min(rect.width / 2, rect.height) else min(rect.height / 2, rect.width))
        val edge = min(outlineWidth.dp.toPx(), min(rect.width, rect.height) / 3)
        if (radius < 0.5f && edge <= 0f) {
            if (brush != null) drawRect(brush, rect.topLeft, rect.size, alpha) else drawRect(color, rect.topLeft, rect.size, alpha)
            return
        }
        val body = if (edge > 0f) rect.deflate(edge / 2) else rect
        val corner = CornerRadius(max(0f, radius - edge / 2))
        val none = CornerRadius.Zero
        path.rewind()
        path.addRoundRect(
            if (isVertical) RoundRect(body, if (isUp) corner else none, if (isUp) corner else none, if (isUp) none else corner, if (isUp) none else corner)
            else RoundRect(body, if (isUp) none else corner, if (isUp) corner else none, if (isUp) corner else none, if (isUp) none else corner),
        )
        drawPath(path, brush ?: SolidColor(color), alpha)
        if (edge > 0f) drawPath(path, outline, alpha, Stroke(edge))
    }
}

/** `custom.thresholdsStyle`: lines and areas at the field's thresholds. */
internal class ThresholdMarks(
    private val steps: List<Pair<Float, Color>>, private val hasLines: Boolean, private val isDashed: Boolean, private val hasAreas: Boolean,
) {
    fun DrawScope.draw(plot: Rect, isVertical: Boolean) {
        fun at(f: Float) = if (isVertical) plot.bottom - plot.height * f else plot.left + plot.width * f
        if (hasAreas) steps.forEachIndexed { i, (from, color) ->
            val a = at(from)
            val b = at(steps.getOrNull(i + 1)?.first ?: 1f)
            val tint = color.copy(alpha = color.alpha * 0.12f)
            if (isVertical) drawRect(tint, Offset(plot.left, min(a, b)), Size(plot.width, maxOf(a, b) - min(a, b)))
            else drawRect(tint, Offset(min(a, b), plot.top), Size(maxOf(a, b) - min(a, b), plot.height))
        }
        if (hasLines) {
            val dash = if (isDashed) PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx())) else null
            for ((f, color) in thresholdLines(steps)) if (f > 0f && f < 1f) {
                val p = at(f)
                if (isVertical) drawLine(color, Offset(plot.left, p), Offset(plot.right, p), 1.5.dp.toPx(), pathEffect = dash)
                else drawLine(color, Offset(p, plot.top), Offset(p, plot.bottom), 1.5.dp.toPx(), pathEffect = dash)
            }
        }
    }

    companion object {
        fun of(field: DisplayField, scale: ValueScale, isDark: Boolean): ThresholdMarks? {
            val mode = field.config.custom.obj("thresholdsStyle")?.text("mode") ?: return null
            if (mode == "off" || mode == "series") return null
            val steps = thresholdColors(field.config, isDark, field.config.min ?: scale.min, field.config.max ?: scale.max)
                .map { (v, color) -> scale.at(maxOf(v, scale.min)) to color }
            return ThresholdMarks(steps, hasLines = mode != "area", isDashed = "dashed" in mode, hasAreas = "area" in mode)
        }
    }
}
