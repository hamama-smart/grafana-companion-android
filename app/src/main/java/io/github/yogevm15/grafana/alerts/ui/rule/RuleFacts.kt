package io.github.yogevm15.grafana.alerts.ui.rule

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.alerts.Rule
import io.github.yogevm15.grafana.alerts.RuleDetails
import io.github.yogevm15.grafana.alerts.RuleQuery
import io.github.yogevm15.grafana.alerts.ui.LabelTags
import io.github.yogevm15.grafana.alerts.ui.LocalAlertClock
import io.github.yogevm15.grafana.alerts.ui.Tag
import io.github.yogevm15.grafana.alerts.ui.spanLabel
import io.github.yogevm15.grafana.assistant.ui.markdown.CopyButton
import io.github.yogevm15.grafana.assistant.ui.markdown.Markdown
import io.github.yogevm15.grafana.assistant.ui.markdown.highlight
import io.github.yogevm15.grafana.dashboard.ui.isolated
import io.github.yogevm15.grafana.ui.components.SectionHeader
import io.github.yogevm15.grafana.ui.components.timeAgo

/** Shown elsewhere on the page, or only meant for Grafana. */
private val KNOWN = setOf("summary", "description", "runbook_url")

/** How the rule works, for those who want to know why it went off. */
internal fun LazyListScope.details(env: RuleEnv) {
    val details = env.details ?: RuleDetails()
    item("details", "header") { SectionHeader(stringResource(R.string.alert_rule_details), Modifier.padding(horizontal = 16.dp).padding(top = 8.dp)) }
    if (details.isProvisioned) part("provisioned") { Provisioned() }
    if (details.queries.isNotEmpty()) part("queries") { Queries(details.queries, details.condition, env.copy) }
    part("facts") { Facts(env.rule, details) }
    val others = env.rule.annotations.filterKeys { it !in KNOWN && !it.startsWith("__") }.filterValues { it.isNotBlank() }
    if (others.isNotEmpty()) part("annotations") {
        Group {
            others.toSortedMap().entries.forEachIndexed { i, (name, _) ->
                if (i > 0) Line()
                Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
                    Name(annotationName(name))
                    Markdown(annotationOf(env.rule, name).orEmpty())
                }
            }
        }
    }
}

@Composable
private fun Group(content: @Composable ColumnScope.() -> Unit) = Surface(
    Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainer,
) { Column(Modifier.padding(vertical = 4.dp), content = content) }

@Composable
private fun Line() = HorizontalDivider(Modifier.padding(horizontal = 20.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))

@Composable
private fun Name(text: String, modifier: Modifier = Modifier) = Text(text, modifier, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun Provisioned() = Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainer) {
    Row(Modifier.padding(horizontal = 20.dp, vertical = 14.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
        Icon(Icons.Rounded.Lock, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(stringResource(R.string.alert_rule_provisioned), style = MaterialTheme.typography.bodyMedium)
    }
}

/** The queries in the order they are worked out, the one that decides marked. */
@Composable
private fun Queries(queries: List<RuleQuery>, condition: String?, copy: (String) -> Unit) = Group {
    queries.forEachIndexed { i, query ->
        if (i > 0) Line()
        val isCondition = query.isCondition || query.refId == condition
        Column(Modifier.padding(start = 20.dp, end = 8.dp, top = 6.dp, bottom = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(query.refId, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                Text(
                    query.dataSource?.isolated() ?: stringResource(R.string.alert_rule_expression), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (isCondition) Tag(
                    stringResource(R.string.alert_rule_condition), MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer,
                    if (query.dataSource == null) Modifier.padding(end = 12.dp) else Modifier,
                )
                if (query.dataSource != null) CopyButton(stringResource(R.string.alert_rule_copy_query, query.refId)) { copy(query.text) } else Spacer(Modifier.height(40.dp))
            }
            // Expressions are sentences; queries are code, which breaks where the screen ends rather than hiding there.
            if (query.dataSource == null) Text(query.text.isolated(), Modifier.padding(end = 12.dp), style = MaterialTheme.typography.bodyLarge)
            else Box(Modifier.padding(end = 12.dp)) { Code(query.text) }
        }
    }
}

@Composable
private fun Code(text: String) {
    val colors = MaterialTheme.colorScheme
    val shown = remember(text, colors) { highlight(text, "promql", colors) }
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        SelectionContainer {
            Text(
                shown, if ('\n' in text) Modifier.horizontalScroll(rememberScrollState()) else Modifier, softWrap = '\n' !in text,
                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr),
            )
        }
    }
}

@Composable
private fun Facts(rule: Rule, details: RuleDetails) = Group {
    val clock = LocalAlertClock.current
    val rows = listOfNotNull(
        rule.intervalMs?.takeIf { it > 0 }?.let { stringResource(R.string.alert_rule_every) to spanLabel(it, withSeconds = true) },
        rule.lastEvaluation?.takeIf { it > 0 }?.let { stringResource(R.string.alert_rule_last_check) to timeAgo(it, clock) },
        if (rule.isRecording) null else stringResource(R.string.alert_rule_pending_period) to
            if (rule.pendingMs > 0) spanLabel(rule.pendingMs, withSeconds = true) else stringResource(R.string.alert_rule_at_once),
        details.keepFiringMs.takeIf { it > 0 }?.let { stringResource(R.string.alert_rule_keep_firing) to spanLabel(it, withSeconds = true) },
        details.noDataState?.let { stringResource(R.string.alert_rule_without_data) to behavior(it) },
        details.errorState?.let { stringResource(R.string.alert_rule_on_error) to behavior(it) },
        details.contactPoint?.takeIf { it.isNotBlank() }?.let { stringResource(R.string.alert_rule_contact) to it.isolated() },
        details.updatedAt?.takeIf { it > 0 }?.let { stringResource(R.string.alert_rule_updated) to timeAgo(it, clock) },
        details.updatedBy?.takeIf { it.isNotBlank() }?.let { stringResource(R.string.alert_rule_updated_by) to it.isolated() },
        stringResource(R.string.alert_rule_source) to rule.source.name.isolated(),
    )
    rows.forEachIndexed { i, (name, value) ->
        if (i > 0) Line()
        Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.padding(horizontal = 20.dp, vertical = 12.dp), Arrangement.spacedBy(16.dp)) {
            Name(name, Modifier.weight(1f))
            Text(value, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        }
    }
    val labels = rule.labels.filterKeys { !it.startsWith("__") }
    if (labels.isNotEmpty()) {
        Line()
        Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp), Arrangement.spacedBy(8.dp)) {
            Name(stringResource(R.string.alert_rule_labels))
            LabelTags(labels.toSortedMap())
        }
    }
}

/** What a rule does when it has nothing to go by. */
@Composable
private fun behavior(state: String): String = when (state.lowercase().replace(" ", "")) {
    "alerting" -> stringResource(R.string.alert_rule_does_alert)
    "nodata" -> stringResource(R.string.alert_rule_does_no_data)
    "error" -> stringResource(R.string.alert_rule_does_error)
    "ok", "normal" -> stringResource(R.string.alert_rule_does_normal)
    "keeplast", "keep_state", "keeplaststate" -> stringResource(R.string.alert_rule_does_keep)
    else -> state
}
