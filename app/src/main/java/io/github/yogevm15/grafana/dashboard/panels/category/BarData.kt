package io.github.yogevm15.grafana.dashboard.panels.category

import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.dashboard.field.DisplayField
import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import kotlin.math.abs
import org.json.JSONObject

internal enum class Stacking { NONE, NORMAL, PERCENT;
    companion object {
        fun of(mode: String?) = when (mode) { "normal" -> NORMAL; "percent" -> PERCENT; else -> NONE }
    }
}

/** The options of a bar chart, with Grafana's defaults. */
internal class BarOptions(o: JSONObject) {
    val xField = o.text("xField")
    val colorByField = o.text("colorByField")
    /** auto, horizontal or vertical. */
    val orientation = o.text("orientation") ?: "auto"
    val stacking = Stacking.of(o.text("stacking"))
    val groupWidth = (o.opt("groupWidth").asDouble() ?: 0.7).coerceIn(0.05, 1.0).toFloat()
    /** Null when it's the default, which leaves hardly a gap: then it's up to the chart. */
    val barWidth = o.opt("barWidth").asDouble()?.takeIf { it != 0.97 }?.coerceIn(0.05, 1.0)?.toFloat()
    val radius = (o.opt("barRadius").asDouble() ?: 0.0).coerceIn(0.0, 0.5).toFloat()
    /** auto, always or never. */
    val showValue = o.text("showValue") ?: "auto"
    val valueSize = o.obj("text")?.opt("valueSize").asDouble()?.coerceIn(8.0, 40.0)?.toFloat()
    val rotation = (o.opt("xTickLabelRotation").asDouble() ?: 0.0).coerceIn(-90.0, 90.0).toFloat()
    val maxLength = o.opt("xTickLabelMaxLength").asDouble()?.toInt()?.takeIf { it > 0 }
    /** The least distance between labels; when negative, the last one is shown rather than the first. */
    val spacing = o.opt("xTickLabelSpacing").asDouble()?.toFloat() ?: 0f
}

/** What a bar chart shows: a group of bars for each row, with one bar for each of [series]. */
internal class BarData(
    /** Null when there's nothing that could name the groups. */
    val category: DisplayField?,
    val series: List<DisplayField> = emptyList(),
    /** Fields that only show in the tooltip. */
    val rest: List<DisplayField> = emptyList(),
    val colors: DisplayField? = null,
) {
    val rows: Int = category?.field?.size ?: 0
}

internal fun barData(frames: List<DisplayFrame>, options: BarOptions): BarData {
    val first = frames.firstOrNull { it.rows > 0 } ?: return BarData(frames.firstOrNull()?.let { category(it, options) })
    // Answers with a series in each frame become one table with a column for each.
    val frame = if (frames.size > 1 && first.time != null) joinByTime(frames.filter { it.time != null }) else first
    val category = category(frame, options) ?: return BarData(null)
    val others = frame.fields.filter { it !== category }
    val series = others.filter { it.type == FieldType.NUMBER }
    return BarData(category, series, others - series.toSet(), options.colorByField?.let { name -> frame.fields.firstOrNull { it.isCalled(name) } })
}

private fun category(frame: DisplayFrame, options: BarOptions) =
    options.xField?.let { name -> frame.fields.firstOrNull { it.isCalled(name) } } ?: frame.fields.firstOrNull { it.type == FieldType.STRING } ?: frame.time

private fun DisplayField.isCalled(name: String) = this.name == name || field.name == name

/** One frame with a row for every time that's in any of [frames]. */
internal fun joinByTime(frames: List<DisplayFrame>): DisplayFrame {
    val times = frames.flatMapTo(sortedSetOf<Long>()) { f -> f.time!!.field.values.mapNotNull { (it as? Number)?.toLong() } }.toList()
    val rowOf = HashMap<Long, Int>(times.size * 2)
    times.forEachIndexed { i, t -> rowOf[t] = i }
    val time = frames.first().time!!
    val fields = mutableListOf(time.with(times) { it })
    for (frame in frames) {
        val rows = IntArray(times.size) { -1 }
        frame.time!!.field.values.forEachIndexed { i, t -> (t as? Number)?.let { rows[rowOf.getValue(it.toLong())] = i } }
        frame.fields.filter { it !== frame.time }.mapTo(fields) { f -> f.with(rows.map { f.field.values.getOrNull(it) }) { rows[it] } }
    }
    return DisplayFrame(frames.first().frame.copy(fields = fields.map { it.field }), fields)
}

private fun DisplayField.with(values: List<Any?>, row: (Int) -> Int) =
    DisplayField(field.copy(values = values), name, config, color, display, { r -> row(r).let { if (it < 0) emptyList() else links(it) } }, origin)

internal fun DisplayField.isHidden(from: String): Boolean = config.custom.obj("hideFrom")?.optBoolean(from) == true

/**
 * Where the bars of one group start and end: a pair for each series, NaN where there's no bar. Stacked bars with negative
 * values go down from zero on their own.
 */
internal fun stack(values: DoubleArray, stacking: Stacking): DoubleArray {
    val out = DoubleArray(values.size * 2) { Double.NaN }
    val total = if (stacking == Stacking.PERCENT) values.sumOf { if (it.isFinite()) abs(it) else 0.0 } else 1.0
    var up = 0.0
    var down = 0.0
    values.forEachIndexed { i, raw ->
        if (!raw.isFinite()) return@forEachIndexed
        val v = if (total == 0.0) 0.0 else raw / total
        val from = if (stacking == Stacking.NONE) 0.0 else if (v < 0) down else up
        out[i * 2] = from
        out[i * 2 + 1] = from + v
        if (v < 0) down = from + v else up = from + v
    }
    return out
}

/** The rows to draw when there are more than fit: the tallest of every few that would share a place. */
internal fun thinned(rows: Int, most: Int, height: (Int) -> Double): IntArray {
    if (rows <= most || most <= 0) return IntArray(rows) { it }
    return IntArray(most) { i ->
        val from = (i.toLong() * rows / most).toInt()
        val to = ((i + 1L) * rows / most).toInt()
        (from until to).maxByOrNull { height(it).let { h -> if (h.isNaN()) -1.0 else h } } ?: from
    }
}
