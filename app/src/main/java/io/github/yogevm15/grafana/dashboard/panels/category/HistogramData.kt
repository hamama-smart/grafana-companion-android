package io.github.yogevm15.grafana.dashboard.panels.category

import io.github.yogevm15.grafana.dashboard.field.DisplayField
import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.field.classicColor
import io.github.yogevm15.grafana.dashboard.field.formatNumber
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.model.asDouble
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.TreeMap
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import org.json.JSONObject

/** The options of a histogram, with Grafana's defaults. */
internal class HistogramOptions(o: JSONObject) {
    /** Null to choose one that gives about [bucketCount] buckets. */
    val bucketSize = o.opt("bucketSize").asDouble()?.takeIf { it > 0 && it.isFinite() }
    val bucketOffset = o.opt("bucketOffset").asDouble()?.takeIf { it.isFinite() } ?: 0.0
    val bucketCount = o.opt("bucketCount").asDouble()?.toInt()?.takeIf { it > 0 } ?: 30
    val isCombined = o.optBoolean("combine")
}

/** How buckets lie next to each other: by their numbers, by the logarithm of these, or just in order. */
internal enum class BucketScale { LINEAR, LOG, ORDINAL }

internal class Histogram(
    val mins: DoubleArray,
    val maxs: DoubleArray,
    val scale: BucketScale,
    val series: List<Counts>,
    private val format: (Double) -> String,
    /** For buckets that only have names. */
    private val names: List<String>? = null,
    /** The width of a bucket when all have the same. */
    val size: Double = Double.NaN,
) {
    val buckets: Int get() = mins.size

    /** The text at the start of a bucket, or at the end of the last one. */
    fun edge(i: Int): String = names?.getOrNull(i) ?: if (i < buckets) format(mins[i]) else format(maxs[buckets - 1])
    fun range(i: Int): String = if (names != null) "${names[i]} – ${names[i + 1]}" else "${format(mins[i])} – ${format(maxs[i])}"
    fun text(edge: Double): String = format(edge)
}

/** One set of bars. [field] has the settings, and the numbers that the legend calculates with. */
internal class Counts(val name: String, val field: DisplayField, val values: DoubleArray, val text: (Double) -> String)

private fun isMin(name: String) = name == "xMin" || name == "BucketMin"
private fun isMax(name: String) = name == "xMax" || name == "BucketMax"

/** Counts values, or takes the buckets that a data source or transformation already made. [countName] is for a single, nameless count. */
internal fun histogram(frames: List<DisplayFrame>, options: HistogramOptions, countName: String): Histogram? {
    val isHeatmap = frames.isNotEmpty() && frames.all { it.frame.meta.type == "heatmap-cells" || it.frame.meta.type == "heatmap-rows" }
    if (frames.size == 1 || isHeatmap) ready(frames, countName)?.let { return it }
    return counted(frames, options, countName)
}

// Buckets that are already there.

private class Buckets(val mins: List<Any>, val maxs: List<Any>, val counts: List<Counts>, val edges: DisplayField?)

private fun ready(frames: List<DisplayFrame>, countName: String): Histogram? {
    val all = frames.mapNotNull {
        when (it.frame.meta.type) {
            "heatmap-cells" -> cells(it, countName)
            "heatmap-rows" -> rows(it, countName)
            else -> explicit(it)
        }
    }.filter { it.mins.isNotEmpty() }
    if (all.isEmpty()) return null
    // The buckets of all frames, those with the same end taken as one.
    val isNamed = all.any { it.maxs.first() is String }
    val order: MutableMap<Any, Any> = if (isNamed) LinkedHashMap() else TreeMap<Any, Any>(compareBy { it as Double })
    val used = if (isNamed) all.filter { it.maxs.first() is String } else all
    for (b in used) b.maxs.forEachIndexed { i, max -> order.putIfAbsent(max, b.mins[i]) }
    val index = HashMap<Any, Int>()
    order.keys.forEachIndexed { i, key -> index[key] = i }
    var next = 0
    val counts = used.flatMap { b ->
        b.counts.map { c ->
            val values = DoubleArray(order.size)
            b.maxs.forEachIndexed { i, max -> c.values.getOrElse(i) { 0.0 }.let { if (it.isFinite()) values[index.getValue(max)] += it } }
            Counts(c.name, c.field.colored(next++), values, c.text)
        }
    }
    if (isNamed) {
        val names = listOf(order.values.first().toString()) + order.keys.map { it.toString() }
        return Histogram(DoubleArray(order.size) { it.toDouble() }, DoubleArray(order.size) { it + 1.0 }, BucketScale.ORDINAL, counts, { "" }, names)
    }
    val mins = order.values.map { it as Double }.toDoubleArray()
    val maxs = order.keys.map { it as Double }.toDoubleArray()
    val widths = DoubleArray(mins.size) { maxs[it] - mins[it] }
    val isEven = widths.all { abs(it - widths[0]) <= abs(widths[0]) * 1e-6 }
    val scale = if (isEven) BucketScale.LINEAR else if (mins[0] > 0) BucketScale.LOG else BucketScale.ORDINAL
    val edges = used.firstNotNullOf { it.edges }
    return Histogram(mins, maxs, scale, counts, { edges.display(it).full }, size = if (isEven) widths[0] else Double.NaN)
}

/** Only counts take colors from the palette, the ends of the buckets don't use any up. */
private fun DisplayField.colored(index: Int): DisplayField {
    if ((config.color?.mode ?: "palette-classic") != "palette-classic") return this
    return DisplayField(field, name, config, classicColor(index, isDark), display, links, origin)
}

private fun explicit(frame: DisplayFrame): Buckets? {
    val min = frame.fields.firstOrNull { isMin(it.field.name) && it.type == FieldType.NUMBER }
    val max = frame.fields.firstOrNull { isMax(it.field.name) && it.type == FieldType.NUMBER }
    val counts = frame.fields.filter { it !== min && it !== max && it.type == FieldType.NUMBER && !isMin(it.field.name) && !isMax(it.field.name) }
    val some = (min ?: max)?.field?.numbers ?: return null
    if (counts.isEmpty() || (min == null || max == null) && some.size < 2) return null
    // With only one end, the first two buckets tell how wide they are.
    val size = if (some.size > 1) rounded(some[1] - some[0], 6) else 0.0
    val mins = min?.field?.numbers ?: DoubleArray(some.size) { some[it] - size }
    val maxs = max?.field?.numbers ?: DoubleArray(some.size) { some[it] + size }
    val rows = mins.indices.filter { mins[it].isFinite() && maxs.getOrElse(it) { Double.NaN }.isFinite() }
    return Buckets(rows.map { mins[it] }, rows.map { maxs[it] }, counts.map { c ->
        Counts(c.name, c, DoubleArray(rows.size) { c.field.numbers.getOrElse(rows[it]) { 0.0 } }) { c.display(it).full }
    }, listOfNotNull(min, max).let { ends -> ends.firstOrNull { it.config.unit != null } ?: ends.first() })
}

/** Counts by time and bucket, as native histograms have them: added up over time. */
private fun cells(frame: DisplayFrame, countName: String): Buckets? {
    fun named(name: String) = frame.fields.firstOrNull { it.field.name == name }
    val min = named("yMin") ?: return null
    val max = named("yMax") ?: return null
    val count = named("count") ?: return null
    val sums = TreeMap<Double, Double>()
    val starts = HashMap<Double, Double>()
    for (i in max.field.numbers.indices) {
        val end = max.field.numbers[i]
        val start = min.field.numbers.getOrElse(i) { Double.NaN }
        if (!end.isFinite() || !start.isFinite()) continue
        starts.putIfAbsent(end, start)
        val n = count.field.numbers.getOrElse(i) { 0.0 }
        sums[end] = (sums[end] ?: 0.0) + if (n.isFinite()) n else 0.0
    }
    val name = count.name.takeIf { it != "count" } ?: frame.name ?: countName
    val counts = Counts(name, count, sums.values.toDoubleArray()) { count.display(it).full }
    return Buckets(sums.keys.map { starts.getValue(it) }, sums.keys.toList(), listOf(counts), if (max.config.unit != null) max else min)
}

/** A field for each bucket, named after its upper end. */
private fun rows(frame: DisplayFrame, countName: String): Buckets? {
    val fields = frame.fields.filter { it.type == FieldType.NUMBER }
    if (fields.isEmpty()) return null
    val ends = fields.map { it.name }
    val sums = DoubleArray(fields.size) { i -> fields[i].field.numbers.sumOf { if (it.isFinite()) it else 0.0 } }
    return Buckets(listOf("0") + ends.dropLast(1), ends, listOf(Counts(frame.name ?: countName, fields[0], sums) { fields[0].display(it).full }), null)
}

// Counting.

private fun counted(frames: List<DisplayFrame>, options: HistogramOptions, countName: String): Histogram? {
    val fields = frames.flatMap { f -> f.fields.filter { it.type == FieldType.NUMBER } }
    val numbers = fields.map { f ->
        val missing = f.config.noValue?.trim()?.toDoubleOrNull()
        val all = f.field.numbers
        if (missing != null && missing.isFinite()) DoubleArray(all.size) { if (all[it].isFinite()) all[it] else missing }
        else all.filter { it.isFinite() }.toDoubleArray()
    }
    if (numbers.all { it.isEmpty() }) return null
    val size = options.bucketSize ?: bucketSize(numbers, options.bucketCount)
    val offset = options.bucketOffset
    val buckets = TreeMap<Long, IntArray>()
    val counts = if (options.isCombined) 1 else fields.size
    numbers.forEachIndexed { n, values ->
        for (v in values) buckets.getOrPut(floor((v - offset) / size).toLong()) { IntArray(counts) }[if (options.isCombined) 0 else n]++
    }
    val mins = buckets.keys.map { rounded(it * size + offset, 9) }.toDoubleArray()
    val unit = fields.firstNotNullOfOrNull { it.config.unit }
    val decimals = BigDecimal(size.toString()).stripTrailingZeros().scale().coerceIn(0, 9)
    val format = { v: Double -> formatNumber(v, unit, decimals.takeIf { it > 0 }).full }
    fun values(n: Int) = buckets.values.map { it[n].toDouble() }.toDoubleArray()
    fun text(field: DisplayField) = field.config.unit.takeIf { it == "short" }.let { unit -> { v: Double -> formatNumber(v, unit).full } }
    val series = if (options.isCombined) {
        val sums = values(0)
        val first = fields.first()
        val field = DisplayField(Field(countName, FieldType.NUMBER, sums.toList()), countName, first.config.copy(unit = null), first.color, first.display)
        listOf(Counts(countName, field, sums, text(first)))
    } else fields.mapIndexed { n, f -> Counts(f.name, f, values(n), text(f)) }
    return Histogram(mins, DoubleArray(mins.size) { rounded(mins[it] + size, 9) }, BucketScale.LINEAR, series, format, size = size)
}

private val STEPS = doubleArrayOf(1.0, 2.0, 2.5, 4.0, 5.0)

/** The smallest round size that gives at most [count] buckets, but no smaller than the values are apart. */
internal fun bucketSize(numbers: List<DoubleArray>, count: Int): Double {
    val all = DoubleArray(numbers.sumOf { it.size })
    var at = 0
    for (n in numbers) { n.copyInto(all, at); at += n.size }
    all.sort()
    var apart = Double.POSITIVE_INFINITY
    for (i in 1 until all.size) (all[i] - all[i - 1]).let { if (it > 0 && it < apart) apart = it }
    if (apart.isInfinite()) apart = 1.0
    val target = (all.last() - all.first()) / count
    val floor = maxOf(target, apart)
    if (!floor.isFinite()) return Double.MAX_VALUE / 4
    var power = 10.0.pow(floor(log10(floor)))
    while (true) {
        for (s in STEPS) {
            // 2.5 is left out where it would be the only one that isn't whole.
            if (s == 2.5 && power == 1.0) continue
            val size = BigDecimal(s * power).round(java.math.MathContext(6)).toDouble()
            if (target < size && size >= apart * (1 - 1e-9)) return size.coerceAtLeast(1e-9)
        }
        power *= 10
    }
}

private fun rounded(v: Double, decimals: Int): Double =
    if (!v.isFinite() || abs(v) > 1e15) v else BigDecimal(v).setScale(decimals, RoundingMode.HALF_UP).toDouble()

/** Which edges get a label when at most [most] fit: every 1, 2, 5, 10… of them, counted so that the round ones do. */
internal fun edgeStep(edges: Int, most: Int): Int {
    if (most <= 0 || edges <= most) return 1
    var power = 1
    while (true) {
        for (s in intArrayOf(1, 2, 5)) if (ceil(edges / (s * power).toDouble()) <= most) return s * power
        power *= 10
    }
}
