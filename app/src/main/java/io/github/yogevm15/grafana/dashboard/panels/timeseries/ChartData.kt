package io.github.yogevm15.grafana.dashboard.panels.timeseries

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import io.github.yogevm15.grafana.dashboard.field.COMPARISON
import io.github.yogevm15.grafana.dashboard.field.DisplayField
import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.field.classicColor
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.earlierBy
import io.github.yogevm15.grafana.dashboard.query.Annotation
import io.github.yogevm15.grafana.dashboard.query.exemplarsOf
import io.github.yogevm15.grafana.dashboard.query.isExemplars
import kotlin.math.abs
import kotlin.math.round

/** The points of a series that have a value, by [x] (a time in ms or a number). */
internal class Points(
    val x: DoubleArray,
    val y: DoubleArray,
    /** Whether something is missing before a point, so that no line leads to it. */
    val starts: BooleanArray,
    /** Which row of the frame each one is. */
    val rows: IntArray,
) {
    val size: Int get() = x.size

    /** How far apart they are, on average. */
    val step: Double get() = if (size < 2) 0.0 else (x.last() - x.first()) / (size - 1)

    /** The first point at or after [at]. */
    fun indexFrom(at: Double): Int {
        var low = 0
        var high = size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (x[mid] < at) low = mid + 1 else high = mid
        }
        return low
    }

    /** The point closest to [at], or -1 when there's none. */
    fun nearest(at: Double): Int {
        if (size == 0) return -1
        val next = indexFrom(at)
        return if (next == size || next > 0 && at - x[next - 1] <= x[next] - at) next - 1 else next
    }

    companion object {
        val None = Points(DoubleArray(0), DoubleArray(0), BooleanArray(0), IntArray(0))
    }
}

/** A field that can be drawn, before others are hidden or stacked. */
internal class Series(
    val field: DisplayField,
    val style: SeriesStyle,
    val color: Color,
    val points: Points,
    /** Series with the same one share an axis. */
    val axis: String,
    /** Texts for whole numbers from 0 on, when the values are states. */
    val states: List<String>? = null,
    /** Part of a candle: counts for the axis and the tooltip but has no line. */
    val isDrawn: Boolean = true,
    /** Says that this is the data of an earlier time, such as "1 d earlier"; null for the time of the panel. */
    val earlier: String? = null,
    /** Which series of the panel's time an earlier one compares with, and the other way round. */
    val pair: Any? = null,
) {
    /** Unique in the panel. */
    val name: String get() = this.field.name
    val title: String get() = this.field.title.let { if (earlier == null) it else "${it.removeSuffix(COMPARISON)} ($earlier)" }

    /** Asked for many points while a finger moves, so it has to be known without formatting them. */
    val isColoredByValue: Boolean = this.field.config.mappings.isNotEmpty() || this.field.config.color?.mode.let {
        it == "thresholds" || it?.startsWith("continuous") == true
    }
}

/** A series and where to draw it: stacked on others and turned around as the dashboard says. */
internal class PlacedSeries(
    val series: Series,
    val points: Points,
    /** The other edge of an area or bar; null for zero. */
    val base: DoubleArray?,
) {
    val style: SeriesStyle get() = series.style
    val color: Color get() = series.color
}

internal class ChartSource(
    val series: List<Series>,
    val candles: Candles? = null,
    /** Why there is nothing to draw. */
    val problem: ChartProblem? = null,
    /** Those that came as data rather than next to it. */
    val exemplars: List<Annotation> = emptyList(),
) {
    /** Those a dashboard was saved without, although its legend has them. */
    val initiallyHidden: Set<String> = series.filter { it.style.isHidden }.map { it.name }.toSet()
}

internal sealed interface ChartProblem {
    data object NoTime : ChartProblem
    data object NoNumbers : ChartProblem
    data object SeveralFrames : ChartProblem
    class Unsorted(val field: String) : ChartProblem
}

/** Finds what can be drawn over time. [earlier] is what to add to the names of series of an earlier time. */
internal fun timeSource(frames: List<DisplayFrame>, earlier: String = ""): ChartSource {
    val exemplars = frames.filter { it.frame.isExemplars }
    if (exemplars.isNotEmpty()) return timeSource(frames - exemplars.toSet(), earlier).run {
        ChartSource(series, null, problem, exemplars.flatMap { exemplarsOf(it.frame) })
    }
    val series = ArrayList<Series>()
    // Texts are only drawn when they are all there is. Next to numbers they say what the numbers are about.
    val hasNumbers = frames.any { frame ->
        frame.fields.any { it.type == FieldType.NUMBER || it.type == FieldType.BOOLEAN || it.field.states != null }
    }
    var hasTime = false
    for (frame in frames) {
        val time = frame.time
        val drawable = frame.fields.filter { it.type == FieldType.NUMBER || it.type == FieldType.BOOLEAN || it.field.states != null }
        if (time == null) continue
        hasTime = true
        val by = frame.frame.earlierBy
        val x = positions(time.field).let { all -> if (by == 0L) all else DoubleArray(all.size) { all[it] + by } }
        val fields = if (hasNumbers) drawable else frame.fields.filter { it.type == FieldType.STRING }
        fields.mapNotNullTo(series) { f ->
            val pair = Triple(frame.frame.refId?.removeSuffix("-compare"), f.field.name, f.field.labels)
            seriesOf(f, x, time.config.interval, series.size)?.let {
                if (by == 0L) it.with(pair = pair) else it.with(asEarlier(it.style), series.colorOf(pair) ?: it.color, earlier, pair)
            }
        }
    }
    return ChartSource(
        series,
        problem = when {
            series.isNotEmpty() || frames.isEmpty() -> null
            hasNumbers && !hasTime -> ChartProblem.NoTime
            else -> ChartProblem.NoNumbers
        },
    )
}

private fun List<Series>.colorOf(pair: Any): Color? = firstOrNull { it.pair == pair && it.earlier == null }?.color

/** Looks like the series it's compared with, but steps back behind it. */
private fun asEarlier(style: SeriesStyle) = style.copy(
    dashes = listOf(5f, 4f), isDotted = false, fillOpacity = style.fillOpacity * 0.3f, points = PointMode.NEVER, stackGroup = style.stackGroup + "/earlier",
    showValues = false, thresholds = ThresholdStyle(),
)

private fun Series.with(style: SeriesStyle = this.style, color: Color = this.color, earlier: String? = this.earlier, pair: Any? = this.pair) =
    Series(field, style, if (earlier == null) color else color.copy(alpha = color.alpha * 0.75f), points, axis, states, isDrawn, earlier, pair)

/** The values of a time or number field, NaN for missing ones. */
internal fun positions(field: Field): DoubleArray =
    if (field.type != FieldType.TIME) field.numbers else DoubleArray(field.size) { (field.values[it] as? Number)?.toDouble() ?: Double.NaN }

/** Null when the dashboard hides it everywhere, or when it can't be drawn. */
internal fun seriesOf(field: DisplayField, x: DoubleArray, interval: Double?, index: Int, isDrawn: Boolean = true): Series? {
    var style = SeriesStyle.of(field.config.custom)
    if (style.isHidden && style.hidesLegend) return null
    val states = if (field.type != FieldType.STRING) null else field.field.states ?: field.field.values.filterNotNull().map { it.toString() }.distinct()
    if (states != null && states.size > MAX_STATES) return null
    val isBoolean = field.type == FieldType.BOOLEAN || field.config.unit in BOOLEAN_UNITS
    // There's nothing between two states.
    if ((isBoolean || states != null) && style.curve != Curve.STEP_BEFORE) style = style.copy(curve = Curve.STEP_AFTER, stacking = Stacking.NONE)
    var values = when {
        states != null -> states.withIndex().associate { it.value to it.index.toDouble() }.let { places ->
            DoubleArray(field.field.size) { places[field.field.values[it]?.toString()] ?: Double.NaN }
        }
        isBoolean -> field.field.numbers.let { all ->
            DoubleArray(all.size) { if (all[it].isNaN()) Double.NaN else if (all[it] == 0.0) 0.0 else 1.0 }
        }
        else -> field.field.numbers
    }
    // "No value: 0" is also how dashboards fill gaps.
    field.config.noValue?.trim()?.toDoubleOrNull()?.let { filler ->
        if (states == null) values = DoubleArray(values.size) { if (field.field.values[it] == null) filler else values[it] }
    }
    val color = field.color.takeIf { it.isSpecified } ?: classicColor(index, field.isDark)
    return Series(
        field, style, color, pointsOf(x, values, style, interval), axisKey(field, style, states, isBoolean),
        states ?: if (isBoolean) emptyList() else null, isDrawn,
    )
}

private const val MAX_STATES = 24
private val BOOLEAN_UNITS = setOf("bool", "bool_yes_no", "bool_on_off")

/** Series share an axis when these settings are the same, as on the web. */
private fun axisKey(field: DisplayField, style: SeriesStyle, states: List<String>?, isBoolean: Boolean): String {
    val config = field.config
    val percent = style.stacking == Stacking.PERCENT
    return listOf(
        if (percent) "%" else config.unit, config.min, config.max, style.softMin, style.softMax, style.placement, style.scale, style.logBase, style.axisLabel,
        style.isCentered, isBoolean, states,
    ).joinToString("/")
}

/** Leaves out missing values but remembers where a line has to break. Sorts by [x] when it isn't. */
internal fun pointsOf(x: DoubleArray, values: DoubleArray, style: SeriesStyle, interval: Double?): Points {
    val n = minOf(x.size, values.size)
    var isSorted = true
    var last = Double.NEGATIVE_INFINITY
    for (i in 0 until n) if (!x[i].isNaN()) { if (x[i] < last) isSorted = false; last = x[i] }
    val order = if (isSorted) null else (0 until n).sortedBy { if (x[it].isNaN()) Double.MAX_VALUE else x[it] }
    val xs = DoubleArray(n)
    val ys = DoubleArray(n)
    val starts = BooleanArray(n)
    val rows = IntArray(n)
    var count = 0
    var isMissing = false
    // Data sources that send no empty rows say how far apart the points should be instead.
    val longest = style.insertNulls ?: interval?.takeIf { it > 0 }
    for (k in 0 until n) {
        val i = order?.get(k) ?: k
        if (x[i].isNaN() || !values[i].isFinite()) { isMissing = true; continue }
        val gap = if (count == 0) Double.POSITIVE_INFINITY else x[i] - xs[count - 1]
        starts[count] = count == 0 || (isMissing || longest != null && gap > longest) && gap > style.spanNulls
        xs[count] = x[i]
        ys[count] = values[i]
        rows[count++] = i
        isMissing = false
    }
    return if (count == n) Points(xs, ys, starts, rows) else Points(xs.copyOf(count), ys.copyOf(count), starts.copyOf(count), rows.copyOf(count))
}

/** Hides and stacks series. The order stays. */
internal fun place(source: ChartSource, hidden: Set<String>): List<PlacedSeries> {
    val shown = source.series.filter { it.name !in hidden }
    val turned = shown.map { s ->
        val p = s.points
        when (s.style.flip) {
            Flip.NONE -> p
            Flip.NEGATIVE -> Points(p.x, DoubleArray(p.size) { -p.y[it] + 0.0 }, p.starts, p.rows)
            Flip.CONSTANT -> Points(p.x, DoubleArray(p.size) { p.y[0] }, p.starts, p.rows)
        }
    }
    val result = arrayOfNulls<PlacedSeries>(shown.size)
    val groups = LinkedHashMap<List<Any?>, MutableList<Int>>()
    shown.forEachIndexed { i, s ->
        if (s.style.stacking == Stacking.NONE || !s.isDrawn) result[i] = PlacedSeries(s, turned[i], null) else {
            val style = s.style
            // Below zero they are stacked downwards on their own.
            val isDown = turned[i].y.let { y -> y.any { it < 0 } && y.none { it > 0 } }
            val kind = when (style.drawStyle) { DrawStyle.LINE -> style.curve; DrawStyle.BARS -> style.barAlignment; else -> null }
            groups.getOrPut(listOf(isDown, style.stacking, style.stackGroup, s.axis, style.drawStyle, kind)) { ArrayList() } += i
        }
    }
    for (group in groups.values) stack(group.map { shown[it] }, group.map { turned[it] }).forEachIndexed { n, placed -> result[group[n]] = placed }
    return result.map { it!! }
}

/** The most times a stack is worked out for; more are more than any screen has pixels. */
private const val MAX_STACK_POINTS = 6000

private fun stack(series: List<Series>, given: List<Points>): List<PlacedSeries> {
    var points = given
    var xs = commonX(points)
    if (xs.size > MAX_STACK_POINTS && points.any { it.size != xs.size }) {
        // Series on many different clocks are moved to a shared one.
        val from = xs.first()
        val step = ((xs.last() - from) / (MAX_STACK_POINTS / 2)).takeIf { it > 0 } ?: 1.0
        points = points.map { p -> Points(DoubleArray(p.size) { from + round((p.x[it] - from) / step) * step }, p.y, p.starts, p.rows) }
        xs = commonX(points)
    }
    val sums = DoubleArray(xs.size)
    // Where at least one of them has a line, so that those above it have something to stand on.
    val isJoined = joined(xs, points)
    val placed = points.mapIndexed { n, p ->
        val style = series[n].style
        val x = DoubleArray(xs.size)
        val top = DoubleArray(xs.size)
        val base = DoubleArray(xs.size)
        val starts = BooleanArray(xs.size)
        val rows = IntArray(xs.size)
        var count = 0
        var next = 0
        var isBroken = true
        for (k in xs.indices) {
            while (next < p.size && p.x[next] < xs[k]) next++
            // Of several values for one moment, the last one counts.
            while (next + 1 < p.size && p.x[next + 1] == xs[k]) next++
            val isExact = next < p.size && p.x[next] == xs[k]
            val v = when {
                isExact -> p.y[next]
                style.drawStyle != DrawStyle.LINE || next == 0 || next == p.size -> Double.NaN
                // A missing value adds nothing to those of the others.
                p.starts[next] -> 0.0
                // Another series has a point here, so this one needs the place on its line.
                style.curve == Curve.STEP_AFTER -> p.y[next - 1]
                style.curve == Curve.STEP_BEFORE -> p.y[next]
                else -> p.y[next - 1] + (p.y[next] - p.y[next - 1]) * (xs[k] - p.x[next - 1]) / (p.x[next] - p.x[next - 1])
            }
            if (v.isNaN()) { isBroken = true; continue }
            x[count] = xs[k]
            base[count] = sums[k]
            sums[k] += v
            top[count] = sums[k]
            starts[count] = isBroken || !isJoined[k]
            rows[count++] = if (isExact) p.rows[next] else -1
            isBroken = false
        }
        PlacedSeries(series[n], Points(x.copyOf(count), top.copyOf(count), starts.copyOf(count), rows.copyOf(count)), base.copyOf(count))
    }
    if (series[0].style.stacking != Stacking.PERCENT) return placed
    return placed.map { s ->
        val p = s.points
        var k = 0
        fun share(i: Int, v: Double): Double {
            while (xs[k] < p.x[i]) k++
            return if (sums[k] == 0.0) 0.0 else v / abs(sums[k])
        }
        val base = DoubleArray(p.size) { share(it, s.base!![it]) }
        k = 0
        PlacedSeries(s.series, Points(p.x, DoubleArray(p.size) { share(it, p.y[it]) }, p.starts, p.rows), base)
    }
}

/** Whether a line of any of them leads from the x before to each one. */
private fun joined(xs: DoubleArray, points: List<Points>): BooleanArray {
    val result = BooleanArray(xs.size)
    for (p in points) {
        var k = 0
        for (i in 1 until p.size) if (!p.starts[i]) {
            while (xs[k] <= p.x[i - 1]) if (++k == xs.size) break
            while (k < xs.size && xs[k] <= p.x[i]) result[k++] = true
            // The next line may start where this one ends.
            if (k > 0) k--
        }
    }
    return result
}

/** Every x of any of them, ascending, once. */
private fun commonX(points: List<Points>): DoubleArray {
    val first = points[0].x
    if (points.all { it.x === first || it.x.contentEquals(first) } && (1 until first.size).all { first[it] > first[it - 1] }) return first
    val all = DoubleArray(points.sumOf { it.size })
    var n = 0
    for (p in points) { p.x.copyInto(all, n); n += p.size }
    all.sort()
    var count = 0
    for (v in all) if (count == 0 || v > all[count - 1]) all[count++] = v
    return all.copyOf(count)
}
