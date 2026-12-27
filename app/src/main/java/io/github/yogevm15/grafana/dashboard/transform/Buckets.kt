package io.github.yogevm15.grafana.dashboard.transform

import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.str
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.frame.FrameMeta
import io.github.yogevm15.grafana.dashboard.model.FieldConfig
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.round
import org.json.JSONObject

// Transformations that count values. The panels of the same names count in the same way.

/**
 * Counts how often values fall into buckets of the same size. The frame has the fields xMin and xMax and one
 * with counts for each field with numbers, or only one with `combine`. null when there are no such fields.
 *
 * [options] may have bucketSize, bucketOffset and combine; [bucketCount] is roughly how many there should be otherwise.
 */
fun buildHistogram(data: List<Frame>, options: JSONObject, bucketCount: Int = 30): Frame? {
    val sources = data.flatMap { it.fields }.filter { it.type == FieldType.NUMBER }.ifEmpty { return null }
    val columns = sources.map { field ->
        val noValue = field.config.noValue?.toNumber()
        val numbers = field.numbers.toMutableList()
        if (noValue != null) numbers.indices.forEach { if (field.values[it] == null) numbers[it] = noValue }
        numbers.filter { it.isFinite() }.toDoubleArray()
    }
    val size = options.opt("bucketSize").asDouble()?.takeIf { it > 0 } ?: niceBucketSize(columns, bucketCount)
    val offset = options.opt("bucketOffset").asDouble() ?: 0.0

    val counts = columns.map { numbers ->
        val byBucket = HashMap<Double, IntArray>()
        for (number in numbers) byBucket.getOrPut(rounded(floor((number - offset) / size) * size + offset, 9)) { IntArray(1) }[0]++
        byBucket
    }
    val buckets = counts.flatMapTo(HashSet()) { it.keys }.sorted()
    val config = (sources.firstOrNull { it.config.unit != null }?.config ?: FieldConfig()).let { config ->
        jsText(size).substringAfter('.', "").length.let { if (it > 0) config.copy(decimals = it) else config }
    }
    val fields = sources.mapIndexed { i, field ->
        val unit = field.config.unit.takeIf { it == "short" }
        val values = columnOf(buckets.size) { counts[i][buckets[it]]?.get(0)?.toDouble() ?: 0.0 }
        field.copy(values = values, config = field.config.copy(unit = unit))
    }
    val shown = if (!options.optBoolean("combine")) fields else {
        listOf(fields.first().copy(name = "count", values = columnOf(buckets.size) { row -> fields.sumOf { it.values[row] as Double } }))
    }
    return Frame(
        refId = "histogram", meta = FrameMeta(type = "histogram"),
        fields = listOf(
            Field("xMin", FieldType.NUMBER, buckets, config = config),
            Field("xMax", FieldType.NUMBER, columnOf(buckets.size) { rounded(buckets[it] + size, 9) }, config = config),
        ) + shown,
    )
}

private fun rounded(value: Double, decimals: Int): Double {
    val factor = 10.0.pow(decimals)
    return if (abs(value) > 1e6) value else round(value * factor) / factor
}

private val BUCKET_SIZES: DoubleArray =
    (-9..9).flatMap { exponent -> listOf("1", "2", "2.5", "4", "5").map { "${it}e$exponent".toDouble() } }.filter { it != 2.5 }.toDoubleArray()

/** The smallest round size that doesn't make more buckets than asked, but not finer than the values are. */
private fun niceBucketSize(columns: List<DoubleArray>, bucketCount: Int): Double {
    val all = DoubleArray(columns.sumOf { it.size })
    columns.fold(0) { at, column -> column.copyInto(all, at); at + column.size }
    all.sort()
    if (all.isEmpty()) return 1.0
    var smallest = if (all.size == 1) 1.0 else Double.POSITIVE_INFINITY
    for (i in 1 until all.size) if (all[i] != all[i - 1]) smallest = minOf(smallest, all[i] - all[i - 1])
    if (smallest.isInfinite()) smallest = 1.0
    val target = (all.last() - all.first()) / bucketCount
    return BUCKET_SIZES.firstOrNull { target < it && it >= smallest } ?: 10.0.pow(floor(log10(maxOf(target, smallest))) + 1)
}

/**
 * Counts how many points fall into each cell of a grid over time and value. The frame has a row for each cell, column
 * by column from the bottom up, with the fields xMin, yMin and Count; its type is "heatmap-cells".
 *
 * [options] are those of `calculation` in a heatmap panel: xBuckets and yBuckets with mode, value and scale.
 * [from] and [to] are the ends of the time axis; without them it's as long as the data.
 */
fun calculateHeatmap(data: List<Frame>, options: JSONObject, from: Long? = null, to: Long? = null): Frame {
    val pairs = data.flatMap { frame ->
        val time = frame.time ?: return@flatMap emptyList()
        frame.fields.filter { it.type == FieldType.NUMBER }.map { time to it }
    }
    require(pairs.isNotEmpty()) { "No heatmap fields found" }
    val xBuckets = options.obj("xBuckets") ?: JSONObject()
    val yBuckets = options.obj("yBuckets") ?: JSONObject()
    val scale = yBuckets.obj("scale") ?: JSONObject().put("type", "linear")
    val base = if (scale.str("type") == "log") if (scale.opt("log").asDouble() == 10.0) 10.0 else 2.0 else null

    var minX = Double.POSITIVE_INFINITY
    var maxX = Double.NEGATIVE_INFINITY
    var minY = Double.POSITIVE_INFINITY
    var maxY = Double.NEGATIVE_INFINITY
    fun each(use: (Double, Double) -> Unit) = pairs.forEach { (time, field) ->
        for (i in 0 until minOf(time.size, field.size)) {
            val y = field.numbers[i]
            if (time.values[i] != null && y.isFinite() && (base == null || y > 0)) use(time.times[i].toDouble(), y)
        }
    }
    each { x, y ->
        minX = minOf(minX, x); maxX = maxOf(maxX, x)
        minY = minOf(minY, y); maxY = maxOf(maxY, y)
    }
    require(minX <= maxX) { "No values found" }
    minX = from?.toDouble() ?: minX
    maxX = to?.toDouble() ?: maxX

    val xValue = xBuckets.text("value")
    val xSize = (if (xBuckets.str("mode") == "size") xValue?.let(::durationMs) else null)
        ?: niceSize(maxX - minX, xValue?.takeIf { xBuckets.str("mode") != "size" }?.toNumber()?.takeIf { it > 0 } ?: 20.0, TIME_SIZES)
    val yValue = yBuckets.text("value")?.toNumber()?.takeIf { it > 0 }
    // On a logarithmic scale the value says into how many parts each power is split.
    val ySize = when {
        base != null -> 1 / (yValue ?: 1.0)
        yBuckets.str("mode") == "size" && yValue != null -> yValue
        else -> niceSize(maxY - minY, yValue ?: 10.0, LINEAR_SIZES)
    }
    fun xPlace(x: Double) = floor(x / xSize)
    fun yPlace(y: Double) = floor(rounded((if (base == null) y else if (base == 2.0) log2(y) else log10(y)) / ySize, 9))
    val left = xPlace(minX)
    val bottom = yPlace(minY)
    val columns = (xPlace(maxX) - left).toLong() + 1
    val rows = (yPlace(maxY) - bottom).toLong() + 1
    require(columns > 0 && rows > 0 && columns.toDouble() * rows <= 1_000_000) { "The buckets are too small for this data." }

    val counts = IntArray((columns * rows).toInt())
    each { x, y -> if (x in minX..maxX) counts[((xPlace(x) - left) * rows + yPlace(y) - bottom).toInt()]++ }
    val (time, value) = pairs.first()
    fun yStart(row: Double) = (bottom + row).let { if (base == null) rounded(it * ySize, 12) else base.pow(it * ySize) }
    return Frame(
        name = value.config.displayName ?: value.config.displayNameFromDS ?: value.name, meta = FrameMeta(type = "heatmap-cells"),
        fields = listOf(
            Field("xMin", FieldType.TIME, columnOf(counts.size) { ((left + it / rows) * xSize).toLong() }, config = time.config),
            Field(
                "yMin", FieldType.NUMBER, columnOf(counts.size) { yStart((it % rows).toDouble()) },
                config = value.config.copy(custom = JSONObject().put("scaleDistribution", scale)),
            ),
            Field("Count", FieldType.NUMBER, columnOf(counts.size) { counts[it].toDouble() }, config = FieldConfig(unit = "short")),
        ),
    )
}

/** The largest round size that makes at least about [count] buckets. */
private fun niceSize(range: Double, count: Double, sizes: DoubleArray): Double {
    val exact = range / maxOf(count - 1, 1.0)
    val next = sizes.indexOfFirst { it > exact }
    return if (next < 0) exact else sizes[maxOf(next - 1, 0)]
}

private val LINEAR_SIZES = (-15..15).flatMap { exponent ->
    (2..19).map { "${it / 2}${if (it % 2 == 1) ".5" else ""}e$exponent".toDouble() }.filter { exponent < 0 || it % 1 == 0.0 }
}.toDoubleArray()

private val TIME_SIZES: DoubleArray = listOf(
    1.0 to listOf(1, 2, 4, 5, 10, 20, 25, 40, 50, 100, 200, 250, 400, 500), 1e3 to listOf(1, 2, 4, 5, 10, 15, 20, 30),
    6e4 to listOf(1, 2, 4, 5, 10, 15, 20, 30), 3.6e6 to listOf(1, 2, 4, 6, 8, 12, 18),
    8.64e7 to listOf(1, 2, 3, 4, 5, 6, 7, 10, 15, 30, 45, 60, 90, 180), 3.1536e10 to (1..10).toList(),
).flatMap { (unit, factors) -> factors.map { it * unit } }.toDoubleArray()

private val DURATION_PART = Regex("([0-9]+)\\s*(ms|[smhdwMy])")
private val DURATION_UNITS = mapOf(
    "ms" to 1.0, "s" to 1e3, "m" to 6e4, "h" to 3.6e6, "d" to 8.64e7, "w" to 6.048e8, "M" to 2.592e9, "y" to 3.1536e10,
)

/** "1h 30m" or a number of ms. null when it's neither. */
private fun durationMs(text: String): Double? {
    fun sum() = DURATION_PART.findAll(text).sumOf { it.groupValues[1].toDouble() * DURATION_UNITS.getValue(it.groupValues[2]) }
    return (text.toNumber() ?: sum()).takeIf { it >= 1 }
}
