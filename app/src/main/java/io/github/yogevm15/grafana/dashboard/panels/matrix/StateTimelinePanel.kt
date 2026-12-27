package io.github.yogevm15.grafana.dashboard.panels.matrix

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import io.github.yogevm15.grafana.dashboard.panels.PanelProps

/** Bars that change their color whenever a value changes. */
@Composable
fun StateTimelinePanel(props: PanelProps, modifier: Modifier = Modifier) {
    val options = props.panel.options
    val timeline = rememberPrepared(props.frames.sumOf { it.rows * it.fields.size }, props.frames, options, props.window, props.isDark) {
        changes(props.frames, props.window.from, props.window.to, props.isDark, merges = options.optBoolean("mergeValues", true))
    }
    if (timeline != null) TimelineChart(timeline, props, isSamples = false, modifier = modifier)
}
