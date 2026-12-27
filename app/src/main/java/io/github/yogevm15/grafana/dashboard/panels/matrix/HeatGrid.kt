package io.github.yogevm15.grafana.dashboard.panels.matrix

import io.github.yogevm15.grafana.assistant.engine.ValueFormat
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.dashboard.field.DisplayField
import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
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
    /** The field with the values, for how to show them. */
    val valueField: DisplayField? = null,
) {
    val columns: Int get() = lefts.size
    val rows: Int get() = lows.size
    fun value(column: Int, row: Int) = values[column * rows + row]
}

private const val MAX_CELLS = 4_000_000

/** Finds the cells in whatever a data source gave, or counts them when the panel asks for it. Null when there are none. */
internal fun heatGrid(frames: List<DisplayFrame>, options: JSONObject, isCumulative: Boolean = false): HeatGrid? {
    val filled = frames.filter { it.rows > 0 && it.fields.size > 1 }
    if (filled.isEmpty()) return null
    if (options.optBoolean("calculate")) return calculated(filled, options.obj("calculation"))
    filled.firstOrNull { it.frame.meta.type == "heatmap-cells" }?.let { return cells(it, options) }
    val rows = filled.firstOrNull { it.frame.meta.type == "heatmap-rows" }
    return rows(if (rows != null) listOf(rows) else filled, options, isCumulative && rows == null)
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
private fun rows(frames: List<DisplayFrame>, options: JSONObject, isCumulative: Boolean): HeatGrid? {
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
    if (isCumulative && areNumbers) {
        // Prometheus counts everything up to a bound; what's in a bucket is the difference to the one before.
        for (column in x.indices) for (row in n - 1 downTo 1) {
            val i = column * n + row
            if (!values[i].isNaN() && !values[i - 1].isNaN()) values[i] = (values[i] - values[i - 1]).coerceAtLeast(0.0)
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
        return HeatGrid(lefts, rights, lows, highs, values, isTime, bound, log = log, fields = sorted.map { it.field }, sourceRows = sourceRows, valueField = sorted.first().field)
    }
    val axis = options.obj("yAxis")
    val unit = axis?.text("unit")
    val decimals = axis?.opt("decimals").asDouble()?.toInt()
    val format = if (unit != null || decimals != null) ValueFormat(unit ?: "short", decimals) else null
    return HeatGrid(
        lefts, rights, DoubleArray(n) { it.toDouble() }, DoubleArray(n) { it + 1.0 }, values, isTime, bound,
        names = sorted.map { s -> if (format != null && s.number?.isFinite() == true) format.format(s.number) else s.name },
        lowest = if (bound == Bound.UPPER) (if (sorted.first().number?.let { it < 0 } == true) "" else format?.format(0.0) ?: "0") else null,
        fields = sorted.map { it.field }, sourceRows = sourceRows, valueField = sorted.first().field,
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
private fun cells(frame: DisplayFrame, options: JSONObject): HeatGrid? {
    fun field(vararg names: String) = names.firstNotNullOfOrNull { name -> frame.fields.firstOrNull { it.field.name == name } }
    val xField = field("x", "xMax", "xMin") ?: frame.fields.first()
    val yField = field("y", "yMin", "yMax") ?: frame.fields.getOrNull(1) ?: return null
    val yMax = field("yMax").takeIf { yField.field.name == "yMin" }
    val valueField = field("count") ?: frame.fields.firstOrNull { it.type == FieldType.NUMBER && it !== xField && it !== yField && it !== yMax } ?: return null
    val xs = if (xField.type == FieldType.TIME) DoubleArray(xField.field.size) { xField.field.times[it].toDouble() } else xField.field.numbers
    val ys = yField.field.numbers
    val tops = yMax?.field?.numbers
    val counts = valueField.field.numbers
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
    val step = xField.config.interval ?: xField.field.config.interval ?: usualStep(x) ?: if (isTime) 60_000.0 else 1.0
    val offset = when (xField.field.name) { "xMax" -> -step; "xMin" -> 0.0; else -> if (isTime) 0.0 else -step / 2 }
    val lefts = DoubleArray(x.size) { x[it] + offset }
    val rights = DoubleArray(x.size) { lefts[it] + step }
    val scale = yField.config.custom.obj("scaleDistribution") ?: yField.field.config.custom.obj("scaleDistribution")
    val ofRows = options.obj("rowsFrame")?.obj("yBucketScale")
    val type = (ofRows ?: scale)?.text("type")
    val log = when {
        type == "log" || type == "symlog" || type == null && tops != null -> if ((ofRows ?: scale)?.opt("log").asDouble() == 10.0) 10 else 2
        else -> 0
    }
    val (lows, highs) = if (tops != null) DoubleArray(pairs.size) { pairs[it].first } to DoubleArray(pairs.size) { pairs[it].second }
    else bounds(DoubleArray(pairs.size) { pairs[it].first }, when (yField.field.name) { "yMax" -> Bound.UPPER; "yMin" -> Bound.LOWER; else -> Bound.MIDDLE }, log)
    val bound = if (tops == null && yField.field.name !in setOf("yMin", "yMax")) Bound.MIDDLE else Bound.LOWER
    return HeatGrid(lefts, rights, lows, highs, values, isTime, bound, log = log, valueField = valueField)
}

private val TIME_SIZES = longArrayOf(
    1, 2, 5, 10, 20, 50, 100, 200, 500, 1000, 2000, 5000, 10_000, 15_000, 30_000, 60_000, 120_000, 300_000, 600_000, 900_000, 1_800_000,
    3_600_000, 7_200_000, 10_800_000, 14_400_000, 21_600_000, 28_800_000, 43_200_000, 86_400_000, 172_800_000, 259_200_000, 345_600_000, 432_000_000,
    518_400_000, 604_800_000, 1_209_600_000, 2_592_000_000, 7_776_000_000, 15_552_000_000, 31_536_000_000,
)

/** The first round number above [v]. */
internal fun roundAbove(v: Double): Double {
    if (v <= 0 || !v.isFinite()) return 1.0
    val magnitude = 10.0.pow(floor(log10(v)))
    return listOf(1.0, 2.0, 2.5, 5.0).map { it * magnitude }.firstOrNull { it > v } ?: (10 * magnitude)
}

private val DURATION = Regex("""(\d+(?:\.\d+)?)\s*(ms|[smhdwMy])""")

/** "1h30m" or "90000" in ms. */
internal fun durationMs(text: String?): Double? {
    text ?: return null
    text.trim().toDoubleOrNull()?.let { return it }
    return DURATION.findAll(text).map { m ->
        m.groupValues[1].toDouble() * when (m.groupValues[2]) {
            "ms" -> 1.0; "s" -> 1e3; "m" -> 6e4; "h" -> 3.6e6; "d" -> 8.64e7; "w" -> 6.048e8; "M" -> 2.592e9; else -> 3.1536e10
        }
    }.toList().ifEmpty { return null }.sum()
}

/** Counts how many values of all series fall into each bucket. */
private fun calculated(frames: List<DisplayFrame>, options: JSONObject?): HeatGrid? {
    val points = frames.flatMap { frame ->
        val x = frame.time ?: frame.fields.first { it.type == FieldType.NUMBER || frame.fields.last() === it }
        frame.fields.filter { it.type == FieldType.NUMBER && it !== x }.map { x to it }
    }
    if (points.isEmpty()) return null
    val isTime = points.first().first.type == FieldType.TIME
    val xOptions = options?.obj("xBuckets")
    val yOptions = options?.obj("yBuckets")
    val scale = yOptions?.obj("scale")
    val log = if (scale?.text("type") == "log") (if (scale.opt("log").asDouble() == 10.0) 10 else 2) else 0
    fun forEach(action: (Double, Double) -> Unit) = points.forEach { (xField, yField) ->
        val ys = yField.field.numbers
        val times = if (isTime) xField.field.times else null
        val numbers = if (isTime) null else xField.field.numbers
        for (i in 0 until minOf(ys.size, xField.field.size)) {
            val x = times?.get(i)?.toDouble() ?: numbers!![i]
            if (ys[i].isFinite() && x.isFinite() && (log == 0 || ys[i] > 0)) action(x, ys[i])
        }
    }
    var minX = Double.POSITIVE_INFINITY; var maxX = Double.NEGATIVE_INFINITY
    var minY = Double.POSITIVE_INFINITY; var maxY = Double.NEGATIVE_INFINITY
    forEach { x, y -> minX = minOf(minX, x); maxX = maxOf(maxX, x); minY = minOf(minY, y); maxY = maxOf(maxY, y) }
    if (minX > maxX) return null

    fun size(o: JSONObject?, min: Double, max: Double, isTime: Boolean, count: Double): Double {
        val value = if (isTime && o?.text("mode") != "count") durationMs(o?.text("value")) else o?.text("value")?.toDoubleOrNull()
        val isValid = value != null && value > 0 && value.isFinite()
        if (isValid && o?.text("mode") != "count") return value!!
        // One moment only: some width to see it.
        if (max <= min) return if (isTime) 60_000.0 else 1.0
        val about = (max - min) / ((if (isValid) value!! else count) - 1).coerceAtLeast(1.0)
        return if (isTime) TIME_SIZES.firstOrNull { it > about }?.toDouble() ?: about else roundAbove(about)
    }
    // A size that would need more buckets than there are pixels is a mistake.
    fun limit(size: Double, span: Double, most: Int) = if (span / size > most) roundAbove(span / most) else size
    val xSize = limit(size(xOptions, minX, maxX, isTime, 20.0), maxX - minX, 4000)
    // On a logarithmic scale the value says into how many parts each power is split.
    val ySize = if (log > 0) 1 / (yOptions?.text("value")?.toDoubleOrNull()?.takeIf { it > 0 } ?: 1.0).coerceAtMost(100.0)
    else limit(size(yOptions, minY, maxY, false, 10.0), maxY - minY, 1000)
    val base = ln(log.coerceAtLeast(2).toDouble())
    fun yOf(v: Double) = if (log > 0) ln(v) / base else v
    // A tiny bit more, so 3 / 0.1 isn't just below 30.
    fun bin(v: Double, size: Double) = floor(v / size + 1e-9)
    val firstX = bin(minX, xSize)
    val firstY = bin(yOf(minY), ySize)
    val columns = (bin(maxX, xSize) - firstX).roundToInt() + 1
    val rows = (bin(yOf(maxY), ySize) - firstY).roundToInt() + 1
    if (columns.toLong() * rows > MAX_CELLS) return null
    val counts = DoubleArray(columns * rows)
    forEach { x, y -> counts[(bin(x, xSize) - firstX).toInt().coerceIn(0, columns - 1) * rows + (bin(yOf(y), ySize) - firstY).toInt().coerceIn(0, rows - 1)]++ }
    fun edge(i: Int) = ((firstY + i) * ySize).let { if (log > 0) log.toDouble().pow(it) else it }
    return HeatGrid(
        DoubleArray(columns) { (firstX + it) * xSize }, DoubleArray(columns) { (firstX + it + 1) * xSize },
        DoubleArray(rows, ::edge), DoubleArray(rows) { edge(it + 1) }, counts, isTime, Bound.LOWER, log = log,
    )
}

/** Whether the queries give Prometheus' own running totals instead of what is in each bucket. */
internal fun isCumulative(formats: List<JSONObject>): Boolean = formats.isNotEmpty() && formats.all { it.text("format") == "heatmap" }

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
