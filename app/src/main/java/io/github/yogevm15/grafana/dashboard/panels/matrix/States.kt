package io.github.yogevm15.grafana.dashboard.panels.matrix

import androidx.compose.ui.graphics.Color
import io.github.yogevm15.grafana.assistant.engine.ValueFormat
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.dashboard.field.DisplayField
import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.field.classicColor
import io.github.yogevm15.grafana.dashboard.field.namedColor
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.model.FieldConfig
import io.github.yogevm15.grafana.dashboard.model.ValueMapping
import io.github.yogevm15.grafana.dashboard.model.asDouble

/** What a value looks like. [key] is its name in the legend; null when a color bar explains it better. */
internal class State(val text: String, val color: Color, val key: String?, /** Text that says little when it's cut. */ val isNumber: Boolean) {
    /** How much of [text] other states have in common with it. */
    var common = 0

    /** [text] as it can stand in a sentence of any language. */
    val sentence: String get() = if (!isNumber && key != null && key.startsWith(LEFT_TO_RIGHT)) key else text
}

/** One line of a timeline: a state for each stretch of time, in order and without overlaps. */
internal class StateRow(
    val name: String,
    val field: DisplayField,
    /** Epoch ms. */
    val starts: LongArray,
    val ends: LongArray,
    /** When the value was taken: the start, or the middle of a sample's box. */
    val times: LongArray,
    /** Where in the [field] each one comes from. */
    val rows: IntArray,
    val states: List<State>,
) {
    val size: Int get() = rows.size

    /** The stretch at [t], or -1. */
    fun at(t: Long): Int {
        val i = lastUpTo(starts, t)
        return if (i >= 0 && t < ends[i]) i else -1
    }

    /** The one closest to [t], at most [reach] away. */
    fun near(t: Long, reach: Long): Int {
        at(t).let { if (it >= 0) return it }
        val i = lastUpTo(starts, t)
        val before = if (i >= 0) t - ends[i] else Long.MAX_VALUE
        val after = if (i + 1 < size) starts[i + 1] - t else Long.MAX_VALUE
        return if (minOf(before, after) > reach) -1 else if (before <= after) i else i + 1
    }

    private fun lastUpTo(sorted: LongArray, t: Long): Int {
        var from = 0
        var to = size
        while (from < to) {
            val middle = (from + to) ushr 1
            if (sorted[middle] <= t) from = middle + 1 else to = middle
        }
        return from - 1
    }
}

internal class Timeline(
    val rows: List<StateRow>,
    /** Each state that occurs, or each step of the thresholds. */
    val legend: List<Pair<String, Color>>,
    /** Colors from [barFrom] to [barTo] for numbers without states. */
    val bar: List<Color>? = null,
    val barFrom: String = "",
    val barTo: String = "",
)

/** Whether a mapping names this very value. */
internal fun isMapped(config: FieldConfig, value: Any?): Boolean = config.mappings.any { m ->
    val number = value as? Double
    when (m) {
        is ValueMapping.Values -> value != null && m.results.keys.any { it == value.toString() || number != null && it.trim().toDoubleOrNull() == number }
        is ValueMapping.Range -> number != null && !number.isNaN() && number >= (m.from ?: Double.NEGATIVE_INFINITY) && number <= (m.to ?: Double.POSITIVE_INFINITY)
        is ValueMapping.Regex -> value is String && runCatching { Regex(m.pattern.removePrefix("/").substringBeforeLast('/')).containsMatchIn(value) }.getOrDefault(false)
        is ValueMapping.Special -> when (m.match) {
            "null" -> value == null
            "nan" -> number?.isNaN() == true
            "null+nan" -> value == null || number?.isNaN() == true
            "true" -> value == true
            "false" -> value == false
            "empty" -> value == ""
            else -> false
        }
    }
}

/** Gives values their text and color, the same for the same value in every row. */
private class StateBook(private val isDark: Boolean, private val mergesSteps: Boolean) {
    private val known = HashMap<DisplayField, HashMap<Any?, State>>()
    private val ownColors = LinkedHashMap<String, Color>()
    private val stepNames = HashMap<DisplayField, List<String>>()

    fun of(field: DisplayField, row: Int): State = known.getOrPut(field) { HashMap() }.getOrPut(field.field.values.getOrNull(row)) { make(field, row) }

    private fun make(field: DisplayField, row: Int): State {
        val shown = field.at(row)
        val value = field.field.values.getOrNull(row)
        val mode = field.config.color?.mode ?: "thresholds"
        val color = shown.color.orElse(field.color).orElse(classicColor(0, isDark))
        if (isMapped(field.config, value)) return State(shown.full, color, shown.full, false)
        if (field.type == FieldType.STRING && (mode == "thresholds" || mode.startsWith("continuous")) && field.config.mappings.isEmpty()) {
            // Numbers decide about the colors, and words have none. A color for each word tells them apart.
            val own = ownColors.getOrPut(shown.full) { classicColor(ownColors.size, isDark) }
            return State(shown.full, own, shown.full, false)
        }
        if (field.type != FieldType.NUMBER) return State(shown.full, color, shown.full, false)
        val steps = field.config.thresholds?.steps.orEmpty()
        return when {
            mode == "thresholds" && steps.size > 1 -> {
                val at = if (field.config.thresholds!!.isPercentage) shown.percent * 100 else shown.numeric
                val step = stepNames.getOrPut(field) { stepNames(field.config) }[steps.indexOfLast { at >= it.value }.coerceAtLeast(0)]
                State(if (mergesSteps) step else shown.full, color, LEFT_TO_RIGHT + step + LEFT_TO_RIGHT, !mergesSteps)
            }
            mode.startsWith("continuous") -> State(shown.full, color, null, true)
            else -> State(shown.full, color, shown.full, true)
        }
    }

    fun legend(rows: List<StateRow>): List<Pair<String, Color>> {
        val used = LinkedHashMap<String, Color>()
        for (row in rows) if (!row.field.hides("legend")) for (state in row.states) if (state.key != null && state.key.isNotEmpty() && state.key !in used) used[state.key] = state.color
        // Steps belong in their own order, also those that never occurred.
        val steps = LinkedHashMap<String, Color>()
        for (row in rows) stepNames[row.field]?.forEachIndexed { i, step ->
            val name = LEFT_TO_RIGHT + step + LEFT_TO_RIGHT
            steps.getOrPut(name) { namedColor(row.field.config.thresholds!!.steps[i].color, isDark).orElse(used[name] ?: classicColor(i, isDark)) }
        }
        if (steps.size > MAX_LEGEND) steps.keys.retainAll(used.keys)
        return (steps.toList() + used.filterKeys { it !in steps }.toList()).take(MAX_LEGEND)
    }
}

private const val MAX_LEGEND = 60

/** Keeps "< 10" from turning into "10 >" in between texts that run from right to left. */
internal const val LEFT_TO_RIGHT = "\u200E"

/** "< 10", "10+", "20+": how Grafana calls the steps of thresholds. */
internal fun stepNames(config: FieldConfig): List<String> {
    val thresholds = config.thresholds ?: return emptyList()
    val format = ValueFormat(if (thresholds.isPercentage) "percent" else config.unit, if (thresholds.isPercentage) null else config.decimals)
    return thresholds.steps.mapIndexed { i, step ->
        if (i == 0) thresholds.steps.getOrNull(1)?.let { "< ${format.format(it.value)}" } ?: "" else "${format.format(step.value)}+"
    }
}

internal fun DisplayField.hides(where: String): Boolean = config.custom.obj("hideFrom")?.optBoolean(where) == true

/** The values of one field that stand for one row, by time. */
private class Lane(val name: String, val field: DisplayField, val rows: IntArray, val times: LongArray, val ends: List<Any?>?, val interval: Double?)

private fun lanes(frames: List<DisplayFrame>): List<Lane> = frames.flatMap { frame ->
    val timeFields = frame.fields.filter { it.type == FieldType.TIME }
    val time = timeFields.firstOrNull() ?: return@flatMap emptyList()
    if (frame.rows == 0) return@flatMap emptyList()
    val at = time.field.times
    val ends = timeFields.getOrNull(1)?.field?.values
    val interval = time.field.config.interval ?: time.config.interval
    val shown = frame.fields.filter { it.type != FieldType.TIME && it.type != FieldType.FRAMES && !it.hides("viz") }
    var all = IntArray(at.size) { it }
    if ((1 until at.size).any { at[it] < at[it - 1] }) all = all.sortedBy { at[it] }.toIntArray()

    val words = shown.filter { it.type == FieldType.STRING }
    val values = shown.filter { it.type == FieldType.NUMBER || it.type == FieldType.BOOLEAN }
    if (frame.frame.meta.type == "timeseries-long" && words.isNotEmpty() && values.isNotEmpty()) {
        // One table with the series below each other: the words say which one a row belongs to.
        all.groupBy { row -> words.joinToString(" ") { it.field.values.getOrNull(row)?.toString().orEmpty() } }.flatMap { (name, rows) ->
            values.map { Lane(if (values.size > 1) "${it.name} $name" else name, it, rows.toIntArray(), at, ends, interval) }
        }
    } else shown.map { Lane(it.name, it, all, at, ends, interval) }
}

/** The changes of every field, from the start to the end of [from]..[to]. */
internal fun changes(frames: List<DisplayFrame>, from: Long, to: Long, isDark: Boolean, merges: Boolean = true): Timeline {
    val book = StateBook(isDark, mergesSteps = merges)
    return timeline(lanes(frames).map { changes(it, from, to, merges, book) }, book)
}

private fun changes(lane: Lane, from: Long, to: Long, merges: Boolean, book: StateBook): StateRow {
    val field = lane.field
    val custom = field.config.custom
    val span = custom.opt("spanNulls")
    val connects = if (span == true) Double.POSITIVE_INFINITY else span.asDouble() ?: 0.0
    val splits = custom.opt("insertNulls").asDouble() ?: Double.POSITIVE_INFINITY
    val interval = lane.interval?.takeIf { it > 0 } ?: Double.POSITIVE_INFINITY
    val showsNull = isMapped(field.config, null)
    val showsNaN = isMapped(field.config, Double.NaN)

    val starts = LongArray(lane.rows.size)
    val ends = LongArray(lane.rows.size)
    val rows = IntArray(lane.rows.size)
    val states = ArrayList<State>()
    var n = 0
    /** Whether the last one still goes on. */
    var isOpen = false
    /** The last sample with a value, and where its stretch would end without another one. */
    var last = 0L
    var gapAt = -1L
    fun close(t: Long) { if (isOpen) { ends[n - 1] = maxOf(starts[n - 1], t); isOpen = false } }

    for (row in lane.rows) {
        val t = lane.times.getOrNull(row) ?: continue
        val value = field.field.values.getOrNull(row)
        val isEmpty = value == null && !showsNull || value is Double && value.isNaN() && !showsNaN
        if (isEmpty) { if (gapAt < 0 && n > 0) gapAt = t; continue }
        if (n > 0 && isOpen) {
            val passed = (t - last).toDouble()
            when {
                passed > splits -> close(minOf(t, last + splits.toLong()))
                passed <= connects -> Unit
                gapAt >= 0 -> close(gapAt)
                passed > interval * 1.01 -> close(minOf(t, last + interval.toLong()))
            }
        }
        val state = book.of(field, row)
        if (merges && isOpen && states[n - 1].text == state.text && states[n - 1].color == state.color) {
            // It goes on.
        } else if (isOpen && starts[n - 1] == t) {
            // Two values at the same moment: the last one counts.
            states[n - 1] = state
            rows[n - 1] = row
        } else {
            close(t)
            if (n > 0) ends[n - 1] = minOf(ends[n - 1], t)
            starts[n] = t
            rows[n] = row
            states += state
            n++
            isOpen = true
        }
        last = t
        gapAt = -1
        lane.ends?.let { all ->
            val end = (all.getOrNull(row) as? Number)?.toLong()
            if (end != null) { close(end); isOpen = false }
        }
    }
    if (isOpen) close(
        when {
            connects == Double.POSITIVE_INFINITY -> to
            gapAt >= 0 -> gapAt
            to - last > interval * 1.01 -> last + interval.toLong()
            else -> maxOf(to, last)
        },
    )
    // What ended before the range only costs time.
    val shown = (0 until n).filter { ends[it] >= from && starts[it] <= to }
    fun pick(a: LongArray) = LongArray(shown.size) { a[shown[it]] }
    val begin = pick(starts)
    return StateRow(lane.name, field, begin, pick(ends), begin, IntArray(shown.size) { rows[shown[it]] }, shown.map { states[it] })
}

/** A box for every sample. Together they leave [colWidth] of the room between two samples filled. */
internal fun samples(frames: List<DisplayFrame>, isDark: Boolean, colWidth: Double = 0.9, /** How long a sample is when there's only one to tell. */ alone: Long = 0): Timeline {
    val book = StateBook(isDark, mergesSteps = false)
    val lanes = lanes(frames)
    val step = lanes.maxByOrNull { it.rows.size }?.let { lane -> usualStep(DoubleArray(lane.rows.size) { lane.times[lane.rows[it]].toDouble() }) }
        ?: lanes.firstNotNullOfOrNull { it.interval } ?: alone.toDouble()
    val half = (step * colWidth / 2).toLong()
    return timeline(
        lanes.map { lane ->
            val showsNull = isMapped(lane.field.config, null)
            val showsNaN = isMapped(lane.field.config, Double.NaN)
            val rows = lane.rows.filter { row ->
                val v = lane.field.field.values.getOrNull(row)
                if (v == null) showsNull else v !is Double || !v.isNaN() || showsNaN
            }.toIntArray()
            val times = LongArray(rows.size) { lane.times[rows[it]] }
            StateRow(
                lane.name, lane.field, LongArray(rows.size) { times[it] - half }, LongArray(rows.size) { times[it] + half }, times, rows,
                rows.map { book.of(lane.field, it) },
            )
        },
        book,
    )
}

/** The time between two samples, for the room at both ends. */
internal val Timeline.step: Long get() = rows.maxByOrNull { it.size }?.let { r -> usualStep(DoubleArray(r.size) { r.times[it].toDouble() })?.toLong() } ?: 0L

private fun timeline(rows: List<StateRow>, book: StateBook): Timeline {
    val legend = book.legend(rows)
    val words = rows.flatMapTo(HashSet()) { it.states }.filter { !it.isNumber }
    if (words.distinctBy { it.text }.size > 1) {
        // Whole words, or whole parts of a version.
        val common = words.map { it.text }.reduce { a, b -> a.commonPrefixWith(b) }.indexOfLast { !it.isLetterOrDigit() } + 1
        if (common >= 4) words.forEach { it.common = common }
    }
    val gradual = rows.filter { row -> row.states.any { it.key == null } }
    if (gradual.isEmpty()) return Timeline(rows, legend)
    // Fields without a range of their own share the one of the data.
    val field = gradual.first().field
    val numbers = gradual.flatMap { r -> r.rows.map { r.field.field.numbers[it] } }.filter(Double::isFinite)
    val low = field.config.min ?: numbers.minOrNull() ?: 0.0
    val high = field.config.max ?: numbers.maxOrNull() ?: 1.0
    if (!(high > low)) return Timeline(rows, legend)
    fun name(v: Double) = ValueFormat(field.config.unit, field.config.decimals).format(v)
    return Timeline(rows, legend, List(BAR_COLORS) { field.display(low + (high - low) * it / (BAR_COLORS - 1)).color.orElse(field.color) }, name(low), name(high))
}

private const val BAR_COLORS = 24
