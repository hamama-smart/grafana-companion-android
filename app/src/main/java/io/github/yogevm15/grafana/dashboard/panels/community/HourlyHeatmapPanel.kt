package io.github.yogevm15.grafana.dashboard.panels.community

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.dashboard.chart.TooltipRow
import io.github.yogevm15.grafana.dashboard.field.DisplayField
import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.field.namedColor
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.parseThresholds
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import io.github.yogevm15.grafana.dashboard.panels.category.Note
import io.github.yogevm15.grafana.dashboard.panels.matrix.AxisLabel
import io.github.yogevm15.grafana.dashboard.panels.matrix.ColorBar
import io.github.yogevm15.grafana.dashboard.panels.matrix.Picked
import io.github.yogevm15.grafana.dashboard.panels.matrix.Tip
import io.github.yogevm15.grafana.dashboard.panels.matrix.axisStyle
import io.github.yogevm15.grafana.dashboard.panels.matrix.drawAxisLabels
import io.github.yogevm15.grafana.dashboard.panels.matrix.orElse
import io.github.yogevm15.grafana.dashboard.panels.matrix.pointing
import io.github.yogevm15.grafana.dashboard.panels.matrix.rememberPrepared
import io.github.yogevm15.grafana.dashboard.panels.matrix.rememberReveal
import io.github.yogevm15.grafana.dashboard.panels.matrix.schemeColor
import io.github.yogevm15.grafana.dashboard.panels.matrix.spread
import io.github.yogevm15.grafana.dashboard.query.TimeWindow
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import org.json.JSONObject

/** Values by day, and by the time of the day in steps of [minutes]. NaN where there's a time without a value, missing where there's none. */
internal class Hours(val field: DisplayField, val firstDay: LocalDate, val days: Int, val fromMinute: Int, val toMinute: Int, val minutes: Int, private val cells: Map<Long, Double>) {
    val rows: Int = ceil((toMinute - fromMinute) / minutes.toDouble()).toInt().coerceAtLeast(1)
    private val finite = cells.values.filter { it.isFinite() }
    val min: Double = field.config.min ?: finite.minOrNull() ?: 0.0
    val max: Double = field.config.max ?: finite.maxOrNull() ?: 1.0
    val isEmpty: Boolean get() = cells.isEmpty()
    fun has(day: Int, row: Int) = cells.containsKey(key(day, row))
    fun value(day: Int, row: Int): Double = cells[key(day, row)] ?: Double.NaN
    fun minute(row: Int): Int = fromMinute + row * minutes

    companion object { fun key(day: Int, row: Int) = day.toLong() shl 16 or row.toLong() }
}

private const val MOST_DAYS = 3700

internal fun hoursOf(frame: DisplayFrame, options: JSONObject, window: TimeWindow, zone: ZoneId): Hours? {
    val times = frame.field(options.text("timeFieldName"), FieldType.TIME) ?: return null
    val values = frame.field(options.text("valueFieldName"), FieldType.NUMBER) ?: return null
    val custom = values.config.custom
    val step = (custom.opt("groupBy").asDouble() ?: 60.0).toInt().coerceIn(1, 24 * 60)
    val from = ((options.text("from")?.toDoubleOrNull() ?: 0.0) * 60).toInt().coerceIn(0, 23 * 60)
    val to = ((options.text("to")?.toDoubleOrNull() ?: 0.0) * 60).toInt().let { if (it <= from) 24 * 60 else it.coerceAtMost(24 * 60) }
    val first = Instant.ofEpochMilli(window.from).atZone(zone).toLocalDate()
    val last = Instant.ofEpochMilli(window.to).atZone(zone).toLocalDate()
    val days = (last.toEpochDay() - first.toEpochDay() + 1).coerceIn(1, MOST_DAYS.toLong()).toInt()
    val groups = HashMap<Long, MutableList<Double>>()
    val numbers = values.field.numbers
    val at = times.field.times
    for (i in 0 until minOf(at.size, numbers.size)) {
        val time = Instant.ofEpochMilli(at[i]).atZone(zone)
        val day = (time.toLocalDate().toEpochDay() - first.toEpochDay()).toInt()
        val minute = time.hour * 60 + time.minute
        if (day !in 0 until days || minute < from || minute >= to) continue
        val group = groups.getOrPut(Hours.key(day, (minute - from) / step)) { mutableListOf() }
        if (!numbers[i].isNaN()) group += numbers[i]
    }
    val calc = custom.text("calculation") ?: "mean"
    return Hours(values, first, days, from, to, step, groups.mapValues { (_, list) ->
        when {
            calc == "count" -> list.size.toDouble()
            list.isEmpty() -> Double.NaN
            else -> when (calc) {
                "sum" -> list.sum()
                "min" -> list.min()
                "max" -> list.max()
                "first" -> list.first()
                "last" -> list.last()
                else -> list.average()
            }
        }
    })
}

/** The colors from the lowest to the highest value, or null when the field's own are used. */
internal fun hourColors(hours: Hours, isDark: Boolean): List<Color>? {
    val custom = hours.field.config.custom
    val name = custom.text("colorPalette") ?: "interpolateSpectral"
    if (name == "fieldOptions") return null
    if (name == "custom") {
        val steps = parseThresholds(custom.obj("thresholds")) ?: return null
        val stops = steps.steps.map { s ->
            val v = if (s.value.isInfinite() || s.value < 0) 0.0 else s.value
            (if (steps.isPercentage) hours.min + (hours.max - hours.min) * v / 100 else v) to namedColor(s.color, isDark).orElse(Color.Gray)
        }
        if (stops.isEmpty()) return null
        return List(PARTS) { i ->
            val v = hours.min + (hours.max - hours.min) * i / (PARTS - 1)
            val next = stops.indexOfFirst { it.first > v }
            when (next) {
                -1 -> stops.last().second
                0 -> stops.first().second
                else -> stops[next - 1].let { (a, from) -> stops[next].let { (b, to) -> lerp(from, to, ((v - a) / (b - a)).toFloat()) } }
            }
        }
    }
    val scheme = name.removePrefix("interpolate").takeIf { it in KNOWN } ?: "Spectral"
    return List(PARTS) { i -> (i / (PARTS - 1.0)).let { t -> Color(schemeColor(scheme, if (custom.optBoolean("invertPalette")) 1 - t else t)) } }
}

private const val PARTS = 65
private val KNOWN = setOf(
    "Spectral", "RdYlGn", "Blues", "Greens", "Greys", "Oranges", "Purples", "Reds", "BuGn", "BuPu", "GnBu", "OrRd", "PuBuGn", "PuBu", "PuRd", "RdPu", "YlGnBu", "YlGn", "YlOrBr", "YlOrRd",
)

/** When in the day things happen: days side by side, with the hours from top to bottom. */
@Composable
fun HourlyHeatmapPanel(props: PanelProps, modifier: Modifier = Modifier) {
    val options = props.panel.options
    val all = rememberPrepared(props.frames.sumOf { it.rows }, props.frames, options, props.window, props.zone) {
        props.frames.mapNotNull { hoursOf(it, options, props.window, props.zone) }.filterNot { it.isEmpty }
    } ?: return
    if (all.isEmpty()) return Note(stringResource(R.string.dash_category_needs_numbers), modifier)
    Column(modifier, Arrangement.spacedBy(12.dp)) { all.forEach { Segment(it, props, Modifier.weight(1f)) } }
}

private data class HourCell(val day: Int, val row: Int, val at: Offset)

@Composable
private fun Segment(hours: Hours, props: PanelProps, modifier: Modifier) {
    val options = props.panel.options
    val palette = remember(hours, props.isDark) { hourColors(hours, props.isDark) }
    val low = hours.field.display(hours.min).full
    val high = hours.field.display(hours.max).full
    val picked = remember(hours) { Picked<HourCell>() }
    val description = stringResource(R.string.dash_community_hourly_description, low, high)
    val missing = remember(hours, props.isDark) { namedColor(hours.field.config.custom.text("nullValueColor") ?: "rgb(155, 155, 155)", props.isDark).orElse(Color.Gray) }
    fun part(v: Double) = if (hours.max > hours.min) ((v - hours.min) / (hours.max - hours.min)).coerceIn(0.0, 1.0).toFloat() else 1f
    fun color(v: Double) = if (v.isNaN()) missing else palette?.let { it[(part(v) * (it.size - 1)).toInt()] } ?: hours.field.display(v).color
    Column(modifier.semantics { contentDescription = description }) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                HourGrid(hours, props, ::color, { picked.now }) { cell -> picked.pick(cell?.takeUnless { c -> picked.recent()?.let { it.day == c.day && it.row == c.row } == true }) }
            }
            picked.now?.takeIf { options.optBoolean("showTooltip", true) }?.let { cell ->
                val v = hours.value(cell.day, cell.row)
                val text = if (v.isNaN()) hours.field.config.noValue ?: "–" else hours.field.display(v).full
                val day = DateTimeFormatter.ofPattern("EEE d MMM", LocalLocale.current.platformLocale).format(hours.firstDay.plusDays(cell.day.toLong()))
                Tip("$day, ${clock(hours.minute(cell.row))} – ${clock(hours.minute(cell.row) + hours.minutes)}", listOf(TooltipRow(hours.field.name, text, color(v))), cell.at, picked::close)
            }
        }
        if (options.optBoolean("showLegend", true)) {
            val colors = palette ?: remember(hours) { List(PARTS) { hours.field.display(hours.min + (hours.max - hours.min) * it / (PARTS - 1)).color } }
            ColorBar(colors, low, high, Modifier.align(Alignment.CenterHorizontally).padding(top = 6.dp), marked = { picked.now?.let { c -> hours.value(c.day, c.row).takeIf { !it.isNaN() }?.let(::part) } })
        }
    }
}

private fun clock(minute: Int): String = "%02d:%02d".format(Locale.ROOT, minute / 60 % 24, minute % 60)

@Composable
private fun HourGrid(hours: Hours, props: PanelProps, color: (Double) -> Color, touched: () -> HourCell?, onTouch: (HourCell?) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val measurer = rememberTextMeasurer(48)
    val style = axisStyle()
    val reveal = rememberReveal()
    val options = props.panel.options
    val touch by rememberUpdatedState(onTouch)
    val shown = remember { arrayOf(Rect.Zero) }
    fun cellAt(at: Offset): HourCell? {
        val plot = shown[0]
        if (plot.isEmpty) return null
        val day = floor((at.x - plot.left) / plot.width * hours.days).toInt()
        val row = floor((at.y - plot.top) / plot.height * hours.rows).toInt()
        return if (day in 0 until hours.days && row in 0 until hours.rows && hours.has(day, row)) HourCell(day, row, at) else null
    }
    Spacer(
        Modifier.fillMaxSize().pointing(
            onTap = { touch(cellAt(it)) },
            onPoint = { at -> cellAt(at).let { cell -> val now = touched(); (cell != null && (cell.day != now?.day || cell.row != now.row)).also { if (it) touch(cell) } } },
        ).drawWithCache {
            val line = measurer.measure("00:00", style)
            val left = line.size.width + 8.dp.toPx()
            val plot = Rect(left, line.size.height / 2f, size.width.coerceAtLeast(left + 1), (size.height - line.size.height - 6.dp.toPx()).coerceAtLeast(line.size.height / 2f + 1))
            shown[0] = plot
            val wide = plot.width / hours.days
            val high = plot.height / hours.rows
            val span = hours.toMinute - hours.fromMinute
            val step = STEPS.firstOrNull { plot.height * it / span >= line.size.height * 1.5f } ?: STEPS.last()
            val yLabels = (0..span / step).map { hours.fromMinute + it * step }.map { m -> plot.top + plot.height * (m - hours.fromMinute) / span to measurer.measure(clock(m), style) }
            val format = DateTimeFormatter.ofPattern(if (hours.days > 300) "MMM yyyy" else if (hours.days <= 8) "EEE d" else "d MMM", Locale.getDefault())
            val dayLabel = { day: Int -> measurer.measure(format.format(hours.firstDay.plusDays(day.toLong())), style, maxLines = 1) }
            val every = ceil((dayLabel(0).size.width + 14.dp.toPx()) / wide).toInt().coerceAtLeast(1)
            val xLabels = spread((0 until hours.days step every).map { AxisLabel(plot.left + wide * (it + 0.5f), dayLabel(it)) }, 6.dp.toPx())
            val gap = if (options.optBoolean("showCellBorder") || minOf(wide, high) > 9.dp.toPx()) 1.dp.toPx() else 0f
            val corner = CornerRadius(if (minOf(wide, high) > 12.dp.toPx()) 2.dp.toPx() else 0f)
            fun place(day: Int, row: Int): Pair<Offset, Size> {
                val x = floor(plot.left + wide * day)
                val y = floor(plot.top + high * row)
                return Offset(x, y) to Size((floor(plot.left + wide * (day + 1)) - x - gap).coerceAtLeast(1f), (floor(plot.top + high * (row + 1)) - y - gap).coerceAtLeast(1f))
            }
            val regions = options.arr("regions")?.objects().orEmpty().mapNotNull { r ->
                fun minute(key: String) = r.obj(key)?.let { (it.opt("hour").asDouble() ?: 0.0) * 60 + (it.opt("minute").asDouble() ?: 0.0) } ?: 0.0
                val from = ((minute("start") - hours.fromMinute) / span).coerceIn(0.0, 1.0).toFloat()
                val to = ((minute("end") - hours.fromMinute) / span).coerceIn(0.0, 1.0).toFloat()
                if (to <= from) null else Triple(from, to, namedColor(r.text("color"), props.isDark).orElse(scheme.outline))
            }
            onDrawBehind {
                for ((y, text) in yLabels) {
                    drawLine(scheme.outlineVariant.copy(alpha = 0.5f), Offset(plot.left, y), Offset(plot.right, y), 1.dp.toPx())
                    drawText(text, topLeft = Offset(plot.left - 8.dp.toPx() - text.size.width, y - text.size.height / 2f))
                }
                drawAxisLabels(xLabels, plot.bottom + 6.dp.toPx())
                clipRect(plot.left, plot.top, plot.left + plot.width * reveal(), plot.bottom) {
                    for (day in 0 until hours.days) for (row in 0 until hours.rows) {
                        if (!hours.has(day, row)) continue
                        val (at, cell) = place(day, row)
                        drawRoundRect(color(hours.value(day, row)), at, cell, corner)
                    }
                    for ((from, to, tint) in regions) {
                        val at = Offset(plot.left, plot.top + plot.height * from)
                        drawRect(tint, at, Size(plot.width, plot.height * (to - from)), 0.12f)
                        drawRect(tint, at, Size(plot.width, plot.height * (to - from)), style = Stroke(1.5.dp.toPx()))
                    }
                }
                touched()?.takeIf { it.day < hours.days && it.row < hours.rows }?.let { c ->
                    val (at, cell) = place(c.day, c.row)
                    drawRoundRect(scheme.surfaceContainerLow, at, cell, corner, Stroke(4.dp.toPx()))
                    drawRoundRect(scheme.onSurface, at, cell, corner, Stroke(2.dp.toPx()))
                }
            }
        },
    )
}

/** In minutes: how far apart the times on the left may be. */
private val STEPS = listOf(60, 120, 180, 240, 360, 720, 1440)

