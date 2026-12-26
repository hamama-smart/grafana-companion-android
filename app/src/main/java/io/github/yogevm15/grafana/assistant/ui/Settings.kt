package io.github.yogevm15.grafana.assistant.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.engine.Rule
import io.github.yogevm15.grafana.assistant.engine.newRule
import io.github.yogevm15.grafana.assistant.net.MonthlyUsage

/** This month's usage, the user's rules, and the organization's to read. */
@Composable
fun Settings(usage: MonthlyUsage?, rules: List<Rule>, orgRules: List<Rule>, onSave: (List<Rule>) -> Unit, modifier: Modifier = Modifier, contentPadding: PaddingValues = PaddingValues()) {
    var editing by rememberSaveable(
        stateSaver = Saver<Rule?, List<Any>>(
            { r -> if (r == null) emptyList() else listOf(r.id, r.text, r.enabled) },
            { if (it.isEmpty()) null else Rule(it[0] as String, it[1] as String, it[2] as Boolean) },
        ),
    ) { mutableStateOf<Rule?>(null) }
    LazyColumn(modifier.fillMaxSize(), contentPadding = contentPadding, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (usage != null) {
            item { Header(stringResource(R.string.assistant_month)) }
            item { UsageSummary(usage) }
        }
        item { Header(stringResource(R.string.assistant_your_rules)) }
        item {
            Text(
                stringResource(R.string.assistant_rules_body), Modifier.padding(horizontal = 8.dp),
                style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        items(rules, key = { it.id }) { rule ->
            RuleCard(rule, Modifier.animateItem(), { editing = rule }) { on -> onSave(rules.map { if (it.id == rule.id) it.copy(enabled = on) else it }) }
        }
        item {
            FilledTonalButton({ editing = newRule() }, Modifier.padding(vertical = 8.dp)) {
                Icon(Icons.Outlined.Add, null, Modifier.padding(end = 8.dp).size(18.dp))
                Text(stringResource(R.string.assistant_rule_add))
            }
        }
        val org = orgRules.filter { it.enabled }
        if (org.isNotEmpty()) {
            item { Header(stringResource(R.string.assistant_org_rules)) }
            items(org, key = { "org-${it.id}" }) { RuleCard(it, Modifier, null, null) }
        }
    }
    editing?.let { rule ->
        val known = rules.any { it.id == rule.id }
        RuleDialog(
            rule, known, { editing = null },
            onSave = { text ->
                onSave(if (known) rules.map { if (it.id == rule.id) it.copy(text = text) else it } else rules + rule.copy(text = text))
                editing = null
            },
            onDelete = { onSave(rules.filter { it.id != rule.id }); editing = null },
        )
    }
}

@Composable
private fun Header(text: String) = Text(
    text, Modifier.padding(start = 8.dp, top = 16.dp).semantics { heading() },
    style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
)

@Composable
private fun RuleCard(rule: Rule, modifier: Modifier, onEdit: (() -> Unit)?, onToggle: ((Boolean) -> Unit)?) {
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(
            (if (onEdit == null) Modifier else Modifier.clickable(onClickLabel = stringResource(R.string.assistant_rule_edit), onClick = onEdit))
                .heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 12.dp),
            Arrangement.spacedBy(16.dp),
            Alignment.CenterVertically,
        ) {
            Text(
                rule.text, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
                color = if (rule.enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (onToggle != null) Switch(rule.enabled, onToggle, Modifier.semantics { contentDescription = rule.text })
        }
    }
}

@Composable
private fun RuleDialog(rule: Rule, known: Boolean, onDismiss: () -> Unit, onSave: (String) -> Unit, onDelete: () -> Unit) {
    var text by rememberSaveable(rule.id) { mutableStateOf(rule.text) }
    AlertDialog(
        onDismiss,
        confirmButton = { TextButton({ onSave(text) }, enabled = text.isNotBlank()) { Text(stringResource(R.string.assistant_save)) } },
        dismissButton = {
            if (known) TextButton(onDelete) { Text(stringResource(R.string.assistant_delete), color = MaterialTheme.colorScheme.error) }
            TextButton(onDismiss) { Text(stringResource(R.string.assistant_cancel)) }
        },
        title = { Text(stringResource(if (known) R.string.assistant_rule_edit else R.string.assistant_rule_add)) },
        text = {
            OutlinedTextField(
                text, { text = it }, Modifier.fillMaxWidth(), minLines = 3, maxLines = 8,
                label = { Text(stringResource(R.string.assistant_rule)) },
                placeholder = { Text(stringResource(R.string.assistant_rule_example)) },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            )
        },
    )
}
