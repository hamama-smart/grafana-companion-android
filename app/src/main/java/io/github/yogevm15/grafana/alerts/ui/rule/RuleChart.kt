package io.github.yogevm15.grafana.alerts.ui.rule

import android.util.Log
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.QueryStats
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.alerts.AlertActions
import io.github.yogevm15.grafana.alerts.RuleState
import io.github.yogevm15.grafana.alerts.ui.lookOf
import io.github.yogevm15.grafana.alerts.ui.spanLabel
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.field.FieldEnv
import io.github.yogevm15.grafana.dashboard.field.processFields
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.field.ResolvedLink
import io.github.yogevm15.grafana.dashboard.model.FieldConfigSource
import io.github.yogevm15.grafana.dashboard.model.Panel
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import io.github.yogevm15.grafana.dashboard.panels.PANEL_TYPES
import io.github.yogevm15.grafana.dashboard.panels.PanelHost
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import io.github.yogevm15.grafana.dashboard.query.Annotation
import io.github.yogevm15.grafana.dashboard.query.TimeWindow
import io.github.yogevm15.grafana.dashboard.ui.LocalFieldWork
import io.github.yogevm15.grafana.dashboard.ui.PanelSkeleton
import io.github.yogevm15.grafana.dashboard.ui.problemTitle
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.ZoneId

/** Data that is ready to be drawn, and what it was made from. */
private class Drawn(val source: List<Frame>, val isDark: Boolean, val panel: Panel, val frames: List<DisplayFrame>, val window: TimeWindow)

private sealed interface ChartPart {
    data object Loading : ChartPart
    data object Ready : ChartPart
    data class Quiet(val text: String) : ChartPart
}

/** What the rule looks at, with its limit and the times it wasn't fine. */
@Composable
internal fun RuleChart(env: RuleEnv, height: Dp) {
    val details = env.details
    val state = details?.chartState
    val panel = remember(details?.chart, state?.frames) { details?.chart?.let { withLimitInSight(it, state?.frames.orEmpty()) } }
    val zone = ZoneId.systemDefault()
    val work = LocalFieldWork.current
    var drawn by remember(env.rule.id) { mutableStateOf<Drawn?>(null) }
    val frames = state?.frames
    LaunchedEffect(panel, frames, env.isDark) {
        if (panel == null || frames == null || drawn?.let { it.source === frames && it.isDark == env.isDark } == true) return@LaunchedEffect
        val window = state.window
        val ready = withContext(work) {
            try {
                processFields(frames, panel.fieldConfig, FieldEnv(env.isDark, zone, from = window.from, to = window.to, panelType = panel.type))
            } catch (e: RuntimeException) {
                // Data comes from outside, and the rest of the page doesn't depend on it.
                Log.w("Alerts", "Can't draw a rule", e)
                emptyList()
            }
        }
        drawn = Drawn(frames, env.isDark, panel, ready, window)
    }
    val type = panel?.let { PANEL_TYPES[it.type] }
    val problem = state?.problem
    val shown = drawn
    val hasData = shown?.frames.orEmpty().any { f -> f.rows > 0 }
    val part = when {
        shown != null && hasData && type != null -> ChartPart.Ready
        details == null && env.isLoading || panel != null && problem == null && (frames == null || shown == null) -> ChartPart.Loading
        panel != null && problem != null -> ChartPart.Quiet(problemTitle(problem))
        panel != null && type != null -> ChartPart.Quiet(stringResource(R.string.alert_rule_chart_empty))
        else -> ChartPart.Quiet(stringResource(R.string.alert_rule_chart_none))
    }
    val marks = marks(env, shown?.window)
    val host = remember(env.actions, env.rest) { ChartHost(env.actions, env.rest) }
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        AnimatedContent(part, label = "chart") { now ->
            when (now) {
                ChartPart.Loading -> PanelSkeleton("timeseries", Modifier.fillMaxWidth().height(height + 44.dp).padding(20.dp))
                is ChartPart.Quiet -> Row(
                    Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 18.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.QueryStats, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(now.text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                ChartPart.Ready -> if (shown != null && type != null) Column {
                    ChartTitle(shown)
                    val series = shown.frames.sumOf { f -> f.fields.count { it.field.type == FieldType.NUMBER } }
                    val props = remember(shown, marks, host) {
                        PanelProps("rule", shown.panel, shown.frames, shown.window, zone, env.isDark, annotations = marks, host = host)
                    }
                    Box(Modifier.fillMaxWidth().height(height + if (series in 2..MOST_NAMED) 40.dp else 0.dp).padding(start = 12.dp, end = 12.dp, bottom = 12.dp)) {
                        type.view(props, Modifier.fillMaxSize())
                    }
                }
            }
        }
    }
}

@Composable
private fun ChartTitle(shown: Drawn) {
    val limits = remember(shown) { shown.panel.limits() }
    val unit = shown.panel.fieldConfig.defaults.unit
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Text(
            stringResource(R.string.alert_rule_last, spanLabel(shown.window.span)), Modifier.weight(1f).semantics { heading() },
            style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        if (limits.isNotEmpty()) Text(
            stringResource(R.string.alert_rule_limit, limits.joinToString(" – ") { numberText(it, unit) }), textAlign = TextAlign.End,
            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
        )
    }
}

/** The times when something was wrong, as periods on the chart. */
@Composable
private fun marks(env: RuleEnv, window: TimeWindow?): List<Annotation> {
    val history = env.details?.history
    if (window == null || window.span <= 0) return emptyList()
    val names = RuleState.entries.associateWith { stringResource(lookOf(it).label) }
    val context = LocalContext.current
    val rule = env.rule
    return remember(window, history, rule.state, rule.instances, names) {
        stretches(rule, history.orEmpty(), window.from, window.to).filter { it.state != RuleState.NORMAL && it.state != RuleState.PAUSED }.map { s ->
            Annotation(
                s.from, s.to, title = names[s.state], text = "${clockTime(context, s.from)} – ${clockTime(context, s.to)}", tags = emptyList(),
                color = when (s.state) {
                    RuleState.FIRING, RuleState.ERROR -> "red"
                    RuleState.PENDING -> "yellow"
                    RuleState.RECOVERING -> "blue"
                    else -> "#808080"
                }, source = "states",
            )
        }
    }
}

/** Above this many, a legend would only push the chart away. */
private const val MOST_NAMED = 4

private fun Panel.limits(): List<Double> = fieldConfig.defaults.thresholds?.steps.orEmpty().map { it.value }.filter { it.isFinite() }.distinct().take(2)

/** The limit is the point of this chart, so it's drawn and never out of sight. */
private fun withLimitInSight(panel: Panel, frames: List<Frame>): Panel {
    val defaults = panel.fieldConfig.defaults
    val custom = JSONObject(defaults.custom.toString())
    val limits = panel.limits()
    if (limits.isNotEmpty()) {
        if (custom.obj("thresholdsStyle")?.text("mode").let { it == null || it == "off" }) custom.put("thresholdsStyle", JSONObject().put("mode", "dashed"))
        // A little more than the limit, or the line would lie on the frame.
        if (!custom.has("axisSoftMax")) custom.put("axisSoftMax", limits.max().let { if (it > 0) it * 1.1 else it * 0.9 })
        if (!custom.has("axisSoftMin") && limits.min() < 0) custom.put("axisSoftMin", limits.min() * 1.1)
    }
    val options = JSONObject(panel.options.toString())
    val series = frames.sumOf { f -> f.fields.count { it.type == FieldType.NUMBER } }
    options.put("legend", JSONObject().put("showLegend", series in 2..MOST_NAMED).put("displayMode", "list").put("placement", "bottom"))
    return Panel(
        panel.key, panel.id, panel.type, panel.title, options = options,
        fieldConfig = FieldConfigSource(defaults.copy(custom = custom), panel.fieldConfig.overrides), dataSource = panel.dataSource, queries = panel.queries,
    )
}

private class ChartHost(private val actions: AlertActions, override val rest: GrafanaRest?) : PanelHost {
    override fun openLinks(title: String, links: List<ResolvedLink>) = links.firstOrNull()?.let { actions.onOpenUrl(it.url) } ?: Unit
    override fun openUrl(url: String) = actions.onOpenUrl(url)
    override fun openDashboard(uid: String, title: String?) = actions.onOpenDashboard(uid, null)
    override fun zoom(from: Long, to: Long) = Unit
}
