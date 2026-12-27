package io.github.yogevm15.grafana.dashboard.panels.category

import android.content.res.Resources
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.dashboard.chart.ChartLegend
import io.github.yogevm15.grafana.dashboard.chart.LegendItem
import io.github.yogevm15.grafana.dashboard.chart.LegendOptions
import io.github.yogevm15.grafana.dashboard.field.DisplayField
import io.github.yogevm15.grafana.dashboard.field.calcName
import io.github.yogevm15.grafana.dashboard.field.formatNumber
import io.github.yogevm15.grafana.dashboard.field.namedColor
import io.github.yogevm15.grafana.dashboard.field.reduce
import io.github.yogevm15.grafana.dashboard.field.thresholdColors
import io.github.yogevm15.grafana.dashboard.model.MappingResult
import io.github.yogevm15.grafana.dashboard.model.ValueMapping
import kotlin.math.max
import kotlin.math.min

/** A chart with its legend, below it or beside it when the dashboard says so and it's wide enough. */
@Composable
internal fun ChartFrame(
    items: List<LegendItem>, options: LegendOptions, onIsolate: (String) -> Unit, onToggle: (String) -> Unit, modifier: Modifier, isExpanded: Boolean,
    chart: @Composable (Modifier) -> Unit,
) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val room = maxHeight
        val width = maxWidth
        val isShown = options.isShown && items.isNotEmpty() && room >= 120.dp
        if (isShown && options.isRight && width >= 480.dp) {
            Row {
                chart(Modifier.weight(1f).fillMaxHeight())
                ChartLegend(items, options, onIsolate, onToggle, Modifier.padding(start = 12.dp).widthIn(max = width * 0.35f), maxHeight = room, isExpanded = isExpanded)
            }
        } else Column {
            chart(Modifier.weight(1f).fillMaxWidth())
            if (isShown) {
                val share: Dp = room * if (options.isTable || isExpanded) 0.4f else 0.32f
                ChartLegend(items, options, onIsolate, onToggle, Modifier.padding(top = 6.dp), maxHeight = share.coerceAtMost(if (isExpanded) 260.dp else 104.dp), isExpanded = isExpanded)
            }
        }
    }
}

@Composable
internal fun labelStyles(): LabelStyles {
    val scheme = MaterialTheme.colorScheme
    val type = MaterialTheme.typography.labelSmall
    return remember(scheme, type) {
        val style = type.copy(fontFeatureSettings = "tnum", letterSpacing = 0.sp, textDirection = TextDirection.Content, fontWeight = FontWeight.Medium)
        LabelStyles(style.copy(color = scheme.onSurfaceVariant), style.copy(color = scheme.onSurface))
    }
}

internal fun seriesItems(series: List<DisplayField>, hidden: Set<String>, calcs: List<String>, fallback: Color): List<LegendItem> =
    series.filter { !it.isHidden("legend") }.map { f ->
        val results = calcs.map { calcName(it) to f.display(reduce(f.field, it)) }
        LegendItem(f.name, f.color.orElse(fallback), results.map { (calc, value) -> calc to value.full }, f.name in hidden, results.map { it.second.numeric }, f.title)
    }

/** Series with what they add up to; and when colors come from the values, what these mean. */
internal fun legendItems(series: List<DisplayField>, hidden: Set<String>, calcs: List<String>, isDark: Boolean, fallback: Color): List<LegendItem> {
    val byThreshold = series.filter { it.config.color?.mode == "thresholds" }
    val thresholds = byThreshold.distinctBy { it.config.thresholds?.steps }.flatMap { f -> thresholdMeanings(f, isDark) }.distinctBy { it.name }
    val mapped = if (series.size > 6) emptyList() else series.flatMap { f -> f.config.mappings.flatMap(::meanings) }
        .mapNotNull { (text, color) -> LegendItem(text, namedColor(color, isDark).takeIf { it != Color.Unspecified } ?: return@mapNotNull null) }.distinctBy { it.name }
    val own = seriesItems(series, hidden, calcs, fallback)
    // Where thresholds choose the colors, those of the series say nothing, nor does that of a single one with mappings.
    val isTold = thresholds.isNotEmpty() && byThreshold.size == series.size || mapped.isNotEmpty() && own.size == 1
    return if (isTold && calcs.isEmpty()) thresholds + mapped else own + mapped
}

/** "< 10", "10+", "20+". */
private fun thresholdMeanings(field: DisplayField, isDark: Boolean): List<LegendItem> {
    val steps = thresholdColors(field.config, isDark, null, null)
    if (steps.size < 2) return emptyList()
    val isPercentage = field.config.thresholds?.isPercentage == true
    fun text(v: Double) = formatNumber(v, if (isPercentage) "percent" else field.config.unit, if (isPercentage) null else field.config.decimals).full
    return steps.mapIndexed { i, (from, color) -> LegendItem(if (i == 0) "< ${text(steps[1].first)}" else "${text(from)}+", color) }
}

private fun meanings(mapping: ValueMapping): List<Pair<String, String?>> {
    fun one(what: String, result: MappingResult) = if (result.color == null) null else (result.text ?: what) to result.color
    return when (mapping) {
        is ValueMapping.Values -> mapping.results.entries.sortedBy { it.value.index }.mapNotNull { one(it.key, it.value) }
        is ValueMapping.Range -> listOfNotNull(one(listOfNotNull(mapping.from, mapping.to).joinToString(" – ") { formatNumber(it).full }, mapping.result))
        is ValueMapping.Regex -> listOfNotNull(one(mapping.pattern, mapping.result))
        is ValueMapping.Special -> listOfNotNull(one(mapping.match, mapping.result))
    }
}

/** Lines and numbers for the values. */
internal fun DrawScope.drawValueAxis(axis: ValueAxisMarks, plot: Rect, isVertical: Boolean, grid: Color, hasGrid: Boolean) {
    val gap = 6.dp.toPx()
    var free = Float.NEGATIVE_INFINITY
    axis.scale.ticks.forEachIndexed { i, tick ->
        val f = axis.scale.at(tick)
        val text = axis.labels[i]
        if (isVertical) {
            val y = plot.bottom - plot.height * f
            if (hasGrid) drawLine(grid, Offset(plot.left, y), Offset(plot.right, y), 1.dp.toPx())
            val x = if (axis.isFar) plot.right + gap else plot.left - gap - text.size.width
            drawText(text, axis.color, Offset(x, y - text.size.height / 2f))
        } else {
            val x = plot.left + plot.width * f
            if (hasGrid) drawLine(grid, Offset(x, plot.top), Offset(x, plot.bottom), 1.dp.toPx())
            val at = (x - text.size.width / 2f).coerceIn(0f, max(0f, size.width - text.size.width))
            if (at > free) {
                drawText(text, axis.color, Offset(at, if (axis.isFar) plot.top - gap - text.size.height else plot.bottom + gap))
                free = at + text.size.width + gap
            }
        }
    }
    if (axis.options.hasBorder) {
        if (isVertical) (if (axis.isFar) plot.right else plot.left).let { drawLine(grid, Offset(it, plot.top), Offset(it, plot.bottom), 1.dp.toPx()) }
        else (if (axis.isFar) plot.top else plot.bottom).let { drawLine(grid, Offset(plot.left, it), Offset(plot.right, it), 1.dp.toPx()) }
    }
}

/** The names of the value axes: on a phone they're easier to read, and shorter, above the numbers than turned beside them. */
internal fun DrawScope.drawAxisNames(axes: List<ValueAxisMarks>, isVertical: Boolean, measurer: TextMeasurer, style: TextStyle) {
    for (axis in axes) {
        val text = measurer.label(axis.options.label ?: continue, style, (size.width / axes.size).toInt())
        val y = if (isVertical || axis.isFar) 0f else size.height - text.size.height
        drawText(text, axis.color, Offset(if (isVertical && !axis.isFar) 0f else size.width - text.size.width, y))
    }
}

/** "Name: highest 5 (A), lowest 1 (B)", for those who can't see the bars. */
internal fun Resources.describe(field: DisplayField, name: (Int) -> String): String {
    var low = -1
    var high = -1
    val numbers = field.field.numbers
    for (i in numbers.indices) if (numbers[i].isFinite()) {
        if (low < 0 || numbers[i] < numbers[low]) low = i
        if (high < 0 || numbers[i] > numbers[high]) high = i
    }
    if (high < 0) return field.name
    if (high == low) return "${field.name}: ${field.at(high).full} (${name(high)})"
    return getString(R.string.dash_category_range, field.name, field.at(high).full, name(high), field.at(low).full, name(low))
}

/** A faint sign of where in a scrolled chart this is. */
internal fun DrawScope.drawScrollbar(color: Color, plot: Rect, isVertical: Boolean, scroll: Float, range: Float) {
    if (range <= 0f) return
    val room = if (isVertical) plot.width else plot.height
    val thumb = max(24.dp.toPx(), room * room / (room + range))
    val at = (room - thumb) * min(1f, scroll / range)
    val width = 3.dp.toPx()
    val radius = CornerRadius(width / 2)
    if (isVertical) drawRoundRect(color, Offset(plot.left + at, plot.bottom + 1.dp.toPx()), Size(thumb, width), radius)
    else drawRoundRect(color, Offset(size.width - width, plot.top + at), Size(width, thumb), radius)
}
