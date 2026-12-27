package io.github.yogevm15.grafana.alerts.ui.list

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.dashboard.ui.isolated

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FilterSheet(filter: RuleFilter, choices: RuleChoices, onChange: (RuleFilter) -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) { FilterOptions(filter, choices, onChange) }
}

/** Every choice shows its effect at once, so there is nothing to confirm. */
@Composable
internal fun FilterOptions(filter: RuleFilter, choices: RuleChoices, onChange: (RuleFilter) -> Unit) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.alerts_list_filter), style = MaterialTheme.typography.titleLargeEmphasized,
                modifier = Modifier.weight(1f).semantics { heading() },
            )
            TextButton(
                onClick = { onChange(RuleFilter(statuses = filter.statuses, sort = filter.sort)) }, enabled = filter.sheetCount > 0,
            ) { Text(stringResource(R.string.action_clear_filters)) }
        }
        val (severities, labels) = choices.labels.partition { it.first == "severity" }
        val labelChips = @Composable { (name, values): Pair<String, List<Choice<String>>> ->
            Choices(
                if (name == "severity") stringResource(R.string.alerts_list_severity) else name, values,
                filter.labels.filter { it.first == name }.map { it.second }.toSet(),
            ) { onChange(filter.copy(labels = filter.labels.toggle(name to it))) }
        }
        severities.forEach { labelChips(it) }
        if (choices.folders.size > 1) {
            Choices(stringResource(R.string.alerts_list_folder), choices.folders, filter.folders) { onChange(filter.copy(folders = filter.folders.toggle(it))) }
        }
        if (choices.sources.size > 1) {
            Choices(stringResource(R.string.alerts_list_source), choices.sources, filter.sources) { onChange(filter.copy(sources = filter.sources.toggle(it))) }
        }
        labels.forEach { labelChips(it) }
        if (choices.recording > 0) {
            Heading(stringResource(R.string.alerts_list_type))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RuleType.entries.forEach { type ->
                    val label = stringResource(if (type == RuleType.ALERTING) R.string.alerts_list_type_alerting else R.string.alerts_list_type_recording)
                    Chip(label, filter.type == type) { onChange(filter.copy(type = type.takeIf { filter.type != type })) }
                }
            }
        }
    }
}

private fun <T> Set<T>.toggle(value: T) = if (value in this) this - value else this + value

private const val SHORT_LIST = 8

@Composable
private fun Choices(title: String, choices: List<Choice<String>>, selected: Set<String>, onToggle: (String) -> Unit) {
    var showsAll by rememberSaveable { mutableStateOf(choices.size <= SHORT_LIST + 2) }
    Heading(title)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        // What is chosen always shows, also when it's far down or no longer there.
        val missing = (selected - choices.map { it.value }.toSet()).map { Choice(it, it, 0) }
        val shown = if (showsAll) choices else choices.take(SHORT_LIST) + choices.drop(SHORT_LIST).filter { it.value in selected }
        (missing + shown).forEach { choice ->
            val name = choice.label.ifEmpty { stringResource(R.string.alerts_list_no_folder) }
            Chip("${name.isolated()}  ${choice.count}", choice.value in selected) { onToggle(choice.value) }
        }
        if (!showsAll) TextButton(onClick = { showsAll = true }) { Text(stringResource(R.string.alerts_list_more_choices, choices.size - shown.size)) }
    }
}

@Composable
private fun Heading(text: String) = Text(
    text, Modifier.padding(top = 16.dp, bottom = 4.dp).semantics { heading() }, MaterialTheme.colorScheme.onSurfaceVariant,
    style = MaterialTheme.typography.titleSmall,
)

@Composable
private fun Chip(label: String, isSelected: Boolean, onClick: () -> Unit) = FilterChip(
    selected = isSelected, onClick = onClick,
    label = { Text(label, Modifier.widthIn(max = 260.dp), maxLines = 1, overflow = TextOverflow.Ellipsis) },
    leadingIcon = if (isSelected) {
        { Icon(Icons.Rounded.Check, null, Modifier.size(FilterChipDefaults.IconSize)) }
    } else {
        null
    },
)
