package io.github.yogevm15.grafana.dashboard.chart

import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.strings
import io.github.yogevm15.grafana.dashboard.field.calcLabel
import io.github.yogevm15.grafana.dashboard.field.calcName
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import org.json.JSONObject

/** `options.legend` of a panel. */
class LegendOptions(
    val isShown: Boolean, val isTable: Boolean, val isRight: Boolean, val calcs: List<String>,
    /** The name of the calculation to sort by; null for the order of the series. */
    val sortBy: String? = null, val isDescending: Boolean = true,
    /** Of a legend on the right. */
    val width: Dp? = null,
) {
    companion object {
        fun of(options: JSONObject): LegendOptions {
            val legend = options.obj("legend")
            return LegendOptions(
                isShown = legend?.optBoolean("showLegend", true) != false && legend?.text("displayMode") != "hidden",
                isTable = legend?.text("displayMode") == "table",
                isRight = legend?.text("placement") == "right",
                calcs = legend?.arr("calcs")?.strings().orEmpty(),
                sortBy = legend?.text("sortBy"),
                isDescending = legend?.optBoolean("sortDesc", true) != false,
                width = legend?.opt("width").asDouble()?.takeIf { it > 0 }?.dp,
            )
        }
    }
}

class LegendItem(
    /** Also what tells it apart from the others. */
    val name: String,
    val color: Color,
    /** The calculations the panel asks for, by name, with units. */
    val values: List<Pair<String, String>> = emptyList(),
    val isHidden: Boolean = false,
    /** The same as [values] in numbers, to sort by. */
    val numbers: List<Double> = emptyList(),
    /** What to show as the name, when another one has the same. */
    val title: String = name,
    /** Its line is, so its sample is too. */
    val isDashed: Boolean = false,
)

/**
 * The names and colors of a chart's series. A tap shows only that series (and all again), holding it hides that one.
 * What doesn't fit in [maxHeight] is one tap away on a sheet; with [isExpanded] it scrolls instead, and tables can be sorted.
 */
@Composable
fun ChartLegend(
    items: List<LegendItem>,
    options: LegendOptions,
    onIsolate: (String) -> Unit,
    onToggle: (String) -> Unit,
    modifier: Modifier = Modifier,
    maxHeight: Dp = 88.dp,
    isExpanded: Boolean = false,
) {
    if (items.isEmpty()) return
    var showsAll by rememberSaveable { mutableStateOf(false) }
    val asTable = options.isTable && items.any { it.values.isNotEmpty() }
    val sorted = remember(items, options) { items.sortedByCalc(options.sortBy, options.isDescending) }
    // Dashboards sort by the English name of a calculation, so items keep it, and it's only shown in the user's language.
    val headings = options.calcs.associate { calc -> calcName(calc) to (calcLabel(calc)?.let { stringResource(it) } ?: calcName(calc)) }
    CompositionLocalProvider(LocalHeadings provides headings) {
        when {
            asTable -> LegendTable(
                sorted, options, onIsolate, onToggle, modifier.heightIn(max = maxHeight), if (isExpanded) null else maxHeight,
            ) { showsAll = true }
            isExpanded -> FlowRow(
                modifier.heightIn(max = maxHeight).verticalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                sorted.forEach { Entry(it, onIsolate, onToggle) }
            }
            else -> LegendFlow(sorted, onIsolate, onToggle, modifier.heightIn(max = maxHeight), maxHeight) { showsAll = true }
        }
        if (showsAll) LegendSheet(items, options, onIsolate, onToggle) { showsAll = false }
    }
}

/** What calculations are called in the user's language, by their English names. */
private val LocalHeadings = compositionLocalOf { emptyMap<String, String>() }

/** Puts the legend below [chart], or beside it when the panel wants that and there's room. */
@Composable
fun ChartWithLegend(
    items: List<LegendItem>,
    options: LegendOptions,
    onIsolate: (String) -> Unit,
    onToggle: (String) -> Unit,
    isExpanded: Boolean,
    modifier: Modifier = Modifier,
    chart: @Composable (Modifier) -> Unit,
) {
    if (!options.isShown || items.isEmpty()) return chart(modifier)
    BoxWithConstraints(modifier) {
        val height = maxHeight
        val whole = maxWidth
        when {
            options.isRight && whole >= 520.dp -> Row {
                chart(Modifier.weight(1f).fillMaxHeight())
                val width = options.width ?: if (options.isTable && options.calcs.isNotEmpty()) whole * 0.4f else whole * 0.25f
                ChartLegend(
                    items, options, onIsolate, onToggle, Modifier.padding(start = 12.dp).width(width.coerceIn(120.dp, whole * 0.45f)), height,
                    isExpanded,
                )
            }
            // The chart itself matters more than a legend that leaves it no room.
            height < 120.dp -> chart(Modifier)
            else -> Column {
                chart(Modifier.weight(1f).fillMaxWidth())
                // Two lines of names on a card, whatever the size of the text.
                val share = if (isExpanded) height * 0.4f else if (options.isTable) height * 0.42f else minOf(
                    60.dp * LocalDensity.current.fontScale, height * 0.4f,
                )
                ChartLegend(items, options, onIsolate, onToggle, Modifier.fillMaxWidth().padding(top = 6.dp), share.coerceAtLeast(30.dp), isExpanded)
            }
        }
    }
}

private fun List<LegendItem>.sortedByCalc(calc: String?, descending: Boolean): List<LegendItem> {
    if (calc == null) return this
    if (calc == NAME) return if (descending) sortedByDescending { it.title.lowercase() } else sortedBy { it.title.lowercase() }
    val column = firstOrNull()?.values?.indexOfFirst { it.first.equals(calc, ignoreCase = true) } ?: -1
    if (column < 0) return this
    val (known, unknown) = partition { it.numbers.getOrNull(column)?.isNaN() == false }
    return (if (descending) known.sortedByDescending { it.numbers[column] } else known.sortedBy { it.numbers[column] }) + unknown
}

private const val NAME = "name"

@Composable
private fun Modifier.legendTouch(item: LegendItem, onIsolate: (String) -> Unit, onToggle: (String) -> Unit): Modifier {
    val haptics = LocalHapticFeedback.current
    val hidden = stringResource(R.string.dash_timeseries_hidden)
    return combinedClickable(
        onClickLabel = stringResource(R.string.dash_timeseries_isolate),
        onLongClickLabel = stringResource(if (item.isHidden) R.string.dash_timeseries_show else R.string.dash_timeseries_hide),
        onLongClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); onToggle(item.name) },
    ) { onIsolate(item.name) }.semantics { if (item.isHidden) stateDescription = hidden }
}

@Composable
private fun Entry(item: LegendItem, onIsolate: (String) -> Unit, onToggle: (String) -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier.clip(MaterialTheme.shapes.small).legendTouch(item, onIsolate, onToggle)
            .heightIn(min = 28.dp).padding(horizontal = 6.dp, vertical = 4.dp).alpha(if (item.isHidden) HIDDEN_ALPHA else 1f),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Swatch(item.color, isHollow = item.isHidden, isDashed = item.isDashed)
        val style = MaterialTheme.typography.labelMedium
        Text(
            item.title, Modifier.weight(1f, fill = false).padding(start = 6.dp), style = style.copy(textDirection = TextDirection.ContentOrLtr), maxLines = 1,
            overflow = TextOverflow.MiddleEllipsis, color = scheme.onSurfaceVariant,
        )
        // One text, so a narrow card shortens it instead of pushing it out.
        if (item.values.isNotEmpty()) Text(
            item.valueText(scheme.onSurface, LocalHeadings.current), Modifier.padding(start = 8.dp), style = style.tabular.copy(textDirection = TextDirection.Ltr),
            maxLines = 1, color = scheme.onSurfaceVariant,
        )
    }
}

private fun LegendItem.valueText(strong: Color, headings: Map<String, String>): AnnotatedString = buildAnnotatedString {
    values.forEachIndexed { i, (calc, value) ->
        if (i > 0) append("  ")
        if (values.size > 1) append("${headings[calc] ?: calc} ")
        withStyle(SpanStyle(color = strong, fontWeight = FontWeight.SemiBold)) { append(value) }
    }
}

private const val HIDDEN_ALPHA = 0.45f

/** As many entries as fit into [height], and a button that says how many there are besides. */
@Composable
private fun LegendFlow(
    items: List<LegendItem>, onIsolate: (String) -> Unit, onToggle: (String) -> Unit, modifier: Modifier, height: Dp, onMore: () -> Unit,
) {
    BoxWithConstraints(modifier) {
        val measurer = rememberTextMeasurer(0)
        val style = MaterialTheme.typography.labelMedium.tabular
        val density = LocalDensity.current
        val width = maxWidth
        val more = pluralStringResource(R.plurals.dash_timeseries_more, items.size, items.size)
        val headings = LocalHeadings.current
        val rows = remember(items, width, height, style, density, more, headings) {
            with(density) {
                val line = maxOf(28.dp, measurer.measure("0", style).size.height.toDp() + 8.dp)
                fun widthOf(text: AnnotatedString) = measurer.measure(text, style, maxLines = 1).size.width.toDp()
                // With what Entry puts around and between them.
                fun widthOf(item: LegendItem) =
                    widthOf(AnnotatedString(item.title)) + 23.dp + if (item.values.isEmpty()) 0.dp else widthOf(item.valueText(Color.Black, headings)) + 8.dp
                fitIntoLines(
                    items.size, (height / line).toInt().coerceAtLeast(1), width.value, 4f,
                    measurer.measure(more, style).size.width.toDp().value + 13f,
                ) { widthOf(items[it]).value }
            }
        }
        Column {
            rows.forEachIndexed { i, row ->
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    // Only one that has the line for itself may be too wide.
                    row.forEach { Entry(items[it], onIsolate, onToggle, if (row.first == row.last) Modifier.weight(1f, fill = false) else Modifier) }
                    val rest = items.size - row.last() - 1
                    if (i == rows.lastIndex && rest > 0) MoreButton(pluralStringResource(R.plurals.dash_timeseries_more, rest, rest), onMore)
                }
            }
        }
    }
}

/**
 * Which of [count] things go into which line, when each is as wide as [widthOf] says. The last line leaves room for something as
 * wide as [more] when not all fit. Each line has at least one thing, even if it's too wide.
 */
internal fun fitIntoLines(count: Int, maxLines: Int, width: Float, gap: Float, more: Float, widthOf: (Int) -> Float): List<IntRange> {
    val lines = ArrayList<IntRange>()
    var next = 0
    while (next < count && lines.size < maxLines) {
        val first = next
        var used = widthOf(next++)
        while (next < count && used + gap + widthOf(next) <= width) used += gap + widthOf(next++)
        if (lines.size == maxLines - 1 && next < count) while (next - first > 1 && used + gap + more > width) used -= widthOf(--next) + gap
        lines += first until next
    }
    return lines
}

@Composable
private fun MoreButton(text: String, onMore: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier.clip(MaterialTheme.shapes.small).clickable(onClick = onMore).padding(horizontal = 6.dp, vertical = 4.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            text, style = MaterialTheme.typography.labelMedium.tabular, color = MaterialTheme.colorScheme.primary, maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Names and calculations below each other. With [cardHeight] it shows the rows and columns that fit; else it scrolls and sorts. */
@Composable
private fun LegendTable(
    items: List<LegendItem>, options: LegendOptions, onIsolate: (String) -> Unit, onToggle: (String) -> Unit, modifier: Modifier,
    cardHeight: Dp?, onMore: () -> Unit,
) {
    var sortBy by rememberSaveable { mutableStateOf<String?>(null) }
    var isDescending by rememberSaveable { mutableStateOf(true) }
    val rows = remember(items, sortBy, isDescending) { items.sortedByCalc(sortBy, isDescending) }
    val scales = cardHeight == null
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val rowHeight = if (scales) 40.dp else 25.dp * fontScale
    BoxWithConstraints(modifier) {
        val available = maxWidth
        val headings = LocalHeadings.current
        val widths = columnWidths(rows, headings)
        // On a card, the first columns that leave the names enough room; the sheet has all of them.
        val nameMin = if (scales) 140.dp else minOf(available * 0.36f, 160.dp)
        var columns = widths.size
        if (!scales) while (columns > 1 && widths.take(columns).fold(0.dp) { a, b -> a + b } > available - nameMin) columns--
        val name = (available - widths.take(columns).fold(0.dp) { a, b -> a + b }).coerceAtLeast(nameMin)
        val content = @Composable { count: Int ->
            Row(Modifier.heightIn(min = if (scales) 40.dp else 24.dp * fontScale), verticalAlignment = Alignment.CenterVertically) {
                // Says that there's more, below or to the side.
                val rest = rows.size - count
                if (!scales && rest > 0) MoreButton(pluralStringResource(R.plurals.dash_timeseries_more, rest, rest), onMore, Modifier.width(name))
                else if (!scales && columns < widths.size) MoreButton(
                    stringResource(R.string.dash_timeseries_all_values), onMore, Modifier.width(name),
                )
                else HeaderCell(
                    stringResource(R.string.dash_timeseries_name), if (scales && sortBy == NAME) isDescending else null, Modifier.width(name),
                    TextAlign.Start, scales,
                ) {
                    if (sortBy == NAME && isDescending) sortBy = null else { isDescending = sortBy == NAME; sortBy = NAME }
                }
                items.first().values.take(columns).forEachIndexed { i, (calc, _) ->
                    HeaderCell(
                        headings[calc] ?: calc, if (scales && sortBy == calc) isDescending else null, Modifier.width(widths[i]), TextAlign.End,
                        scales,
                    ) {
                        if (sortBy == calc && !isDescending) sortBy = null else { isDescending = sortBy != calc; sortBy = calc }
                    }
                }
            }
            if (!scales) rows.take(count).forEach { TableRow(it, name, widths.take(columns), rowHeight, onIsolate, onToggle) }
        }
        if (scales) {
            Column(Modifier.horizontalScroll(rememberScrollState())) {
                content(0)
                HorizontalDivider(Modifier.width(name + widths.fold(0.dp) { a, b -> a + b }), color = MaterialTheme.colorScheme.outlineVariant)
                LazyColumn { itemsIndexed(rows) { _, item -> TableRow(item, name, widths, rowHeight, onIsolate, onToggle) } }
            }
        } else {
            Column { content(((cardHeight!! - 24.dp * fontScale) / rowHeight).toInt().coerceIn(1, rows.size)) }
        }
    }
}

@Composable
private fun columnWidths(items: List<LegendItem>, headings: Map<String, String>): List<Dp> {
    val measurer = rememberTextMeasurer(0)
    val value = MaterialTheme.typography.labelMedium.tabular.copy(fontWeight = FontWeight.SemiBold)
    val header = MaterialTheme.typography.labelSmall
    val density = LocalDensity.current
    return remember(items, headings, value, density) {
        val calcs = items.firstOrNull()?.values.orEmpty()
        calcs.indices.map { c ->
            // The longest texts are the widest, near enough, and measuring all of a thousand takes time.
            val texts = items.mapNotNull { it.values.getOrNull(c)?.second }.distinct().sortedByDescending { it.length }.take(6)
            val widest = maxOf(
                measurer.measure(headings[calcs[c].first] ?: calcs[c].first, header).size.width,
                texts.maxOfOrNull { measurer.measure(it, value).size.width } ?: 0,
            )
            with(density) { widest.toDp() } + 14.dp
        }
    }
}

@Composable
private fun HeaderCell(text: String, descending: Boolean?, modifier: Modifier, align: TextAlign, canSort: Boolean, onSort: () -> Unit) {
    Row(
        modifier.then(
            if (canSort) Modifier.clip(MaterialTheme.shapes.small).clickable(
                onClickLabel = stringResource(R.string.dash_timeseries_sort), onClick = onSort,
            ).heightIn(min = 40.dp) else Modifier,
        ),
        horizontalArrangement = if (align == TextAlign.End) Arrangement.End else Arrangement.Start, verticalAlignment = Alignment.CenterVertically,
    ) {
        if (descending != null) {
            Icon(
                if (descending) Icons.Rounded.ArrowDownward else Icons.Rounded.ArrowUpward, null, Modifier.size(12.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
        }
        Text(
            text, Modifier.padding(start = if (align == TextAlign.Start) 6.dp else 0.dp),
            style = MaterialTheme.typography.labelSmall.copy(textDirection = TextDirection.ContentOrLtr), maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = if (descending != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun TableRow(item: LegendItem, name: Dp, widths: List<Dp>, height: Dp, onIsolate: (String) -> Unit, onToggle: (String) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val style = MaterialTheme.typography.labelMedium
    Row(
        Modifier.clip(MaterialTheme.shapes.small).legendTouch(item, onIsolate, onToggle).heightIn(min = height).alpha(if (item.isHidden) HIDDEN_ALPHA else 1f),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(Modifier.width(name).padding(start = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Swatch(item.color, isHollow = item.isHidden, isDashed = item.isDashed)
            Text(
                item.title, Modifier.padding(start = 6.dp), style = style.copy(textDirection = TextDirection.ContentOrLtr), maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis, color = scheme.onSurfaceVariant,
            )
        }
        widths.forEachIndexed { i, width ->
            Text(
                item.values.getOrNull(i)?.second.orEmpty(), Modifier.width(width), style = style.tabular.copy(textDirection = TextDirection.Ltr),
                fontWeight = FontWeight.SemiBold, maxLines = 1,
                textAlign = if (LocalLayoutDirection.current == LayoutDirection.Rtl) TextAlign.Left else TextAlign.Right, color = scheme.onSurface,
            )
        }
    }
}

/** All series with all calculations. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LegendSheet(
    items: List<LegendItem>, options: LegendOptions, onIsolate: (String) -> Unit, onToggle: (String) -> Unit, onClose: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onClose) {
        Column(Modifier.padding(horizontal = 16.dp).navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(start = 6.dp, bottom = 8.dp)) {
                    Text(pluralStringResource(R.plurals.dash_timeseries_series, items.size, items.size), style = MaterialTheme.typography.titleMedium)
                    Text(
                        stringResource(R.string.dash_timeseries_legend_hint), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                val hidden = items.filter { it.isHidden }
                if (hidden.isNotEmpty()) TextButton({
                    // Isolating the only one that's left shows all again.
                    items.singleOrNull { !it.isHidden }?.let { onIsolate(it.name) } ?: hidden.forEach { onToggle(it.name) }
                }) { Text(stringResource(R.string.dash_timeseries_show_all)) }
            }
            LegendTable(
                remember(items, options) { items.sortedByCalc(options.sortBy, options.isDescending) }, options, onIsolate, onToggle,
                Modifier.fillMaxWidth(), null,
            ) {}
        }
    }
}

/** What a tap or a long press on [name] leaves hidden. */
fun isolate(name: String, all: List<String>, hidden: Set<String>): Set<String> {
    val others = all.filter { it != name }.toSet()
    // It's the only one already, also when others have come or gone since.
    return if (name !in hidden && hidden.containsAll(others)) emptySet() else others
}

fun toggle(name: String, hidden: Set<String>): Set<String> = if (name in hidden) hidden - name else hidden + name
