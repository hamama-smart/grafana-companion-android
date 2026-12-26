package io.github.yogevm15.grafana.assistant.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.engine.AssistantMode
import io.github.yogevm15.grafana.assistant.engine.ContextInfo
import io.github.yogevm15.grafana.assistant.engine.ContextKey
import io.github.yogevm15.grafana.assistant.engine.formatTokens
import io.github.yogevm15.grafana.assistant.state.ChatState

@Composable
private fun Sheet(content: @Composable ColumnScope.() -> Unit) = Column(
    Modifier.verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 16.dp).navigationBarsPadding(),
    content = content,
)

@Composable
private fun Section(text: String) = Text(
    text,
    Modifier.padding(top = 16.dp, bottom = 4.dp).semantics { heading() },
    style = MaterialTheme.typography.titleSmall,
    color = MaterialTheme.colorScheme.primary,
)

@Composable
private fun Choice(title: String, body: String?, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).selectable(selected, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 56.dp).padding(vertical = 4.dp),
        Arrangement.spacedBy(16.dp),
        Alignment.CenterVertically,
    ) {
        RadioButton(selected, null)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (body != null) Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Model, reasoning effort and mode. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OptionsSheetContent(state: ChatState, onChooseModel: () -> Unit, onEffort: (String) -> Unit, onMode: (AssistantMode) -> Unit) = Sheet {
    val config = state.config ?: return@Sheet
    SheetTitle(stringResource(R.string.assistant_options))
    Section(stringResource(R.string.assistant_mode))
    Column(Modifier.selectableGroup()) {
        Choice(
            stringResource(R.string.assistant_mode_assistant), stringResource(R.string.assistant_mode_assistant_body),
            state.mode == AssistantMode.Assistant,
        ) { onMode(AssistantMode.Assistant) }
        Choice(
            stringResource(R.string.assistant_mode_investigation), stringResource(R.string.assistant_mode_investigation_body),
            state.mode == AssistantMode.Investigation,
        ) { onMode(AssistantMode.Investigation) }
    }
    Section(stringResource(R.string.assistant_model))
    val model = config.model(state.model)
    Row(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).clickable(onClickLabel = stringResource(R.string.assistant_choose_model), onClick = onChooseModel)
            .heightIn(min = 56.dp).padding(vertical = 4.dp),
        Arrangement.spacedBy(16.dp),
        Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(model?.label ?: state.model.orEmpty(), style = MaterialTheme.typography.bodyLarge)
            val details = model?.let { modelDetails(it) }.orEmpty()
            if (details.isNotEmpty()) Text(details, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (config.model(state.model)?.reasoning == true && config.efforts.isNotEmpty()) {
        Section(stringResource(R.string.assistant_effort))
        Text(stringResource(R.string.assistant_effort_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(Modifier.padding(top = 4.dp).selectableGroup(), Arrangement.spacedBy(8.dp)) {
            config.efforts.forEach { e ->
                val on = e == state.effort
                FilterChip(
                    on, { onEffort(e) }, { Text(effortLabel(e)) },
                    leadingIcon = if (on) { { Icon(Icons.Outlined.Check, null, Modifier.size(18.dp)) } } else null,
                )
            }
        }
    }
}

/** What fills the model's context, its size, and summarizing older messages. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ContextSheetContent(info: ContextInfo, busy: Boolean, onSize: (Int) -> Unit, onCompact: () -> Unit) = Sheet {
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    SheetTitle(stringResource(R.string.assistant_context))
    Text(
        stringResource(R.string.assistant_context_total, formatTokens(info.total), formatTokens(info.budget), info.percent),
        Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyLarge, color = secondary,
    )
    val scale = maxOf(info.budget, info.total).toFloat()
    val shades = info.parts.mapIndexed { i, _ -> partColor(i, info.parts.size) }
    Row(
        Modifier.padding(vertical = 16.dp).fillMaxWidth().height(12.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHighest),
        Arrangement.spacedBy(2.dp),
    ) {
        info.parts.forEachIndexed { i, p ->
            if (p.tokens / scale > 0.004f) Box(Modifier.weight(p.tokens / scale).fillMaxHeight().background(shades[i]))
        }
        val free = 1 - info.total / scale
        if (free > 0.001f) Box(Modifier.weight(free))
    }
    info.parts.forEachIndexed { i, p ->
        Row(Modifier.fillMaxWidth().heightIn(min = 36.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Box(Modifier.size(12.dp).background(shades[i], CircleShape))
            Text(stringResource(partLabel(p.key)), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Text(formatTokens(p.tokens), style = MaterialTheme.typography.bodyLarge, color = secondary)
        }
    }
    if (info.lastTrimmed) Text(stringResource(R.string.assistant_usage_trimmed), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium, color = secondary)

    Section(stringResource(R.string.assistant_compact_title))
    Text(
        listOfNotNull(
            info.compactedTokens?.let { stringResource(R.string.assistant_compacted, formatTokens(it)) },
            stringResource(R.string.assistant_compact_body),
        ).joinToString(" "),
        style = MaterialTheme.typography.bodyMedium, color = secondary,
    )
    FilledTonalButton(onCompact, Modifier.padding(top = 8.dp), enabled = !busy && info.canCompact) { Text(stringResource(R.string.assistant_compact_now)) }

    if (info.options.size > 1) {
        Section(stringResource(R.string.assistant_context_size))
        Text(stringResource(R.string.assistant_context_size_body), style = MaterialTheme.typography.bodyMedium, color = secondary)
        FlowRow(Modifier.padding(top = 4.dp).selectableGroup(), Arrangement.spacedBy(8.dp)) {
            info.options.forEach { size ->
                FilterChip(
                    size == info.size, { onSize(size) }, { Text(formatTokens(size)) },
                    leadingIcon = if (size == info.size) { { Icon(Icons.Outlined.Check, null, Modifier.size(18.dp)) } } else null,
                )
            }
        }
        if (info.size < info.minSize) Text(
            stringResource(R.string.assistant_context_too_small, formatTokens(info.minSize)),
            Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
        )
    }
}

/** Steps between two theme colors; the list below the bar names them in the same order. */
@Composable
private fun partColor(i: Int, count: Int): Color {
    val c = MaterialTheme.colorScheme
    val stops = listOf(c.primary, c.tertiary, c.secondary, c.onSurfaceVariant)
    val at = if (count < 2) 0f else i * (stops.size - 1f) / (count - 1)
    val n = at.toInt().coerceAtMost(stops.size - 2)
    return androidx.compose.ui.graphics.lerp(stops[n], stops[n + 1], at - n)
}

private fun partLabel(key: ContextKey): Int = when (key) {
    ContextKey.Instructions -> R.string.assistant_part_instructions
    ContextKey.OrgRules -> R.string.assistant_org_rules
    ContextKey.UserRules -> R.string.assistant_your_rules
    ContextKey.Tools -> R.string.assistant_part_tools
    ContextKey.PageContext -> R.string.assistant_part_page
    ContextKey.Conversation -> R.string.assistant_part_conversation
    ContextKey.ToolResults -> R.string.assistant_part_results
}
