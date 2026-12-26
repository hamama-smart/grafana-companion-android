package io.github.yogevm15.grafana.assistant.ui.chart

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.OpenInFull
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.engine.ChartData
import io.github.yogevm15.grafana.assistant.engine.ChartSpec
import io.github.yogevm15.grafana.assistant.engine.ChartType
import io.github.yogevm15.grafana.assistant.engine.FieldKind
import io.github.yogevm15.grafana.assistant.engine.QueryFailedException
import io.github.yogevm15.grafana.assistant.engine.Series
import io.github.yogevm15.grafana.assistant.engine.ValueFormat
import io.github.yogevm15.grafana.assistant.ui.LocalContentActions
import io.github.yogevm15.grafana.assistant.ui.markdown.TableLayout
import io.github.yogevm15.grafana.data.UnauthorizedException
import java.time.ZoneId
import kotlin.math.abs
import kotlinx.coroutines.CancellationException

private sealed interface Load {
    data object Running : Load
    data class Done(val data: ChartData) : Load
    data object SignedOut : Load
    /** [message] is the data source's; null when Grafana couldn't be reached. */
    data class Failed(val message: String?) : Load
}

private class Loader(val load: Load, val again: () -> Unit)

@Composable
private fun rememberChart(spec: ChartSpec): Loader {
    val actions = LocalContentActions.current
    var attempt by remember { mutableIntStateOf(0) }
    val load by produceState<Load>(Load.Running, spec, attempt) {
        value = Load.Running
        value = try {
            Load.Done(actions.chartData(spec, attempt > 0))
        } catch (e: CancellationException) {
            throw e
        } catch (_: UnauthorizedException) {
            Load.SignedOut
        } catch (e: Exception) {
            Load.Failed((e as? QueryFailedException)?.message)
        }
    }
    return Loader(load) { attempt++ }
}

/** Why there is no chart, and what to do about it. */
@Composable
private fun NotLoaded(chart: Loader, signIn: () -> Unit) {
    val signedOut = chart.load == Load.SignedOut
    Column(Modifier.fillMaxWidth().padding(vertical = 24.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
        Text(
            if (signedOut) stringResource(R.string.assistant_error_session)
            else (chart.load as? Load.Failed)?.message ?: stringResource(R.string.assistant_error_offline),
            style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content), textAlign = TextAlign.Center,
        )
        FilledTonalButton(if (signedOut) signIn else chart.again) {
            if (!signedOut) Icon(Icons.Outlined.Refresh, null, Modifier.padding(end = 8.dp).size(18.dp))
            Text(stringResource(if (signedOut) R.string.assistant_sign_in else R.string.assistant_try_again))
        }
    }
}

/**
 * A chart inside an answer. [onLoaded] gets how much taller the card became
 * with its data, so the list can stay in place.
 */
@Composable
fun ChartCard(spec: ChartSpec, modifier: Modifier = Modifier, onEnlarge: () -> Unit = {}, onSignIn: () -> Unit = {}, onLoaded: (Int) -> Unit = {}) {
    val actions = LocalContentActions.current
    val zone = actions.zone()
    val chart = rememberChart(spec)
    var waiting by remember(spec) { mutableIntStateOf(0) }
    val density = LocalDensity.current
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column {
            Header(spec, zone) {
                IconButton({ actions.exploreChart(spec) }) {
                    Icon(Icons.Outlined.Explore, stringResource(R.string.assistant_open_explore), Modifier.size(20.dp))
                }
                if (chart.load is Load.Done) IconButton(onEnlarge) {
                    Icon(Icons.Outlined.OpenInFull, stringResource(R.string.assistant_chart_enlarge), Modifier.size(20.dp))
                }
            }
            Column(
                Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp).onSizeChanged { size ->
                    if (chart.load == Load.Running) waiting = size.height
                    if (chart.load is Load.Done) {
                        actions.chartHeights[spec] = with(density) { size.height.toDp() }
                        if (waiting > 0) onLoaded(size.height - waiting)
                        waiting = 0
                    }
                },
            ) {
                when (val l = chart.load) {
                    // As tall as it was the last time it was on screen.
                    Load.Running -> Box(Modifier.fillMaxWidth().height(actions.chartHeights[spec] ?: 200.dp), Alignment.Center) { CircularProgressIndicator() }
                    is Load.Done -> ChartBody(spec, l.data, zone, Modifier.fillMaxWidth().height(200.dp), LIMIT)
                    else -> NotLoaded(chart, onSignIn)
                }
            }
        }
    }
}

/** A chart on the whole screen. */
@Composable
fun ChartDialog(spec: ChartSpec, onSignIn: () -> Unit, onDismiss: () -> Unit) {
    val zone = LocalContentActions.current.zone()
    val chart = rememberChart(spec)
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val view = LocalView.current
        val light = MaterialTheme.colorScheme.surface.luminance() > 0.5f
        // The dialog is a window of its own, so the icons in the system's bars follow it.
        LaunchedEffect(view, light) {
            val window = (view.parent as? DialogWindowProvider)?.window ?: return@LaunchedEffect
            WindowCompat.getInsetsController(window, view).run {
                isAppearanceLightStatusBars = light
                isAppearanceLightNavigationBars = light
            }
        }
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            BoxWithConstraints(Modifier.safeDrawingPadding()) {
                val height = minOf(maxWidth / 1.3f, maxHeight * 0.65f, 480.dp)
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Header(spec, zone) {
                        IconButton(onDismiss) { Icon(Icons.Outlined.Close, stringResource(R.string.assistant_close)) }
                    }
                    Column(Modifier.padding(16.dp)) {
                        when (val l = chart.load) {
                            Load.Running -> Box(Modifier.fillMaxWidth().height(height), Alignment.Center) { CircularProgressIndicator() }
                            is Load.Done -> ChartBody(spec, l.data, zone, Modifier.fillMaxWidth().height(height), Int.MAX_VALUE)
                            else -> NotLoaded(chart, onSignIn)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Header(spec: ChartSpec, zone: ZoneId, buttons: @Composable () -> Unit) {
    Row(Modifier.padding(start = 16.dp, top = 8.dp, end = 4.dp, bottom = 4.dp)) {
        Column(Modifier.weight(1f).padding(top = 8.dp)) {
            Text(
                spec.title,
                Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMedium.copy(textDirection = TextDirection.Content),
            )
            Text(
                "\u2068${timeRange(spec.from, spec.to, zone)}\u2069",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        buttons()
    }
}

/** Rows of a legend, bars or table shown before "Show all". */
private const val LIMIT = 8

/** More rows than this don't fit on a screen in any useful way. */
private const val MAX_ROWS = 200

/** More lines than this can't be told apart, and take long to draw. */
private const val MAX_LINES = 50

@Composable
private fun ColumnScope.ChartBody(spec: ChartSpec, data: ChartData, zone: ZoneId, plot: Modifier, limit: Int) {
    val series = data.series
    val unit = spec.unit ?: series.firstNotNullOfOrNull { it.unit }
    val format = remember(unit, spec.decimals) { ValueFormat(unit, spec.decimals) }
    val overTime = series.any { it.times.size > 1 && it.times[0] > 1_000_000_000L }
    val noNumbers = series.none { it.finite.isNotEmpty() }
    when {
        data.table == null || (noNumbers && spec.type != ChartType.Table && data.table?.columns?.any { it.kind == FieldKind.Text } != true) -> NoData()
        spec.type == ChartType.Table && overTime && series.size > 1 -> SeriesTable(series, format, limit)
        spec.type == ChartType.Table || noNumbers -> DataTable(data, spec, zone, limit)
        spec.type == ChartType.Stat || spec.type == ChartType.Gauge -> Stats(spec, series, format, unit, limit)
        spec.type == ChartType.PieChart && series.size > 1 -> Pie(spec, series, format)
        (spec.type == ChartType.TimeSeries || spec.type == ChartType.BarChart) && overTime -> TimeSeries(spec, series, format, unit, zone, plot, limit)
        else -> Bars(series, format, limit)
    }
}

@Composable
private fun NoData() = Text(
    stringResource(R.string.assistant_chart_no_data), Modifier.fillMaxWidth().padding(vertical = 24.dp),
    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
)

@Composable
private fun ColumnScope.TimeSeries(
    spec: ChartSpec, series: List<Series>, format: ValueFormat, unit: String?, zone: ZoneId, plot: Modifier, limit: Int,
) {
    val palette = chartColors()
    val lines = remember(series) { series.take(MAX_LINES) }
    // What the legend says is about the chart's time range.
    val inside = remember(lines, spec) { lines.map { it.within(spec.from, spec.to) } }
    if (inside.none { it.finite.isNotEmpty() }) return NoData()
    val colors = remember(lines, palette) { lines.indices.map { palette.of(it, lines.size) } }
    var hidden by remember(series) { mutableStateOf(emptySet<Int>()) }
    val picked = remember(series) { mutableStateOf<Long?>(null) }
    val description = describe(spec, inside, series.size, format)
    TimeSeriesChart(
        lines, colors, hidden, spec.from, spec.to, unit, spec.decimals, spec.stacked, spec.type == ChartType.BarChart, zone,
        { picked.value }, { picked.value = it }, plot.semantics { contentDescription = description },
    )
    Spacer(Modifier.height(12.dp))
    Legend(spec, inside, series.size, format, zone, colors, picked, hidden, limit) { i, on ->
        hidden = if (on) hidden - i else (hidden + i).takeIf { it.size < lines.size } ?: emptySet()
    }
}

/** The series with their values: the latest, or those under the crosshair. */
@Composable
private fun ColumnScope.Legend(
    spec: ChartSpec, series: List<Series>, total: Int, format: ValueFormat, zone: ZoneId, colors: List<Color>,
    picked: State<Long?>, hidden: Set<Int>, limit: Int, onToggle: (Int, Boolean) -> Unit,
) {
    val at = picked.value
    Text(
        at?.let { fullTime(it, spec.to - spec.from, zone) } ?: stringResource(R.string.assistant_chart_latest),
        Modifier.align(Alignment.End),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Limited(total, limit, MAX_LINES) { count ->
        for (i in 0 until count) {
            val s = series[i]
            val v = if (at == null) s.last else s.values.getOrNull(nearestIndex(s.times, at))
            LegendRow(
                s.name, v?.let(format::format) ?: "–", colors[i],
                on = i !in hidden,
                onToggle = if (series.size == 1) null else { on -> onToggle(i, on) },
            )
        }
    }
}

@Composable
private fun LegendRow(name: String, value: String, color: Color, on: Boolean, onToggle: ((Boolean) -> Unit)?) {
    val toggle = if (onToggle == null) Modifier else Modifier.toggleable(on, role = Role.Switch, onValueChange = onToggle)
    Row(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).then(toggle).heightIn(min = if (onToggle == null) 32.dp else 48.dp)
            .alpha(if (on) 1f else 0.45f),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(16.dp, 4.dp).background(color, CircleShape))
        Text(name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(value, style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum", fontWeight = FontWeight.SemiBold, textDirection = TextDirection.Ltr))
    }
}

/** Shows some of [size] rows and a button for the rest, at most [max] in all. */
@Composable
private fun ColumnScope.Limited(size: Int, limit: Int, max: Int = MAX_ROWS, rows: @Composable (Int) -> Unit) {
    var all by rememberSaveable { mutableStateOf(false) }
    val most = minOf(size, max)
    // One hidden row isn't worth a button.
    val cut = !all && most - 1 > limit
    rows(if (cut) limit else most)
    if (cut) TextButton({ all = true }, Modifier.align(Alignment.CenterHorizontally)) {
        Text(if (most == size) stringResource(R.string.assistant_show_all, size) else stringResource(R.string.assistant_show_some, most, size))
    } else if (most < size) Text(
        stringResource(R.string.assistant_showing_some, most, size), Modifier.align(Alignment.CenterHorizontally).padding(top = 8.dp),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun describe(spec: ChartSpec, series: List<Series>, total: Int, format: ValueFormat): String {
    val count = pluralStringResource(R.plurals.assistant_chart_series, total, total)
    val each = series.take(5).filter { it.finite.isNotEmpty() }.map { s ->
        val v = s.finite
        stringResource(R.string.assistant_chart_series_summary, s.name, format.format(v.last()), format.format(v.min()), format.format(v.max()))
    }
    return (listOf(spec.title, count) + each).joinToString(". ")
}

@Composable
private fun ColumnScope.Bars(series: List<Series>, format: ValueFormat, limit: Int) {
    val color = MaterialTheme.colorScheme.primary
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    val max = series.maxOf { abs(it.last ?: 0.0) }.takeIf { it > 0 } ?: 1.0
    val grow = remember { Animatable(0f) }
    LaunchedEffect(Unit) { grow.animateTo(1f, tween(500)) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 8.dp)) {
        this@Bars.Limited(series.size, limit) { count ->
            series.take(count).forEach { s ->
                Column(Modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(s.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            s.last?.let(format::format) ?: "–",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold, textDirection = TextDirection.Ltr),
                        )
                    }
                    Box(Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(5.dp)).background(track)) {
                        val share = (abs(s.last ?: 0.0) / max).toFloat() * grow.value
                        Box(Modifier.fillMaxWidth(share).height(10.dp).clip(RoundedCornerShape(5.dp)).background(color))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColumnScope.Stats(spec: ChartSpec, series: List<Series>, format: ValueFormat, unit: String?, limit: Int) = Limited(series.size, limit) { count ->
    FlowRow(Modifier.fillMaxWidth().padding(top = 8.dp), Arrangement.spacedBy(24.dp), Arrangement.spacedBy(16.dp)) {
        series.take(count).forEach { s ->
            val share = when (unit) {
                "percent" -> s.last?.div(100)
                "percentunit" -> s.last
                else -> null
            }?.takeIf { spec.type == ChartType.Gauge }?.coerceIn(0.0, 1.0)
            Column(Modifier.widthIn(min = 120.dp).then(if (series.size == 1) Modifier.fillMaxWidth() else Modifier).semantics(mergeDescendants = true) {}) {
                val (number, suffix) = s.last?.let(format::parts) ?: ("–" to "")
                if (series.size > 1) {
                    Text(s.name, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                // A number comes before its unit in every language.
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Row {
                        Text(
                            number, Modifier.alignByBaseline(),
                            style = (if (series.size > 1) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.displayMedium).copy(textDirection = TextDirection.Ltr),
                        )
                        if (suffix.isNotEmpty()) {
                            Text(suffix, Modifier.alignByBaseline().padding(start = 4.dp), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                if (share != null) {
                    Box(Modifier.padding(top = 8.dp).fillMaxWidth().height(10.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
                        Box(Modifier.fillMaxWidth(share.toFloat()).height(10.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary))
                    }
                } else if (s.finite.size > 2) {
                    Sparkline(s, Modifier.padding(top = 8.dp).then(if (series.size == 1) Modifier.fillMaxWidth() else Modifier.width(120.dp)).height(if (series.size == 1) 56.dp else 32.dp))
                }
            }
        }
    }
}

@Composable
private fun Sparkline(s: Series, modifier: Modifier) {
    val color = MaterialTheme.colorScheme.primary
    Canvas(modifier.clearAndSetSemantics {}) {
        val v = s.finite
        val min = v.min()
        val range = (v.max() - min).takeIf { it > 0 } ?: 1.0
        val pad = 4.dp.toPx()
        val path = Path()
        var end = Offset.Zero
        v.forEachIndexed { i, y ->
            end = Offset(pad + (size.width - 2 * pad) * i / (v.size - 1), size.height - pad - ((y - min) / range).toFloat() * (size.height - 2 * pad))
            if (i == 0) path.moveTo(end.x, end.y) else path.lineTo(end.x, end.y)
        }
        drawPath(path, color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawCircle(color, 4.dp.toPx(), end)
    }
}

@Composable
private fun ColumnScope.Pie(spec: ChartSpec, series: List<Series>, format: ValueFormat) {
    val palette = chartColors()
    val other = stringResource(R.string.assistant_chart_other)
    val slices = remember(series, other) {
        val all = series.map { it.name to (it.last ?: 0.0).coerceAtLeast(0.0) }.sortedByDescending { it.second }
        // Slices of nothing are left out, unless there is nothing else.
        val sorted = all.filter { it.second > 0 }.ifEmpty { all }
        // More slices than colors: the smallest are one slice.
        if (sorted.size <= palette.size) sorted else sorted.take(palette.size - 1) + (other to sorted.drop(palette.size - 1).sumOf { it.second })
    }
    val total = slices.sumOf { it.second }.takeIf { it > 0 } ?: 1.0
    fun color(i: Int) = if (slices[i].first == other && i == slices.lastIndex) palette.other else palette.of(i, maxOf(2, slices.size))
    val percent = remember { ValueFormat("percentunit") }
    val description = describe(spec, series, series.size, format)
    val none = MaterialTheme.colorScheme.surfaceContainerHighest
    val sweep = remember { Animatable(0f) }
    LaunchedEffect(Unit) { sweep.animateTo(1f, tween(600)) }
    Canvas(Modifier.padding(vertical = 8.dp).size(168.dp).align(Alignment.CenterHorizontally).semantics { contentDescription = description }) {
        val width = 28.dp.toPx()
        val inset = width / 2
        var start = -90f
        if (slices.all { it.second == 0.0 }) return@Canvas drawCircle(none, (size.width - width) / 2, style = Stroke(width))
        slices.forEachIndexed { i, (_, v) ->
            val angle = (v / total * 360).toFloat()
            val gap = if (slices.size > 1) minOf(1.6f, angle / 3) else 0f
            drawArc(
                color(i), start + gap / 2, ((angle - gap) * sweep.value).coerceAtLeast(0.1f), useCenter = false,
                topLeft = Offset(inset, inset), size = Size(size.width - width, size.height - width), style = Stroke(width),
            )
            start += angle * sweep.value
        }
    }
    slices.forEachIndexed { i, (name, v) ->
        LegendRow(name, "${format.format(v)}  ·  ${percent.format(v / total)}", color(i), on = true, onToggle = null)
    }
}

/** Many series over time don't fit a phone as rows of times: one row per series instead. */
@Composable
private fun ColumnScope.SeriesTable(series: List<Series>, format: ValueFormat, limit: Int) {
    val head = listOf(R.string.assistant_name, R.string.assistant_chart_latest, R.string.assistant_chart_lowest, R.string.assistant_chart_highest).map { stringResource(it) }
    Limited(series.size, limit) { count ->
        TableLayout(count + 1, head.size, Modifier.padding(top = 8.dp)) { r, c ->
            val s = series.getOrNull(r - 1)
            val v = when (c) {
                1 -> s?.last
                2 -> s?.finite?.minOrNull()
                else -> s?.finite?.maxOrNull()
            }
            Cell(if (s == null) head[c] else if (c == 0) s.name else v?.let(format::format) ?: "–", header = s == null, number = c > 0)
        }
    }
}

@Composable
private fun Cell(text: String, header: Boolean, number: Boolean) = Text(
    text,
    style = MaterialTheme.typography.bodyMedium.copy(
        fontWeight = if (header) FontWeight.SemiBold else FontWeight.Normal,
        // The side is the table's, the order of the characters is the text's: "-3 GiB" stays that in Hebrew.
        textAlign = if (number == (LocalLayoutDirection.current == LayoutDirection.Rtl)) TextAlign.Left else TextAlign.Right,
        textDirection = if (number && !header) TextDirection.Ltr else TextDirection.Content,
        fontFeatureSettings = if (number) "tnum" else null,
    ),
)

@Composable
private fun ColumnScope.DataTable(data: ChartData, spec: ChartSpec, zone: ZoneId, limit: Int) {
    val table = data.table ?: return NoData()
    val formats = remember(table, spec) { table.columns.map { ValueFormat(it.unit ?: spec.unit, spec.decimals) } }
    // Newest first, so the rows shown are the ones that matter.
    val reversed = remember(table) {
        table.columns.firstOrNull { it.kind == FieldKind.Time }?.values?.filterIsInstance<Long>()?.let { it.size > 1 && it.last() > it.first() } == true
    }
    Limited(table.rows, limit) { count ->
        TableLayout(count + 1, table.columns.size, Modifier.padding(top = 8.dp)) { r, c ->
            val f = table.columns[c]
            val number = f.kind == FieldKind.Number
            Cell(
                if (r == 0) f.displayName ?: f.name else when (val v = f.values.getOrNull(if (reversed) table.rows - r else r - 1)) {
                    null -> "–"
                    is Double -> formats[c].format(v)
                    is Long -> fullTime(v, 0, zone)
                    else -> v.toString()
                },
                header = r == 0,
                number = number,
            )
        }
    }
}
