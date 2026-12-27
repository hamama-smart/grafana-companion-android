package io.github.yogevm15.grafana.dashboard.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.dashboard.model.AdHocFilter
import io.github.yogevm15.grafana.dashboard.model.Option
import io.github.yogevm15.grafana.dashboard.model.Variable
import io.github.yogevm15.grafana.dashboard.state.DashboardController
import io.github.yogevm15.grafana.dashboard.vars.VariableState
import kotlin.coroutines.cancellation.CancellationException

/** As Grafana writes them. Those with a bar compare with several values. */
private val OPERATORS = listOf("=", "!=", "=~", "!~", "=|", "!=|", "<", ">")

/** A copy of [filters] with the one at [index] replaced, or [filter] added. */
internal fun withFilter(filters: List<AdHocFilter>, index: Int?, filter: AdHocFilter): List<AdHocFilter> =
    if (index != null && index in filters.indices) filters.mapIndexed { i, old -> if (i == index) filter else old } else filters + filter

/** Builds one filter: first what to compare, then how and with what. */
@Composable
internal fun ColumnScope.FilterSheet(state: VariableState, index: Int?, controller: DashboardController, close: Closer) {
    val old = index?.let { state.filters.getOrNull(it) }
    var key by remember { mutableStateOf(old?.key) }
    var operator by remember { mutableStateOf(old?.operator ?: "=") }
    var values by remember { mutableStateOf(old?.let { it.values.ifEmpty { listOf(it.value) } }.orEmpty()) }
    var isPickingKey by remember { mutableStateOf(old == null) }
    val isMulti = operator.endsWith("|")
    fun apply() {
        val picked = if (isMulti) values else values.take(1)
        val name = key
        if (name == null || picked.isEmpty()) return
        val filter = AdHocFilter(name, operator, picked.first(), picked)
        if (filter != old) controller.setFilters(state.name, withFilter(state.filters, index, filter))
    }
    Column(Modifier.fillMaxHeight(0.92f).imePadding()) {
        SheetTitle(
            stringResource(if (old == null) R.string.dash_shell_filter_add else R.string.dash_shell_filter_edit),
            supporting = (state.variable as? Variable.AdHoc)?.shownName,
        )
        // The filter as it's read, from left to right in every language.
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                Part(key ?: stringResource(R.string.dash_shell_filter_key), isPickingKey, key != null, Modifier.weight(1f)) { isPickingKey = true }
                Text(operator, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                Part(
                    values.joinToString(", ").ifEmpty { stringResource(R.string.dash_shell_value) }, !isPickingKey, values.isNotEmpty(),
                    Modifier.weight(1f),
                ) {
                    if (key != null) isPickingKey = false
                }
            }
        }
        if (isPickingKey) {
            val keys by produceState<Result<List<Option>>?>(null, state.name) { value = attempt { controller.filterKeys(state.name) } }
            SuggestionList(keys, listOfNotNull(key), stringResource(R.string.dash_shell_filter_key_search), isMulti = false, Modifier.weight(1f)) {
                if (it.value != key) values = emptyList()
                key = it.value
                isPickingKey = false
            }
        } else {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 4.dp),
                Arrangement.spacedBy(8.dp),
            ) {
                OPERATORS.forEach { o ->
                    val label = when (o) {
                        "=|" -> stringResource(R.string.dash_shell_filter_one_of)
                        "!=|" -> stringResource(R.string.dash_shell_filter_none_of)
                        else -> o
                    }
                    FilterChip(o == operator, onClick = { operator = o }, label = { Text(label) })
                }
            }
            val suggestions by produceState<Result<List<Option>>?>(null, state.name, key) {
                value = null
                value = attempt { controller.filterValues(state.name, key.orEmpty()) }
            }
            SuggestionList(suggestions, values, stringResource(R.string.dash_shell_options_search), isMulti, Modifier.weight(1f)) { option ->
                if (isMulti) {
                    values = if (option.value in values) values - option.value else values + option.value
                } else {
                    values = listOf(option.value)
                    close(::apply)
                }
            }
        }
        HorizontalDivider()
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            if (old != null) TextButton(
                onClick = { close { controller.setFilters(state.name, state.filters.filterIndexed { i, _ -> i != index }) } },
            ) {
                Text(stringResource(R.string.dash_shell_filter_delete), color = MaterialTheme.colorScheme.error)
            }
            Box(Modifier.weight(1f))
            Button(onClick = { close(::apply) }, enabled = key != null && values.isNotEmpty()) { Text(stringResource(R.string.time_apply)) }
        }
    }
}

@Composable
private fun Part(text: String, isActive: Boolean, isFilled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick, modifier, shape = MaterialTheme.shapes.medium, color = if (isActive) colors.secondaryContainer else colors.surfaceContainerHigh,
        contentColor = if (!isFilled) colors.onSurfaceVariant else if (isActive) colors.onSecondaryContainer else colors.onSurface,
    ) {
        Box(Modifier.heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 8.dp), Alignment.CenterStart) {
            Text(text, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Suggestions only help. Whatever goes wrong with them, a value can still be typed in. */
private suspend fun <T> attempt(run: suspend () -> T): Result<T> = try {
    Result.success(run())
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Result.failure(e)
}
