package io.github.yogevm15.grafana.dashboard.panels.trace

import android.text.BidiFormatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.UnfoldLess
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material.icons.rounded.ZoomOut
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.ui.LocalContentActions
import io.github.yogevm15.grafana.assistant.ui.markdown.CopyButton
import io.github.yogevm15.grafana.dashboard.chart.tabular
import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.field.FieldEnv
import io.github.yogevm15.grafana.dashboard.field.processFields
import io.github.yogevm15.grafana.dashboard.field.textOf
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import io.github.yogevm15.grafana.dashboard.panels.content.ListHint
import io.github.yogevm15.grafana.dashboard.panels.content.Loadable
import io.github.yogevm15.grafana.dashboard.panels.content.ProblemHint
import io.github.yogevm15.grafana.dashboard.panels.content.fadingEdge
import io.github.yogevm15.grafana.dashboard.panels.content.finiteHeight
import io.github.yogevm15.grafana.dashboard.panels.matrix.rememberPrepared
import io.github.yogevm15.grafana.dashboard.panels.matrix.rememberReveal
import io.github.yogevm15.grafana.dashboard.panels.table.TablePanel
import io.github.yogevm15.grafana.dashboard.query.TRACE_SOURCES
import io.github.yogevm15.grafana.dashboard.query.traceById
import io.github.yogevm15.grafana.ui.components.Loading
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun DisplayFrame.has(name: String) = fields.any { it.field.name == name }

/** One trace with all its spans, or traces to choose from. */
@Composable
fun TracePanel(props: PanelProps, modifier: Modifier = Modifier) {
    val frame = props.frames.firstOrNull { it.has("spanID") && it.rows > 0 }
    val list = props.frames.firstOrNull { it.has("traceID") && it.rows > 0 }
    val canLoad = props.host.rest != null && list?.frame?.meta?.let { it.dataSourceUid != null && it.dataSourceType in TRACE_SOURCES } == true
    // Of a trace that is picked from a list, or that another one refers to.
    var opened by rememberSaveable { mutableStateOf<String?>(null) }
    val open = opened
    val onTrace: ((String) -> Unit)? = if (canLoad) ({ opened = it }) else null
    when {
        list != null && open != null && canLoad -> key(open) { Other(props, list, open, modifier, onTrace) { opened = null } }
        frame != null -> {
            val trace = rememberPrepared(frame.rows * 20, frame) { listOfNotNull(Trace.of(frame)) } ?: return
            if (trace.isEmpty()) NoTrace(modifier) else key(trace[0].id) { TraceView(trace[0], props, modifier, null, onTrace) }
        }
        list != null && canLoad -> TraceList(list, modifier) { opened = it }
        props.frames.any { it.rows > 0 } -> TablePanel(props, modifier)
        else -> NoTrace(modifier)
    }
}

@Composable
private fun NoTrace(modifier: Modifier) = ListHint(Icons.Rounded.AccountTree, stringResource(R.string.dash_trace_none), modifier)

/** A trace that isn't part of the data of the panel. */
@Composable
private fun Other(props: PanelProps, list: DisplayFrame, id: String, modifier: Modifier, onTrace: ((String) -> Unit)?, onBack: () -> Unit) {
    val rest = props.host.rest ?: return
    val meta = list.frame.meta
    var loaded by remember { mutableStateOf(Loadable<List<Trace>>()) }
    var attempt by remember { mutableStateOf(0) }
    LaunchedEffect(attempt) {
        if (loaded.value != null) return@LaunchedEffect
        loaded = try {
            Loadable(withContext(Dispatchers.Default) {
                val frames = traceById(rest, meta.dataSourceType!!, meta.dataSourceUid!!, id)
                val fields = FieldEnv(props.isDark, props.zone, props.interpolator, props.window.from, props.window.to, props.panel.type)
                listOfNotNull(processFields(frames, props.panel.fieldConfig, fields).firstOrNull()?.let(Trace::of))
            })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Loadable(problem = e)
        }
    }
    BackHandler(props.isExpanded, onBack)
    val trace = loaded.value?.firstOrNull()
    if (trace != null) TraceView(trace, props, modifier, onBack, onTrace)
    else Column(modifier.finiteHeight()) {
        IconButton(onBack, Modifier.padding(start = 4.dp)) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.action_back)) }
        val problem = loaded.problem
        when {
            problem != null -> ProblemHint(problem, { loaded = Loadable(); attempt++ })
            loaded.value != null -> NoTrace(Modifier)
            else -> Loading(Modifier.fillMaxSize())
        }
    }
}

@Composable
private fun TraceView(trace: Trace, props: PanelProps, modifier: Modifier, onBack: (() -> Unit)?, onTrace: ((String) -> Unit)?) {
    val options = props.panel.options
    val preset = remember(options) { options.obj("spanFilters") }
    val conditions = remember(preset, props.interpolator) { SpanFilter.conditions(preset) { props.interpolator.replace(it) } }
    val scheme = MaterialTheme.colorScheme
    val colors = remember(props.isDark, scheme.surfaceContainerLow) { serviceColors(props.isDark, scheme.surfaceContainerLow) }
    val path = remember(trace) { criticalPath(trace) }
    val zoom = remember(trace) { Zoom(trace.duration.coerceAtLeast(1e-6)) }
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    // What is closed or picked goes by its place, which stays the same as long as it's the same trace.
    var closed by rememberSaveable { mutableStateOf<List<Int>>(emptyList()) }
    var service by rememberSaveable { mutableStateOf<String?>(null) }
    var onlyErrors by rememberSaveable { mutableStateOf(false) }
    var onlyPath by rememberSaveable { mutableStateOf(preset?.optBoolean("criticalPathOnly") == true) }
    var usesPreset by rememberSaveable { mutableStateOf(true) }
    var picked by rememberSaveable { mutableStateOf(-1) }
    val query = rememberTextFieldState()
    val words = if (props.isExpanded) query.text.toString().trim().split(' ').filter { it.isNotEmpty() } else emptyList()
    val filter = remember(words, service, onlyErrors, onlyPath, usesPreset, conditions, props.isExpanded) {
        val own = conditions.takeIf { usesPreset }.orEmpty()
        if (props.isExpanded) SpanFilter(words, service, onlyErrors, onlyPath, own) else SpanFilter(onlyPath = onlyPath, conditions = own)
    }
    val matches = rememberPrepared(if (filter.words.isEmpty() && filter.conditions.isEmpty()) 0 else trace.spans.size * 20, trace, filter) {
        listOf(if (filter.isEmpty) null else BooleanArray(trace.spans.size) { filter.matches(trace, it, path) })
    }?.firstOrNull()?.takeIf { it.size == trace.spans.size }
    val rows = remember(trace, closed, matches) { visibleSpans(trace, closed.toSet(), matches, preset?.optBoolean("matchesOnly") == true) }

    val focused = remember(trace) { options.text("focusedSpanId")?.let { props.interpolator.replace(it) }?.let { id -> trace.spans.indexOfFirst { it.id == id } } ?: -1 }
    val list = rememberLazyListState((rows.indexOf(focused) - 1).coerceAtLeast(0))
    fun goTo(index: Int) {
        // It may be inside something closed.
        val above = generateSequence(trace.spans[index].parent) { trace.spans[it].parent }.takeWhile { it >= 0 }.toSet()
        if (closed.any { it in above }) closed = closed - above
        val now = visibleSpans(trace, closed.toSet(), matches, false)
        scope.launch { list.animateScrollToItem((now.indexOf(index) - 1).coerceAtLeast(0)) }
    }
    var lastError by remember(trace) { mutableStateOf(-1) }
    val nextError = {
        lastError = trace.errors.firstOrNull { it > lastError } ?: trace.errors.first()
        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
        goTo(lastError)
    }

    val reveal = rememberReveal()
    BoxWithConstraints(modifier.finiteHeight()) {
        val isWide = maxWidth >= 600.dp
        val style = remember(trace, colors, path, zoom, isWide) { RowStyle(trace, colors, path, zoom, isWide) }
        CompositionLocalProvider(LocalReveal provides reveal) {
            Column(Modifier.fillMaxSize()) {
                if (!options.optBoolean("hideHeaderDetails") || onBack != null) Header(trace, style, props, onBack, nextError)
                if (props.isExpanded) {
                    SearchField(query, stringResource(R.string.dash_trace_search_spans))
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), Arrangement.spacedBy(8.dp),
                        Alignment.CenterVertically,
                    ) {
                        val inner = remember(trace) { trace.spans.indices.filter { trace.spans[it].depth > 0 && trace.hasChildren(it) } }
                        if (inner.isNotEmpty()) IconButton({ closed = if (closed.isEmpty()) inner else emptyList() }, enabled = filter.isEmpty) {
                            Icon(
                                if (closed.isEmpty()) Icons.Rounded.UnfoldLess else Icons.Rounded.UnfoldMore,
                                stringResource(if (closed.isEmpty()) R.string.dash_trace_close_all else R.string.dash_trace_open_all),
                            )
                        }
                        if (conditions.isNotEmpty()) FilterChip(usesPreset, { usesPreset = !usesPreset }, { Text(stringResource(R.string.dash_trace_preset)) })
                        if (trace.errors.isNotEmpty()) FilterChip(onlyErrors, { onlyErrors = !onlyErrors }, { Text(stringResource(R.string.dash_trace_only_errors)) })
                        FilterChip(onlyPath, { onlyPath = !onlyPath }, { Text(stringResource(R.string.dash_trace_path)) })
                        if (trace.services.size > 1) trace.services.forEach {
                            FilterChip(
                                service == it.name, { service = if (service == it.name) null else it.name }, { Text("${it.name} ${it.spans}") },
                                leadingIcon = { Spacer(Modifier.size(10.dp).background(colors[it.index % colors.size], CircleShape)) },
                            )
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                    if (isWide) Spacer(Modifier.weight(NAMES))
                    Column(Modifier.weight(1 - NAMES)) {
                        if (trace.spans.size > 1) Box {
                            Overview(style, rows, list, Modifier.fillMaxWidth().height(if (props.isExpanded) 52.dp else 32.dp)) { row ->
                                scope.launch { list.animateScrollToItem((row - 1).coerceAtLeast(0)) }
                            }
                            if (zoom.isZoomed) FilledTonalIconButton({ zoom.show(0.0, Double.MAX_VALUE) }, Modifier.align(Alignment.CenterEnd).size(40.dp)) {
                                Icon(Icons.Rounded.ZoomOut, stringResource(R.string.dash_trace_zoom_out))
                            }
                        }
                        TimeAxis(style, Modifier.fillMaxWidth().padding(top = 4.dp))
                    }
                }
                if (rows.isEmpty()) ListHint(Icons.Rounded.Search, stringResource(R.string.browse_no_match_title), Modifier.weight(1f))
                else LazyColumn(Modifier.weight(1f).fillMaxWidth().fadingEdge { list.canScrollForward }.timeGrid(style), list, PaddingValues(bottom = 12.dp)) {
                    items(rows.size, key = { rows[it] }, contentType = { 0 }) { at ->
                        val index = rows[at]
                        val isOpen = index !in closed
                        SpanRow(
                            style, index, isOpen, isQuiet = matches != null && !matches[index], isFocused = index == if (lastError >= 0) lastError else focused,
                            onToggle = if (matches != null || !trace.hasChildren(index)) null else ({
                                closed = if (isOpen) closed + index else closed - index
                                haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                            }),
                            onOpen = { picked = index },
                        )
                    }
                }
            }
        }
        if (picked in trace.spans.indices) {
            val at = rows.indexOf(picked)
            SpanSheet(
                style, picked, props.host, { picked = -1 }, onPrevious = if (at > 0) ({ picked = rows[at - 1] }) else null,
                onNext = if (at >= 0 && at < rows.lastIndex) ({ picked = rows[at + 1] }) else null, onGo = { picked = it; goTo(it) }, onTrace,
            )
        }
    }
}

/** What the trace is about, and how it went. */
@Composable
private fun Header(trace: Trace, style: RowStyle, props: PanelProps, onBack: (() -> Unit)?, onNextError: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val copy = LocalContentActions.current.copy
    val root = trace.root
    Row(Modifier.fillMaxWidth().padding(start = if (onBack == null) 16.dp else 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.action_back)) }
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.padding(end = 8.dp).size(8.dp).background(style.color(root), CircleShape))
                Text(
                    root.service, Modifier.padding(end = 6.dp).weight(1f, fill = false), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    root.operation.ifEmpty { trace.id }, Modifier.weight(2f, fill = false), style = MaterialTheme.typography.titleSmall, maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val time = remember(trace, props.zone) {
                val at = Instant.ofEpochMilli(trace.start.toLong()).atZone(props.zone)
                DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM).format(at)
            }
            Text(
                listOf(
                    lengthText(trace.duration), time, pluralStringResource(R.plurals.dash_trace_spans, trace.spans.size, trace.spans.size),
                    pluralStringResource(R.plurals.dash_trace_services, trace.services.size, trace.services.size),
                ).joinToString(" · ") { BidiFormatter.getInstance().unicodeWrap(it.replace(' ', '\u00A0')) },
                Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodySmall.tabular, color = colors.onSurfaceVariant, maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (props.isExpanded) Text(
                trace.id, style = MaterialTheme.typography.bodySmall.tabular.copy(textDirection = TextDirection.Ltr), color = colors.onSurfaceVariant, maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis,
            )
        }
        if (trace.errors.isNotEmpty()) {
            val label = pluralStringResource(R.plurals.dash_trace_errors, trace.errors.size, trace.errors.size)
            Surface(
                onNextError, Modifier.padding(start = 8.dp).minimumInteractiveComponentSize().semantics { contentDescription = label }, shape = CircleShape,
                color = colors.errorContainer, contentColor = colors.onErrorContainer,
            ) {
                Row(Modifier.padding(horizontal = 10.dp, vertical = 5.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Error, null, Modifier.size(16.dp))
                    Text("${trace.errors.size}", style = MaterialTheme.typography.labelLarge.tabular)
                }
            }
        }
        CopyButton(stringResource(R.string.dash_trace_copy_id)) { copy(trace.id) }
    }
}

/** Traces that a search found. Each opens. */
@Composable
private fun TraceList(frame: DisplayFrame, modifier: Modifier, onOpen: (String) -> Unit) {
    fun field(vararg names: String) = names.firstNotNullOfOrNull { name -> frame.fields.firstOrNull { it.field.name == name } }
    val ids = field("traceID") ?: return
    val names = field("traceName")
    val services = field("traceService")
    val lengths = field("traceDuration", "duration")
    val times = field("startTime")
    val longest = remember(frame) { lengths?.field?.numbers?.filter { it.isFinite() }?.maxOrNull()?.takeIf { it > 0 } ?: 1.0 }
    val colors = MaterialTheme.colorScheme
    val list = rememberLazyListState()
    LazyColumn(modifier.finiteHeight().fadingEdge { list.canScrollForward }, list, PaddingValues(bottom = 12.dp)) {
        items((0 until frame.rows).toList()) { row ->
            val part = ((lengths?.field?.numbers?.getOrNull(row) ?: 0.0) / longest).takeIf { it.isFinite() }?.coerceIn(0.0, 1.0)?.toFloat() ?: 0f
            Column(
                Modifier.fillMaxWidth().clickable { onOpen(textOf(ids.field.values.getOrNull(row))) }.heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                Arrangement.Center,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        names?.at(row)?.full?.ifEmpty { null } ?: textOf(ids.field.values.getOrNull(row)), Modifier.weight(1f), fontWeight = FontWeight.Medium,
                        style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    if (lengths != null) Text(
                        lengths.at(row).full, Modifier.padding(start = 12.dp),
                        style = MaterialTheme.typography.labelLarge.tabular.copy(textDirection = TextDirection.Ltr),
                    )
                }
                Text(
                    listOfNotNull(services?.at(row)?.full?.ifEmpty { null }, times?.at(row)?.full).joinToString(" · "), Modifier.padding(top = 1.dp, bottom = 6.dp),
                    style = MaterialTheme.typography.bodySmall.tabular, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.fillMaxWidth().height(3.dp).drawBehind {
                    val width = size.width * part
                    drawRoundRect(colors.outlineVariant, alpha = 0.4f, cornerRadius = CornerRadius(size.height / 2))
                    drawRoundRect(
                        colors.primary, Offset(if (layoutDirection == LayoutDirection.Rtl) size.width - width else 0f, 0f), Size(width, size.height),
                        CornerRadius(size.height / 2),
                    )
                })
            }
        }
    }
}
