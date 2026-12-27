package io.github.yogevm15.grafana.dashboard.panels.matrix

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.panels.PanelProps

/** A box for every sample, in the color of its value. */
@Composable
fun StatusHistoryPanel(props: PanelProps, modifier: Modifier = Modifier) {
    val options = props.panel.options
    val timeline = rememberPrepared(props.frames.sumOf { it.rows * it.fields.size }, props.frames, options, props.isDark) {
        samples(props.frames, props.isDark, (options.opt("colWidth").asDouble() ?: 0.9).coerceIn(0.05, 1.0))
    }
    if (timeline != null) TimelineChart(timeline, props, isSamples = true, modifier = modifier)
}
