package io.github.yogevm15.grafana.dashboard.field

import androidx.annotation.StringRes
import androidx.compose.ui.graphics.Color
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.model.FieldConfigSource
import io.github.yogevm15.grafana.dashboard.model.Matcher
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import org.json.JSONObject
import kotlin.math.sqrt

/** The name a calculation has now, for the names it had. */
private fun current(calc: String) = when (calc) {
    "current" -> "lastNotNull"
    "avg" -> "mean"
    "total" -> "sum"
    "minAboveZero" -> "logmin"
    else -> calc
}

/** 95 for "p95", null for anything but p1 to p99. */
private fun percentile(calc: String): Int? = if (calc.length in 2..3 && calc[0] == 'p') calc.substring(1).toIntOrNull()?.takeIf { it in 1..99 } else null

/**
 * Works out one of Grafana's calculations, such as "lastNotNull", "mean", "max", "sum", "count", "range", "diff" or "p95".
 * Numbers come as Double, times as Long, "allIsZero" as Boolean, "allValues" as a List. Null when there's nothing to say.
 */
fun reduce(field: Field, calc: String): Any? {
    val values = field.values
    val nullIsZero = field.config.isNullZero
    val countsNull = nullIsZero || field.config.nullValueMode == "null"
    if (values.isEmpty()) return when (current(calc)) {
        "sum", "count", "countAll" -> 0.0
        "allIsZero" -> false
        "allIsNull" -> true
        else -> null
    }
    when (current(calc)) {
        "last" -> return values.lastOrNull()
        "first" -> return values.firstOrNull()
        "lastNotNull" -> return values.lastOrNull(::isThere)
        "firstNotNull" -> return values.firstOrNull(::isThere)
        "count" -> return (if (countsNull) values.size else values.count { it != null }).toDouble()
        "countAll" -> return values.size.toDouble()
        "allValues" -> return values
        "uniqueValues" -> return values.distinct()
        "distinctCount" -> return seen(values, countsNull, nullIsZero).distinct().count().toDouble()
        "changeCount" -> return seen(values, countsNull, nullIsZero).zipWithNext().count { (a, b) -> a != b }.toDouble()
    }
    if (field.type != FieldType.NUMBER && field.type != FieldType.TIME) return when (current(calc)) {
        // Grafana only looks for numbers here, and matchers count on that.
        "allIsNull" -> true
        "allIsZero" -> false
        "sum", "delta", "variance", "stdDev" -> 0.0
        else -> null
    }
    val numbers = numbers(field, nullIsZero)
    val n = numbers.size
    val result: Double? = when (val id = current(calc)) {
        "allIsNull" -> return n == 0
        "allIsZero" -> return n > 0 && numbers.all { it == 0.0 }
        "sum" -> numbers.sum()
        "mean" -> if (n == 0) null else numbers.sum() / n
        "min" -> numbers.minOrNull()
        "max" -> numbers.maxOrNull()
        "logmin" -> numbers.filter { it > 0 }.minOrNull()
        "range" -> if (n == 0) null else numbers.max() - numbers.min()
        "diff" -> if (n == 0) null else numbers.last() - numbers.first()
        "diffperc" -> if (n == 0) null else (numbers.last() - numbers.first()) / numbers.first() * 100
        "delta" -> delta(numbers)
        "step" -> if (n < 2) null else (1 until n).minOf { numbers[it] - numbers[it - 1] }
        "variance" -> variance(numbers)
        "stdDev" -> sqrt(variance(numbers))
        "median" -> if (n == 0) null else numbers.sortedArray().let { s -> if (n % 2 == 0) (s[n / 2 - 1] + s[n / 2]) / 2 else s[n / 2] }
        else -> percentile(id)?.let { p -> if (n == 0) null else numbers.sortedArray()[Math.round((n - 1) * (p / 100.0)).toInt()] }
    }
    val isMoment = field.type == FieldType.TIME && (calc == "min" || calc == "max" || calc == "median" || calc == "mean" || percentile(calc) != null)
    return if (isMoment) result?.toLong() else result
}

private fun isThere(value: Any?) = value != null && !(value is Double && value.isNaN())

private fun seen(values: List<Any?>, countsNull: Boolean, nullIsZero: Boolean): Sequence<Any?> =
    values.asSequence().filter { countsNull || it != null }.map { if (it == null && nullIsZero) 0.0 else it }

/** The numbers without gaps. */
private fun numbers(field: Field, nullIsZero: Boolean): DoubleArray {
    val all = field.numbers
    if (all.none { it.isNaN() }) return all
    val some = DoubleArray(all.size)
    var n = 0
    for (i in all.indices) {
        val v = if (nullIsZero && field.values[i] == null) 0.0 else all[i]
        if (!v.isNaN()) some[n++] = v
    }
    return some.copyOf(n)
}

/** How much a counter went up. Where it falls it started again. */
private fun delta(numbers: DoubleArray): Double {
    var sum = 0.0
    var wasUp = true
    for (i in 1 until numbers.size) {
        val step = numbers[i] - numbers[i - 1]
        if (step < 0) wasUp = false else {
            if (wasUp) sum += step
            wasUp = true
        }
    }
    return sum
}

private fun variance(numbers: DoubleArray): Double {
    var mean = 0.0
    var squares = 0.0
    numbers.forEachIndexed { i, v ->
        val before = mean
        mean += (v - before) / (i + 1)
        squares += (v - before) * (v - mean)
    }
    return if (numbers.isEmpty()) 0.0 else squares / numbers.size
}

/** Whether the result is among the values, or at least between them. */
private fun staysInRange(calc: String) = percentile(calc) != null || when (current(calc)) {
    "lastNotNull", "last", "firstNotNull", "first", "min", "max", "mean", "median", "logmin" -> true
    else -> false
}

/** The name of a calculation as Grafana shows it in English, such as "Last *". On screen, use [calcLabel] where there is one. */
fun calcName(calc: String): String = when (val id = current(calc)) {
    "lastNotNull" -> "Last *"
    "last" -> "Last"
    "firstNotNull" -> "First *"
    "first" -> "First"
    "min" -> "Min"
    "max" -> "Max"
    "mean" -> "Mean"
    "median" -> "Median"
    "variance" -> "Variance"
    "stdDev" -> "StdDev"
    "sum" -> "Total"
    "count" -> "Count"
    "countAll" -> "Count all"
    "range" -> "Range"
    "delta" -> "Delta"
    "step" -> "Step"
    "diff" -> "Difference"
    "diffperc" -> "Difference percent"
    "logmin" -> "Min (above zero)"
    "allIsZero" -> "All Zeros"
    "allIsNull" -> "All Nulls"
    "changeCount" -> "Change Count"
    "distinctCount" -> "Distinct Count"
    "allValues" -> "All values"
    "uniqueValues" -> "All unique values"
    else -> percentile(id)?.let { "$it${ordinal(it.toLong())} %" } ?: calc
}

/** The name of a calculation in the user's language. Null for percentiles and what isn't known, which [calcName] names for everyone. */
@StringRes
fun calcLabel(calc: String): Int? = when (current(calc)) {
    "lastNotNull" -> R.string.dash_field_calc_last_not_null
    "last" -> R.string.dash_field_calc_last
    "firstNotNull" -> R.string.dash_field_calc_first_not_null
    "first" -> R.string.dash_field_calc_first
    "min" -> R.string.dash_field_calc_min
    "max" -> R.string.dash_field_calc_max
    "mean" -> R.string.dash_field_calc_mean
    "median" -> R.string.dash_field_calc_median
    "variance" -> R.string.dash_field_calc_variance
    "stdDev" -> R.string.dash_field_calc_std_dev
    "sum" -> R.string.dash_field_calc_sum
    "count" -> R.string.dash_field_calc_count
    "countAll" -> R.string.dash_field_calc_count_all
    "range" -> R.string.dash_field_calc_range
    "delta" -> R.string.dash_field_calc_delta
    "step" -> R.string.dash_field_calc_step
    "diff" -> R.string.dash_field_calc_diff
    "diffperc" -> R.string.dash_field_calc_diff_percent
    "logmin" -> R.string.dash_field_calc_min_above_zero
    "allIsZero" -> R.string.dash_field_calc_all_zeros
    "allIsNull" -> R.string.dash_field_calc_all_nulls
    "changeCount" -> R.string.dash_field_calc_change_count
    "distinctCount" -> R.string.dash_field_calc_distinct_count
    "allValues" -> R.string.dash_field_calc_all_values
    "uniqueValues" -> R.string.dash_field_calc_unique_values
    else -> null
}

/** One big number of a stat, a gauge, a bar gauge or a slice of a pie. */
class ReducedValue(
    val title: String,
    val value: DisplayValue,
    /** Here, min and max are always in its settings: the ends of a gauge. */
    val field: DisplayField,
    /** The numbers and times behind it, for a sparkline. */
    val trend: DoubleArray? = null,
    val times: LongArray? = null,
    val links: List<ResolvedLink> = emptyList(),
    /** The change from first to last value, 0.1 for 10%. */
    val change: Double? = null,
    val color: Color = value.color,
)

/**
 * What `options.reduceOptions` asks for: one value for each field and calculation, or one for each row. When no field fits, it's the
 * text for "no value" if the panel has one, and an empty list if not.
 */
fun reduceValues(frames: List<DisplayFrame>, reduceOptions: JSONObject?): List<ReducedValue> {
    val calcs = reduceOptions?.arr("calcs")?.let { a -> (0 until a.length()).map { a.opt(it).toString() } }?.ifEmpty { listOf("last") } ?: listOf("lastNotNull")
    val wanted = reduceOptions?.text("fields")
    val plain = frames.map { it.frame }
    val names = frames.flatMap { frame -> frame.fields.map { it.field to (it.origin?.title ?: it.name) } }.let { java.util.IdentityHashMap(it.toMap()) }
    val matches = fieldMatcher(if (wanted == null) Matcher("numeric", null) else Matcher("byRegexp", wanted)) { field, _, _ -> names[field].orEmpty() }
    val fields = frames.flatMap { frame -> frame.fields.filter { matches(it.field, frame.frame, plain) }.map { frame to it } }

    val values = if (reduceOptions?.optBoolean("values") == true) {
        val limit = reduceOptions.opt("limit").asDouble()?.toInt()?.takeIf { it > 0 } ?: 25
        rows(fields, limit)
    } else {
        fitted(fields.flatMap { (frame, field) -> calcs.map { Reduced(frame, field, it) } })
    }
    return values.ifEmpty { listOfNotNull(noValue(frames)) }
}

private class Reduced(val frame: DisplayFrame, val field: DisplayField, val calc: String) {
    val raw = reduce(field.field, calc)
    val number = numberOf(raw)

    fun toValue(range: ValueRange? = null): ReducedValue {
        val shown = field.withRange(range)
        val value = shown.display(raw)
        val scope = field.origin?.scope
        val named = field.config.displayName?.takeIf { it.isNotEmpty() }
        val times = frame.time?.field?.times
        val hasTrend = field.type == FieldType.NUMBER && field.field.size > 1
        return ReducedValue(
            title = if (named != null && scope != null) scope.at(null, calc = calc).fill(named) else field.origin?.title ?: field.name,
            value = value,
            field = shown,
            trend = if (hasTrend) field.field.numbers else null,
            times = if (hasTrend) times else null,
            links = when {
                field.config.links.isEmpty() -> emptyList()
                // Only then it's clear which row the value belongs to.
                frame.rows == 1 || scope == null -> field.links(0)
                else -> scope.at(null, value, calc).links(field.config.links)
            },
            change = (reduce(field.field, "diffperc") as? Double)?.takeIf { it.isFinite() }?.div(100),
        )
    }
}

/** The same field with its range as min and max, or with another [range]. */
private fun DisplayField.withRange(range: ValueRange? = null): DisplayField {
    if (range == null && config.min != null && config.max != null) return this
    val ends = range ?: ValueRange(min, max)
    val full = config.copy(min = ends.min, max = ends.max)
    val from = origin ?: return DisplayField(field, name, full, color, display, links)
    return displayField(field, full, FieldOrigin(from.of, from.title, from.index, ends, from.scope), name)
}

/** Sums and counts can be far outside the range of the values. Those of the same calculation then share a range that starts at 0. */
private fun fitted(all: List<Reduced>): List<ReducedValue> {
    fun isOutside(r: Reduced) = r.field.type == FieldType.NUMBER && !staysInRange(r.calc) && r.number.isFinite() && r.raw is Double
    val ranges = all.filter(::isOutside).groupBy { it.calc }.mapValues { (_, same) -> minOf(0.0, same.minOf { it.number }) to maxOf(0.0, same.maxOf { it.number }) }
    return all.map { r ->
        val config = r.field.config
        val shared = ranges[r.calc]
        if (shared == null || !isOutside(r) || config.min != null && config.max != null) return@map r.toValue()
        val low = if (config.fieldMinMax == true) minOf(0.0, r.number) else shared.first
        val high = (if (config.fieldMinMax == true) maxOf(0.0, r.number) else shared.second).let { if (low == 0.0 && it == 0.0) 100.0 else it }
        val min = config.min ?: minOf(low, config.max ?: low)
        r.toValue(ValueRange(min, config.max ?: maxOf(high, min)))
    }
}

private fun rows(fields: List<Pair<DisplayFrame, DisplayField>>, limit: Int): List<ReducedValue> {
    val values = mutableListOf<ReducedValue>()
    for ((frame, field) in fields) {
        val shown = field.withRange()
        for (row in 0 until field.field.size) {
            if (values.size >= limit) return values
            val value = shown.at(row)
            val title = rowTitle(frame, field, row)
            // A palette gives each row a color of its own.
            val color = field.origin?.let { overriddenColor(title, it.of.source, it.of.env.isDark) }
                ?: if (value.isColorByValue) value.color else field.colorAs(values.size)
            values += ReducedValue(title, value.withColor(color), shown, links = field.links(row))
        }
    }
    return values
}

private fun DisplayValue.withColor(color: Color) =
    if (color == this.color) this else DisplayValue(text, numeric, prefix, suffix, color, isColorByValue, percent, icon)

/** The texts in the same row, and the name of the field if it isn't the only one with numbers. */
private fun rowTitle(frame: DisplayFrame, field: DisplayField, row: Int): String {
    field.config.displayName?.takeIf { it.isNotEmpty() }?.let { named -> return field.origin?.scope?.at(row)?.fill(withoutCells(named)) ?: named }
    val others = frame.fields.filter { it !== field }
    val texts = others.filter { it.type == FieldType.STRING }.map { it.display(it.field.values.getOrNull(row) ?: "").text }.filter { it.isNotEmpty() }
    val name = if (field.origin == null) field.name else FieldNames(emptyList()).of(field.field, frame.frame, field.config)
    return (if (texts.isEmpty() || others.any { it.type == FieldType.NUMBER }) texts + name else texts).joinToString(" ")
}

/** An override can give the row with this very title a color. */
private fun overriddenColor(title: String, source: FieldConfigSource, isDark: Boolean): Color? = source.overrides
    .filter { it.matcher.id == "byName" && it.matcher.options == title }
    .firstNotNullOfOrNull { rule -> rule.properties.firstNotNullOfOrNull { (id, value) -> if (id == "color") (value as? JSONObject)?.text("fixedColor") else null } }
    ?.let { namedColor(it, isDark) }?.takeIf { it != Color.Unspecified }

private fun noValue(frames: List<DisplayFrame>): ReducedValue? {
    val origin = frames.firstNotNullOfOrNull { it.fields.firstOrNull()?.origin } ?: return null
    val text = origin.of.source.defaults.noValue ?: return null
    val frame = io.github.yogevm15.grafana.dashboard.frame.Frame(fields = listOf(Field("", FieldType.OTHER, listOf(null))))
    val field = processFields(listOf(frame), FieldConfigSource(origin.of.source.defaults.copy(noValue = text)), origin.of.env)[0].fields[0]
    return ReducedValue("", field.at(0), field.withRange())
}
