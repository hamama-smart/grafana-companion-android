package io.github.yogevm15.grafana.dashboard.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.ui.SearchField
import io.github.yogevm15.grafana.dashboard.model.Choice
import io.github.yogevm15.grafana.dashboard.model.Option
import io.github.yogevm15.grafana.dashboard.model.Variable
import io.github.yogevm15.grafana.dashboard.state.DashboardController
import io.github.yogevm15.grafana.dashboard.vars.VariableState
import io.github.yogevm15.grafana.dashboard.vars.problemText

/** Fewer than this are seen at a glance. */
private const val NEEDS_SEARCH = 8

/** What to offer for a variable: its options without "All", each value once, those in [first] on top. */
internal fun offered(options: List<Option>, first: Collection<Option>): List<Option> {
    val real = options.filter { it.value != Choice.ALL }.distinctBy { it.value }
    if (first.isEmpty()) return real
    val picked = first.filter { it.value != Choice.ALL }.distinctBy { it.value }
    val values = picked.map { it.value }.toSet()
    return picked + real.filter { it.value !in values }
}

/** Options with every word of the search in their text or value. */
internal fun searchOptions(options: List<Option>, query: String): List<Option> {
    val words = query.lowercase().split(' ').filter { it.isNotEmpty() }
    if (words.isEmpty()) return options
    return options.filter { o -> words.all { it in o.text.lowercase() || it in o.value.lowercase() } }
}

/** The choice after a tap on [option] while several can be picked. */
internal fun toggled(choice: Choice, option: Option): Choice = when {
    choice.isAll -> Choice(listOf(option))
    option.value in choice.values -> Choice(choice.options.filter { it.value != option.value })
    else -> Choice(choice.options + option)
}

@Composable
internal fun ColumnScope.VariableSheet(state: VariableState, controller: DashboardController, onLeave: OnLeave, close: Closer) {
    val variable = state.variable
    if (variable is Variable.Text) return TextValue(state, controller, close)
    val isMulti = (variable as? Variable.Listed)?.isMulti == true || variable is Variable.GroupBy
    val hasAll = (variable as? Variable.Listed)?.includeAll == true || state.options.any { it.value == Choice.ALL }
    val allowsCustom = (variable as? Variable.Listed)?.allowCustom == true
    val haptics = LocalHapticFeedback.current
    var query by rememberSaveable { mutableStateOf("") }
    var draft by remember(state.name) { mutableStateOf(state.choice) }
    // What was picked before is on top, and stays there while others are ticked, so that nothing moves under the finger.
    val all = remember(state.options, state.name) { offered(state.options, if (state.choice.isAll) emptyList() else state.choice.options) }
    val shown = remember(all, query) { searchOptions(all, query) }
    val custom = query.trim().takeIf { q -> allowsCustom && q.isNotEmpty() && all.none { it.value == q || it.text == q } }
    fun apply() {
        if (draft != state.choice) controller.pick(state.name, draft)
    }
    SideEffect { onLeave.run = if (isMulti) ::apply else ({}) }
    fun pick(option: Option) {
        if (isMulti) {
            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
            draft = toggled(draft, option)
        } else {
            close { controller.pick(state.name, if (option.value == Choice.ALL) Choice(listOf(option), true) else Choice(listOf(option))) }
        }
    }

    val problem = state.problemText(LocalResources.current)
    val hasSearch = all.size > NEEDS_SEARCH || allowsCustom
    val list = rememberLazyListState()
    LaunchedEffect(query) { list.scrollToItem(0) }
    // As tall as it gets when there's much to search in, so that it doesn't jump while typing.
    val isTall = all.size > NEEDS_SEARCH
    Column((if (isTall) Modifier.fillMaxHeight(0.92f) else Modifier).imePadding()) {
        SheetTitle(variable.shownName, supporting = variable.description)
        if (hasSearch) SearchField(query, stringResource(R.string.dash_shell_options_search)) { query = it }
        Box(Modifier.fillMaxWidth().heightIn(min = 2.dp)) { if (state.isLoading) LinearProgressIndicator(Modifier.fillMaxWidth()) }
        LazyColumn(Modifier.weight(1f, fill = isTall).fillMaxWidth(), list, PaddingValues(bottom = 16.dp)) {
            problem?.let { problem -> item("problem") { Problem(stringResource(R.string.dash_shell_options_failed), problem) } }
            if (custom != null) item("custom") {
                OptionRow(stringResource(R.string.dash_shell_use_custom, custom), null, onClick = {
                    pick(Option(custom, custom))
                    query = ""
                }) { Icon(Icons.Rounded.Add, null, tint = MaterialTheme.colorScheme.primary) }
            }
            if (hasAll && query.isBlank()) item("all") {
                val label = Option(stringResource(R.string.dash_shell_all), Choice.ALL)
                if (isMulti) TickRow(label, draft.isAll) { draft = if (draft.isAll) Choice() else Choice(listOf(label), true) }
                else PickRow(label, draft.isAll) { pick(label) }
            }
            items(shown, key = { "o:" + it.value }, contentType = { "option" }) { option ->
                if (isMulti) TickRow(option, !draft.isAll && option.value in draft.values) { pick(option) }
                else PickRow(option, !draft.isAll && option.value in draft.values) { pick(option) }
            }
            if (shown.isEmpty() && custom == null && !state.isLoading && problem == null) item("nothing") {
                Text(
                    stringResource(if (query.isBlank()) R.string.dash_shell_options_empty else R.string.browse_no_match_title),
                    Modifier.padding(horizontal = 24.dp, vertical = 24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (isMulti) {
            HorizontalDivider()
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                TextButton(
                    onClick = { draft = Choice() }, enabled = draft.options.isNotEmpty() || draft.isAll,
                ) { Text(stringResource(R.string.dash_shell_select_none)) }
                Box(Modifier.weight(1f))
                Button(onClick = { close(::apply) }) {
                    val count = if (draft.isAll) null else draft.options.size.takeIf { it > 0 }
                    Text(if (count == null) stringResource(R.string.time_apply) else stringResource(R.string.dash_shell_apply_count, count))
                }
            }
        }
    }
}

@Composable
internal fun Problem(title: String, text: String) = Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp)) {
    Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.error)
    Text(
        text, style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content), color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 6, overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun OptionRow(
    text: String, value: String?, onClick: () -> Unit, modifier: Modifier = Modifier, isStrong: Boolean = false,
    sign: @Composable () -> Unit,
) {
    Row(
        modifier.fillMaxWidth().selectable(
            isStrong, role = Role.Button, onClick = onClick,
        ).heightIn(min = 52.dp).padding(horizontal = 24.dp, vertical = 6.dp),
        Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
    ) { OptionContent(text, value, isStrong, sign) }
}

@Composable
private fun RowScope.OptionContent(text: String, value: String?, isStrong: Boolean, sign: @Composable () -> Unit) {
    Box(Modifier.size(24.dp), Alignment.Center) { sign() }
    Column(Modifier.weight(1f)) {
        Text(
            text, style = MaterialTheme.typography.bodyLarge, fontWeight = if (isStrong) FontWeight.SemiBold else null, maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (value != null && value != text) Text(
            value, style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Ltr), color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PickRow(option: Option, isPicked: Boolean, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().selectable(
        isPicked, role = Role.RadioButton, onClick = onClick,
    ).heightIn(min = 52.dp).padding(horizontal = 24.dp, vertical = 6.dp),
    Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
) {
    OptionContent(option.text.ifBlank { option.value }, valueOf(option), isPicked) {
        if (isPicked) Icon(Icons.Rounded.Check, null, tint = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun TickRow(option: Option, isPicked: Boolean, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().toggleable(isPicked, role = Role.Checkbox) { onClick() }.heightIn(min = 52.dp).padding(horizontal = 24.dp, vertical = 6.dp),
    Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
) { OptionContent(option.text.ifBlank { option.value }, valueOf(option), isPicked) { Checkbox(isPicked, null) } }

private fun valueOf(option: Option) = option.value.takeIf { it != Choice.ALL }

/** A list of options that is loaded when it's first needed, for one of them to be picked or another one typed in. */
@Composable
internal fun SuggestionList(
    options: Result<List<Option>>?, picked: Collection<String>, label: String, isMulti: Boolean, modifier: Modifier = Modifier,
    onPick: (Option) -> Unit,
) {
    var query by rememberSaveable(label) { mutableStateOf("") }
    // Those that were picked at the start, which may not be among the options, are on top.
    val first = remember(label) { picked.map { Option(it, it) } }
    val all = remember(options) { offered(options?.getOrNull().orEmpty(), first) }
    val shown = remember(all, query) { searchOptions(all, query) }
    val typed = query.trim()
    Column(modifier) {
        SearchField(query, label) { query = it }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(bottom = 16.dp)) {
            if (typed.isNotEmpty() && all.none { it.value == typed }) item("custom") {
                OptionRow(stringResource(R.string.dash_shell_use_custom, typed), null, onClick = {
                    query = ""
                    onPick(Option(typed, typed))
                }) { Icon(Icons.Rounded.Add, null, tint = MaterialTheme.colorScheme.primary) }
            }
            items(shown, key = { "o:" + it.value }, contentType = { "option" }) { option ->
                if (isMulti) TickRow(option, option.value in picked) { onPick(option) } else PickRow(option, option.value in picked) { onPick(option) }
            }
            when {
                options == null -> item("loading") { Box(Modifier.fillMaxWidth().padding(32.dp), Alignment.Center) { CircularProgressIndicator() } }
                options.isFailure -> item("problem") { Problem(
                    stringResource(R.string.dash_shell_options_failed), options.exceptionOrNull()?.message.orEmpty(),
                ) }
                shown.isEmpty() && typed.isEmpty() -> item("nothing") {
                    Text(
                        stringResource(R.string.dash_shell_options_empty), Modifier.padding(24.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun TextValue(state: VariableState, controller: DashboardController, close: Closer) {
    var text by rememberSaveable { mutableStateOf(state.choice.values.firstOrNull().orEmpty()) }
    val focus = remember { FocusRequester() }
    val apply = { close { if (text != state.choice.values.firstOrNull().orEmpty()) controller.pick(state.name, Choice.of(text)) } }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Column(Modifier.imePadding().padding(bottom = 16.dp)) {
        SheetTitle(state.variable.shownName, supporting = state.variable.description)
        OutlinedTextField(
            text, { text = it }, Modifier.fillMaxWidth().padding(horizontal = 24.dp).focusRequester(focus), singleLine = true,
            label = { Text(stringResource(R.string.dash_shell_value)) }, shape = MaterialTheme.shapes.large,
            keyboardOptions = KeyboardOptions(
                autoCorrectEnabled = false, imeAction = ImeAction.Done,
            ), keyboardActions = KeyboardActions(onDone = { apply() }),
        )
        Button(
            onClick = apply, Modifier.align(Alignment.End).padding(horizontal = 24.dp, vertical = 16.dp),
        ) { Text(stringResource(R.string.time_apply)) }
    }
}
