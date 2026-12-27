package io.github.yogevm15.grafana.dashboard.panels.community

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.assistant.engine.strings
import io.github.yogevm15.grafana.assistant.ui.chart.fullTime
import io.github.yogevm15.grafana.dashboard.chart.TooltipRow
import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.field.ResolvedLink
import io.github.yogevm15.grafana.dashboard.field.namedColor
import io.github.yogevm15.grafana.dashboard.field.parseTime
import io.github.yogevm15.grafana.dashboard.field.textOf
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import io.github.yogevm15.grafana.dashboard.panels.category.Note
import io.github.yogevm15.grafana.dashboard.panels.matrix.Picked
import io.github.yogevm15.grafana.dashboard.panels.matrix.Tip
import io.github.yogevm15.grafana.dashboard.panels.matrix.axisStyle
import io.github.yogevm15.grafana.dashboard.panels.matrix.drawAxisLabels
import io.github.yogevm15.grafana.dashboard.panels.matrix.durationText
import io.github.yogevm15.grafana.dashboard.panels.matrix.orElse
import io.github.yogevm15.grafana.dashboard.panels.matrix.pointing
import io.github.yogevm15.grafana.dashboard.panels.matrix.rememberPrepared
import io.github.yogevm15.grafana.dashboard.panels.matrix.rememberReveal
import io.github.yogevm15.grafana.dashboard.panels.matrix.timeAxis
import io.github.yogevm15.grafana.dashboard.panels.stat.label
import io.github.yogevm15.grafana.dashboard.query.TimeWindow
import org.json.JSONObject

/** Something that began and maybe ended. */
internal class Task(
    val name: String, val group: String?, val start: Long?, val end: Long?, val color: Color, val details: List<Pair<String, String>>, val links: () -> List<ResolvedLink>,
)

internal class Tasks(val all: List<Task>, val groups: List<String>, /** The time shown goes by the tasks instead of the dashboard. */ val fitsTasks: Boolean, val isSortedByName: Boolean, val isDescending: Boolean) {
    /** The lines from top to bottom, one for each name. */
    fun rows(group: String?, window: TimeWindow): List<List<Task>> {
        val shown = all.filter { t ->
            (group == null || t.group == group) && (fitsTasks || (t.start ?: Long.MIN_VALUE) <= window.to && (t.end ?: Long.MAX_VALUE) >= window.from)
        }
        val order: Comparator<Task> = if (isSortedByName) compareBy(String.CASE_INSENSITIVE_ORDER) { it.name } else compareBy { it.start ?: Long.MIN_VALUE }
        return shown.sortedWith(if (isDescending) order.reversed() else order).groupBy { it.name }.values.toList()
    }

    fun window(tasks: List<Task>, window: TimeWindow): TimeWindow {
        if (!fitsTasks && groups.isEmpty()) return window
        val from = tasks.mapNotNull { it.start }.minOrNull() ?: return window
        val to = tasks.maxOf { it.end ?: window.to }
        return if (to > from) TimeWindow(from, to) else window
    }
}

/** Null when the data has no names with a start and an end. */
internal fun tasksOf(frame: DisplayFrame, options: JSONObject, isDark: Boolean): Tasks? {
    val names = frame.field(options.text("textField"), FieldType.STRING) ?: return null
    val times = frame.fields.filter { it.type == FieldType.TIME }
    val starts = options.text("startField")?.let { frame.field(it) ?: return null } ?: times.firstOrNull() ?: return null
    val ends = options.text("endField")?.let { frame.field(it) ?: return null } ?: times.firstOrNull { it !== starts } ?: return null
    val groups = options.text("groupByField")?.let(frame::field)
    val colorField = options.text("colorByField")?.let(frame::field) ?: names
    val colors = options.arr("colors")?.objects().orEmpty().associate { it.text("text").orEmpty() to namedColor(it.text("color"), isDark) }
    val green = namedColor("green", isDark)
    val details = options.arr("labelFields")?.strings().orEmpty().mapNotNull(frame::field)
    fun time(v: Any?): Long? = when (v) {
        is Number -> v.toLong().takeIf { it > 0 }
        is String -> parseTime(v).takeIf { it.isFinite() }?.toLong()
        else -> null
    }
    val all = List(frame.rows) { row ->
        Task(
            names.at(row).full, groups?.at(row)?.full, time(starts.field.values.getOrNull(row)), time(ends.field.values.getOrNull(row)),
            colors[textOf(colorField.field.values.getOrNull(row))]?.orElse(green) ?: green,
            details.map { it.name to it.at(row).full }.filter { it.second.isNotEmpty() },
        ) { names.links(row) }
    }
    val trial = options.obj("experiments")?.takeIf { it.optBoolean("enabled") }
    return Tasks(
        all.filter { it.start != null || it.end != null }, if (groups == null) emptyList() else all.mapNotNull { it.group }.distinct(),
        trial?.optBoolean("lockToExtents") == true, options.text("sortBy") == "text", options.text("sortOrder") == "desc",
    )
}

/** When tasks ran, as bars below their names. */
@Composable
fun GanttPanel(props: PanelProps, modifier: Modifier = Modifier) {
    val options = props.panel.options
    val frame = props.frames.firstOrNull() ?: return Note(stringResource(R.string.dash_community_gantt_missing), modifier)
    val prepared = rememberPrepared(frame.rows * frame.fields.size, frame, options, props.isDark) { listOf(tasksOf(frame, options, props.isDark)) } ?: return
    val tasks = prepared[0] ?: return Note(stringResource(R.string.dash_community_gantt_missing), modifier)
    var chosen by rememberSaveable(props.id) { mutableStateOf<String?>(null) }
    val group = tasks.groups.firstOrNull { it == chosen } ?: tasks.groups.firstOrNull()
    val rows = remember(tasks, group, props.window) { tasks.rows(group, props.window) }
    val description = stringResource(R.string.dash_community_gantt_description, rows.take(20).joinToString { it.first().name })
    Column(modifier) {
        if (tasks.groups.isNotEmpty()) LazyRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(tasks.groups.size) { i -> FilterChip(tasks.groups[i] == group, { chosen = tasks.groups[i] }, { Text(tasks.groups[i].ifEmpty { "–" }, maxLines = 1) }) }
        }
        if (rows.isEmpty()) return@Column Note(stringResource(R.string.dash_community_gantt_none), Modifier.weight(1f))
        val window = remember(rows, props.window) { tasks.window(rows.flatten(), props.window) }
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().semantics { contentDescription = description }) {
                val hasNames = options.optBoolean("showYAxis", true)
                val density = LocalDensity.current
                val text = with(density) { MaterialTheme.typography.labelMedium.lineHeight.toDp() }
                val style = axisStyle()
                val axisHeight = with(density) { style.lineHeight.toDp() } + 4.dp
                val measurer = rememberTextMeasurer(16)
                val labels = remember(window, props.zone, style, maxWidth) {
                    with(density) { timeAxis(measurer, style, window.from, window.to, props.zone, 0f, maxWidth.toPx(), 20.dp.toPx()) }
                }
                val least = if (hasNames) text + 22.dp else 26.dp
                val each = ((maxHeight - axisHeight) / rows.size).coerceIn(least, least * 1.7f)
                Column {
                    Bars(rows, window, props, labels.map { it.at }, if (hasNames) text else 0.dp, each, Modifier.weight(1f))
                    Spacer(Modifier.fillMaxWidth().height(axisHeight).drawBehind { drawAxisLabels(labels, 4.dp.toPx()) })
                }
            }
        }
    }
}

@Composable
private fun Bars(rows: List<List<Task>>, window: TimeWindow, props: PanelProps, ticks: List<Float>, nameHeight: Dp, height: Dp, modifier: Modifier) {
    val picked = remember { Picked<Pair<Task, Offset>>() }
    val reveal = rememberReveal()
    LazyColumn(modifier.fillMaxWidth()) {
        items(rows.size, key = { rows[it].first().name }) { i ->
            val row = rows[i]
            Box(Modifier.fillMaxWidth().height(height)) {
                Bar(row, window, props, nameHeight, ticks, reveal, { picked.now?.first }) { task, at ->
                    picked.pick(if (task == null || picked.recent()?.first === task) null else task to at)
                }
                picked.now?.takeIf { it.first in row }?.let { (task, at) -> TaskTip(task, at, props, picked::close) }
            }
        }
    }
}

@Composable
private fun Bar(
    row: List<Task>, window: TimeWindow, props: PanelProps, nameHeight: Dp, ticks: List<Float>, reveal: () -> Float, touched: () -> Task?, onTouch: (Task?, Offset) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val measurer = rememberTextMeasurer(4)
    val style = MaterialTheme.typography.labelMedium.copy(color = scheme.onSurface, fontWeight = FontWeight.Medium)
    val touch by rememberUpdatedState(onTouch)
    val places = remember { arrayOf(emptyList<Pair<Task, ClosedFloatingPointRange<Float>>>()) }
    val span = window.span.coerceAtLeast(1).toDouble()
    fun find(at: Offset, slop: Float) = places[0].filter { (_, x) -> at.x >= x.start - slop && at.x <= x.endInclusive + slop }.minByOrNull { (_, x) -> x.endInclusive - x.start }?.first
    val slop = with(LocalDensity.current) { 16.dp.toPx() }
    Spacer(
        Modifier.fillMaxSize().pointing(
            onTap = { touch(find(it, slop), it) },
            onPoint = { at -> find(at, 0f).let { task -> (task != null && task !== touched()).also { if (it) touch(task, at) } } },
        ).drawWithCache {
            val name = if (nameHeight > 0.dp) measurer.label(this, row.first().name, style.fontSize.toPx(), size.width, style) else null
            val top = nameHeight.toPx() + 2.dp.toPx()
            val bottom = size.height - 6.dp.toPx()
            fun x(t: Long) = ((t - window.from) / span * size.width).coerceIn(0.0, size.width.toDouble()).toFloat()
            val bars = row.map { t -> t to x(t.start ?: window.from)..maxOf(x(t.end ?: window.to), x(t.start ?: window.from) + 3.dp.toPx()) }
            places[0] = bars
            val corner = CornerRadius(minOf(6.dp.toPx(), (bottom - top) / 2))
            onDrawBehind {
                for (t in ticks) drawLine(scheme.outlineVariant.copy(alpha = 0.5f), Offset(t, top), Offset(t, size.height), 1.dp.toPx())
                name?.let { drawText(it, topLeft = Offset.Zero) }
                drawRoundRect(scheme.surfaceContainerHighest.copy(alpha = 0.5f), Offset(0f, top), Size(size.width, bottom - top), corner)
                for ((task, at) in bars) {
                    val width = (at.endInclusive - at.start) * reveal()
                    drawRoundRect(task.color, Offset(at.start, top), Size(width, bottom - top), corner)
                    if (task === touched()) drawRoundRect(scheme.onSurface, Offset(at.start, top), Size(width, bottom - top), corner, Stroke(2.dp.toPx()))
                }
                props.cursor.shownIn(props.id)?.takeIf { it in window.from..window.to }?.let { drawLine(scheme.onSurface.copy(alpha = 0.6f), Offset(x(it), top), Offset(x(it), size.height), 1.dp.toPx()) }
            }
        },
    )
}

@Composable
private fun TaskTip(task: Task, at: Offset, props: PanelProps, onClose: () -> Unit) {
    val links = remember(task) { task.links() }
    val rows = buildList {
        add(TooltipRow(task.name, durationText((task.end ?: props.window.to) - (task.start ?: props.window.from)), task.color, isEmphasized = true))
        task.start?.let { add(TooltipRow(stringResource(R.string.dash_community_gantt_start), fullTime(it, 0, props.zone))) }
        task.end?.let { add(TooltipRow(stringResource(R.string.dash_community_gantt_end), fullTime(it, 0, props.zone))) }
        task.details.forEach { (name, text) -> add(TooltipRow(name, text)) }
    }
    Tip(null, rows, at, onClose, links, { props.open(task.name, links) })
}
