package io.github.yogevm15.grafana.dashboard.panels.content

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Notes
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

@Immutable
internal class LogOptions(json: JSONObject, isTable: Boolean) {
    val showTime = json.optBoolean("showTime", isTable)
    val showLabels = json.optBoolean("showLabels")
    val showCommonLabels = json.optBoolean("showCommonLabels")
    val wraps = json.optBoolean("wrapLogMessage")
    val prettifies = json.optBoolean("prettifyLogMessage", wraps)
    val tints = json.optBoolean("syntaxHighlighting", true)
    val hasDetails = json.optBoolean("enableLogDetails", true) && !json.optBoolean("noInteractions")
    val newestFirst = json.text("sortOrder") != "Ascending"
    val dedup = json.text("dedupStrategy") ?: "none"
    val isSmall = json.text("fontSize") == "small"
}

/** More lines than this are read off the main thread. */
private const val QUICK = 2000

/** Reads at once what is quick to read, so that it's there from the first frame; for the rest, the old value stays meanwhile. */
@Composable
private fun <T> prepare(isQuick: Boolean, vararg keys: Any?, block: () -> T): T? {
    if (isQuick) return remember(*keys) { block() }
    return produceState<T?>(null, *keys) { value = withContext(Dispatchers.Default) { block() } }.value
}

@Composable
fun LogsPanel(props: PanelProps, modifier: Modifier = Modifier) {
    val options = remember(props.panel.options) { LogOptions(props.panel.options, isTable = props.panel.type == "logstable") }
    val isQuick = props.frames.sumOf { it.rows } <= QUICK
    val list = prepare(isQuick, props.frames, options) {
        // Asked for here because it may take a while.
        readLogs(props.frames, options.newestFirst, options.dedup).also { if (options.showLabels || options.showCommonLabels) it.common }
    } ?: return
    if (list.rows.isEmpty()) {
        ListHint(Icons.AutoMirrored.Outlined.Notes, stringResource(R.string.dash_content_logs_empty), modifier)
        return
    }
    val query = rememberTextFieldState()
    var level by rememberSaveable { mutableStateOf<LogLevel?>(null) }
    var wraps by rememberSaveable(options.wraps) { mutableStateOf(options.wraps) }
    val words = if (props.isExpanded) query.text.toString().trim().split(' ').filter { it.isNotEmpty() } else emptyList()
    val shownLevel = level.takeIf { props.isExpanded }
    val rows = if (words.isEmpty() && shownLevel == null) list.rows
    else prepare(isQuick, list, words, shownLevel) {
        list.rows.filter { row -> (shownLevel == null || row.level == shownLevel) && row.matches(words) }
    } ?: list.rows
    var opened by remember { mutableStateOf<LogRow?>(null) }

    val scroll = rememberLazyListState(if (options.newestFirst) 0 else rows.lastIndex.coerceAtLeast(0))
    if (!options.newestFirst) LaunchedEffect(list) {
        val last = scroll.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: return@LaunchedEffect
        if (last >= scroll.layoutInfo.totalItemsCount - 2) scroll.scrollToItem(rows.lastIndex.coerceAtLeast(0))
    }
    val times = remember(list, props.zone) { LogTimes(list.rows, props.zone) }
    BoxWithConstraints(modifier.finiteHeight()) {
        val isWide = maxWidth >= 560.dp
        Column(Modifier.fillMaxSize()) {
            if (props.isExpanded) {
                val levels = prepare(isQuick, list) { list.rows.groupingBy { it.level }.eachCount() }.orEmpty()
                // The one that was chosen stays, or there would be no way back when it's gone after a refresh.
                val chosen = level?.let { mapOf(it to 0) }.orEmpty()
                LogTools(query, (chosen + levels).toSortedMap().toList(), level, { level = it }, wraps, { wraps = it })
            }
            if (options.showCommonLabels && list.common.isNotEmpty()) CommonLabels(list.common)
            if (rows.isEmpty()) ListHint(Icons.Rounded.Search, stringResource(R.string.browse_no_match_title), Modifier.weight(1f))
            else LazyColumn(
                Modifier.weight(1f).fillMaxWidth().fadingEdge { scroll.canScrollForward }, scroll,
                PaddingValues(top = 2.dp, bottom = 8.dp),
            ) {
                items(rows, contentType = { 0 }) { row ->
                    LogLine(
                        row, options, wraps, props.isExpanded, isWide, times, words, if (options.showLabels) list.common else null,
                        if (options.hasDetails) ({ opened = row }) else null,
                    )
                }
            }
        }
    }
    opened?.let { row ->
        // After a refresh the same line is another object at another place.
        val at = remember(rows, row) { rows.indexOf(row).let { i -> if (i >= 0) i else rows.indexOfFirst { it.order == row.order && it.raw == row.raw } } }
        LogDetailsSheet(
            row, props, { opened = null },
            onPrevious = if (at > 0) ({ opened = rows[at - 1] }) else null,
            onNext = if (at >= 0 && at < rows.lastIndex) ({ opened = rows[at + 1] }) else null,
        )
    }
}

/** Times as short as can be: with the day only when the lines are of several. */
internal class LogTimes(rows: List<LogRow>, private val zone: ZoneId, private val locale: Locale = Locale.getDefault()) {
    private val hasDays = rows.isNotEmpty() && day(rows.first().time) != day(rows.last().time)
    private val short = DateTimeFormatter.ofPattern(if (hasDays) "d MMM HH:mm:ss" else "HH:mm:ss.SSS", locale)

    private fun day(time: Long?) = time?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
    fun short(time: Long): String = short.format(Instant.ofEpochMilli(time).atZone(zone))
}

@Composable
private fun LogLine(
    row: LogRow, options: LogOptions, wraps: Boolean, isExpanded: Boolean, isWide: Boolean, times: LogTimes, words: List<String>,
    common: Map<String, String>?, onOpen: (() -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    val message = remember(row, options, wraps, words, colors) { logText(row, options.prettifies && wraps, options.tints, words, colors) }
    val size = if (options.isSmall) 11.sp else 12.5.sp
    val style = MaterialTheme.typography.bodySmall.copy(
        fontFamily = FontFamily.Monospace, fontSize = size, lineHeight = size * 1.45f, letterSpacing = 0.sp,
        textDirection = TextDirection.Ltr, textAlign = TextAlign.Left,
    )
    val quiet = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum", color = colors.onSurfaceVariant)
    val levelName = row.level.takeIf { it != LogLevel.UNKNOWN }?.let { stringResource(it.label) }
    val bar = row.level.color
    val time = if (options.showTime) row.time?.let(times::short) else null
    val base = Modifier.fillMaxWidth().then(if (onOpen == null) Modifier else Modifier.clickable(onClick = onOpen))
        .semantics { if (levelName != null) stateDescription = levelName }
    Row(
        base.heightIn(min = if (onOpen != null && isExpanded) 40.dp else 32.dp).drawBehind {
            val width = 3.dp.toPx()
            val gap = 2.dp.toPx()
            val x = 8.dp.toPx().let { if (layoutDirection == LayoutDirection.Rtl) this.size.width - it - width else it }
            drawRoundRect(bar, Offset(x, gap), Size(width, this.size.height - gap * 2), CornerRadius(width / 2))
        }.padding(start = 20.dp, end = 12.dp, top = 5.dp, bottom = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (isWide && time != null) Text(time, Modifier.widthIn(min = 88.dp).padding(top = 1.dp), style = quiet, maxLines = 1)
        Column(Modifier.weight(1f)) {
            if (!isWide && time != null) Text(time, style = quiet, maxLines = 1)
            Text(
                message, Modifier.fillMaxWidth(), style = style, maxLines = if (!wraps) 2 else if (isExpanded) 60 else 14,
                overflow = TextOverflow.Ellipsis,
            )
            if (common != null) {
                val own = remember(row, common) { row.labels.filterKeys { it !in common && it !in LEVEL_LABELS } }
                if (own.isNotEmpty()) Text(
                    labelText(own, colors), Modifier.padding(top = 2.dp), style = quiet, maxLines = if (isExpanded) 3 else 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (row.repeats > 0) SmallTag("×${row.repeats + 1}", container = colors.secondaryContainer, content = colors.onSecondaryContainer)
    }
}

/** The bar already tells them. */
private val LEVEL_LABELS = setOf("level", "detected_level", "severity", "lvl")

private fun labelText(labels: Map<String, String>, colors: ColorScheme): AnnotatedString = buildAnnotatedString {
    labels.entries.sortedBy { it.key }.forEachIndexed { i, (name, value) ->
        if (i > 0) append("   ")
        append("$name ")
        withStyle(SpanStyle(color = colors.onSurface)) { append(value) }
    }
}

@Composable
private fun CommonLabels(labels: Map<String, String>) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 6.dp),
        Arrangement.spacedBy(6.dp),
    ) {
        labels.toSortedMap().forEach { (name, value) -> SmallTag("$name=$value", Modifier.widthIn(max = 260.dp)) }
    }
}

@Composable
private fun LogTools(
    query: TextFieldState, levels: List<Pair<LogLevel, Int>>, level: LogLevel?, onLevel: (LogLevel?) -> Unit, wraps: Boolean,
    onWrap: (Boolean) -> Unit,
) {
    TextField(
        query, Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        placeholder = { Text(stringResource(R.string.dash_content_logs_search)) },
        leadingIcon = { Icon(Icons.Rounded.Search, null) },
        trailingIcon = if (query.text.isEmpty()) null else ({ IconButton({ query.clearText() }) { Icon(
            Icons.Rounded.Close, stringResource(R.string.browse_clear),
        ) } }),
        lineLimits = TextFieldLineLimits.SingleLine, shape = MaterialTheme.shapes.extraLarge,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
        ),
    )
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), Arrangement.spacedBy(8.dp),
        Alignment.CenterVertically,
    ) {
        FilterChip(wraps, { onWrap(!wraps) }, { Text(stringResource(R.string.dash_content_logs_wrap)) })
        if (levels.size > 1 || level != null) levels.forEach { (it, count) ->
            FilterChip(
                level == it, { onLevel(if (level == it) null else it) }, { Text("${stringResource(it.label)} $count") },
                leadingIcon = { Box(Modifier.padding(start = 4.dp).widthIn(8.dp).heightIn(8.dp).drawBehind { drawCircle(it.color, 4.dp.toPx()) }) },
            )
        }
    }
}

internal val LogLevel.label: Int
    get() = when (this) {
        LogLevel.CRITICAL -> R.string.dash_content_level_critical
        LogLevel.ERROR -> R.string.dash_content_level_error
        LogLevel.WARNING -> R.string.dash_content_level_warning
        LogLevel.INFO -> R.string.dash_content_level_info
        LogLevel.DEBUG -> R.string.dash_content_level_debug
        LogLevel.TRACE -> R.string.dash_content_level_trace
        LogLevel.UNKNOWN -> R.string.dash_content_level_other
    }

/** What a card shows of one line. The whole of it is in the details. */
private const val MAX_SHOWN = 4000
private val JSON_NAME = Regex("\"(?:[^\"\\\\\\n]|\\\\.)*+\"(?=\\s*:)")
private val LOGFMT_NAME = Regex("(?<=^|\\s)[a-zA-Z_@][\\w.@/-]*=")

/** The message with its names quieter than its values, the colors it came with, and the [words] that are looked for marked. */
internal fun logText(
    row: LogRow, pretty: Boolean, tints: Boolean, words: List<String>, colors: ColorScheme, limit: Int = MAX_SHOWN,
): AnnotatedString {
    val raw = row.raw
    val ansi = ansiSpans(raw)
    val whole = stripAnsi(raw).let { text -> (if (pretty) prettyJson(text) else null) ?: text.trimEnd() }
    val text = if (whole.length > limit) whole.take(limit) + "…" else whole
    return buildAnnotatedString {
        append(text)
        if (ansi.isEmpty() && tints) {
            val names = SpanStyle(color = colors.onSurfaceVariant)
            (if (text.trimStart().startsWith("{")) JSON_NAME else LOGFMT_NAME).findAll(text).forEach { addStyle(
                names, it.range.first, it.range.last + 1,
            ) }
        }
        if (whole.length <= raw.length) for (span in ansi) if (span.start < text.length) addStyle(
            span.style.toSpan(colors), span.start, span.end.coerceAtMost(text.length),
        )
        for (word in words) {
            var i = text.indexOf(word, ignoreCase = true)
            while (i >= 0) {
                addStyle(SpanStyle(color = colors.onPrimaryContainer, background = colors.primaryContainer), i, i + word.length)
                i = text.indexOf(word, i + word.length, ignoreCase = true)
            }
        }
    }
}

private fun AnsiStyle.toSpan(colors: ColorScheme): SpanStyle {
    val behind = ground ?: colors.surfaceContainerLow
    val plain = if (ground == null) colors.onSurface else textOn(ground, colors.onSurface)
    return SpanStyle(
        color = color?.let { readable(it, behind, plain) } ?: if (dim) colors.onSurfaceVariant else if (ground != null) plain else Color.Unspecified,
        background = ground ?: Color.Unspecified, fontWeight = if (bold) FontWeight.Bold else null,
        fontStyle = if (italic) FontStyle.Italic else null,
        textDecoration = if (underline) TextDecoration.Underline else null,
    )
}
