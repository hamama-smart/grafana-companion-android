package io.github.yogevm15.grafana.dashboard.panels.category

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.yogevm15.grafana.dashboard.chart.ScaleOptions
import io.github.yogevm15.grafana.dashboard.chart.ValueScale
import io.github.yogevm15.grafana.dashboard.field.DisplayField
import io.github.yogevm15.grafana.dashboard.field.formatNumber
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** One bar. Places along the categories are in px from the start of its group, those along the values from 0 to 1. */
internal class Bar(
    val group: Int, val row: Int, val series: Int, val offset: Float, val size: Float, val from: Float, val to: Float,
    val color: Color, /** The end of a stack, or a bar on its own. */ val isEnd: Boolean, val key: Any,
) {
    var label: TextLayoutResult? = null
}

/** An axis for values with its labels. [isFar] is the one on the other side. */
internal class ValueAxisMarks(val scale: ValueScale, val labels: List<TextLayoutResult>, val options: AxisOptions, val color: Color, val isFar: Boolean)

internal class LabelStyles(val axis: TextStyle, val value: TextStyle)

/** Where everything of a bar chart goes, in a chart of a certain size. */
internal class BarPlan(
    val isVertical: Boolean,
    val plot: Rect,
    /** Where the names start, below the plot or left of it. */
    val namesAt: Float,
    /** The length one group takes, and all of them. More than fits scrolls. */
    val step: Float,
    val rows: IntArray,
    val bars: List<Bar>,
    /** The index of the first bar of each group, and the end. */
    val firsts: IntArray,
    val axes: List<ValueAxisMarks>,
    val brushes: Map<Int, Brush>,
    val categories: CategoryLabels?,
    val isInside: Boolean,
) {
    val length: Float get() = step * rows.size
    val room: Float get() = if (isVertical) plot.width else plot.height
    val scrollRange: Float get() = (length - room).coerceAtLeast(0f)
    val keys: List<Any> = bars.map { it.key }
    val ends = FloatArray(bars.size * 2) { i -> bars[i / 2].let { if (i % 2 == 0) it.from else it.to } }
    /** Every bar starts flat, on the line it stands on. */
    val starts = FloatArray(bars.size * 2) { i -> bars[i / 2].let { if (isInside) 0f else it.from } }

    fun value(fraction: Float) = if (isVertical) plot.bottom - plot.height * fraction else plot.left + plot.width * fraction

    fun rect(bar: Bar, from: Float, to: Float, scroll: Float): Rect {
        val a = (if (isVertical) plot.left else plot.top) + bar.group * step - scroll + bar.offset
        // Whole pixels, or thin bars look blurred and uneven.
        val start = Math.round(a).toFloat()
        val end = max(start + 1f, Math.round(a + bar.size).toFloat())
        val low = value(min(from, to))
        val high = value(max(from, to))
        return if (isVertical) Rect(start, high, end, low) else Rect(low, start, high, end)
    }

    fun groupAt(p: Offset, scroll: Float): Int =
        floor(((if (isVertical) p.x - plot.left else p.y - plot.top) + scroll) / step).toInt().coerceIn(0, rows.lastIndex)

    /** The bar of a group that's closest to a finger. */
    fun barAt(p: Offset, group: Int, scroll: Float): Bar? {
        var best: Bar? = null
        var least = Float.MAX_VALUE
        for (i in firsts[group] until firsts[group + 1]) {
            val r = rect(bars[i], bars[i].from, bars[i].to, scroll)
            val dx = max(0f, max(r.left - p.x, p.x - r.right))
            val dy = max(0f, max(r.top - p.y, p.y - r.bottom))
            // Beside each other only the place across counts, since bars can be short.
            val d = if (isInside) dx + dy else if (isVertical) dx + dy / 1000 else dy + dx / 1000
            if (d < least) { least = d; best = bars[i] }
        }
        return best
    }
}

/** The names below or beside the groups, measured when they come into view. */
internal class CategoryLabels(
    private val rows: IntArray, private val text: (Int) -> String, private val measurer: TextMeasurer, private val style: TextStyle,
    /** Only every so many groups have a name, counted from [phase]. */
    val every: Int, val phase: Int, private val width: Int, private val lines: Int, val rotation: Float = 0f,
) {
    private val known = HashMap<Int, TextLayoutResult>()

    operator fun get(group: Int): TextLayoutResult? =
        if ((group - phase).mod(every) != 0) null else known.getOrPut(group) { measurer.label(text(rows[group]), style, width, lines) }
}

/** Whether a line ends in the middle of a word. */
internal fun TextLayoutResult.hasBrokenWord(): Boolean = (0 until lineCount - 1).any { line ->
    val end = getLineEnd(line)
    val text = layoutInput.text
    end in 1 until text.length && text[end - 1].isLetterOrDigit() && text[end].isLetterOrDigit()
}

internal fun TextMeasurer.label(text: String, style: TextStyle, width: Int = Constraints.Infinity, lines: Int = 1) =
    measure(text, style, TextOverflow.Ellipsis, softWrap = lines > 1, maxLines = lines, constraints = Constraints(maxWidth = width.coerceAtLeast(1)))

/** Names for times that are [step] apart: as much of them as tells one from the next. */
internal fun timeName(t: Long, step: Long, span: Long, zone: ZoneId, locale: Locale): String {
    val day = 86400_000L
    val pattern = when {
        step >= 300 * day -> "yyyy"
        step >= 27 * day -> if (span < 330 * day) "MMM" else "MMM yyyy"
        step >= day * 23 / 24 -> if (span < 8 * day) "EEE d" else "d MMM"
        span > 36 * 3600_000L -> "EEE HH:mm"
        step < 60_000L -> "HH:mm:ss"
        else -> "HH:mm"
    }
    return DateTimeFormatter.ofPattern(pattern, locale).format(Instant.ofEpochMilli(t).atZone(zone))
}

/** The texts of the category axis, by row. */
internal fun categoryNames(category: DisplayField, zone: ZoneId, locale: Locale): (Int) -> String {
    if (category.type != FieldType.TIME || category.config.unit?.startsWith("time:") == true) return { category.at(it).full }
    val times = category.field.times.filter { it != 0L }.sorted()
    val step = times.zipWithNext { a, b -> b - a }.filter { it > 0 }.minOrNull() ?: 0L
    val span = if (times.isEmpty()) 0L else times.last() - times.first()
    return { row ->
        if (category.field.values.getOrNull(row) == null) "" else timeName(category.field.times[row], if (step == 0L) 60_000L else step, span, zone, locale)
    }
}

private const val MAX_BARS = 4000

/** [shown] are indices into the series of [data]. */
internal fun Density.planBars(
    data: BarData, shown: List<Int>, options: BarOptions, name: (Int) -> String, width: Float, height: Float, isExpanded: Boolean,
    measurer: TextMeasurer, styles: LabelStyles, fallback: Color,
): BarPlan? {
    val fields = shown.map { data.series[it] }
    if (data.rows == 0 || fields.isEmpty() || width < 24.dp.toPx() || height < 24.dp.toPx()) return null
    val isStacked = options.stacking != Stacking.NONE
    val isTime = data.category!!.type == FieldType.TIME
    val line = measurer.label("0", styles.axis).size.height.toFloat()
    val beside = if (isStacked) 1 else fields.size
    val signs = DoubleArray(fields.size) { if (fields[it].config.custom.optString("transform") == "negative-Y") -1.0 else 1.0 }
    fun values(row: Int) = DoubleArray(fields.size) { fields[it].field.numbers.getOrElse(row) { Double.NaN } * signs[it] }

    val isVertical = when (options.orientation) {
        "vertical" -> true
        "horizontal" -> false
        else -> {
            val least = max(line * 0.75f, beside * 4.dp.toPx() + 3.dp.toPx())
            val rowsFit = isExpanded || data.rows * least <= height - line * 2
            isTime || !rowsFit || namesFit(data.rows, name, (width - 40.dp.toPx()) / data.rows - 6.dp.toPx(), measurer, styles.axis)
        }
    }

    // Values.
    val gap = 6.dp.toPx()
    val across = if (isVertical) width else height
    val keys = fields.map { if (isStacked) "" else it.config.unit.orEmpty() + (if (it.config.custom.optString("axisPlacement") == "right") "/right" else "") }
    val groups = keys.distinct()
    val most = max(1, (across / 1.5.dp.toPx()).toInt()).let { if (isExpanded && !isTime) MAX_BARS else it }
    val rows = thinned(data.rows, most) { row -> values(row).sumOf { v -> if (v.isFinite()) abs(v) else 0.0 } }
    val stacks = rows.map { stack(values(it), options.stacking) }
    val axes = groups.mapIndexed { g, key ->
        val own = keys.indices.filter { keys[it] == key }
        var low = Double.POSITIVE_INFINITY
        var high = Double.NEGATIVE_INFINITY
        var lowest = Double.POSITIVE_INFINITY
        for (s in stacks) for (i in own) {
            val v = s[i * 2 + 1]
            if (v.isNaN()) continue
            low = min(low, v)
            high = max(high, v)
            if (v > 0) lowest = min(lowest, v)
        }
        val configs = own.map { fields[it].config }
        val isPercent = options.stacking == Stacking.PERCENT
        val scaling = if (isPercent) ScaleOptions(min = if (low < 0) -1.0 else 0.0, max = if (high > 0) 1.0 else 0.0) else scaleOptions(configs)
        val first = fields[own.first()]
        val target = (if (isVertical) (height - line * 2) / 30.dp.toPx() else width / 88.dp.toPx()).toInt().coerceIn(1, 6)
        val scale = barScale(low, high, lowest, scaling, target)
        val labels = scale.labels(scaling.unit) { v, decimals -> if (isPercent) tickText(v, "percentunit", decimals) else first.tick(v, decimals) }
        val axis = AxisOptions(first.config)
        val color = if (axis.isSeriesColored) first.color.orElse(fallback) else Color.Unspecified
        val isFar = if (axis.placement == "right") true else g > 0
        ValueAxisMarks(scale, labels.map { measurer.label(it, styles.axis) }, axis, color, isFar)
    }
    // There's room for one axis on each side. The values of the others are in the tooltip.
    val visible = axes.filter { it.options.placement != "hidden" }.distinctBy { it.isFar }
    val near = visible.firstOrNull { !it.isFar }
    val far = visible.firstOrNull { it.isFar }

    // The names of the groups, and with them the room that's left.
    val hasNames = data.category.config.custom.optString("axisPlacement") != "hidden"
    val sample = List(min(rows.size, 400)) { rows[(it.toLong() * rows.size / min(rows.size, 400)).toInt()] }
    // Measuring takes longer than all the rest. Times all look alike, and one of the longest names is the widest.
    fun widest(name: (Int) -> String) = if (!hasNames) 0 else {
        sample.mapTo(HashSet(), name).sortedByDescending { it.length }.take(if (isTime) 8 else 40).maxOf { measurer.label(it, styles.axis).size.width }
    }
    var names = name
    var widest = widest(names)
    if (!isTime && widest > if (isVertical) (width - 40.dp.toPx()) / rows.size - gap else width * 0.38f) {
        // What all have in common is what's least missed when the names have to be cut.
        val same = sharedStart(sample.map(name))
        if (same > 0) {
            names = { row -> "…" + name(row).drop(same) }
            widest = widest(names)
        }
    }
    val captions = line + 2.dp.toPx()
    var left: Float
    var right = width
    var top = 0f
    var bottom = height
    if (isVertical) {
        left = near?.let { a -> (a.labels.maxOfOrNull { it.size.width } ?: 0) + gap } ?: 0f
        far?.let { a -> right -= (a.labels.maxOfOrNull { it.size.width } ?: 0) + gap }
        if (visible.isNotEmpty()) top += line / 2
        if (visible.any { it.options.label != null }) top += captions
        if (data.category.config.custom.optString("axisLabel").isNotEmpty()) bottom -= captions
    } else {
        left = if (hasNames) min(widest.toFloat(), width * 0.38f) + gap * 1.33f else 0f
        near?.let { bottom -= line + gap }
        far?.let { top += line + gap }
        if (near?.options?.label != null) bottom -= captions
        if (far?.options?.label != null) top += captions
        // Half of the last label is beyond the end of the axis.
        visible.maxOfOrNull { a -> if (a.scale.ticks.isEmpty() || a.scale.at(a.scale.ticks.last()) < 0.95f) 0 else a.labels.last().size.width / 2 }
            ?.let { right -= it }
    }

    val named = (right - left) / rows.size * labelStep(options, rows.size, right - left, widest.toFloat())
    if (isVertical && !isTime && options.rotation != 0f && widest + 8.dp.toPx() > named) {
        // Turned names of the first or last group reach beyond it.
        val beyond = (min(widest.toFloat(), height * 0.4f) * cos(Math.toRadians(options.rotation.toDouble()))).toFloat() - (right - left) / rows.size / 2
        if (options.rotation > 0) right -= beyond.coerceIn(0f, width * 0.2f) else left = max(left, beyond.coerceIn(0f, width * 0.2f))
    }
    val room = if (isVertical) right - left else bottom - top
    val comfortable = when {
        isTime -> 5.dp
        isVertical -> maxOf(20.dp, 10.dp * beside + 8.dp)
        else -> maxOf(30.dp, 12.dp * beside + 10.dp)
    }
    val step = if (isExpanded) max(room / rows.size, comfortable.toPx()) else room / rows.size
    val categories = if (!hasNames) null else if (!isVertical) {
        val lines = if (step >= line * 2.1f) 2 else 1
        val every = ceil(line * 0.95f / step).toInt().coerceAtLeast(1)
        CategoryLabels(rows, names, measurer, styles.axis, every, 0, (left - gap * 1.33f).toInt(), lines)
    } else {
        verticalNames(rows, names, widest, step, isTime, options, room, height, line, measurer, styles.axis).also { bottom -= it.second + gap }.first
    }

    // Bars.
    val alone = !isStacked && beside == 1
    // One series alone gets the width of a bar, several share that of a group. When stacked, Grafana swaps the two.
    val share = if (alone || isStacked) options.barWidth ?: if (step < 6.dp.toPx()) 0.97f else 0.76f else options.groupWidth
    var groupSize = step * share
    if (groupSize > step - 1.dp.toPx() && step > 5.dp.toPx()) groupSize = step - 1.5.dp.toPx()
    groupSize = min(groupSize, (if (isVertical) 64.dp else 40.dp).toPx() * (if (beside == 1) 1f else beside * 0.6f + 0.4f))
    // Bars too thin to see are drawn as one, the tallest of them.
    val members = if (isStacked || groupSize / beside >= 1f) beside else max(1, groupSize.toInt())
    val pitch = groupSize / members
    val size = if (members == 1) pitch else {
        val bar = pitch * (options.barWidth ?: 0.94f)
        if (pitch > 5.dp.toPx()) min(bar, pitch - 1.5.dp.toPx()) else bar
    }
    val start = (step - groupSize) / 2
    val scaleOf = keys.map { key -> axes[groups.indexOf(key)].scale }
    val hasNamesTwice = data.rows <= 400 && (0 until data.rows).mapTo(HashSet()) { name(it) }.size < data.rows
    val isByValue = fields.map { it.isColoredByValue() }
    val bars = ArrayList<Bar>()
    val firsts = IntArray(rows.size + 1)
    rows.forEachIndexed { g, row ->
        firsts[g] = bars.size
        val ends = stacks[g]
        fun add(i: Int, place: Int, isEnd: Boolean) {
            val scale = scaleOf[i]
            val from = if (isStacked) ends[i * 2] else scale.zero
            val color = (data.colors?.at(row)?.color ?: if (isByValue[i]) fields[i].at(row).color else fields[i].color).orElse(fallback)
            // The same name can come twice, then only the row tells them apart.
            val key = fields[i].name + "\u0000" + if (hasNamesTwice) row else name(row)
            bars += Bar(g, row, shown[i], start + place * pitch, if (isStacked) groupSize else size, scale.at(from), scale.at(ends[i * 2 + 1]), color, isEnd, key)
        }
        if (isStacked) {
            val lastUp = fields.indices.lastOrNull { ends[it * 2 + 1] > ends[it * 2] }
            val lastDown = fields.indices.lastOrNull { ends[it * 2 + 1] < ends[it * 2] }
            for (i in fields.indices) if (!ends[i * 2 + 1].isNaN()) add(i, 0, i == lastUp || i == lastDown)
        } else for (m in 0 until members) {
            val i = (m.toLong() * beside / members).toInt() until ((m + 1L) * beside / members).toInt()
            i.filter { !ends[it * 2 + 1].isNaN() }.maxByOrNull { abs(ends[it * 2 + 1]) }?.let { add(it, m, true) }
        }
    }
    firsts[rows.size] = bars.size

    val namesAt = if (isVertical) bottom else left
    var plot = Rect(left, top, max(left + 1f, right), max(top + 1f, bottom))
    if (options.showValue != "never" && bars.isNotEmpty()) {
        fun text(bar: Bar): String {
            val field = data.series[bar.series]
            if (options.stacking != Stacking.PERCENT) return field.at(bar.row).full
            val total = values(bar.row).sumOf { if (it.isFinite()) abs(it) else 0.0 }
            return formatNumber(field.field.numbers[bar.row] / total.coerceAtLeast(Double.MIN_VALUE), "percentunit", field.config.decimals).full
        }
        val zero = axes.maxOf { a -> a.scale.at(a.scale.zero) }
        val above = if (visible.any { it.options.label != null }) captions else 0f
        plot = labelBars(bars, ::text, isVertical, isStacked, plot, step, if (isStacked) groupSize else pitch, options, measurer, styles.value, zero, above)
    }
    val brushes = if (data.colors != null) emptyMap() else fields.indices.mapNotNull { i ->
        val color = fields[i].color.orElse(fallback)
        val ends = if (isVertical) Offset(0f, plot.bottom) to Offset(0f, plot.top) else Offset(plot.left, 0f) to Offset(plot.right, 0f)
        Fill(fields[i], color).brush(scaleOf[i], ends.first, ends.second)?.let { shown[i] to it }
    }.toMap()
    return BarPlan(isVertical, plot, namesAt, step, rows, bars, firsts, visible, brushes, categories, isStacked)
}

/** The length of what all names start with, up to a sign such as "/" or "-"; 0 when that's not worth dropping. */
internal fun sharedStart(names: List<String>): Int {
    if (names.size < 2) return 0
    var same = names[0].length
    for (n in names) same = min(same, n.commonPrefixWith(names[0]).length)
    val end = names[0].substring(0, same).indexOfLast { it in "/-._: |" } + 1
    return if (end >= 4 && names.all { it.length > end }) end else 0
}

/** Whether all names are readable below their groups, on two lines at most and without breaking words. */
private fun namesFit(rows: Int, name: (Int) -> String, width: Float, measurer: TextMeasurer, style: TextStyle): Boolean {
    if (rows > 60 || width < 8) return false
    return (0 until rows).all { row ->
        val text = measurer.label(name(row), style, width.toInt(), 2)
        !text.didOverflowHeight && !text.hasBrokenWord()
    }
}

/** Every how many groups a name is wanted. The distance is meant for wide screens; here it's enough that the names stay apart. */
private fun Density.labelStep(options: BarOptions, groups: Int, room: Float, widest: Float): Int {
    if (options.spacing == 0f) return 1
    val distance = min(abs(options.spacing) * density, widest + 12.dp.toPx())
    return ceil(groups / max(1f, floor(room / distance))).toInt().coerceAtLeast(1)
}

/** The names below upright bars, and how much height they take. */
private fun Density.verticalNames(
    rows: IntArray, name: (Int) -> String, widest: Int, step: Float, isTime: Boolean, options: BarOptions, room: Float, height: Float, line: Float,
    measurer: TextMeasurer, style: TextStyle,
): Pair<CategoryLabels, Float> {
    val space = 8.dp.toPx()
    val phase: (Int) -> Int = { every -> if (options.spacing < 0) (rows.size - 1) % every else 0 }
    val asked = labelStep(options, rows.size, room, widest.toFloat())
    val fits = widest + space <= step * asked
    if (options.rotation != 0f && !isTime && !fits) {
        val angle = Math.toRadians(abs(options.rotation).toDouble())
        val longest = min(widest.toFloat(), ((height * 0.4f - line * cos(angle)) / sin(angle).coerceAtLeast(0.1)).toFloat())
        val text: (Int) -> String = { row -> name(row).let { n -> options.maxLength?.let { m -> if (n.length > m) n.take(m) + "…" else n } ?: n } }
        val every = max(asked, ceil(line / sin(angle).coerceAtLeast(0.3) / step).toInt()).coerceAtLeast(1)
        val used = if (options.maxLength == null) longest else min(longest, rows.take(200).maxOf { measurer.label(text(it), style).size.width }.toFloat())
        return CategoryLabels(rows, text, measurer, style, every, phase(every), longest.toInt(), 1, options.rotation) to (used * sin(angle) + line * cos(angle)).toFloat()
    }
    if (fits || isTime) {
        val every = max(asked, ceil((widest + space) / step).toInt())
        return CategoryLabels(rows, name, measurer, style, every, phase(every), widest + 1, 1) to line
    }
    // Two lines while a group is wide enough for a word, else some of the names.
    if (step * asked >= 44.dp.toPx()) {
        val width = (step * asked - space / 2).toInt()
        val lines = rows.take(60).maxOf { measurer.label(name(it), style, width, 2).lineCount }
        return CategoryLabels(rows, name, measurer, style, asked, phase(asked), width, 2) to line * lines
    }
    val width = min(widest + space, 72.dp.toPx())
    val every = max(asked, ceil(width / step).toInt())
    return CategoryLabels(rows, name, measurer, style, every, phase(every), (every * step - space).toInt(), 1) to line
}

private val VALUE_SIZES = floatArrayOf(12f, 11f, 10f)

/** Gives bars their values where they can be read, and returns the plot with the room they need outside the bars. */
private fun Density.labelBars(
    bars: List<Bar>, text: (Bar) -> String, isVertical: Boolean, isInside: Boolean, plot: Rect, step: Float, size: Float, options: BarOptions,
    measurer: TextMeasurer, style: TextStyle, zero: Float, captions: Float,
): Rect {
    val isForced = options.showValue == "always"
    if (size < 9.dp.toPx() && !isForced || step < 9.dp.toPx() || bars.size > 600) return plot
    val gap = 3.dp.toPx()
    val sizes = options.valueSize?.let { floatArrayOf(it) } ?: VALUE_SIZES
    val texts = bars.map(text)
    fun measured(sp: Float) = texts.map { measurer.label(it, style.copy(fontSize = sp.sp)) }

    if (isInside) {
        val fitting = sizes.filter { it <= 12f || options.valueSize != null }.ifEmpty { sizes.toList() }
        // Every part that's large enough for its value shows it.
        bars.zip(measured(fitting.first())).forEach { (bar, t) ->
            val length = abs(bar.to - bar.from) * if (isVertical) plot.height else plot.width
            val (along, over) = if (isVertical) t.size.height to t.size.width else t.size.width to t.size.height
            if (along * (if (isVertical) 0.95f else 1f) + gap <= length && over <= size + gap) bar.label = t
        }
        return plot
    }

    val up = bars.any { it.to >= it.from }
    val down = bars.any { it.to < it.from }
    if (!isVertical) {
        val labels = sizes.map(::measured).firstOrNull { all -> all.first().size.height * 0.8f <= size && all.maxOf { it.size.width } <= plot.width * 0.32f }
            ?: if (isForced) measured(sizes.last()) else return plot
        bars.zip(labels).forEach { (bar, t) -> bar.label = t }
        val room = labels.maxOf { it.size.width } + gap * 2
        // The longest bar needs room for its value behind its end.
        var left = 0f
        var right = 0f
        repeat(2) {
            right = bars.zip(labels).maxOf { (b, t) -> if (b.to < b.from) 0f else room(b.to, t.size.width + gap * 2, plot.width - left) }.coerceAtMost(room)
            left = bars.zip(labels).maxOf { (b, t) -> if (b.to >= b.from) 0f else room(1 - b.to, t.size.width + gap * 2, plot.width - right) }.coerceAtMost(room)
        }
        return Rect(plot.left + left, plot.top, plot.right - right, plot.bottom)
    }

    // Upright bars can have wide values: side by side as long as none hides another or a neighbor.
    val height = measured(sizes.first()).first().size.height + gap
    var inner = plot
    val isScrolled = step * (bars.last().group + 1) > plot.width + 1
    repeat(2) {
        // Above the plot there's half a line that only the axis uses, below it a small gap.
        val top = if (up) bars.maxOf { if (it.to < it.from) 0f else room(it.to, height - (plot.top - captions), plot.height) } else 0f
        val bottom = if (down) bars.maxOf { if (it.to >= it.from) 0f else room(1 - it.to, height - 3.dp.toPx(), plot.height - top) } else 0f
        inner = Rect(plot.left, plot.top + max(0f, top), plot.right, plot.bottom - max(0f, bottom))
    }
    // Too low for bars and values.
    if (inner.height < height) return plot
    for (sp in sizes) {
        val labels = measured(sp)
        val boxes = bars.zip(labels).map { (bar, t) ->
            // A wide one on the first or last bar moves inside, or its end would be cut off and the number a different one.
            val x = (inner.left + bar.group * step + bar.offset + bar.size / 2).let { if (isScrolled) it else inside(it, t.size.width / 2f, inner) }
            val y = inner.bottom - inner.height * bar.to
            if (bar.to >= bar.from) Rect(x - t.size.width / 2f, y - gap - t.size.height, x + t.size.width / 2f, y - gap)
            else Rect(x - t.size.width / 2f, y + gap, x + t.size.width / 2f, y + gap + t.size.height)
        }
        val bodies = bars.map { b ->
            val x = inner.left + b.group * step + b.offset
            Rect(x, inner.bottom - inner.height * max(b.from, b.to), x + b.size, inner.bottom - inner.height * min(b.from, b.to))
        }
        // Digits don't fill their line, so these can touch.
        val inks = boxes.map { Rect(it.left + 0.5.dp.toPx(), it.top + it.height * 0.16f, it.right - 0.5.dp.toPx(), it.bottom - it.height * 0.16f) }
        val kept = BooleanArray(bars.size)
        for (i in bars.indices.sortedByDescending { abs(bars[it].to - zero) }) {
            val box = Rect(boxes[i].left + gap / 2, inks[i].top, boxes[i].right - gap / 2, inks[i].bottom)
            kept[i] = (isScrolled || box.width <= inner.width) && (max(0, i - 8)..min(bars.lastIndex, i + 8)).none { j -> j != i && (kept[j] && inks[j].overlaps(inks[i]) || bodies[j].overlaps(box)) }
        }
        val share = kept.count { it } / bars.size.toFloat()
        if (share == 1f || sp == sizes.last() && (isForced || share >= 0.75f)) {
            bars.forEachIndexed { i, bar -> if (kept[i]) bar.label = labels[i] }
            return inner
        }
    }
    return plot
}

/** The middle of something that reaches [half] to both sides, so that it's within the [plot]. */
internal fun inside(middle: Float, half: Float, plot: Rect): Float = if (half * 2 > plot.width) middle else middle.coerceIn(plot.left + half, plot.right - half)

/** How much shorter the plot has to get so that something of [size] fits behind the bar's end. */
private fun room(end: Float, size: Float, length: Float): Float = if (end <= 0f || size <= 0f) 0f else max(0f, size - length * (1 - end)) / max(end, 0.2f)
