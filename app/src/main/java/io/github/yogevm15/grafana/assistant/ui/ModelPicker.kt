package io.github.yogevm15.grafana.assistant.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.engine.formatTokens
import io.github.yogevm15.grafana.assistant.net.ModelOption
import io.github.yogevm15.grafana.assistant.state.ChatState
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale

/** More rows than this don't help anyone find a model. */
private const val MAX_ROWS = 100

/** Models with every word of the search in their name or ID. */
fun searchModels(models: List<ModelOption>, query: String): List<ModelOption> {
    val words = query.lowercase().split(' ', '\t', '\n').filter { it.isNotEmpty() }
    return models.filter { m -> "${m.label} ${m.id}".lowercase().let { text -> words.all { it in text } } }
}

private fun price(v: Double) = "$" + DecimalFormat("0.####", DecimalFormatSymbols(Locale.US)).format(v)

/** The price, the context and whether the model sees images, as far as they're known. */
@Composable
internal fun modelDetails(m: ModelOption): String = listOfNotNull(
    if (m.promptPrice == null || m.completionPrice == null) null
    else if (m.promptPrice == 0.0 && m.completionPrice == 0.0) stringResource(R.string.assistant_model_free)
    else stringResource(R.string.assistant_model_price, price(m.promptPrice), price(m.completionPrice)),
    m.contextLength?.let { stringResource(R.string.assistant_model_context, formatTokens(it)) },
    if (m.vision) stringResource(R.string.assistant_model_images) else null,
).joinToString(" · ") { "\u2068$it\u2069" }

/** Recommended models first, then all the provider offers. */
@Composable
fun ModelPicker(state: ChatState, onPick: (String) -> Unit) {
    val models = state.config?.models.orEmpty()
    var query by rememberSaveable { mutableStateOf("") }
    val (recommended, others) = remember(models, query) { searchModels(models, query).partition { it.recommended } }
    val list = rememberLazyListState()
    LaunchedEffect(query) { list.scrollToItem(0) }
    // As tall as the sheet gets, so that it doesn't jump while searching.
    Column(Modifier.fillMaxHeight().imePadding()) {
        SheetTitle(stringResource(R.string.assistant_model), Modifier.padding(horizontal = 24.dp))
        SearchField(query, stringResource(R.string.assistant_models_search)) { query = it }
        LazyColumn(Modifier.weight(1f), list, PaddingValues(bottom = 16.dp)) {
            fun group(title: Int, group: List<ModelOption>) {
                if (group.isEmpty()) return
                item(key = title, contentType = "group") {
                    Text(
                        stringResource(title), Modifier.padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 4.dp).semantics { heading() },
                        style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
                    )
                }
                items(group, { it.id }, { "model" }) { ModelRow(it, it.id == state.model, it.id == state.config?.defaultModel) { onPick(it.id) } }
            }
            val shown = others.take((MAX_ROWS - recommended.size).coerceAtLeast(0))
            group(R.string.assistant_models_recommended, recommended)
            group(R.string.assistant_models_all, shown)
            val more = others.size - shown.size
            if (more > 0) item { Note(stringResource(R.string.assistant_models_more, more)) }
            if (state.modelsLoading) item {
                Row(Modifier.heightIn(min = 56.dp).padding(horizontal = 24.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Text(stringResource(R.string.assistant_models_loading), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            state.modelsError?.let { e -> item { Note(e.ifEmpty { stringResource(R.string.assistant_models_failed) }) } }
            if (recommended.isEmpty() && others.isEmpty() && !state.modelsLoading && state.modelsError == null) {
                item { Note(stringResource(R.string.assistant_models_no_match)) }
            }
        }
    }
}

@Composable
private fun Note(text: String) = Text(
    text, Modifier.padding(horizontal = 24.dp, vertical = 16.dp),
    style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content), color = MaterialTheme.colorScheme.onSurfaceVariant,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModelRow(m: ModelOption, selected: Boolean, default: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 56.dp).padding(horizontal = 24.dp, vertical = 8.dp),
        Arrangement.spacedBy(16.dp),
        Alignment.CenterVertically,
    ) {
        RadioButton(selected, null)
        Column(Modifier.weight(1f)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                Text(m.label, style = MaterialTheme.typography.bodyLarge)
                if (default) Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.secondaryContainer) {
                    Text(stringResource(R.string.assistant_models_default), Modifier.padding(horizontal = 8.dp, vertical = 2.dp), style = MaterialTheme.typography.labelMedium)
                }
            }
            val details = modelDetails(m)
            if (details.isNotEmpty()) Text(details, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
