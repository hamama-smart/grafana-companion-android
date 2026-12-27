package io.github.yogevm15.grafana.dashboard.panels.content

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.HourglassTop
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.dashboard.field.namedColor
import io.github.yogevm15.grafana.dashboard.model.parseThresholds
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import io.github.yogevm15.grafana.ui.components.RowIcon
import io.github.yogevm15.grafana.ui.components.joinDetails
import io.github.yogevm15.grafana.ui.components.rowColors
import io.github.yogevm15.grafana.ui.components.rowShapes
import io.github.yogevm15.grafana.ui.components.timeAgo
import kotlinx.coroutines.awaitCancellation
import okhttp3.HttpUrl.Companion.toHttpUrl

/** The alert rules in the states the panel asks for: a list, a list by labels, or just how many. */
@Composable
fun AlertListPanel(props: PanelProps, modifier: Modifier = Modifier) {
    val options = remember(
        props.panel.options, props.interpolator,
    ) { AlertListOptions(props.panel.options) { props.interpolator.replace(it) } }
    val loader = rememberLoader(props, props.moment()) { listOf(loadRules(props.host.rest ?: awaitCancellation(), options)) }
    val state by loader.state
    val rules = remember(state.value, options) { state.value?.let { filterRules(it.single(), options, props.dashboardUid()) } }
    if (options.isStat && rules != null) {
        if (state.problem == null) AlertCount(rules.size, props, modifier) else Column(modifier) {
            StaleNote(loader.retry)
            AlertCount(rules.size, props, Modifier.weight(1f, fill = false))
        }
        return
    }
    val open = { rule: AlertRule -> props.host.openUrl(rule.path()) }
    // Nothing to list is told by an empty list, so what was loaded is wrapped once more.
    val shown = remember(rules, options) {
        when {
            rules == null -> null
            options.groupBy.isEmpty() -> listOf(AlertSection(emptyMap(), rules.take(options.maxItems), emptyList()))
            else -> groupInstances(rules, options.groupBy).map { (labels, instances) -> AlertSection(labels, emptyList(), instances) }
        }?.filter { it.rules.isNotEmpty() || it.instances.isNotEmpty() }
    }
    val sections = remember(shown, state.problem) { Loader(mutableStateOf(Loadable(shown, state.problem)), loader.retry) }
    ListPanel(
        sections, Icons.Rounded.CheckCircle,
        stringResource(if (AlertState.NORMAL in options.states) R.string.dash_content_alerts_none else R.string.home_no_alerts), modifier,
    ) { all ->
        all.forEach { section ->
            if (options.groupBy.isNotEmpty()) item(contentType = "heading") { SectionLabels(section.labels) }
            itemsIndexed(
                section.rules, contentType = { _, _ -> "rule" },
            ) { i, rule -> RuleRow(rule, options.showInstances, i, section.rules.size) { open(rule) } }
            itemsIndexed(
                section.instances, contentType = { _, _ -> "instance" },
            ) { i, (rule, instance) -> InstanceRow(rule, instance, options.groupBy, i, section.instances.size) { open(rule) } }
        }
    }
}

private class AlertSection(val labels: Map<String, String>, val rules: List<AlertRule>, val instances: List<Pair<AlertRule, AlertInstance>>)

private suspend fun loadRules(rest: GrafanaRest, options: AlertListOptions): List<AlertRule> {
    val source = options.dataSource?.let { name ->
        val path = "https://x/".toHttpUrl().newBuilder().addPathSegments("api/datasources/name").addPathSegment(name).build().encodedPath.drop(1)
        rest.getObject(path).text("uid")
    } ?: "grafana"
    return parseRules(rest.getObject("api/prometheus/$source/api/v1/rules"))
}

private fun AlertRule.path() = if (uid != null) "/alerting/grafana/$uid/view" else withQuery(
    "/alerting/list", listOf("search" to "rule:\"$name\""),
)

private class StateLook(val icon: ImageVector, val container: Color, val content: Color, val label: Int)

@Composable
private fun look(state: AlertState): StateLook {
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.red < 0.5f
    val amber = if (isDark) Color(0xFF5A3F00) to Color(0xFFFFDEA6) else Color(0xFFFFE1A8) to Color(0xFF5B4000)
    return when (state) {
        AlertState.FIRING -> StateLook(
            Icons.Rounded.NotificationsActive, colors.errorContainer, colors.onErrorContainer, R.string.dash_content_state_firing,
        )
        AlertState.ERROR -> StateLook(
            Icons.Rounded.ErrorOutline, colors.errorContainer, colors.onErrorContainer, R.string.dash_content_state_error,
        )
        AlertState.PENDING -> StateLook(Icons.Rounded.HourglassTop, amber.first, amber.second, R.string.dash_content_state_pending)
        AlertState.NO_DATA -> StateLook(
            Icons.AutoMirrored.Rounded.HelpOutline, colors.surfaceContainerHighest, colors.onSurfaceVariant,
            R.string.dash_content_state_no_data,
        )
        AlertState.RECOVERING -> StateLook(
            Icons.Rounded.Restore, colors.secondaryContainer, colors.onSecondaryContainer, R.string.dash_content_state_recovering,
        )
        AlertState.NORMAL -> StateLook(
            Icons.Rounded.CheckCircle, colors.tertiaryContainer, colors.onTertiaryContainer, R.string.dash_content_state_normal,
        )
    }
}

private const val MAX_INSTANCES = 5

@Composable
private fun RuleRow(rule: AlertRule, showInstances: Boolean, index: Int, count: Int, onOpen: () -> Unit) {
    val state = rule.shownState
    val look = look(state)
    val instances = rule.instances
    // A single one without labels of its own has nothing to add.
    val listsInstances = showInstances && (instances.size > 1 || instances.any { ownLabels(it, rule).isNotEmpty() })
    SegmentedListItem(
        onClick = onOpen, shapes = rowShapes(index, count), colors = rowColors(), modifier = Modifier.heightIn(min = 72.dp),
        verticalAlignment = if (listsInstances) Alignment.Top else Alignment.CenterVertically,
        leadingContent = { RowIcon(look.icon, container = look.container, content = look.content) },
        supportingContent = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    joinDetails(
                        stringResource(look.label), rule.since?.let { timeAgo(it) },
                        if (instances.size > 1) pluralStringResource(
                            R.plurals.alert_instances, instances.size, instances.size,
                        ) else null, rule.folder,
                    ),
                    maxLines = if (LocalDensity.current.fontScale >= 1.3f) 2 else 1, overflow = TextOverflow.Ellipsis,
                )
                if (listsInstances) {
                    instances.take(MAX_INSTANCES).forEach { InstanceLine(it, rule) }
                    if (instances.size > MAX_INSTANCES) Text(
                        "+${instances.size - MAX_INSTANCES}", style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        },
        trailingContent = rule.severity?.let { { Severity(it, state) } },
    ) { Text(rule.name, maxLines = 2, overflow = TextOverflow.Ellipsis) }
}

@Composable
private fun Severity(severity: String, state: AlertState) {
    // Nothing is critical about a rule that is fine.
    val look = when (if (state == AlertState.NORMAL) "" else severity.lowercase()) {
        "critical", "page", "emergency", "p1" -> look(AlertState.FIRING)
        "warning", "high", "major", "error", "p2" -> look(AlertState.PENDING)
        else -> look(AlertState.NO_DATA)
    }
    SmallTag(severity, Modifier.widthIn(max = 96.dp), look.container, look.content)
}

@Composable
private fun InstanceLine(instance: AlertInstance, rule: AlertRule) {
    val look = look(instance.state)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(8.dp).background(
            if (instance.state == AlertState.NO_DATA) MaterialTheme.colorScheme.outline else look.content, CircleShape,
        ))
        Text(
            labelLine(ownLabels(instance, rule)).ifEmpty { stringResource(look.label) }, Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun ownLabels(
    instance: AlertInstance, rule: AlertRule,
) = instance.ownLabels.filter { (name, value) -> name != "severity" && rule.labels[name] != value }

private fun labelLine(labels: Map<String, String>) =
    labels.entries.filter { it.key != "severity" }.sortedBy { it.key }.joinToString("  ") { "\u2068${it.key}=${it.value}\u2069" }

@Composable
private fun InstanceRow(rule: AlertRule, instance: AlertInstance, groupBy: List<String>, index: Int, count: Int, onOpen: () -> Unit) {
    val look = look(instance.state)
    val labels = labelLine(instance.ownLabels - groupBy.toSet())
    SegmentedListItem(
        onClick = onOpen, shapes = rowShapes(index, count), colors = rowColors(), verticalAlignment = Alignment.CenterVertically,
        leadingContent = { RowIcon(look.icon, container = look.container, content = look.content) },
        supportingContent = {
            Column {
                Text(
                    joinDetails(stringResource(look.label), instance.since?.let { timeAgo(it) }), maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (labels.isNotEmpty()) Text(
                    labels, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
        },
        trailingContent = instance.labels["severity"]?.takeIf { "severity" !in groupBy }?.let { { Severity(it, instance.state) } },
    ) { Text(rule.name, maxLines = 2, overflow = TextOverflow.Ellipsis) }
}

@Composable
private fun SectionLabels(labels: Map<String, String>) {
    if (labels.isEmpty()) ListHeading(stringResource(R.string.dash_content_alerts_ungrouped))
    else FlowRow(Modifier.padding(start = 4.dp, top = 10.dp, bottom = 6.dp), Arrangement.spacedBy(6.dp), Arrangement.spacedBy(6.dp)) {
        labels.forEach { (name, value) -> SmallTag(
            "$name=$value", container = MaterialTheme.colorScheme.secondaryContainer,
            content = MaterialTheme.colorScheme.onSecondaryContainer,
        ) }
    }
}

@Composable
private fun AlertCount(count: Int, props: PanelProps, modifier: Modifier) {
    val options = props.panel.options
    val mode = options.text("statColorMode") ?: "none"
    val step = parseThresholds(options.obj("statThresholds"))?.steps?.lastOrNull { count >= it.value }?.color
    val color = if (mode == "none") Color.Unspecified else namedColor(step ?: if (count >= 80) "red" else "green", props.isDark)
    val isFilled = mode.startsWith("background") && color != Color.Unspecified
    val ground = if (isFilled) color else MaterialTheme.colorScheme.surfaceContainerLow
    val plain = MaterialTheme.colorScheme.onSurface
    val content = if (isFilled) textOn(ground, plain) else if (color == Color.Unspecified) plain else readable(color, ground, plain)
    Column(
        modifier.fillMaxWidth().then(if (isFilled) Modifier.background(ground) else Modifier)
            .clickable(role = Role.Button) { props.host.openUrl("/alerting/list") }
            .padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 16.dp),
        Arrangement.Center, Alignment.CenterHorizontally,
    ) {
        Text(
            "$count", style = MaterialTheme.typography.displayMedium.copy(fontFeatureSettings = "tnum"), fontWeight = FontWeight.SemiBold,
            color = content, maxLines = 1,
        )
        Text(
            pluralStringResource(R.plurals.dash_content_alert_rules, count), style = MaterialTheme.typography.bodyMedium,
            color = if (isFilled) content else MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
        )
    }
}
