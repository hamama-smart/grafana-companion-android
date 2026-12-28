package io.github.yogevm15.grafana.dashboard.panels.timeseries

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.dashboard.chart.LANE_HEIGHT
import io.github.yogevm15.grafana.dashboard.chart.ScaleKind
import io.github.yogevm15.grafana.dashboard.chart.ScaleOptions
import io.github.yogevm15.grafana.dashboard.chart.ValueScale
import io.github.yogevm15.grafana.dashboard.chart.chartTimeTicks
import io.github.yogevm15.grafana.dashboard.chart.preciseTime
import io.github.yogevm15.grafana.dashboard.chart.scaleLabels
import io.github.yogevm15.grafana.dashboard.chart.tabular
import io.github.yogevm15.grafana.dashboard.chart.valueScale
import io.github.yogevm15.grafana.dashboard.chart.widestTimeLabel
import io.github.yogevm15.grafana.dashboard.field.DisplayField
import io.github.yogevm15.grafana.dashboard.field.formatNumber
import io.github.yogevm15.grafana.dashboard.model.ValueMapping
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

/** Room for the halves of bars whose times are at the ends of the chart: how much more it has to show before and after. */
internal fun barRoom(chart: List<PlacedSeries>, candles: Candles?, from: Double, to: Double): Pair<Double, Double> {
    var before = 0.0
    var after = 0.0
    for (s in chart) {
        val p = s.points
        if (p.size == 0 || s.series.isDrawn && s.style.drawStyle != DrawStyle.BARS || !s.series.isDrawn && candles == null) continue
        val step = p.shortestStep().takeIf { it.isFinite() } ?: ((to - from) / 12)
        val width = step.coerceAtMost((to - from) / 6) * if (s.series.isDrawn) s.style.barWidth.toDouble() else 0.7
        val alignment = if (s.series.isDrawn) s.style.barAlignment else 0
        val first = p.x.getOrNull(p.indexFrom(from))?.takeIf { it <= to } ?: continue
        val last = p.x[p.indexFrom(to).let { if (it < p.size && p.x[it] == to) it else it - 1 }]
        before = maxOf(before, width * (1 - alignment) / 2 - (first - from))
        after = maxOf(after, width * (1 + alignment) / 2 - (to - last))
    }
    return before to after
}

/** What runs from left to right: time, or the numbers of a field. */
internal class Horizontal(
    val from: Double, val to: Double, val zone: ZoneId, /** Null for time. */ val field: DisplayField? = null,
    /** All time zones the panel wants to see, when it's more than [zone]. */
    val zones: List<ZoneId> = listOf(zone),
) {
    val isTime: Boolean get() = this.field == null

    fun describe(x: Double, step: Double): String =
        if (field == null) preciseTime(x.toLong(), step.toLong().coerceAtLeast(1), zone) else "${field.title}  ${field.display(x).full}"

    fun ticks(from: Double, to: Double, max: Int, zone: ZoneId = this.zone): List<Pair<Double, String>> =
        if (field == null) chartTimeTicks(from.toLong(), to.toLong(), max, zone).map { it.at.toDouble() to it.label } else {
            val scale = valueScale(from, to, ScaleOptions(min = from, max = to, unit = field.config.unit, decimals = field.config.decimals), max - 1)
            scale.ticks.zip(exactLabels(scale.ticks, field))
        }

    fun widest(from: Double, to: Double): String =
        if (field == null) widestTimeLabel(from.toLong(), to.toLong(), zone) else ticks(from, to, 4).maxByOrNull { it.second.length }?.second.orEmpty()
}

internal class ValueAxis(
    val scale: ValueScale, val labels: List<TextLayoutResult>, val title: TextLayoutResult?, val isLeft: Boolean,
    /** Where the labels end (left) or start (right). */
    val x: Float, val color: Color, val hasGrid: Boolean, val hasLine: Boolean = false,
)

/** One line of labels below the chart; with several time zones, each has its own. */
internal class TickRow(val name: TextLayoutResult?, val ticks: List<Pair<Double, TextLayoutResult>>)

/** Where everything is, for one size and one stretch of time. Pixels from the top left. */
internal class ChartLayout(
    val size: Size, val plot: Rect, val from: Double, val to: Double, val scales: Map<String, ValueScale>, val axes: List<ValueAxis>,
    val rows: List<TickRow>, private val rowHeight: Float,
    /** What runs from left to right, when it isn't time. */
    val name: TextLayoutResult? = null,
) {
    /** Where the first line of labels below the chart ends. */
    val labelBottom: Float get() = size.height - (name?.size?.height ?: 0) - rowHeight * (rows.size - 1)

    fun rowBottom(row: Int): Float = labelBottom + rowHeight * row

    fun x(at: Double): Float = plot.left + (plot.width * ((at - from) / (to - from))).coerceIn(-1e5, 1e5).toFloat()
    fun at(x: Float): Double = from + (x - plot.left) / plot.width.toDouble() * (to - from)
    fun y(axis: String, v: Double): Float = plot.bottom - plot.height * (scales[axis]?.position(v) ?: 0f)
}

internal class ChartText(
    val measurer: TextMeasurer, label: TextStyle, val color: Color, /** For what has to be read more easily. */ val strong: Color,
) {
    val label = label.copy(color = color, textDirection = TextDirection.Ltr).tabular
}

/** The lowest and highest value drawn between [from] and [to], and the lowest above zero. */
internal class Extent {
    var low = Double.POSITIVE_INFINITY
    var high = Double.NEGATIVE_INFINITY
    var lowestPositive = Double.POSITIVE_INFINITY

    fun add(v: Double) {
        if (v < low) low = v
        if (v > high) high = v
        if (v > 0 && v < lowestPositive) lowestPositive = v
    }

    fun add(series: PlacedSeries, from: Double, to: Double) {
        val p = series.points
        var first = p.indexFrom(from)
        var end = p.indexFrom(to).let { var e = it; while (e < p.size && p.x[e] <= to) e++; e }
        // A line may cross the chart although none of its points is inside.
        if (first == end) { first = (first - 1).coerceAtLeast(0); end = (end + 1).coerceAtMost(p.size) }
        val base = series.base
        for (i in first until end) {
            add(p.y[i])
            if (base != null) add(base[i])
        }
    }
}

/** The settings of the axis that [series] share. */
internal fun scaleOptions(series: List<PlacedSeries>, extent: Extent): ScaleOptions {
    val style = series[0].style
    val config = series[0].series.field.config
    if (style.stacking == Stacking.PERCENT) {
        return ScaleOptions(min = if (extent.low < 0) -1.0 else 0.0, max = if (extent.high > 0 || extent.low >= 0) 1.0 else 0.0, unit = "percentunit")
    }
    series[0].series.states?.let { return ScaleOptions(min = -0.1, max = maxOf(1, it.size - 1) + 0.1) }
    return ScaleOptions(
        style.scale, style.logBase, style.linearUpTo, config.min, config.max, style.softMin, style.softMax, style.isCentered,
        hasZero = series.any { it.series.isDrawn && it.style.drawStyle == DrawStyle.BARS }, unit = config.unit, decimals = config.decimals,
    )
}

private const val WIDE = 600

internal fun layOut(
    chart: List<PlacedSeries>, candles: Candles?, horizontal: Horizontal, from: Double, to: Double, size: Size, text: ChartText, density: Density,
    /** Lines of marks below the chart. */
    lanes: Int = 0,
): ChartLayout =
    with(density) {
        val measurer = text.measurer
        val height = measurer.measure("0", text.label).size.height
        val isWide = size.width >= WIDE.dp.toPx()
        val byAxis = chart.groupBy { it.series.axis }
        val extents = byAxis.mapValues { (_, list) -> Extent().also { e -> list.forEach { e.add(it, from, to) } } }
        val sides = LinkedHashMap<String, Boolean>()
        // Volumes below prices only take what others leave.
        val quietAxis = candles?.volumeAxis?.takeIf { candles.hasPrice }
        for ((axis, list) in byAxis) {
            val wanted = when (list[0].style.placement) {
                Placement.HIDDEN -> continue
                Placement.LEFT -> true
                Placement.RIGHT -> false
                Placement.AUTO -> true !in sides.values
            }
            if (axis == quietAxis) continue
            // A phone has room for one axis on each side. The values of the others are a touch away.
            if (sides.values.count { it == wanted } < if (isWide) 2 else 1) sides[axis] = wanted
        }
        val hasRoom = false !in sides.values && size.width >= 300.dp.toPx()
        if (hasRoom && quietAxis in byAxis && byAxis.getValue(quietAxis!!)[0].style.placement != Placement.HIDDEN) {
            sides[quietAxis] = false
        }
        if (size.width < 180.dp.toPx() && true in sides.values) sides.values.removeAll { !it }
        val hasTitles = sides.keys.any { byAxis.getValue(it)[0].style.axisLabel != null }

        // Labels and values that stand above the highest point need some room too.
        val top = (if (chart.any { it.style.showValues }) height + 4.dp.toPx() else height / 2f) + if (hasTitles) height + 6.dp.toPx() else 0f
        val name = horizontal.field?.let { f ->
            measurer.measure(
                SeriesStyle.of(f.config.custom).axisLabel ?: f.title, text.label.copy(textDirection = TextDirection.ContentOrLtr), TextOverflow.Ellipsis,
                maxLines = 1, constraints = Constraints(maxWidth = size.width.toInt()),
            )
        }
        val rowHeight = height + 2.dp.toPx()
        val bottom = size.height - (name?.size?.height ?: 0) - height - rowHeight * (horizontal.zones.size - 1) -
            if (lanes == 0) 7.dp.toPx() else 4.dp.toPx() + LANE_HEIGHT.toPx() * lanes
        val target = ((bottom - top) / (height * 1.5f)).toInt().coerceIn(2, 8)
        val scales = byAxis.mapValues { (axis, list) ->
            val e = extents.getValue(axis)
            val low = if (e.low > e.high) Double.NaN else e.low
            val options = scaleOptions(list, e)
            if (axis == quietAxis) ValueScale(
                0.0, maxOf(e.high * candles.volumeRoom, 1e-9), if (e.high > 0) valueScale(
                    0.0, e.high, ScaleOptions(max = e.high, unit = options.unit), 1,
                ).ticks else emptyList(),
            )
            else list[0].series.states?.let { ValueScale(options.min!!, options.max!!, (0..maxOf(1, it.size - 1)).map { n -> n.toDouble() }) }
                ?: valueScale(low, if (e.low > e.high) Double.NaN else e.high, options, target, e.lowestPositive).withMeanings(list)
        }
        val gap = 6.dp.toPx()
        val edge = 4.dp.toPx()
        var left = 0f
        var right = size.width
        val axes = sides.map { (axis, isLeft) ->
            val first = byAxis.getValue(axis)[0]
            val style = if (first.style.hasColoredAxis) text.label.copy(color = lerp(first.color, text.strong, 0.2f)) else text.label
            val scale = scales.getValue(axis)
            // Digits don't fill the height of their line.
            val spots = apart(scale, bottom - top, height * 0.8f)
            val most = (size.width * 0.3f).toInt()
            fun widthOf(text: String) = measurer.measure(text, style, maxLines = 1, softWrap = false).size.width
            val labels = shortened(axisTexts(first.series, scale, first.style.stacking), first.series, scale) { widthOf(it) <= most }
                .mapIndexed { i, label -> if (i in spots) label else "" }.map {
                    measurer.measure(it, style, TextOverflow.Ellipsis, maxLines = 1, softWrap = false, constraints = Constraints(maxWidth = most))
                }
            // On a phone, lining up with the chart above isn't worth the room.
            val least = if (isWide) first.style.axisWidth?.dp?.toPx() ?: 0f else 0f
            val width = ((labels.maxOfOrNull { it.size.width } ?: 0) + gap).coerceAtLeast(minOf(least, size.width * 0.3f))
            val title = first.style.axisLabel?.let {
                measurer.measure(
                    it, style.copy(textDirection = TextDirection.ContentOrLtr), TextOverflow.Ellipsis, maxLines = 1,
                    constraints = Constraints(maxWidth = (size.width / maxOf(1, sides.size) - gap).toInt().coerceAtLeast(0)),
                )
            }
            val x = if (isLeft) { left += width; left - gap } else { right -= width; right + gap }
            ValueAxis(scale, labels, title, isLeft, x, style.color, first.style.hasGrid && axis != quietAxis, first.style.hasAxisLine)
        }
        // Half of the round end of a line, or of the first time's label, has to fit too.
        val plot = Rect(maxOf(left, edge), top, minOf(right, size.width - edge).coerceAtLeast(maxOf(left, edge) + 1), bottom.coerceAtLeast(top + 1))
        val widest = measurer.measure(horizontal.widest(from, to), text.label).size.width
        val count = (plot.width / (widest + 22.dp.toPx())).toInt().coerceIn(2, 12)
        val rows = horizontal.zones.map { zone ->
            val ticks = if (from >= to) emptyList() else horizontal.ticks(from, to, count + 1, zone).map { (at, label) ->
                at to measurer.measure(label, text.label, maxLines = 1, softWrap = false)
            }
            TickRow(
                if (horizontal.zones.size == 1) null else measurer.measure(zoneName(zone, to.toLong()), text.label, maxLines = 1, softWrap = false),
                ticks,
            )
        }
        ChartLayout(size, plot, from, to, scales, axes, rows, rowHeight, name)
    }

/** When all values stand for something, as 0 for "OK" and 1 for "Warning", there is nothing to label between them. */
private fun ValueScale.withMeanings(series: List<PlacedSeries>): ValueScale {
    val meanings = series[0].series.field.config.mappings.filterIsInstance<ValueMapping.Values>()
        .flatMap { it.results.keys }.mapNotNull { it.toDoubleOrNull() }.toSet()
    if (meanings.isEmpty() || kind != ScaleKind.LINEAR || series.any { s -> s.base != null || s.points.y.any { it !in meanings } }) return this
    return ValueScale(min, max, meanings.filter { it in min..max }.sorted())
}

/** Which values of a scale can have a label without touching each other. Zero matters most, then those far from it. */
private fun apart(scale: ValueScale, height: Float, room: Float): Set<Int> {
    val places = scale.ticks.map { scale.position(it) * height }
    val kept = ArrayList<Int>()
    val order = scale.ticks.indices.sortedByDescending { if (scale.ticks[it] == 0.0) Double.MAX_VALUE else abs(scale.ticks[it]) }
    for (i in order) if (kept.none { abs(places[it] - places[i]) < room }) kept += i
    return kept.toSet()
}

/** The texts beside an axis. Values with a mapping show what they mean. */
private fun axisTexts(series: Series, scale: ValueScale, stacking: Stacking): List<String> {
    val states = series.states
    val field = series.field
    return when {
        stacking == Stacking.PERCENT -> scaleLabels(scale, "percentunit", null)
        states != null && states.isNotEmpty() -> scale.ticks.map { field.display(states.getOrNull(it.toInt()).orEmpty()).full }
        states != null -> scale.ticks.map { v -> (if (field.field.values.any { it is Boolean }) field.display(v != 0.0) else field.display(v)).full }
        scale.kind != ScaleKind.LINEAR -> scale.ticks.map { exactLabels(listOf(it), field)[0] }
        else -> exactLabels(scale.ticks, field)
    }
}

/** Half of a number is a wrong one, unlike half of a name: when not all of [texts] fit, long numbers are written as "20 K", or else not at all. */
private fun shortened(texts: List<String>, series: Series, scale: ValueScale, fits: (String) -> Boolean): List<String> {
    if (series.states != null || series.field.config.mappings.isNotEmpty() || texts.all(fits)) return texts
    val isPlain = series.style.stacking != Stacking.PERCENT && series.field.config.unit in setOf(null, "", "none", "locale")
    return (if (isPlain) fewestDecimals { d -> scale.ticks.map { plainText(it, "short", d) } } else texts).map { if (fits(it)) it else "" }
}

/** With as few decimals as show the values as they are, or as the dashboard says, unless that makes different values look the same. */
private fun exactLabels(ticks: List<Double>, field: DisplayField): List<String> {
    val best = fewestDecimals { d -> ticks.map { field.tick(it, d) } }
    if (field.config.decimals == null || best.isDistinct()) return best
    return fewestDecimals { d -> ticks.map { plainText(it, field.config.unit, d) } }
}

private fun fewestDecimals(labels: (Int) -> List<String>): List<String> =
    (0..12).firstNotNullOfOrNull { d -> labels(d).takeIf { it.isDistinct() && it == labels(d + 3) } }
        ?: (1..12).firstNotNullOfOrNull { d -> labels(d).takeIf { it.isDistinct() } }
        ?: labels(2)

private fun plainText(v: Double, unit: String?, decimals: Int) = formatNumber(v, unit, decimals).let { it.prefix + it.text.withoutZeros() + it.suffix }

private fun List<String>.isDistinct() = toSet().size == size

private fun String.withoutZeros() = if ('.' in this && 'e' !in this) trimEnd('0').trimEnd('.') else this

/** Where the labels of a [row] go so that none is cut off or covers its neighbour. */
internal fun ChartLayout.timeLabels(row: Int, gap: Float, xOf: (Double) -> Float = ::x): List<Pair<TextLayoutResult, Offset>> {
    // Rather every second one, or third, than one missing here and there. Which ones doesn't change while the chart slides, or they would blink.
    val every = (1..rows[row].ticks.size).firstOrNull { timeLabels(row, gap, it, ::x) != null } ?: 1
    return timeLabels(row, gap, every, xOf, skips = true).orEmpty()
}

/** Null when one of them would cover the one before, unless it [skips] such ones. */
private fun ChartLayout.timeLabels(
    row: Int, gap: Float, every: Int, xOf: (Double) -> Float, skips: Boolean = false,
): List<Pair<TextLayoutResult, Offset>>? {
    val result = ArrayList<Pair<TextLayoutResult, Offset>>()
    val bottom = rowBottom(row)
    var end = Float.NEGATIVE_INFINITY
    rows[row].name?.let { name ->
        result += name to Offset(0f, bottom - name.size.height)
        end = name.size.width.toFloat()
    }
    val first = result.size
    rows[row].ticks.forEachIndexed { i, (at, text) ->
        val middle = xOf(at)
        if (i % every != 0 || middle < plot.left - 1 || middle > plot.right + 1) return@forEachIndexed
        val wanted = middle - text.size.width / 2f
        val left = wanted.coerceIn(0f, (size.width - text.size.width).coerceAtLeast(0f))
        // One that had to move far from its place says the wrong thing.
        if (abs(left - wanted) > text.size.width / 4f && result.size > first) return@forEachIndexed
        // The name of the time zone may cover the first ones.
        if (left < end + gap) if (result.size > first && !skips) return null else return@forEachIndexed
        result += text to Offset(left, bottom - text.size.height)
        end = left + text.size.width
    }
    return result
}

/** Short, such as "UTC" or "GMT+2", as of the time shown. */
private fun zoneName(zone: ZoneId, at: Long): String =
    DateTimeFormatter.ofPattern("zzz", Locale.getDefault()).format(Instant.ofEpochMilli(at).atZone(zone)).let { if (it == "Z") "UTC" else it }

internal val ValueScale.isLog: Boolean get() = kind == ScaleKind.LOG
