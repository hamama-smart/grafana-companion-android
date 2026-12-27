package io.github.yogevm15.grafana.dashboard.panels.live

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import java.time.Instant
import java.time.ZoneId

/** For those who build dashboards: what arrives at a panel, or the moment another chart is touched at. */
@Composable
fun DebugPanel(props: PanelProps, modifier: Modifier = Modifier) {
    if (props.panel.options.text("mode") == "cursor") {
        val at = props.cursor.time ?: return Words(stringResource(R.string.dash_live_no_cursor), modifier)
        return Code("time: ${time(at, props.zone)}\nms: $at\npanel: ${props.cursor.source}", "text", props.isExpanded, modifier)
    }
    if (props.frames.isEmpty()) return Words(stringResource(R.string.dash_live_nothing), modifier)
    Code(remember(props.frames, props.window, props.zone) { describe(props) }, "text", props.isExpanded, modifier)
}

private const val MOST_FRAMES = 50
private const val MOST_FIELDS = 100

internal fun describe(props: PanelProps): String = buildString {
    append("from: ").append(time(props.window.from, props.zone)).append("\nto: ").append(time(props.window.to, props.zone)).append('\n')
    props.frames.take(MOST_FRAMES).forEachIndexed { i, it -> frame(i, it) }
    if (props.frames.size > MOST_FRAMES) append("\n# +").append(props.frames.size - MOST_FRAMES).append('\n')
}

private fun time(at: Long, zone: ZoneId) = Instant.ofEpochMilli(at).atZone(zone).toLocalDateTime().toString()

private fun StringBuilder.frame(index: Int, shown: DisplayFrame) {
    val frame = shown.frame
    append("\nframe ").append(index).append(": ").append(frame.name ?: frame.refId ?: "-").append('\n')
    fun line(name: String, value: Any?) {
        if (value != null && value != "") append("  ").append(name).append(": ").append(value).append('\n')
    }
    line("query", frame.refId)
    line("type", frame.meta.type)
    line("source", frame.meta.dataSourceType)
    line("rows", frame.rows)
    shown.fields.take(MOST_FIELDS).forEach { f ->
        append("  - ").append(f.name).append(" (").append(f.type.name.lowercase()).append(")\n")
        val labels = f.field.labels.entries.joinToString(", ") { "${it.key}=${it.value}" }
        if (labels.isNotEmpty()) append("      labels: ").append(labels).append('\n')
        if (f.field.size > 0) append("      last: ").append(f.at(f.field.size - 1).full.take(200)).append('\n')
    }
    if (shown.fields.size > MOST_FIELDS) append("  # +").append(shown.fields.size - MOST_FIELDS).append('\n')
}
