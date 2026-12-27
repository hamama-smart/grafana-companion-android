package io.github.yogevm15.grafana.dashboard.panels.timeseries

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.strings
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import io.github.yogevm15.grafana.dashboard.query.PREVIOUS_PERIOD
import io.github.yogevm15.grafana.ui.components.intervalLabel
import java.time.ZoneId
import java.time.ZoneOffset
import org.json.JSONObject

/** Grafana's time series: lines, bars and points over time. */
@Composable
fun TimeSeriesPanel(props: PanelProps, modifier: Modifier = Modifier) {
    val zones = remember(props.panel.options, props.zone) { zonesOf(props.panel.options, props.zone) }
    val earlier = props.panel.queryOptions.timeCompare?.let { earlierLabel(it) }.orEmpty()
    SeriesPanel(props, modifier, { overTime(props, zones) }) { timeSource(props.frames, earlier) }
}

internal fun overTime(props: PanelProps, zones: List<ZoneId> = listOf(props.zone)) = props.window.let {
    Horizontal(it.from.toDouble(), maxOf(it.to, it.from + 1).toDouble(), zones[0], zones = zones)
}

/** A panel may have time zones of its own, each with a line of labels. */
private fun zonesOf(options: JSONObject, default: ZoneId): List<ZoneId> = options.arr("timezone")?.strings().orEmpty().map { name ->
    when (name) {
        "", "browser" -> default
        "utc" -> ZoneOffset.UTC
        else -> runCatching { ZoneId.of(name) }.getOrDefault(default)
    }
}.distinct().take(3).ifEmpty { listOf(default) }

/** What to call data from [compare] before the panel's time, such as "1 d earlier". */
@Composable
internal fun earlierLabel(compare: String): String =
    if (compare == PREVIOUS_PERIOD) stringResource(R.string.dash_timeseries_previous) else stringResource(
        R.string.dash_shell_time_shift, intervalLabel(compare),
    )
