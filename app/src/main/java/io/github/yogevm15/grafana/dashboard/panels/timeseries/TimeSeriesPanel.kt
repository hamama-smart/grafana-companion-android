package io.github.yogevm15.grafana.dashboard.panels.timeseries

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.strings
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import java.time.ZoneId
import java.time.ZoneOffset
import org.json.JSONObject

/** Grafana's time series: lines, bars and points over time. */
@Composable
fun TimeSeriesPanel(props: PanelProps, modifier: Modifier = Modifier) {
    val zone = remember(props.panel.options, props.zone) { zoneOf(props.panel.options, props.zone) }
    SeriesPanel(props, modifier, { overTime(props, zone) }) { timeSource(props.frames) }
}

internal fun overTime(props: PanelProps, zone: ZoneId = props.zone) = props.window.let {
    Horizontal(it.from.toDouble(), maxOf(it.to, it.from + 1).toDouble(), zone)
}

/** A panel may have time zones of its own. There's room for one axis, so the first one counts. */
private fun zoneOf(options: JSONObject, default: ZoneId): ZoneId = when (val name = options.arr("timezone")?.strings()?.firstOrNull()) {
    null, "", "browser" -> default
    "utc" -> ZoneOffset.UTC
    else -> runCatching { ZoneId.of(name) }.getOrDefault(default)
}
