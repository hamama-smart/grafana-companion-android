package io.github.yogevm15.grafana.dashboard.panels.table

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.ui.LocalContentActions
import io.github.yogevm15.grafana.assistant.ui.SheetTitle
import io.github.yogevm15.grafana.assistant.ui.markdown.CopyButton
import io.github.yogevm15.grafana.dashboard.field.ResolvedLink
import io.github.yogevm15.grafana.dashboard.model.Panel
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import io.github.yogevm15.grafana.dashboard.panels.content.TextPanel
import io.github.yogevm15.grafana.dashboard.panels.content.prettyJson
import io.github.yogevm15.grafana.ui.components.Loading
import java.text.NumberFormat
import java.time.ZoneOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Everything in one row, with room to read it. [position] counts the rows as they're shown. */
@Composable
internal fun RowDetails(
    columns: List<TableColumn>, rows: IntArray, position: Int, style: TableStyle, onMove: (Int) -> Unit, modifier: Modifier = Modifier, firstColumn: Int = 0,
) {
    val row = rows.getOrNull(position) ?: return
    val copy = LocalContentActions.current.copy
    val number = remember { NumberFormat.getIntegerInstance() }
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 24.dp, end = 12.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            SheetTitle(stringResource(R.string.dash_table_row, number.format(position + 1), number.format(rows.size)), Modifier.weight(1f))
            IconButton({ onMove(position - 1) }, enabled = position > 0) { Icon(Icons.Outlined.KeyboardArrowUp, stringResource(R.string.dash_table_previous)) }
            IconButton({ onMove(position + 1) }, enabled = position < rows.lastIndex) { Icon(Icons.Outlined.KeyboardArrowDown, stringResource(R.string.dash_table_next)) }
        }
        LazyColumn(
            Modifier.weight(1f, fill = false), rememberLazyListState((firstColumn - 1).coerceAtLeast(0)),
            contentPadding = PaddingValues(bottom = 16.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()),
        ) {
            items(columns.size, key = { it }) { i ->
                if (i > 0) HorizontalDivider(Modifier.padding(horizontal = 24.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                Detail(columns[i], row, style, copy)
            }
        }
    }
}

@Composable
private fun Detail(column: TableColumn, row: Int, style: TableStyle, copy: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val look = column.look
    val text = remember(column, row) {
        when (look) {
            CellLook.Json -> column.json(row, 2)
            CellLook.Pills, CellLook.Links, is CellLook.Spark -> column.text(row)
            else -> column.field.at(row).full.let { prettyJson(it) ?: it }
        }
    }
    val links = remember(column, row) {
        column.field.links(row).ifEmpty { if (text.startsWith("http://") || text.startsWith("https://")) listOf(ResolvedLink("", text.trim(), opensOutside = true)) else emptyList() }
    }
    Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 10.dp, bottom = 10.dp)) {
        Column(Modifier.weight(1f).padding(end = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(column.title, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            when {
                text.isEmpty() -> Text(stringResource(R.string.dash_table_empty_value), style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant)
                look == CellLook.Pills -> FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    column.pills(row).forEach { PillView(it, style) }
                }
                look == CellLook.Rich -> RichDetail(text, style)
                look == CellLook.Links -> Unit
                look == CellLook.Json || text.startsWith("{\n") || text.startsWith("[\n") -> Surface(shape = MaterialTheme.shapes.medium, color = colors.surfaceContainerHigh) {
                    SelectionContainer {
                        Text(
                            text.take(MAX_SHOWN), Modifier.fillMaxWidth().padding(12.dp),
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr),
                        )
                    }
                }
                else -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    val color = if (look == CellLook.Plain || look is CellLook.Spark) Color.Unspecified else column.value(row).color
                    if (color != Color.Unspecified && color.alpha > 0.01f) Spacer(Modifier.size(12.dp).background(color, CircleShape))
                    SelectionContainer {
                        Text(text.take(MAX_SHOWN), style = MaterialTheme.typography.bodyLarge.copy(fontFeatureSettings = "tnum", textDirection = TextDirection.ContentOrLtr))
                    }
                }
            }
            if (look is CellLook.Spark) BigSpark(column, look, row, style)
            if (links.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                links.forEach { link ->
                    AssistChip(
                        onClick = { style.host.openLinks(column.title, listOf(link)) },
                        label = { Text(link.title.ifEmpty { stringResource(R.string.dash_table_open_link) }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        leadingIcon = { Icon(Icons.AutoMirrored.Outlined.OpenInNew, null, Modifier.size(AssistChipDefaults.IconSize)) },
                    )
                }
            }
        }
        if (text.isNotEmpty()) CopyButton(stringResource(R.string.dash_table_copy, column.title), Modifier.alpha(0.75f)) { copy(text) }
    }
}

/** Markdown with all it can have, as a text panel shows it. */
@Composable
private fun RichDetail(text: String, style: TableStyle) {
    val props = remember(text, style) {
        val panel = Panel("cell", 0, "text", "", options = JSONObject().put("mode", "markdown").put("content", text))
        PanelProps(panel.key, panel, emptyList(), style.window, ZoneOffset.UTC, style.isDark, host = style.host)
    }
    TextPanel(props, Modifier.fillMaxWidth())
}

private const val MAX_SHOWN = 20_000

@Composable
private fun BigSpark(column: TableColumn, look: CellLook.Spark, row: Int, style: TableStyle) {
    val trend = remember(column, row) { trendOf(column.field.field.values.getOrNull(row)) } ?: return
    val color = column.value(row).color.takeOrElse { column.field.color }.takeOrElse { style.colors.primary }
    Spacer(Modifier.fillMaxWidth().height(96.dp).drawWithCache {
        val chart = sparkGeometry(trend, look, size, style.window, column.field.config.min, column.field.config.max, density)
        onDrawBehind {
            chart.area?.let { drawPath(it, color.copy(alpha = look.fill * color.alpha)) }
            chart.line?.let { drawPath(it, color, style = Stroke(2.dp.toPx())) }
            chart.shapes?.let { drawPath(it, color) }
        }
    })
}

/** Which values of a column to show. None chosen means all. */
@Composable
internal fun FilterChoices(column: TableColumn, count: Int, selected: Set<String>, onSelect: (Set<String>) -> Unit, modifier: Modifier = Modifier) {
    val isQuick = count <= QUICK_ROWS
    val quick = remember(column, count) { if (isQuick) filterChoices(column, count) else null }
    val slow by produceState<List<Pair<String, Int>>?>(null, column, count) {
        if (!isQuick) value = withContext(Dispatchers.Default) { filterChoices(column, count) }
    }
    val query = rememberTextFieldState()
    val colors = MaterialTheme.colorScheme
    val number = remember { NumberFormat.getIntegerInstance() }
    Column(modifier.fillMaxWidth().imePadding()) {
        Row(Modifier.padding(start = 24.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            SheetTitle(stringResource(R.string.dash_table_filter, column.title), Modifier.weight(1f))
            TextButton({ onSelect(emptySet()) }, enabled = selected.isNotEmpty()) { Text(stringResource(R.string.assistant_clear)) }
        }
        val all = if (isQuick) quick else slow
        if (all == null) {
            Loading(Modifier.fillMaxWidth().height(240.dp))
            return@Column
        }
        TextField(
            query, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            placeholder = { Text(stringResource(R.string.dash_table_filter_search)) },
            leadingIcon = { Icon(Icons.Outlined.Search, null) },
            trailingIcon = if (query.text.isEmpty()) null else { { IconButton({ query.clearText() }) { Icon(Icons.Outlined.Clear, stringResource(R.string.browse_clear)) } } },
            lineLimits = TextFieldLineLimits.SingleLine,
            shape = CircleShape,
            colors = TextFieldDefaults.colors(
                focusedContainerColor = colors.surfaceContainerHighest, unfocusedContainerColor = colors.surfaceContainerHighest,
                focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
            ),
        )
        val found = remember(all, query.text.toString()) { searchChoices(all, query.text.toString()) }
        LazyColumn(
            Modifier.weight(1f, fill = false),
            contentPadding = PaddingValues(bottom = 16.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()),
        ) {
            if (found.size > 1 && found.size < all.size) item {
                val isAll = found.all { it.first in selected }
                Choice(stringResource(R.string.dash_table_select_found), number.format(found.size), isAll) {
                    val texts = found.map { it.first }.toSet()
                    onSelect(if (isAll) selected - texts else selected + texts)
                }
                HorizontalDivider(Modifier.padding(horizontal = 24.dp), color = colors.outlineVariant)
            }
            if (found.isEmpty()) item {
                Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.browse_no_match_title), style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant)
                }
            }
            items(found) { (value, times) ->
                Choice(value.ifEmpty { stringResource(R.string.dash_table_empty_value) }, number.format(times), value in selected, isQuiet = value.isEmpty()) {
                    onSelect(if (value in selected) selected - value else selected + value)
                }
            }
        }
    }
}

/** Up to here everything is ready at once, on the main thread. */
internal const val QUICK_ROWS = 500

@Composable
private fun Choice(text: String, count: String, isOn: Boolean, isQuiet: Boolean = false, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(isOn, role = Role.Checkbox) { onToggle() }.heightIn(min = 48.dp).padding(horizontal = 24.dp, vertical = 4.dp),
        Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
    ) {
        Checkbox(isOn, null)
        Text(
            text, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge.copy(fontFeatureSettings = "tnum", textDirection = TextDirection.ContentOrLtr),
            color = if (isQuiet) MaterialTheme.colorScheme.onSurfaceVariant else Color.Unspecified, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        Text(count, style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
