package io.github.yogevm15.grafana.dashboard.panels.timeseries

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.dashboard.chart.TooltipRow
import io.github.yogevm15.grafana.dashboard.field.ResolvedLink
import io.github.yogevm15.grafana.dashboard.model.text
import kotlin.math.abs
import org.json.JSONObject

/** `options.tooltip` of a panel. */
internal class TooltipOptions(
    val isShown: Boolean, val hasAll: Boolean, /** Null for the order of the series. */ val isDescending: Boolean?, val hidesZeros: Boolean,
) {
    companion object {
        fun of(options: JSONObject): TooltipOptions {
            val tooltip = options.obj("tooltip")
            val mode = tooltip?.text("mode")
            return TooltipOptions(
                mode != "none", mode == "multi",
                when (tooltip?.text("sort")) { "asc" -> false; "desc" -> true; else -> null },
                tooltip?.optBoolean("hideZeros") == true,
            )
        }
    }
}

/** Where the user points at: always the exact place of a point. [y] is where the finger is. */
internal data class Pick(val x: Double, val y: Float)

/** A point under the crosshair. */
internal class Hit(
    val series: PlacedSeries,
    /** In the frame. */
    val row: Int,
    val x: Double, val value: Double,
    /** On the screen, as is [base], the other end of a bar or area. */
    val at: Offset, private val base: Float?,
) {
    val color: Color get() = if (!series.series.isColoredByValue) series.color else series.series.field.at(row).let {
        if (it.isColorByValue && it.color.isSpecified) it.color else series.color
    }

    fun distance(y: Float): Float = if (base != null && y in minOf(at.y, base)..maxOf(at.y, base)) 0f else abs(at.y - y)
}

/** The points of all series at [x], or close enough that they mean the same moment. */
internal fun hitsAt(chart: List<PlacedSeries>, layout: ChartLayout, x: Double): List<Hit> = chart.mapNotNull { s ->
    if (s.style.hidesTooltip) return@mapNotNull null
    val given = s.series.points
    val i = given.nearest(x)
    if (i < 0 || abs(given.x[i] - x) > given.step * 0.75 && given.x[i] != x) return@mapNotNull null
    val k = s.points.nearest(given.x[i])
    val axis = s.series.axis
    val isBar = s.style.drawStyle == DrawStyle.BARS
    Hit(
        s, given.rows[i], given.x[i], given.y[i], Offset(layout.x(given.x[i]), layout.y(axis, s.points.y[k])),
        if (s.base != null) layout.y(axis, s.base[k]) else if (isBar) layout.y(axis, 0.0) else null,
    )
}

/** The x of the point closest to [at] of any series, null when there's none on the screen. */
internal fun snap(chart: List<PlacedSeries>, layout: ChartLayout, at: Double): Double? {
    var best: Double? = null
    for (s in chart) {
        val p = s.series.points
        val i = p.nearest(at.coerceIn(layout.from, layout.to))
        if (i < 0) continue
        for (k in i - 1..i + 1) {
            val x = p.x.getOrNull(k) ?: continue
            if (x >= layout.from && x <= layout.to && (best == null || abs(x - at) < abs(best - at))) best = x
        }
    }
    return best
}

internal class TooltipContent(val rows: List<TooltipRow>, val more: Int, val main: Hit?) {
    fun links(): List<ResolvedLink> = main?.let { it.series.series.field.links(it.row) }.orEmpty()
}

private const val MAX_ROWS = 8

/** What the tooltip says: one series or all of them, as [options] ask for, but never more than a phone can show. */
internal fun tooltipFor(hits: List<Hit>, y: Float, options: TooltipOptions, maxRows: Int = MAX_ROWS): TooltipContent {
    val shown = if (options.hidesZeros) hits.filter { it.value != 0.0 } else hits
    val main = shown.filter { it.series.series.isDrawn }.minByOrNull { it.distance(y) } ?: shown.minByOrNull { it.distance(y) }
    if (main == null) return TooltipContent(emptyList(), 0, null)
    // A series of an earlier time only means something next to the one it's compared with.
    fun isPair(a: Series, b: Series) = a.pair != null && a.pair == b.pair && (a.earlier == null) != (b.earlier == null)
    var list = if (options.hasAll) shown else listOf(main) + shown.filter { isPair(it.series.series, main.series.series) }
    list = when (options.isDescending) {
        true -> list.sortedByDescending { it.value }
        false -> list.sortedBy { it.value }
        null -> list
    }
    if (list.size > maxRows) {
        list = if (options.isDescending != null) {
            // The rows around the finger.
            val first = (list.indexOf(main) - maxRows / 2).coerceIn(0, list.size - maxRows)
            list.subList(first, first + maxRows)
        } else list.sortedBy { it.distance(y) }.take(maxRows).sortedBy { it.at.y }
    }
    return TooltipContent(
        list.map {
            TooltipRow(
                it.series.series.title, it.series.series.field.at(it.row).full, it.color, it === main && list.size > 1,
                it.series.series.earlier != null,
            )
        },
        if (options.hasAll) shown.size - list.size else 0, main,
    )
}
