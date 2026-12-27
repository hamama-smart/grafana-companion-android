package io.github.yogevm15.grafana.alerts.ui.rule

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.alerts.RuleInstance
import io.github.yogevm15.grafana.alerts.RuleState
import io.github.yogevm15.grafana.alerts.ui.LabelTags
import io.github.yogevm15.grafana.alerts.ui.lookOf
import io.github.yogevm15.grafana.alerts.ui.stateSentence
import io.github.yogevm15.grafana.assistant.ui.SearchField
import io.github.yogevm15.grafana.assistant.ui.markdown.CopyButton
import io.github.yogevm15.grafana.assistant.ui.markdown.Markdown
import io.github.yogevm15.grafana.dashboard.ui.isolated
import io.github.yogevm15.grafana.ui.components.RowIcon
import io.github.yogevm15.grafana.ui.components.SectionHeader
import io.github.yogevm15.grafana.ui.components.joinDetails
import io.github.yogevm15.grafana.ui.components.rowColors
import io.github.yogevm15.grafana.ui.components.rowShapes
import kotlinx.coroutines.launch

/** So many are there without asking. The history below them shouldn't be a long way off. */
private const val FEW = 6
private const val NEEDS_SEARCH = 20

/** The instances as they are searched and filtered. */
@Stable
internal class InstanceList(
    val all: List<RuleInstance>, val names: List<String>, isOpen: MutableState<Boolean>, query: MutableState<String>, filter: MutableState<RuleState?>,
) {
    var isOpen by isOpen
    var query by query
    var filter by filter
    private val byState = all.groupingBy { it.state }.eachCount()
    /** What is in effect can be undone, also when fewer are left by now. */
    val hasSearch: Boolean get() = all.size >= NEEDS_SEARCH || this.query.isNotEmpty() || this.filter != null
    val counts: List<Pair<RuleState, Int>>
        get() = (byState.keys + listOfNotNull(this.filter)).sorted().map { it to (byState[it] ?: 0) }
    val found: List<RuleInstance> by derivedStateOf {
        val words = this.query.lowercase().split(' ').filter { it.isNotEmpty() }
        val state = this.filter
        if (words.isEmpty() && state == null) all else all.filter { i ->
            (state == null || i.state == state) && words.all { w -> i.labels.any { (name, value) -> w in value.lowercase() || w in "$name=$value".lowercase() } }
        }
    }
    /** What stands on the page now. One more than a few is shown right away. */
    val shown: List<RuleInstance> get() = if (this.isOpen) found else if (all.size <= FEW + 1) all else all.take(FEW)
}

@Composable
internal fun rememberInstances(env: RuleEnv): InstanceList {
    val isOpen = rememberSaveable { mutableStateOf(false) }
    val query = rememberSaveable { mutableStateOf("") }
    val filter = rememberSaveable { mutableStateOf<RuleState?>(null) }
    return remember(env.rule) { InstanceList(worstFirst(env.rule.instances), distinctLabels(env.rule), isOpen, query, filter) }
}

internal fun LazyListScope.instances(list: InstanceList, env: RuleEnv) {
    // What a single one without a name has to say is at the top of the page.
    if (list.all.isEmpty() || list.all.size == 1 && list.names.isEmpty()) return
    item("instances", "header") {
        Column(Modifier.padding(horizontal = 16.dp).padding(top = 8.dp, bottom = 6.dp)) {
            SectionHeader(
                stringResource(R.string.alert_rule_instances), actionLabel = if (list.isOpen) stringResource(R.string.alert_rule_show_fewer) else null,
                onAction = {
                    list.isOpen = false
                    list.query = ""
                    list.filter = null
                },
            )
            if (list.names.isNotEmpty()) Text(
                stringResource(R.string.alert_rule_by_labels, list.names.joinToString(", ") { it.isolated() }), Modifier.padding(horizontal = 4.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
    }
    if (list.isOpen && list.hasSearch) stickyHeader("search", "search") {
        Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)) {
            SearchField(list.query, stringResource(R.string.alert_rule_search)) { list.query = it }
            if (list.counts.size > 1) StateFilter(list)
        }
    }
    val shown = list.shown
    if (shown.isEmpty()) item("none", "none") {
        Text(
            stringResource(R.string.browse_no_match_title), Modifier.fillMaxWidth().padding(32.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
        )
    }
    itemsIndexed(shown, contentType = { _, _ -> "instance" }) { i, instance ->
        InstanceRow(instance, list.names, i, shown.size, env, Modifier.padding(horizontal = 16.dp).padding(bottom = ListItemDefaults.SegmentedGap))
    }
    if (!list.isOpen && shown.size < list.all.size) item("all", "more") { MoreButton(stringResource(R.string.alert_rule_show_all, list.all.size)) { list.isOpen = true } }
}

@Composable
internal fun MoreButton(label: String, onClick: () -> Unit) = Button(
    onClick, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).heightIn(min = 48.dp), colors = ButtonDefaults.filledTonalButtonColors(),
) { Text(label) }

@Composable
private fun StateFilter(list: InstanceList) = Row(
    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 4.dp), Arrangement.spacedBy(8.dp),
) {
    list.counts.forEach { (state, count) ->
        val isOn = list.filter == state
        val look = lookOf(state)
        FilterChip(
            isOn, { list.filter = if (isOn) null else state }, { Text("${stringResource(look.label)} $count") },
            leadingIcon = {
                val tint = if (isOn) MaterialTheme.colorScheme.onSecondaryContainer else look.accent
                Icon(if (isOn) Icons.Rounded.Check else look.icon, null, Modifier.size(FilterChipDefaults.IconSize), tint = tint)
            },
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun InstanceRow(instance: RuleInstance, names: List<String>, index: Int, count: Int, env: RuleEnv, modifier: Modifier) {
    val look = lookOf(instance.state)
    val colors = MaterialTheme.colorScheme
    val value = valueText(instance.value, env.unit)
    // Whole sentences instead of numbers go below, where there's room.
    val isShort = value == null || value.length <= 14 && LocalDensity.current.fontScale < 1.3f
    val since = stateSentence(instance.state, instance.since, env.rule.pendingMs, env.now)
    val silenced = if (instance.isSilenced) stringResource(R.string.alert_rule_silenced) else null
    SegmentedListItem(
        onClick = { env.onOpenInstance(instance) }, shapes = rowShapes(index, count), colors = rowColors(), modifier = modifier.heightIn(min = 72.dp),
        verticalAlignment = Alignment.CenterVertically,
        leadingContent = {
            // The bell is crossed out for those that are quiet, the color still says how they are.
            RowIcon(if (instance.isSilenced) Icons.Rounded.NotificationsOff else look.icon, container = look.container, content = look.content)
        },
        supportingContent = { Text(joinDetails(since, silenced, value.takeIf { !isShort }), maxLines = 2, overflow = TextOverflow.Ellipsis) },
        trailingContent = if (value == null || !isShort) null else {
            {
                Text(
                    value, Modifier.widthIn(max = 140.dp), style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                    color = if (instance.state == RuleState.NORMAL) colors.onSurfaceVariant else colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        },
    ) {
        val name = nameOf(instance, names).ifEmpty { stringResource(R.string.alert_rule_instance_number, index + 1) }
        Text(name, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** Everything about one instance, and the way to quiet only this one. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun InstanceSheet(env: RuleEnv, instance: RuleInstance, onDismiss: () -> Unit) {
    val sheet = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
    val scope = rememberCoroutineScope()
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        InstanceBody(env, instance) { then -> scope.launch { sheet.hide() }.invokeOnCompletion { onDismiss(); then() } }
    }
}

@Composable
internal fun InstanceBody(env: RuleEnv, instance: RuleInstance, close: (then: () -> Unit) -> Unit) {
    val look = lookOf(instance.state)
    val colors = MaterialTheme.colorScheme
    val names = remember(env.rule) { distinctLabels(env.rule) }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
        Row(Modifier.semantics(mergeDescendants = true) {}, Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
            RowIcon(look.icon, Modifier.size(48.dp), look.container, look.content)
            Column(Modifier.weight(1f)) {
                Text(stateSentence(instance.state, instance.since, env.rule.pendingMs, env.now), style = MaterialTheme.typography.titleLargeEmphasized)
                Text(nameOf(instance, names).ifEmpty { env.rule.name.isolated() }, style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant)
            }
        }
        valueText(instance.value, env.unit)?.let { value ->
            Text(
                value, Modifier.padding(top = 20.dp),
                style = (if (value.length <= 14) MaterialTheme.typography.displaySmallEmphasized else MaterialTheme.typography.titleMedium).copy(fontFeatureSettings = "tnum"),
            )
            instance.since?.takeIf { instance.state != RuleState.NORMAL }?.let {
                Text(stringResource(R.string.alert_rule_since, momentLabel(it, env.now)), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            }
        }
        val silence = env.silences.firstOrNull { it.id in instance.silencedBy } ?: env.silences.firstOrNull { it.isActive && Coverage(it.matchers).covers(env.rule, instance) }
        if (silence != null) Text(
            stringResource(R.string.alert_rule_silenced_until, momentLabel(silence.endsAt, env.now)), Modifier.padding(top = 12.dp),
            style = MaterialTheme.typography.titleSmall, color = colors.secondary,
        )
        val words = instance.annotations.filter { (name, text) -> text.isNotBlank() && !name.startsWith("__") }
        words.entries.sortedBy { ORDER.indexOf(it.key).let { i -> if (i < 0) ORDER.size else i } }.forEach { (name, text) ->
            Text(annotationName(name), Modifier.padding(top = 16.dp, bottom = 2.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall, color = colors.onSurfaceVariant)
            Markdown(text)
        }
        Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.alert_rule_labels), Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleSmall, color = colors.onSurfaceVariant)
            CopyButton(stringResource(R.string.alert_rule_copy_labels)) { env.copy((env.rule.labels + instance.labels).toSortedMap().entries.joinToString("\n") { "${it.key}=${it.value}" }) }
        }
        val labels = remember(instance.labels, env.rule.labels) {
            // Its own ones first; the others are those of the rule.
            val all = env.rule.labels + instance.labels
            val own = names.filter { it in all }
            (own + (all.keys - own.toSet()).filter { !it.startsWith("__") }.sorted()).associateWith { all.getValue(it) }
        }
        LabelTags(labels, Modifier.padding(top = 4.dp))
        if (env.canSilence) {
            Spacer(Modifier.size(24.dp))
            val hasMany = env.rule.instances.size > 1
            Button(
                { close { env.onSilence(instance, silence) } }, Modifier.fillMaxWidth().heightIn(min = 56.dp),
                colors = if (instance.state == RuleState.FIRING && silence == null) ButtonDefaults.buttonColors() else ButtonDefaults.filledTonalButtonColors(),
            ) {
                Icon(Icons.Rounded.NotificationsOff, null, Modifier.size(20.dp))
                Spacer(Modifier.size(8.dp))
                Text(
                    stringResource(if (silence != null) R.string.alert_rule_silence_change else if (hasMany) R.string.alert_rule_silence_one else R.string.alert_rule_silence),
                    style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center,
                )
            }
        }
    }
}

private val ORDER = listOf("summary", "description")

@Composable
internal fun annotationName(name: String): String = when (name) {
    "summary" -> stringResource(R.string.alert_rule_summary)
    "description" -> stringResource(R.string.alert_rule_description)
    "runbook_url", "runbook" -> stringResource(R.string.alert_rule_runbook)
    else -> name
}
