package io.github.yogevm15.grafana.dashboard.panels.timeseries

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import io.github.yogevm15.grafana.dashboard.field.DisplayField
import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.panels.PanelProps

/** Like a time series, but over the numbers of a field. */
@Composable
fun TrendPanel(props: PanelProps, modifier: Modifier = Modifier) {
    val name = props.panel.options.text("xField")
    SeriesPanel(props, modifier, { source ->
        val lows = source.series.filter { it.points.size > 0 }
        val from = lows.minOfOrNull { it.points.x.first() } ?: 0.0
        val to = lows.maxOfOrNull { it.points.x.last() } ?: 1.0
        // One number alone sits in the middle.
        val pad = if (to > from) 0.0 else 1.0
        Horizontal(from - pad, to + pad, props.zone, trendField(props.frames, name))
    }) { trendSource(props.frames, name) }
}

/** The field for the horizontal axis: the one named in the options, or else the first number. */
private fun trendField(frames: List<DisplayFrame>, name: String?): DisplayField? =
    frames.firstOrNull()?.fields?.firstOrNull { it.type == FieldType.NUMBER && (name == null || it.name == name || it.field.name == name) }

internal fun trendSource(frames: List<DisplayFrame>, name: String?): ChartSource {
    if (frames.isEmpty()) return ChartSource(emptyList())
    if (frames.size > 1) return ChartSource(emptyList(), problem = ChartProblem.SeveralFrames)
    val field = trendField(frames, name) ?: return ChartSource(emptyList(), problem = ChartProblem.NoNumbers)
    val x = positions(field.field)
    val known = x.filter { !it.isNaN() }
    if (known.zipWithNext().any { (a, b) -> b < a }) return ChartSource(emptyList(), problem = ChartProblem.Unsorted(field.title))
    val series = ArrayList<Series>()
    frames[0].fields.filter {
        it !== field && (it.type == FieldType.NUMBER || it.type == FieldType.BOOLEAN)
    }.mapNotNullTo(series) { seriesOf(it, x, null, series.size) }
    return ChartSource(series, problem = if (series.isEmpty()) ChartProblem.NoNumbers else null)
}
