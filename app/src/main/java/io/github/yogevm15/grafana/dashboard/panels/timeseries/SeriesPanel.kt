package io.github.yogevm15.grafana.dashboard.panels.timeseries

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.dashboard.chart.ChartWithLegend
import io.github.yogevm15.grafana.dashboard.chart.LegendItem
import io.github.yogevm15.grafana.dashboard.chart.LegendOptions
import io.github.yogevm15.grafana.dashboard.chart.isolate
import io.github.yogevm15.grafana.dashboard.chart.toggle
import io.github.yogevm15.grafana.dashboard.field.calcName
import io.github.yogevm15.grafana.dashboard.field.reduce
import io.github.yogevm15.grafana.dashboard.panels.PanelProps

/** Above this many points, work moves to the background. */
private const val HEAVY = 15_000

/** Series before one is hidden or stacked, what the legend says about them, and where they are drawn. */
private class Prepared(val source: ChartSource, val legend: List<LegendItem>, val summary: List<List<String>>)

/** The chart all panels here share, with its legend: lines, bars and points of what [read] finds, over [horizontal]. */
@Composable
internal fun SeriesPanel(props: PanelProps, modifier: Modifier, horizontal: (ChartSource) -> Horizontal, read: () -> ChartSource) {
    val options = props.panel.options
    val legendOptions = remember(options) { LegendOptions.of(options) }
    val isHeavy = remember(props.frames) { props.frames.sumOf { it.rows.toLong() * it.fields.size } > HEAVY }
    val prepared = rememberPrepared(isHeavy, props.frames, options) {
        read().let { Prepared(it, if (legendOptions.isShown) legendOf(it, legendOptions) else emptyList(), summaryOf(it)) }
    } ?: return Box(modifier)
    val source = prepared.source
    if (source.problem != null) return Problem(source.problem, modifier)
    if (source.series.isEmpty()) return Box(modifier)

    var picked by rememberSaveable { mutableStateOf<List<String>?>(null) }
    // Asked again when the legend is touched: it may hide or show several in a row.
    fun hiddenNow() = picked?.toSet() ?: source.initiallyHidden
    val hidden = remember(picked, source) { hiddenNow() }
    val chart = rememberPrepared(isHeavy, source, hidden) { place(source, hidden) } ?: return Box(modifier)
    val range = remember(source, props.window, props.zone) { horizontal(source) }

    val description = describe(source.series.size, prepared.summary)

    ChartWithLegend(
        remember(prepared, hidden) {
            if (hidden.isEmpty()) prepared.legend else prepared.legend.map {
                if (it.name in hidden) LegendItem(it.name, it.color, it.values, true, it.numbers, it.title, it.isDashed) else it
            }
        },
        legendOptions,
        { name -> picked = isolate(name, prepared.legend.map { it.name }, hiddenNow()).toList() },
        { name -> picked = toggle(name, hiddenNow()).toList() },
        props.isExpanded, modifier,
    ) { Plot(props, source, chart, range, isHeavy, description, it) }
}

private fun legendOf(source: ChartSource, options: LegendOptions): List<LegendItem> = source.series.filter { !it.style.hidesLegend }.map { s ->
    val results = options.calcs.map { calc -> calcName(calc) to s.field.display(reduce(s.field.field, calc)) }
    LegendItem(
        s.name, s.color, results.map { (name, value) -> name to value.full }, numbers = results.map { it.second.numeric }, title = s.title,
        isDashed = s.style.dashes.isNotEmpty() && s.style.drawStyle == DrawStyle.LINE,
    )
}

/** Why there's nothing to see, in the middle of the panel. */
@Composable
private fun Problem(problem: ChartProblem, modifier: Modifier) = Message(
    when (problem) {
        ChartProblem.NoTime -> stringResource(R.string.dash_timeseries_no_time)
        ChartProblem.NoNumbers -> stringResource(R.string.dash_timeseries_no_numbers)
        ChartProblem.SeveralFrames -> stringResource(R.string.dash_timeseries_one_table)
        is ChartProblem.Unsorted -> stringResource(R.string.dash_timeseries_unsorted, problem.field)
    },
    modifier,
)

@Composable
internal fun Message(text: String, modifier: Modifier, action: String? = null, onAction: () -> Unit = {}) {
    Box(modifier.fillMaxSize().padding(8.dp), Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
            if (action != null) FilledTonalButton(onAction) { Text(action) }
        }
    }
}

/** The name, last, lowest and highest value of the first few series. */
private fun summaryOf(source: ChartSource): List<List<String>> = source.series.take(4).map { s ->
    listOf(s.title) + listOf("lastNotNull", "min", "max").map { s.field.display(reduce(s.field.field, it)).full }
}

/** The chart in words, for those who can't see it. */
@Composable
private fun describe(count: Int, summary: List<List<String>>): String {
    val items = summary.map { stringResource(R.string.dash_timeseries_summary_item, *it.toTypedArray()) }
    return stringResource(
        R.string.dash_timeseries_summary, pluralStringResource(R.plurals.dash_timeseries_series, count, count), items.joinToString(" "),
    )
}
