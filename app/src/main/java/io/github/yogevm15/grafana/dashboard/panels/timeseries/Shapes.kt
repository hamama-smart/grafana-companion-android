package io.github.yogevm15.grafana.dashboard.panels.timeseries

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PointMode as Dots
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.graphics.ColorUtils
import io.github.yogevm15.grafana.dashboard.chart.ValueScale
import io.github.yogevm15.grafana.dashboard.chart.decimate
import io.github.yogevm15.grafana.dashboard.field.DisplayField
import io.github.yogevm15.grafana.dashboard.field.thresholdColors
import kotlin.math.abs
import kotlin.math.floor

/** One series, ready to be drawn. */
internal class Shape(
    val series: PlacedSeries,
    val area: Path? = null,
    val fill: Brush? = null,
    val line: Path? = null,
    val ink: Brush = SolidColor(series.color),
    val stroke: Stroke = Stroke(),
    /** Points that get a dot. */
    val dots: List<Offset> = emptyList(),
    val dotSize: Float = 0f,
    /** How wide a bar's place is, to light up under the finger. */
    val barSpace: Float = 0f,
)

/** Lines and dots may reach a little over the edge of [plot], as half of them does at the lowest value, but areas would show there. */
internal fun DrawScope.draw(shape: Shape, plot: Rect, isEmphasized: Boolean = false) {
    if (shape.area != null && shape.fill != null) clipRect(0f, plot.top, size.width, plot.bottom) { drawPath(shape.area, shape.fill) }
    if (shape.line != null) drawPath(
        shape.line, shape.ink,
        style = if (isEmphasized) shape.stroke.run { Stroke(width + 1.dp.toPx(), miter, cap, join, pathEffect) } else shape.stroke,
    )
    if (shape.dots.isNotEmpty()) drawPoints(shape.dots, Dots.Points, shape.ink, shape.dotSize, StrokeCap.Round)
}

/** Many thin lines read better, and draw faster, than many thick ones. */
private const val MANY = 20

internal fun shapesOf(chart: List<PlacedSeries>, layout: ChartLayout, density: Density, isDark: Boolean): List<Shape> {
    val isCrowded = chart.size > MANY
    return chart.filter { it.series.isDrawn && it.points.size > 0 }.map { s ->
        val scale = layout.scales.getValue(s.series.axis)
        if (s.style.drawStyle == DrawStyle.BARS) barShape(s, layout, scale, density, isDark)
        else lineShape(
            s, layout, scale, density, isDark, isCrowded,
            s.style.fillBelowTo?.let { name -> chart.firstOrNull { it !== s && (it.series.name == name || it.series.field.field.name == name) } },
        )
    }
}

private fun lineShape(
    s: PlacedSeries, layout: ChartLayout, scale: ValueScale, density: Density, isDark: Boolean, isCrowded: Boolean, other: PlacedSeries?,
): Shape = with(density) {
    val style = s.style
    val part = s.partIn(layout, scale)
    val x = part.x
    val y = part.y
    val isLine = style.drawStyle == DrawStyle.LINE
    val hasLine = isLine && style.lineWidth > 0
    val opacity = if (other != null && style.fillOpacity == 0f) 0.35f else if (isLine) style.fillOpacity else 0f
    val zero = layout.plot.bottom - layout.plot.height * scale.position(
        if (scale.isLog) scale.min else 0.0.coerceIn(scale.min, scale.max),
    ).coerceIn(0f, 1f)
    // One physical pixel per CSS pixel is too thin to be the loudest thing on the card.
    val width = style.lineWidth.coerceAtLeast(if (isCrowded) 1.1f else 1.5f).dp.toPx()

    val line = if (hasLine) Path() else null
    val area = if (opacity > 0) Path() else null
    val lonely = ArrayList<Offset>()
    val tangents = if (style.curve == Curve.SMOOTH && !part.isDecimated) tangents(x, y, part.starts) else null
    val below = part.base
    val lower = other?.partIn(layout, layout.scales.getValue(other.series.axis))
    val belowTangents = if (tangents != null && below != null) tangents(x, below, part.starts) else null
    var i = 0
    while (i < x.size) {
        var end = i
        while (end + 1 < x.size && !part.starts[end + 1]) end++
        if (end == i) lonely += Offset(x[i], y[i]) else {
            line?.moveTo(x[i], y[i])
            line?.follow(x, y, i, end, style.curve, tangents)
            if (area != null) {
                area.moveTo(x[i], y[i])
                area.follow(x, y, i, end, style.curve, tangents)
                val band = lower?.between(x[i], x[end])
                when {
                    band != null -> for (k in band.indices.reversed()) area.lineTo(band[k].x, band[k].y)
                    below != null -> { area.lineTo(x[end], below[end]); area.followBack(x, below, end, i, style.curve, belowTangents) }
                    else -> { area.lineTo(x[end], zero); area.lineTo(x[i], zero) }
                }
                area.close()
            }
        }
        i = end + 1
    }
    val dotSize = style.pointSize.dp.toPx() * 1.15f
    val showsAll = when {
        style.drawStyle == DrawStyle.POINTS || style.points == PointMode.ALWAYS -> true
        style.points == PointMode.NEVER -> false
        else -> part.count <= layout.plot.width / (style.pointSize * 2).dp.toPx()
    }
    val stops = byValue(s, scale, isDark)
    val fill = when {
        area == null -> null
        style.gradient == Gradient.SCHEME && stops != null -> layout.vertical(stops.map { (at, c) -> at to c.copy(alpha = c.alpha * opacity) })
        style.gradient == Gradient.HUE -> layout.vertical(hues(s.color).map { (at, c) -> at to c.copy(alpha = opacity) })
        // Strongest at the values and gone at zero, on either side of it.
        style.gradient == Gradient.OPACITY || style.gradient == Gradient.SCHEME -> {
            val at = ((layout.plot.bottom - zero) / layout.plot.height).coerceIn(0f, 1f)
            val faint = s.color.copy(alpha = opacity * 0.08f)
            val strong = s.color.copy(alpha = opacity)
            layout.vertical(buildList {
                if (at > 0.01f) add(0f to strong)
                add(at to faint)
                if (at < 0.99f) add(1f to strong)
            })
        }
        else -> SolidColor(s.color.copy(alpha = opacity))
    }
    val ink = when {
        style.gradient == Gradient.SCHEME && stops != null -> layout.vertical(stops)
        style.gradient == Gradient.HUE -> layout.vertical(hues(s.color))
        else -> SolidColor(s.color)
    }
    val effect = style.dashes.takeIf { it.isNotEmpty() }?.let { d ->
        // Round ends reach into the gaps.
        PathEffect.dashPathEffect(
            FloatArray(d.size) { n ->
                val length = d[n].dp.toPx()
                if (style.isDotted && n % 2 == 1) maxOf(length, width * 2) else length.coerceAtLeast(0.1f)
            },
        )
    }
    Shape(
        s, area, fill, line, ink, Stroke(
            width, cap = if (effect != null && !style.isDotted) StrokeCap.Butt else StrokeCap.Round, join = StrokeJoin.Round, pathEffect = effect,
        ),
        dots = if (showsAll) List(x.size) { Offset(x[it], y[it]) } else lonely,
        dotSize = if (showsAll) dotSize.coerceAtLeast(width) else maxOf(dotSize * 0.8f, width * 1.8f),
    )
}

/** The points of a series on the screen, thinned out to what it can show. */
private class Part(
    val x: FloatArray, val y: FloatArray, val base: FloatArray?, val starts: BooleanArray, /** Before thinning out. */ val count: Int,
) {
    val isDecimated: Boolean get() = x.size < count

    /** The points from [from] to [to], with ends in between where needed; null when there are fewer than two. */
    fun between(from: Float, to: Float): List<Offset>? {
        val result = ArrayList<Offset>()
        for (i in x.indices) {
            if (i > 0) for (edge in floatArrayOf(from, to)) if (x[i - 1] < edge && x[i] > edge) result += Offset(
                edge, y[i - 1] + (y[i] - y[i - 1]) * (edge - x[i - 1]) / (x[i] - x[i - 1]),
            )
            if (x[i] in from..to) result += Offset(x[i], y[i])
        }
        return result.takeIf { it.size > 1 }
    }
}

private fun PlacedSeries.partIn(layout: ChartLayout, scale: ValueScale): Part {
    val p = points
    // The neighbours outside are where lines come from and go to.
    val first = (p.indexFrom(layout.from) - 1).coerceAtLeast(0)
    val end = (p.indexFrom(layout.to) + 2).coerceAtMost(p.size).let { var e = it; while (e < p.size && p.x[e] <= layout.to) e++; e }
    val n = (end - first).coerceAtLeast(0)
    val plot = layout.plot
    val x = FloatArray(n) { layout.x(p.x[first + it]) }
    val y = FloatArray(n) { plot.bottom - plot.height * scale.position(p.y[first + it]) }
    val lower = base?.let { b -> FloatArray(n) { plot.bottom - plot.height * scale.position(b[first + it]) } }
    val starts = BooleanArray(n) { it == 0 || p.starts[first + it] }
    if (n <= plot.width) return Part(x, y, lower, starts, n)
    val kept = decimate(x, y, starts)
    return Part(
        FloatArray(kept.size) { x[kept[it]] }, FloatArray(kept.size) { y[kept[it]] }, lower?.let { b -> FloatArray(kept.size) { b[kept[it]] } },
        BooleanArray(kept.size) { starts[kept[it]] }, n,
    )
}

/** Slopes for a smooth curve through all points that never goes beyond them (Fritsch and Carlson's). */
internal fun tangents(x: FloatArray, y: FloatArray, starts: BooleanArray): FloatArray {
    val m = FloatArray(x.size)
    fun slope(i: Int) = if (x[i + 1] > x[i]) (y[i + 1] - y[i]) / (x[i + 1] - x[i]) else 0f
    for (i in x.indices) {
        val hasBefore = i > 0 && !starts[i]
        val hasAfter = i + 1 < x.size && !starts[i + 1]
        m[i] = when {
            hasBefore && hasAfter -> {
                val a = slope(i - 1)
                val b = slope(i)
                if (a * b <= 0) 0f else {
                    val before = x[i] - x[i - 1]
                    val after = x[i + 1] - x[i]
                    3 * (before + after) / ((2 * after + before) / a + (after + 2 * before) / b)
                }
            }
            hasBefore -> slope(i - 1)
            hasAfter -> slope(i)
            else -> 0f
        }
    }
    return m
}

private fun Path.follow(x: FloatArray, y: FloatArray, from: Int, to: Int, curve: Curve, tangents: FloatArray?) {
    for (i in from until to) when {
        curve == Curve.STEP_AFTER -> { lineTo(x[i + 1], y[i]); lineTo(x[i + 1], y[i + 1]) }
        curve == Curve.STEP_BEFORE -> { lineTo(x[i], y[i + 1]); lineTo(x[i + 1], y[i + 1]) }
        tangents != null -> {
            val third = (x[i + 1] - x[i]) / 3
            cubicTo(x[i] + third, y[i] + tangents[i] * third, x[i + 1] - third, y[i + 1] - tangents[i + 1] * third, x[i + 1], y[i + 1])
        }
        else -> lineTo(x[i + 1], y[i + 1])
    }
}

private fun Path.followBack(x: FloatArray, y: FloatArray, from: Int, to: Int, curve: Curve, tangents: FloatArray?) {
    for (i in from downTo to + 1) when {
        curve == Curve.STEP_AFTER -> { lineTo(x[i], y[i - 1]); lineTo(x[i - 1], y[i - 1]) }
        curve == Curve.STEP_BEFORE -> { lineTo(x[i - 1], y[i]); lineTo(x[i - 1], y[i - 1]) }
        tangents != null -> {
            val third = (x[i] - x[i - 1]) / 3
            cubicTo(x[i] - third, y[i] - tangents[i] * third, x[i - 1] + third, y[i - 1] + tangents[i - 1] * third, x[i - 1], y[i - 1])
        }
        else -> lineTo(x[i - 1], y[i - 1])
    }
}

/** The shortest distance between two points: the time one bar stands for. */
internal fun Points.shortestStep(): Double {
    var least = Double.POSITIVE_INFINITY
    for (i in 1 until size) { val d = x[i] - x[i - 1]; if (d > 0 && d < least) least = d }
    return least
}

private fun barShape(s: PlacedSeries, layout: ChartLayout, scale: ValueScale, density: Density, isDark: Boolean): Shape = with(density) {
    val style = s.style
    val p = s.points
    val plot = layout.plot
    val step = p.shortestStep().takeIf { it.isFinite() } ?: s.series.field.config.interval ?: ((layout.to - layout.from) / 12)
    val space = (plot.width * (step / (layout.to - layout.from))).toFloat().coerceAtMost(plot.width)
    // A pixel alone could hardly be seen.
    val width = (space * style.barWidth).coerceAtMost(style.barMaxWidth?.dp?.toPx() ?: Float.MAX_VALUE).coerceAtLeast(1.dp.toPx())
    val zero = scale.position(if (scale.isLog) scale.min else 0.0.coerceIn(scale.min, scale.max))
    val reach = step
    val first = p.indexFrom(layout.from - reach)
    val end = p.indexFrom(layout.to + reach)
    fun y(position: Float) = plot.bottom - plot.height * position
    fun left(i: Int) = layout.x(p.x[i]) - when (style.barAlignment) { -1 -> width; 1 -> 0f; else -> width / 2 }

    val outline = if (width >= 5.dp.toPx() && style.fillOpacity < 1f) style.lineWidth.dp.toPx().coerceAtMost(width / 3) else 0f
    val area = Path()
    val border = if (outline > 0) Path() else null
    val radius = if (s.base == null && width >= 6.dp.toPx()) minOf(width / 4, 3.dp.toPx()) else 0f
    if (end - first > plot.width) {
        // More bars than pixels: each column shows how far they reach.
        var i = first
        while (i < end) {
            val column = floor(left(i))
            var low = zero
            var high = zero
            if (s.base != null) { low = Float.MAX_VALUE; high = -Float.MAX_VALUE }
            while (i < end && floor(left(i)) == column) {
                val v = scale.position(p.y[i])
                val b = s.base?.let { scale.position(it[i]) } ?: zero
                low = minOf(low, v, b)
                high = maxOf(high, v, b)
                i++
            }
            area.addRect(Rect(column, y(high), column + maxOf(1f, floor(width)), y(low).coerceAtLeast(y(high) + 0.5f)))
        }
    } else for (i in first until end) {
        val x = left(i)
        val v = y(scale.position(p.y[i]))
        val b = y(s.base?.let { scale.position(it[i]) } ?: zero)
        // One that would only peek in at the edge isn't a part of this time range.
        if (abs(v - b) < 0.01f || x >= plot.right - 0.5f || x + width <= plot.left + 0.5f) continue
        // Bars on top of each other keep a hair's breadth between them.
        val rect = Rect(x, minOf(v, b), x + width, maxOf(v, b).coerceAtLeast(minOf(v, b) + 1))
        area.addBar(rect, if (p.y[i] >= 0) radius else 0f, if (p.y[i] < 0) radius else 0f)
        border?.addBar(rect.deflate(minOf(outline / 2, rect.height / 2)), if (p.y[i] >= 0) radius else 0f, if (p.y[i] < 0) radius else 0f)
    }
    val stops = byValue(s, scale, isDark)
    // Thin bars are all outline on the web, so they are as strong as one.
    val opacity = if (outline == 0f && style.lineWidth > 0) maxOf(style.fillOpacity, 0.85f) else style.fillOpacity
    val (fill, ink) = when {
        style.gradient == Gradient.SCHEME && stops != null -> layout.vertical(
            stops.map { (at, c) -> at to c.copy(alpha = c.alpha * opacity) },
        ) to layout.vertical(stops)
        style.gradient == Gradient.HUE -> layout.vertical(
            hues(s.color).map { (at, c) -> at to c.copy(alpha = opacity) },
        ) to layout.vertical(hues(s.color))
        style.gradient == Gradient.OPACITY -> layout.vertical(
            listOf(0f to s.color.copy(alpha = opacity * 0.15f), 1f to s.color.copy(alpha = opacity)),
        ) to SolidColor(s.color)
        else -> SolidColor(s.color.copy(alpha = opacity)) to SolidColor(s.color)
    }
    Shape(s, area.takeIf { opacity > 0 }, fill, border, ink, Stroke(outline), barSpace = maxOf(width, space))
}

private fun Path.addBar(rect: Rect, top: Float, bottom: Float) {
    if (top == 0f && bottom == 0f) addRect(rect) else {
        val a = CornerRadius(minOf(top, rect.height))
        val b = CornerRadius(minOf(bottom, rect.height))
        addRoundRect(RoundRect(rect, a, a, b, b))
    }
}

/** A gradient over the height of the chart; [stops] go from the bottom (0) to the top (1). */
private fun ChartLayout.vertical(stops: List<Pair<Float, Color>>): Brush =
    if (stops.size == 1) SolidColor(stops[0].second)
    else Brush.linearGradient(*stops.toTypedArray(), start = Offset(0f, plot.bottom), end = Offset(0f, plot.top))

private fun hues(color: Color): List<Pair<Float, Color>> {
    val hsl = FloatArray(3)
    ColorUtils.colorToHSL(color.toArgb(), hsl)
    fun turned(by: Float, lighter: Float) = Color(
        ColorUtils.HSLToColor(floatArrayOf((hsl[0] + by + 360) % 360, hsl[1], (hsl[2] + lighter).coerceIn(0f, 1f))),
    )
    return listOf(0f to turned(-25f, -0.04f), 0.5f to color, 1f to turned(25f, 0.04f))
}

/** The colors along the axis when the dashboard colors by value; null when the whole series has one color. */
private fun byValue(s: PlacedSeries, scale: ValueScale, isDark: Boolean): List<Pair<Float, Color>>? {
    val field = s.series.field
    val mode = field.config.color?.mode ?: return null
    if (s.style.gradient != Gradient.SCHEME) return null
    if (mode == "thresholds") {
        val steps = thresholds(field, scale, isDark)
        if (steps.isEmpty()) return null
        return buildList {
            steps.forEach { (value, color) ->
                val at = if (value.isInfinite()) 0f else scale.position(value).coerceIn(0f, 1f)
                // What ends at the bottom would still color what sticks out below it.
                if (at <= 0f) clear() else if (isNotEmpty()) add(at to last().second)
                add(at to color)
            }
            add(1f to last().second)
        }
    }
    if (!mode.startsWith("continuous")) return null
    // Turned around and stacked series are colored by where they are drawn.
    return (0..COLOR_STEPS).mapNotNull { i ->
        val at = i / COLOR_STEPS.toFloat()
        field.display(scale.valueAt(at)).color.takeIf { it.isSpecified }?.let { at to it }
    }.takeIf { it.size > 1 }
}

private const val COLOR_STEPS = 16

/** Each threshold's value and color, ascending. The first one starts at minus infinity. */
internal fun thresholds(field: DisplayField, scale: ValueScale, isDark: Boolean): List<Pair<Double, Color>> =
    thresholdColors(field.config, isDark, field.config.min ?: scale.min, field.config.max ?: scale.max)
