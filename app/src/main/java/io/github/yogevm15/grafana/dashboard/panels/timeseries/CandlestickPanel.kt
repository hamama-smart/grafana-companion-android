package io.github.yogevm15.grafana.dashboard.panels.timeseries

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.res.stringResource
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.dashboard.chart.TooltipRow
import io.github.yogevm15.grafana.dashboard.field.DisplayField
import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.field.namedColor
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import org.json.JSONObject

/** Prices over time: how a value opened, closed and moved in each period, with its volume below. */
@Composable
fun CandlestickPanel(props: PanelProps, modifier: Modifier = Modifier) {
    SeriesPanel(props, modifier, { overTime(props) }) { candleSource(props.frames, props.panel.options, props.isDark) }
}

private val NAMES = mapOf(
    "open" to setOf("open", "o"), "high" to setOf("high", "h", "max"), "low" to setOf("low", "l", "min"),
    "close" to setOf("close", "c"), "volume" to setOf("volume", "v"),
)

/** Finds the prices by the names in the options, or else by what they are usually called. */
internal fun candleSource(frames: List<DisplayFrame>, options: JSONObject, isDark: Boolean): ChartSource {
    if (frames.isEmpty()) return ChartSource(emptyList())
    // The parts may come from several queries; those with the times of the first one belong to it.
    val time = frames.firstNotNullOfOrNull { it.time } ?: return ChartSource(emptyList(), problem = ChartProblem.NoTime)
    val x = positions(time.field)
    val numbers = frames.filter {
        it.time != null && it.time!!.field.times.contentEquals(time.field.times)
    }.flatMap { it.fields }.filter { it.type == FieldType.NUMBER }
    val chosen = options.obj("fields")
    fun find(role: String): DisplayField? = chosen?.text(role)?.let { name -> numbers.firstOrNull { it.name == name || it.field.name == name } }
        ?: numbers.firstOrNull { it.name.lowercase() in NAMES.getValue(role) || it.field.name.lowercase() in NAMES.getValue(role) }

    val mode = options.text("mode") ?: "candles+volume"
    var open = find("open")
    val close = find("close")
    if (open == null && close == null) open = numbers.firstOrNull() ?: return ChartSource(emptyList(), problem = ChartProblem.NoNumbers)
    // With only one of them, the other is that of the next or last period.
    val opens = open?.field?.numbers ?: close!!.field.numbers.let { c -> DoubleArray(c.size) { c[maxOf(it - 1, 0)] } }
    val closes = close?.field?.numbers ?: open!!.field.numbers.let { o -> DoubleArray(o.size) { o[minOf(it + 1, o.lastIndex)] } }
    val main = open ?: close!!
    val high = if (mode == "volume") null else find("high") ?: main
    val low = if (mode == "volume") null else find("low") ?: main
    val volume = if (mode == "candles") null else find("volume")

    val used = listOfNotNull(open, high, low, close, volume).distinct()
    val interval = time.config.interval
    val hidden = if (mode == "volume") listOfNotNull(volume) else used
    // In a chart of volumes only, prices would stretch the axis.
    val series = hidden.mapNotNull { seriesOf(it, x, interval, 0, isDrawn = false) }.toMutableList()
    if (options.optBoolean("includeAllFields")) (numbers - used.toSet()).mapNotNullTo(series) { seriesOf(it, x, interval, series.size) }
    if (mode == "volume" && volume == null) return ChartSource(emptyList(), problem = ChartProblem.NoNumbers)
    val volumeSeries = series.firstOrNull { it.field === volume }?.let { own ->
        // Volumes always start at zero and never share the axis of the prices.
        Series(own.field, own.style.copy(drawStyle = DrawStyle.BARS), own.color, own.points, "volume/" + own.axis, isDrawn = false)
    }
    val all = series.map { if (it.field === volume && volumeSeries != null) volumeSeries else it }.map { if (it.isDrawn) it else it.withoutLegend() }
    val colors = options.obj("colors")
    fun color(role: String, default: String, fallback: Color) = namedColor(colors?.text(role) ?: default, isDark).takeIf { it.isSpecified } ?: fallback
    return ChartSource(
        all,
        Candles(
            x, opens, high?.field?.numbers, low?.field?.numbers, closes, volume?.field?.numbers,
            all.firstOrNull { it.field === high }?.axis, volumeSeries?.axis,
            isCloseToClose = options.text("colorStrategy") == "close-close", areBars = options.text("candleStyle") == "ohlcbars",
            up = color("up", "green", Color(0xFF73BF69)), down = color("down", "red", Color(0xFFF2495C)), flat = color("flat", "gray", Color(0xFF8E8E8E)),
        ),
    )
}

/** Candles say what they are by their looks. */
private fun Series.withoutLegend() = Series(field, style.copy(hidesLegend = true, isHidden = false), color, points, axis, states, isDrawn)

@Composable
internal fun candleTooltip(candles: Candles, hits: List<Hit>): TooltipContent {
    val change = stringResource(R.string.dash_timeseries_change)
    val names = listOf(
        R.string.dash_timeseries_open, R.string.dash_timeseries_high, R.string.dash_timeseries_low, R.string.dash_timeseries_close,
        R.string.dash_timeseries_volume,
    ).map { stringResource(it) }
    return remember(candles, hits, names) {
        val (others, parts) = hits.partition { it.series.series.isDrawn }
        val row = parts.firstOrNull()?.row ?: return@remember TooltipContent(emptyList(), 0, null)
        val price = parts.firstOrNull { it.series.series.axis != candles.volumeAxis }?.series?.series?.field
        val volume = parts.firstOrNull { it.series.series.axis == candles.volumeAxis }
        val color = candles.color(row)
        val rows = buildList {
            if (price != null) {
                listOf(candles.open, candles.high, candles.low, candles.close).forEachIndexed { i, values ->
                    values?.getOrNull(row)?.takeIf { !it.isNaN() }?.let { add(TooltipRow(names[i], price.display(it).full)) }
                }
                val moved = candles.change(row)
                val before = if (candles.isCloseToClose) candles.close.getOrNull(row - 1) else candles.open[row]
                if (!moved.isNaN() && before != null && before != 0.0) {
                    add(TooltipRow(change, java.lang.String.format(java.util.Locale.US, "%+.2f%%", moved / kotlin.math.abs(before) * 100), color))
                }
            }
            if (volume != null) add(TooltipRow(names[4], volume.series.series.field.at(row).full))
            others.take(6).forEach { add(TooltipRow(it.series.series.title, it.series.series.field.at(it.row).full, it.color)) }
        }
        TooltipContent(rows, (others.size - 6).coerceAtLeast(0), others.firstOrNull() ?: parts.first())
    }
}
