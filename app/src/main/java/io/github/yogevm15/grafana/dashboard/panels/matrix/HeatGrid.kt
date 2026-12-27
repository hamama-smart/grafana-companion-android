package io.github.yogevm15.grafana.dashboard.panels.matrix

import io.github.yogevm15.grafana.assistant.engine.ValueFormat
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.dashboard.field.DisplayField
import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.model.FieldConfig
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.query.TimeWindow
import io.github.yogevm15.grafana.dashboard.transform.calculateHeatmap
import kotlin.math.sqrt
import org.json.JSONObject

/** Which end of a bucket its name or value stands for. */
internal enum class Bound { LOWER, MIDDLE, UPPER }

/** The cells of a heatmap: buckets of time (or numbers) from left to right, buckets of values from bottom to top. */
internal class HeatGrid(
    /** Where each column starts and ends, ascending. Epoch ms when [isTime]. */
    val lefts: DoubleArray,
    val rights: DoubleArray,
    /** Where each row starts and ends, ascending. Counts rows when there are [names]. */
    val lows: DoubleArray,
    val highs: DoubleArray,
    /** Column after column; NaN where there is nothing. */
    val values: DoubleArray,
    val isTime: Boolean,
    val bound: Bound = Bound.MIDDLE,
    /** What the rows are called when they aren't simply numbers on a scale. */
    val names: List<String>? = null,
    /** Below the first of [names]. */
    val lowest: String? = null,
    /** The base of the scale that keeps the rows equally high, or 0. */
    val log: Int = 0,
    /** Where the numbers come from: a field for each row, and the row in it for each column. */
    val fields: List<DisplayField> = emptyList(),
    val sourceRows: IntArray = IntArray(0),
    /** How to show the values. */
    val valueConfig: FieldConfig = FieldConfig(),
) {
    val columns: Int get() = lefts.size
    val rows: Int get() = lows.size
    fun value(column: Int, row: Int) = values[column * rows + row]
}

private const val MAX_CELLS = 4_000_000

/** Finds the cells in whatever a data source gave, or counts them when the panel asks for it. Null when there are none. */
internal fun heatGrid(frames: List<DisplayFrame>, options: JSONObject, window: TimeWindow? = null): HeatGrid? {
    val filled = frames.filter { it.rows > 0 && it.fields.size > 1 }
    if (filled.isEmpty()) return null
    if (options.optBoolean("calculate")) {
        val counted = runCatching {
            calculateHeatmap(filled.map { it.frame }, options.obj("calculation") ?: JSONObject(), window?.from, window?.to)
        }.getOrNull() ?: return null
        return cells(counted.fields.map { it to it.config }, options)
    }
    filled.firstOrNull { it.frame.meta.type == "heatmap-cells" }?.let { frame -> return cells(frame.fields.map { it.field to it.config }, options) }
    val rows = filled.firstOrNull { it.frame.meta.type == "heatmap-rows" }
    return rows(if (rows != null) listOf(rows) else filled, options)
}

/** The number in the name of a bucket, also "+Inf". */
internal fun bucketNumber(name: String): Double? = when (name.trim().lowercase()) {
    "+inf", "inf", "+infinity", "infinity" -> Double.POSITIVE_INFINITY
    "-inf", "-infinity" -> Double.NEGATIVE_INFINITY
    else -> name.trim().toDoubleOrNull()?.takeIf { !it.isNaN() }
}

/** The usual distance between neighbours. */
internal fun usualStep(sorted: DoubleArray): Double? {
    if (sorted.size < 2) return null
    val steps = DoubleArray(sorted.size - 1) { sorted[it + 1] - sorted[it] }.filter { it > 0 }.sorted()
    return steps.getOrNull(steps.size / 2)
}

/** A series for each bucket, in one frame or in many. */
private fun rows(frames: List<DisplayFrame>, options: JSONObject): HeatGrid? {
    class Source(val field: DisplayField, val x: DisplayField, val name: String, val number: Double?)
    val sources = frames.flatMap { frame ->
        val x = frame.time ?: frame.fields.first()
        if (x.type != FieldType.TIME && x.type != FieldType.NUMBER) return@flatMap emptyList()
        frame.fields.filter { it.type == FieldType.NUMBER && it !== x }.map { f ->
            val number = bucketNumber(f.name)
            val label = if (number == null) (f.field.labels["le"] ?: f.field.labels["ge"])?.takeIf { bucketNumber(it) != null } else null
            Source(f, x, label ?: f.name, number ?: label?.let(::bucketNumber))
        }
    }
    if (sources.isEmpty()) return null
    val areNumbers = sources.all { it.number != null }
    val sorted = if (areNumbers) sources.sortedBy { it.number } else sources
    val isTime = sorted.first().x.type == FieldType.TIME
    fun xs(f: DisplayField) = if (f.type == FieldType.TIME) DoubleArray(f.field.size) { f.field.times[it].toDouble() } else f.field.numbers
    val columnOf = sorted.map { it.x }.distinct().flatMap { xs(it).filter(Double::isFinite) }.toSortedSet().withIndex().associate { it.value to it.index }
    val x = columnOf.keys.toDoubleArray()
    val n = sorted.size
    if (x.isEmpty() || x.size.toLong() * n > MAX_CELLS) return null
    val values = DoubleArray(x.size * n) { Double.NaN }
    val sourceRows = IntArray(x.size) { -1 }
    sorted.forEachIndexed { row, s ->
        val at = xs(s.x)
        val numbers = s.field.field.numbers
        for (i in 0 until minOf(at.size, numbers.size)) {
            val column = columnOf[at[i]] ?: continue
            values[column * n + row] = numbers[i]
            sourceRows[column] = i
        }
    }

    val rowsFrame = options.obj("rowsFrame")
    val bound = when (rowsFrame?.text("layout")) {
        "le" -> Bound.UPPER
        "ge" -> Bound.LOWER
        "unknown" -> Bound.MIDDLE
        else -> if (sorted.first().field.field.labels["le"] != null || areNumbers && sorted.last().number == Double.POSITIVE_INFINITY) Bound.UPPER else Bound.MIDDLE
    }
    val step = usualStep(x) ?: sorted.first().x.config.interval ?: if (isTime) 60_000.0 else 1.0
    // A moment stands for the time up to it.
    val lefts = DoubleArray(x.size) { if (isTime) x[it] - step else x[it] - step / 2 }
    val rights = DoubleArray(x.size) { lefts[it] + step }

    val scale = rowsFrame?.obj("yBucketScale")?.text("type")
    if (areNumbers && (scale == "linear" || scale == "log" || scale == "symlog") && sorted.map { it.number }.distinct().size == n) {
        val log = if (scale == "linear") 0 else if (rowsFrame.obj("yBucketScale")?.opt("log").asDouble() == 10.0) 10 else 2
        val (lows, highs) = bounds(DoubleArray(n) { sorted[it].number!! }, bound, log)
        return HeatGrid(lefts, rights, lows, highs, values, isTime, bound, log = log, fields = sorted.map { it.field }, sourceRows = sourceRows, valueConfig = sorted.first().field.config)
    }
    val axis = options.obj("yAxis")
    val unit = axis?.text("unit")
    val decimals = axis?.opt("decimals").asDouble()?.toInt()
    val format = if (unit != null || decimals != null) ValueFormat(unit ?: "short", decimals) else null
    return HeatGrid(
        lefts, rights, DoubleArray(n) { it.toDouble() }, DoubleArray(n) { it + 1.0 }, values, isTime, bound,
        names = sorted.map { s -> if (format != null && s.number?.isFinite() == true) format.format(s.number) else s.name },
        lowest = if (bound == Bound.UPPER) (if (sorted.first().number?.let { it < 0 } == true) "" else format?.format(0.0) ?: "0") else null,
        fields = sorted.map { it.field }, sourceRows = sourceRows, valueConfig = sorted.first().field.config,
    )
}

/** Both ends of buckets that are known by one of them. */
private fun bounds(at: DoubleArray, bound: Bound, log: Int): Pair<DoubleArray, DoubleArray> {
    val n = at.size
    val finite = at.filter { it.isFinite() && (log == 0 || it > 0) }
    val step = usualStep(finite.toDoubleArray()) ?: 1.0
    val factor = if (finite.size > 1) finite[1] / finite[0] else log.coerceAtLeast(2).toDouble()
    fun before(v: Double) = if (log > 0) v / factor else v - step
    fun after(v: Double) = if (log > 0) v * factor else v + step
    val first = finite.firstOrNull() ?: 1.0
    val last = finite.lastOrNull() ?: 1.0
    fun known(i: Int) = when {
        at[i] == Double.POSITIVE_INFINITY -> after(last)
        at[i].isFinite() && (log == 0 || at[i] > 0) -> at[i]
        else -> before(first)
    }
    return when (bound) {
        Bound.UPPER -> DoubleArray(n) { if (it > 0) known(it - 1) else before(known(0)) } to DoubleArray(n, ::known)
        Bound.LOWER -> DoubleArray(n, ::known) to DoubleArray(n) { if (it < n - 1) known(it + 1) else after(known(n - 1)) }
        Bound.MIDDLE -> {
            fun between(a: Double, b: Double) = if (log > 0) sqrt(a * b) else (a + b) / 2
            DoubleArray(n) { between(if (it > 0) known(it - 1) else before(known(0)), known(it)) } to
                DoubleArray(n) { between(known(it), if (it < n - 1) known(it + 1) else after(known(n - 1))) }
        }
    }
}

/** A row in the frame for each cell. */
private fun cells(fields: List<Pair<Field, FieldConfig>>, options: JSONObject): HeatGrid? {
    fun field(vararg names: String) = names.firstNotNullOfOrNull { name -> fields.firstOrNull { it.first.name == name } }
    val (xField, xConfig) = field("x", "xMax", "xMin") ?: fields.first()
    val (yField, yConfig) = field("y", "yMin", "yMax") ?: fields.getOrNull(1) ?: return null
    val yMax = field("yMax")?.first.takeIf { yField.name == "yMin" }
    val (valueField, valueConfig) = field("count") ?: fields.firstOrNull { (f) -> f.type == FieldType.NUMBER && f !== xField && f !== yField && f !== yMax } ?: return null
    val xs = if (xField.type == FieldType.TIME) DoubleArray(xField.size) { xField.times[it].toDouble() } else xField.numbers
    val ys = yField.numbers
    val tops = yMax?.numbers
    val counts = valueField.numbers
    val size = minOf(xs.size, ys.size, counts.size)

    val x = xs.filter(Double::isFinite).toSortedSet().toDoubleArray()
    val pairs = (0 until size).filter { ys[it].isFinite() }.map { ys[it] to (tops?.getOrNull(it) ?: ys[it]) }.distinct().sortedWith(compareBy({ it.first }, { it.second }))
    if (x.isEmpty() || pairs.isEmpty() || x.size.toLong() * pairs.size > MAX_CELLS) return null
    val columnOf = x.withIndex().associate { it.value to it.index }
    val rowOf = pairs.withIndex().associate { it.value to it.index }
    val values = DoubleArray(x.size * pairs.size) { Double.NaN }
    val sourceRows = IntArray(x.size) { -1 }
    for (i in 0 until size) {
        val column = columnOf[xs[i]] ?: continue
        val row = rowOf[ys[i] to (tops?.getOrNull(i) ?: ys[i])] ?: continue
        values[column * pairs.size + row] = counts[i]
        sourceRows[column] = i
    }

    val isTime = xField.type == FieldType.TIME
    val step = xConfig.interval?.takeIf { xField.name == "xMax" } ?: usualStep(x) ?: if (isTime) 60_000.0 else 1.0
    val offset = when (xField.name) { "xMax" -> -step; "xMin" -> 0.0; else -> if (isTime) 0.0 else -step / 2 }
    val lefts = DoubleArray(x.size) { x[it] + offset }
    val rights = DoubleArray(x.size) { lefts[it] + step }
    val scale = yConfig.custom.obj("scaleDistribution")
    val ofRows = options.obj("rowsFrame")?.obj("yBucketScale")
    val type = (ofRows ?: scale)?.text("type")
    val log = when {
        type == "log" || type == "symlog" || type == null && tops != null -> if ((ofRows ?: scale)?.opt("log").asDouble() == 10.0) 10 else 2
        else -> 0
    }
    val (lows, highs) = if (tops != null) DoubleArray(pairs.size) { pairs[it].first } to DoubleArray(pairs.size) { pairs[it].second }
    else bounds(DoubleArray(pairs.size) { pairs[it].first }, when (yField.name) { "yMax" -> Bound.UPPER; "yMin" -> Bound.LOWER; else -> Bound.MIDDLE }, log)
    val bound = if (tops == null && yField.name !in setOf("yMin", "yMax")) Bound.MIDDLE else Bound.LOWER
    return HeatGrid(lefts, rights, lows, highs, values, isTime, bound, log = log, valueConfig = valueConfig)
}

/** From where to where the colors go, by the panel's options or the values that are shown. */
internal class HeatRange(options: JSONObject, grid: HeatGrid) {
    private val filter = options.obj("filterValues")
    /** Nothing up to this value is drawn. Zeros aren't by default. */
    private val hideUpTo = if (filter == null) 1e-9 else filter.opt("le").asDouble() ?: Double.NEGATIVE_INFINITY
    private val hideFrom = filter?.opt("ge").asDouble() ?: Double.POSITIVE_INFINITY
    val min: Double
    val max: Double

    init {
        var low = Double.POSITIVE_INFINITY
        var high = Double.NEGATIVE_INFINITY
        for (v in grid.values) if (isShown(v)) { low = minOf(low, v); high = maxOf(high, v) }
        val color = options.obj("color")
        val from = color?.opt("min").asDouble() ?: if (low <= high) low else 0.0
        val to = color?.opt("max").asDouble() ?: if (low <= high) high else 1.0
        min = minOf(from, to)
        max = maxOf(from, to)
    }

    fun isShown(v: Double) = v.isFinite() && v > hideUpTo && v < hideFrom
    /** Which of [steps] colors a value gets. */
    fun step(v: Double, steps: Int): Int = when {
        v >= max -> steps - 1
        v <= min -> 0
        else -> ((v - min) / (max - min) * steps).toInt().coerceIn(0, steps - 1)
    }
}
