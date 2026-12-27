package io.github.yogevm15.grafana.dashboard.ui

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.ui.markdown.MarkdownBlock
import io.github.yogevm15.grafana.dashboard.field.DisplayField
import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.field.reduce
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.load.PlacedPanel
import io.github.yogevm15.grafana.dashboard.model.Panel
import io.github.yogevm15.grafana.dashboard.model.PanelQuery
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.panels.PANEL_TYPES
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import io.github.yogevm15.grafana.dashboard.vars.Interpolator
import io.github.yogevm15.grafana.dashboard.vars.replaceAll
import io.github.yogevm15.grafana.util.ExternalLinks
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import io.github.yogevm15.grafana.assistant.ui.markdown.Block as MarkdownPart

/** Another app gets a text only up to about this length. */
private const val MAX_SHARED = 100_000

/** What is behind a panel: its data as a table, the numbers of each series, and the queries. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ColumnScope.Inspect(placed: PlacedPanel, env: PanelEnv) {
    val state by remember(placed.id) { env.controller.panel(placed.id) }.collectAsStateWithLifecycle()
    val frames = pictureOf(placed, state, env)?.let { if (it.isMissing) emptyList() else it.frames }
    var page by rememberSaveable { mutableIntStateOf(0) }
    val title = env.title(placed).ifEmpty { stringResource(R.string.dash_shell_panel_untitled) }
    Column(Modifier.fillMaxHeight(0.95f)) {
        Row(Modifier.padding(end = 12.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            SheetTitle(title, Modifier.weight(1f), below = 0.dp)
            if (frames?.any { it.rows > 0 } == true) Export(title, frames, env)
        }
        val pages = listOf(R.string.dash_shell_data, R.string.dash_shell_statistics, R.string.dash_shell_query)
        Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp), Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
            pages.forEachIndexed { i, label ->
                ToggleButton(
                    i == page, onCheckedChange = { page = i }, Modifier.weight(1f).semantics { role = Role.RadioButton },
                    shapes = when (i) {
                        0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                        pages.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                        else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                    },
                ) { Text(stringResource(label), maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth().padding(top = 12.dp)) {
            when {
                page == 2 -> Queries(placed, state.frames.orEmpty(), env.scoped(placed))
                frames == null && state.problem == null -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
                frames == null || frames.none { it.rows > 0 } -> Box(Modifier.fillMaxSize(), Alignment.Center) {
                    Text(stringResource(R.string.dash_shell_no_data), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                page == 0 -> Data(placed, frames, env)
                else -> Statistics(frames)
            }
        }
    }
}

@Composable
private fun Export(title: String, frames: List<DisplayFrame>, env: PanelEnv) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) scope.launch(Dispatchers.IO) {
            try {
                context.contentResolver.openOutputStream(uri)?.use { it.write(toCsv(frames, env.zone).toByteArray()) }
            } catch (_: IOException) {
                // The place that was picked is full or gone; Android shows an empty file there.
            }
        }
    }
    IconButton(onClick = {
        scope.launch {
            val text = withContext(Dispatchers.Default) { toCsv(frames, env.zone) }
            // Cut at a line, so that what arrives is still a table.
            ExternalLinks.share(context, title, if (text.length <= MAX_SHARED) text else text.take(MAX_SHARED).substringBeforeLast('\n'))
        }
    }) { Icon(Icons.Rounded.Share, stringResource(R.string.dash_shell_share_csv)) }
    IconButton(onClick = {
        try {
            save.launch(title.replace(Regex("[^\\p{L}\\p{N} ._-]"), "_").take(80).ifBlank { "data" } + ".csv")
        } catch (_: ActivityNotFoundException) {
            // Some devices have no app to pick a place with. Sharing still works.
        }
    }) { Icon(Icons.Rounded.Download, stringResource(R.string.dash_shell_save_csv)) }
}

@Composable
private fun Data(placed: PlacedPanel, frames: List<DisplayFrame>, env: PanelEnv) {
    val table = PANEL_TYPES["table"] ?: return
    var index by rememberSaveable { mutableIntStateOf(0) }
    val frame = frames.getOrElse(index) { frames.first() }
    Column {
        if (frames.size > 1) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 24.dp), Arrangement.spacedBy(8.dp)) {
                frames.take(200).forEachIndexed { i, f ->
                    FilterChip(
                        f === frame, onClick = { index = i },
                        label = { Text(frameName(f, i), Modifier.widthIn(max = 220.dp), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    )
                }
            }
        }
        val props = remember(frame, env) {
            PanelProps(
                id = "inspect:${placed.id}", panel = Panel("inspect", placed.panel.id, "table", "", fieldConfig = placed.panel.fieldConfig),
                frames = listOf(frame), window = env.controller.state.value.window, zone = env.zone, isDark = env.isDark,
                interpolator = env.scoped(placed), isExpanded = true, host = env.host,
            )
        }
        table.view(props, Modifier.weight(1f).fillMaxWidth())
    }
}

private fun frameName(frame: DisplayFrame, index: Int): String =
    frame.fields.singleOrNull { it.type == FieldType.NUMBER }?.name ?: frame.name?.ifBlank { null } ?: frame.frame.refId?.ifBlank { null } ?: "${index + 1}"

private class Summary(val field: DisplayField, val least: String, val mean: String, val most: String, val last: String)

@Composable
private fun Statistics(frames: List<DisplayFrame>) {
    val work = LocalFieldWork.current
    val summaries by produceState<List<Summary>?>(null, frames) {
        value = withContext(work) {
            frames.flatMap { it.fields }.filter { it.type == FieldType.NUMBER }.take(300).map { f ->
                fun shown(calc: String) = f.display(reduce(f.field, calc)).full.ifEmpty { "–" }
                Summary(f, shown("min"), shown("mean"), shown("max"), shown("lastNotNull"))
            }
        }
    }
    LazyColumn(
        Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Text(
                stringResource(R.string.dash_shell_size, frames.size, frames.sumOf { it.rows }), Modifier.padding(horizontal = 8.dp),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        itemsIndexed(summaries.orEmpty()) { _, s ->
            Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.padding(16.dp), Arrangement.spacedBy(10.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (s.field.color.isSpecified) Box(Modifier.size(10.dp).background(s.field.color, CircleShape))
                        Text(s.field.name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    Row(Modifier.fillMaxWidth()) {
                        Figure(R.string.dash_shell_min, s.least)
                        Figure(R.string.dash_shell_mean, s.mean)
                        Figure(R.string.dash_shell_max, s.most)
                        Figure(R.string.dash_shell_last, s.last)
                    }
                }
            }
        }
    }
}

@Composable
private fun RowScope.Figure(label: Int, value: String) = Column(Modifier.weight(1f)) {
    Text(stringResource(label), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    Text(
        value, style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"), maxLines = 1,
        overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Start,
    )
}

/** A query in the language of its data source. */
internal data class QueryText(val refId: String, val language: String, val text: String)

/** As the data source ran them, or as written with variables filled in when it doesn't say. */
internal fun queryTexts(
    queries: List<PanelQuery>, frames: List<Frame>, interpolator: Interpolator,
): List<QueryText> = queries.filter { !it.isHidden }.map { query ->
    val executed = frames.firstOrNull { it.refId == query.refId && !it.meta.executedQuery.isNullOrBlank() }?.meta?.executedQuery
    val (key, language) = LANGUAGES.firstOrNull { (key, _) -> query.model.text(key) != null } ?: (null to "json")
    val isLoki = query.dataSource?.type == "loki"
    val written = if (key != null) interpolator.replace(query.model.text(key).orEmpty()) else (interpolator.replaceAll(query.model) as JSONObject).toString(2)
    QueryText(query.refId, if (isLoki) "logql" else if (executed != null && key == null) "" else language, (executed ?: written).trim())
}

private val LANGUAGES = listOf("expr" to "promql", "rawSql" to "sql", "query" to "", "queryText" to "", "target" to "", "expression" to "")

@Composable
private fun Queries(placed: PlacedPanel, frames: List<Frame>, interpolator: Interpolator) {
    val queries = remember(placed, frames, interpolator) { queryTexts(placed.panel.queries, frames, interpolator) }
    LazyColumn(
        Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (queries.isEmpty()) item {
            Text(
                stringResource(R.string.dash_shell_no_queries), Modifier.heightIn(min = 48.dp).padding(8.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        itemsIndexed(queries) { _, query ->
            Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(4.dp)) {
                Text(
                    stringResource(R.string.dash_shell_query_named, query.refId), Modifier.padding(start = 8.dp, top = 8.dp),
                    style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                MarkdownBlock(MarkdownPart.Code(query.language, query.text))
            }
        }
    }
}
