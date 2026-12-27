package io.github.yogevm15.grafana.dashboard.panels.table

import android.content.ClipData
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.overscroll
import androidx.compose.foundation.rememberOverscrollEffect
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.FilterAlt
import androidx.compose.material.icons.outlined.FilterAltOff
import androidx.compose.material.icons.rounded.FilterAlt
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ScrollAxisRange
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.horizontalScrollAxisRange
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.ui.ContentActions
import io.github.yogevm15.grafana.assistant.ui.LocalContentActions
import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.field.calcLabel
import io.github.yogevm15.grafana.dashboard.field.calcName
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import java.text.NumberFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Rows and columns, of which only those on the screen exist. The header, pinned columns and the footer
 * stay in place. Without room for all columns it scrolls sideways; a tap on a row shows all of it.
 */
@Composable
fun TablePanel(props: PanelProps, modifier: Modifier = Modifier) {
    val options = remember(props.panel) { TableOptions.of(props.panel.options) }
    val sources = remember(props.frames) { tableSources(props.frames) }
    if (sources.all { it.frame.fields.isEmpty() }) return Box(modifier)
    var chosen by rememberSaveable { mutableIntStateOf(options.frameIndex) }
    val index = if (chosen in sources.indices) chosen else 0
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val actions = remember(props.host, clipboard) {
        ContentActions(
            openUrl = props.host::openUrl,
            copy = { text -> scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(null, text))) } },
        )
    }
    CompositionLocalProvider(LocalContentActions provides actions) {
        // Sorting and filters belong to one of the frames.
        key(index) {
            FrameTable(props, options, sources[index], modifier) {
                if (sources.size > 1) FramePicker(sources, index) { chosen = it }
            }
        }
    }
}

/** A table ready to be laid out. */
internal class TableView(
    val source: TableSource,
    val columns: List<TableColumn>,
    val natural: List<NaturalWidth>,
    val rows: IntArray,
    val footer: List<List<FooterLine>>?,
    /** The tables in the rows that are open. */
    val children: Map<Int, List<SubTable>>,
    /** What the rows were arranged by. */
    val arrangement: Any,
)

/** A table inside a row. */
internal class SubTable(val columns: List<TableColumn>, val natural: List<NaturalWidth>, val rows: IntArray, val hasHeader: Boolean) {
    val scroll = SidewaysScroll()
}

private data class ViewRequest(
    val source: TableSource, val options: TableOptions, val type: TableType, val sort: List<SortBy>, val filters: Map<String, Set<String>>, val open: Set<Int>,
    /** The names of calculations are in this language. */
    val locale: LocaleList,
) {
    val rowCount: Int get() = source.frame.rows
    val isQuick: Boolean = rowCount <= QUICK_ROWS && rowCount * source.frame.fields.size <= QUICK_CELLS && (!source.isNested || open.size < 20)

    /** [last] is what was shown until now: what stays the same is taken from there. */
    fun build(last: TableView?, calcText: (String) -> String): TableView {
        val same = last?.takeIf { it.source === source }
        val columns = same?.columns ?: tableColumns(source.frame)
        val rows = arrange(columns, rowCount, sort, filters)
        val footer = footerOf(columns, rows, calcText)
        val natural = same?.natural ?: columns.mapIndexed { i, c -> naturalWidth(c, rowCount, type, footer?.get(i)) }.let { fresh ->
            // New data doesn't make columns narrower, so nothing jumps with every refresh.
            if (last == null || last.columns.map { it.name } != columns.map { it.name }) fresh
            else fresh.zip(last.natural) { a, b -> NaturalWidth(maxOf(a.cell, b.cell), maxOf(a.value, b.value), a.titleLines) }
        }
        val opened = open.associateWith { row ->
            same?.children?.get(row) ?: childFrames(source, row).map { frame ->
                val own = tableColumns(frame)
                SubTable(own, own.map { naturalWidth(it, frame.rows, type, null) }, IntArray(frame.rows) { it }, !frame.frame.meta.custom.optBoolean("noHeader"))
            }
        }
        return TableView(source, columns, natural, rows, footer, opened, sort to filters)
    }
}

private const val QUICK_CELLS = 3000

/** Small tables are ready with the first frame, large ones are prepared in the background while the last one stays. */
@Composable
private fun rememberView(request: ViewRequest): TableView? {
    val resources = LocalResources.current
    val calcText = { calc: String ->
        if (calc == "countAll") resources.getString(R.string.dash_table_count) else calcLabel(calc)?.let(resources::getString) ?: calcName(calc)
    }
    val last = remember { arrayOfNulls<TableView>(1) }
    if (request.isQuick) return remember(request) { request.build(last[0], calcText).also { last[0] = it } }
    var ready by remember { mutableStateOf(last[0]) }
    LaunchedEffect(request) { ready = withContext(Dispatchers.Default) { request.build(last[0], calcText) }.also { last[0] = it } }
    return ready
}

@Composable
private fun rememberTableType(): TableType {
    val density = LocalDensity.current
    val resolver = LocalFontFamilyResolver.current
    val direction = LocalLayoutDirection.current
    val typography = MaterialTheme.typography
    return remember(density, resolver, direction, typography) {
        val body = typography.bodyMedium.copy(fontFeatureSettings = "tnum", textDirection = TextDirection.ContentOrLtr, letterSpacing = 0.1.sp)
        TableType(
            // Without a cache it may be used on any thread.
            TextMeasurer(resolver, density, direction, cacheSize = 0), density, body,
            mono = body.copy(fontFamily = FontFamily.Monospace, fontSize = typography.bodySmall.fontSize, letterSpacing = 0.sp),
            header = typography.labelMedium.copy(fontWeight = FontWeight.Medium, textDirection = TextDirection.ContentOrLtr),
            label = typography.labelMedium.copy(fontFeatureSettings = "tnum", textDirection = TextDirection.ContentOrLtr),
        )
    }
}

/** Sorting and filters survive when the panel leaves the screen. */
private val SortSaver = Saver<List<SortBy>, ArrayList<String>>(
    save = { list -> list.flatMapTo(ArrayList()) { listOf(it.name, it.isDescending.toString()) } },
    restore = { list -> list.chunked(2).map { (name, desc) -> SortBy(name, desc.toBoolean()) } },
)
private val FilterSaver = Saver<Map<String, Set<String>>, HashMap<String, ArrayList<String>>>(
    save = { map -> map.mapValuesTo(HashMap()) { ArrayList(it.value) } },
    restore = { map -> map.mapValues { it.value.toSet() } },
)

/** The row, and the column that was touched. */
private class OpenRow(val columns: List<TableColumn>, val rows: IntArray, val position: Int, val column: Int)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FrameTable(props: PanelProps, options: TableOptions, source: TableSource, modifier: Modifier, picker: @Composable () -> Unit) {
    var sort by rememberSaveable(stateSaver = SortSaver) { mutableStateOf(options.sortBy) }
    var filters by rememberSaveable(stateSaver = FilterSaver) { mutableStateOf(emptyMap()) }
    // Rows that aren't as the data says: closed ones among open ones, or the other way round.
    var toggled by rememberSaveable(stateSaver = Saver<Set<Int>, IntArray>({ it.toIntArray() }, { it.toSet() })) { mutableStateOf(emptySet()) }
    val open = remember(source, toggled) {
        if (!source.isNested) emptySet() else if (source.startsExpanded) (0 until source.frame.rows).toSet() - toggled else toggled.filterTo(HashSet()) { it < source.frame.rows }
    }
    val type = rememberTableType()
    val colors = MaterialTheme.colorScheme
    val host = props.host
    val style = remember(type, colors, props.isDark, props.window, host) { TableStyle(type, colors, props.isDark, props.window, host) }
    val request = ViewRequest(source, options, type, sort, filters, open, LocaleList.current)
    val view = rememberView(request)
    var opened by remember { mutableStateOf<OpenRow?>(null) }
    var filtering by remember { mutableStateOf<String?>(null) }

    // It's as high as its rows when it may be, and else keeps the bar at the bottom.
    Column(modifier, Arrangement.SpaceBetween) {
        Box(Modifier.weight(1f, fill = false).fillMaxWidth()) {
            if (view == null) Spacer(Modifier.fillMaxSize()) else TableBody(
                view, options, style, props.isExpanded, sort, filters,
                onSort = { sort = it }, onFilter = { filtering = it }, onClearFilters = { filters = emptyMap() },
                onToggle = { toggled = if (it in toggled) toggled - it else toggled + it }, onOpen = { opened = it },
            )
        }
        val isFiltered = filters.values.any { it.isNotEmpty() }
        val hasPicker = props.frames.size > 1
        if (view != null && (hasPicker || options.showsCount || props.isExpanded || isFiltered)) {
            HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.6f))
            Row(Modifier.fillMaxWidth().heightIn(min = if (hasPicker || isFiltered) 48.dp else 36.dp).padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { picker() }
                RowCount(view.rows.size, view.source.frame.rows, Modifier.padding(start = 8.dp, end = if (isFiltered) 0.dp else 12.dp))
                if (isFiltered) IconButton({ filters = emptyMap() }) {
                    Icon(Icons.Outlined.FilterAltOff, stringResource(R.string.action_clear_filters), Modifier.size(20.dp), tint = colors.primary)
                }
            }
        }
    }

    opened?.let { row ->
        var position by remember(row) { mutableIntStateOf(row.position) }
        ModalBottomSheet({ opened = null }) { RowDetails(row.columns, row.rows, position, style, { position = it }, firstColumn = row.column) }
    }
    val filtered = filtering?.let { name -> view?.columns?.find { it.name == name } }
    if (view != null && filtered != null) ModalBottomSheet({ filtering = null }) {
        FilterChoices(filtered, view.source.frame.rows, filters[filtered.name].orEmpty(), {
            filters = if (it.isEmpty()) filters - filtered.name else filters + (filtered.name to it)
        })
    }
}

/** Up, down, and back to the order of the data. */
internal fun nextSort(sort: List<SortBy>, name: String): List<SortBy> {
    val now = sort.singleOrNull()?.takeIf { it.name == name }
    return when (now?.isDescending) {
        null -> listOf(SortBy(name, false))
        false -> listOf(SortBy(name, true))
        true -> emptyList()
    }
}

private fun childFrames(source: TableSource, row: Int): List<DisplayFrame> = source.children[row] ?: source.nested?.nested(row).orEmpty()

@Composable
private fun RowCount(shown: Int, all: Int, modifier: Modifier = Modifier) {
    val number = remember { NumberFormat.getIntegerInstance() }
    Text(
        if (shown == all) pluralStringResource(R.plurals.dash_table_rows, all, number.format(all))
        else pluralStringResource(R.plurals.dash_table_rows_of, all, number.format(shown), number.format(all)),
        modifier, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
    )
}

/** An item of the list: a row, or a part of a table inside of one. */
private sealed interface Item {
    class Main(val position: Int) : Item
    class Header(val row: Int, val number: Int, val table: SubTable) : Item
    class Sub(val row: Int, val number: Int, val table: SubTable, val position: Int) : Item
    class Nothing(val row: Int) : Item
}

private fun itemsOf(view: TableView): List<Item> = buildList {
    view.rows.forEachIndexed { position, row ->
        add(Item.Main(position))
        val tables = view.children[row] ?: return@forEachIndexed
        if (tables.all { it.rows.isEmpty() || it.columns.isEmpty() }) add(Item.Nothing(row))
        else tables.forEachIndexed { number, table ->
            if (table.hasHeader) add(Item.Header(row, number, table))
            table.rows.indices.forEach { add(Item.Sub(row, number, table, it)) }
        }
    }
}

private val EXPANDER = 44.dp
private val SUB_START = 16.dp
private val SUB_END = 12.dp

@Composable
private fun TableBody(
    view: TableView, options: TableOptions, style: TableStyle, isExpanded: Boolean, sort: List<SortBy>, filters: Map<String, Set<String>>,
    onSort: (List<SortBy>) -> Unit, onFilter: (String) -> Unit, onClearFilters: () -> Unit, onToggle: (Int) -> Unit, onOpen: (OpenRow) -> Unit,
) = BoxWithConstraints(Modifier.fillMaxWidth()) {
    val type = style.type
    val width = constraints.maxWidth
    val height = maxHeight
    val isNested = view.source.isNested
    val lead = if (isNested) EXPANDER else 0.dp
    if (width <= type.px(lead) || view.columns.isEmpty()) return@BoxWithConstraints
    val scroll = remember { SidewaysScroll() }
    val grid = remember(view.columns, view.natural, width, options, type) {
        Grid.of(view.columns, view.natural, width - type.px(lead), options.pinned, scroll, type.density)
    }
    SideEffect { scroll.limit(grid.overflow) }
    val list = rememberLazyListState()
    val shown = remember { arrayOfNulls<TableView>(1) }
    SideEffect {
        val before = shown[0]
        // Otherwise the list would follow the row it knows to wherever that went.
        if (before != null && before !== view) {
            if (before.arrangement != view.arrangement) list.requestScrollToItem(0)
            else if (before.source !== view.source) list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)
        }
        shown[0] = view
    }
    val canScroll by remember { derivedStateOf { list.canScrollForward || list.canScrollBackward } }
    val direction = LocalLayoutDirection.current
    val overscroll = rememberOverscrollEffect()
    val sideways = Modifier
        .semantics { if (grid.overflow > 0) horizontalScrollAxisRange = ScrollAxisRange({ scroll.offset }, { scroll.max.toFloat() }) }
        .scrollable(
            scroll.state, Orientation.Horizontal, enabled = grid.overflow > 0, overscrollEffect = overscroll,
            reverseDirection = ScrollableDefaults.reverseDirection(direction, Orientation.Horizontal, reverseScrolling = false),
        )
        .overscroll(overscroll)
    val rowHeight = maxOf(
        when (options.rowSize) {
            RowSize.SMALL -> 48.dp
            RowSize.MEDIUM -> 56.dp
            RowSize.LARGE -> 72.dp
        },
        type.lineHeight() + 20.dp,
    )
    Column(sideways.fillMaxWidth().edges(grid, lead, style)) {
        if (options.hasHeader) HeaderRow(grid, lead, style, sort, filters, onSort, onFilter)
        if (view.rows.isEmpty()) NoRows(filters.values.any { it.isNotEmpty() }, onClearFilters)
        else Box(Modifier.weight(1f, fill = false)) {
            val fillColumn = remember(grid) { grid.columns.firstOrNull { (it.look as? CellLook.Filled)?.fillsRow == true } }
            val items = remember(view) { if (isNested) itemsOf(view) else null }
            val glide = view.rows.size <= QUICK_ROWS
            val lastRow = view.rows.lastIndex
            LazyColumn(Modifier.fillMaxWidth(), list, userScrollEnabled = canScroll) {
                items(
                    items?.size ?: view.rows.size,
                    key = { i ->
                        when (val item = items?.get(i)) {
                            null -> view.rows[i]
                            is Item.Main -> view.rows[item.position]
                            is Item.Header -> "h${item.row}:${item.number}"
                            is Item.Sub -> "s${item.row}:${item.number}:${item.position}"
                            is Item.Nothing -> "n${item.row}"
                        }
                    },
                    contentType = { i -> items?.get(i)?.javaClass },
                ) { i ->
                    val moving = if (glide) Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null) else Modifier
                    when (val item = items?.get(i)) {
                        null, is Item.Main -> {
                            val position = (item as? Item.Main)?.position ?: i
                            val row = view.rows[position]
                            DataRow(
                                grid, row, style, rowHeight, options.maxRowHeight, fillColumn, moving, hasLine = position < lastRow,
                                lead = if (!isNested) null else { { Expander(row in view.children) { onToggle(row) } } },
                            ) { column -> onOpen(OpenRow(view.columns, view.rows, position, column)) }
                        }
                        is Item.Header -> SubPart(item.table, width, style, moving, isFirst = true, isLast = false) { sub ->
                            HeaderRow(sub, 0.dp, style, emptyList(), emptyMap(), null, null)
                        }
                        is Item.Sub -> SubPart(item.table, width, style, moving, isFirst = item.position == 0 && !item.table.hasHeader, isLast = item.position == item.table.rows.lastIndex) { sub ->
                            val subFill = remember(sub) { sub.columns.firstOrNull { (it.look as? CellLook.Filled)?.fillsRow == true } }
                            DataRow(sub, item.position, style, rowHeight - 4.dp, options.maxRowHeight, subFill, hasLine = item.position < item.table.rows.lastIndex) { column ->
                                onOpen(OpenRow(sub.columns, item.table.rows, item.position, column))
                            }
                        }
                        is Item.Nothing -> Text(
                            stringResource(R.string.dash_table_no_rows), moving.fillMaxWidth().padding(start = EXPANDER + EDGE_PADDING, top = 8.dp, bottom = 16.dp),
                            style = MaterialTheme.typography.bodyMedium, color = style.colors.onSurfaceVariant,
                        )
                    }
                }
            }
            Thumb(list, items?.size ?: view.rows.size, canDrag = isExpanded, Modifier.matchParentSize())
        }
        view.footer?.let { FooterRow(it, grid, lead, style, if (isExpanded) height / 2 else height * 0.35f) }
    }
}

/** What tells that there's more: soft edges, and a line next to the pinned columns. */
private fun Modifier.edges(grid: Grid, lead: Dp, style: TableStyle): Modifier = if (grid.overflow == 0) this else this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        val offset = grid.scroll.offset
        val fade = 24.dp.toPx()
        val pinned = lead.toPx() + grid.pinnedWidth
        scale(if (layoutDirection == LayoutDirection.Rtl) -1f else 1f, 1f) {
            val after = ((grid.overflow - offset) / fade).coerceIn(0f, 1f)
            if (after > 0) drawRect(
                Brush.horizontalGradient(listOf(Color.Black, Color.Black.copy(alpha = 1 - after)), size.width - fade, size.width),
                Offset(size.width - fade, 0f), Size(fade, size.height), blendMode = BlendMode.DstIn,
            )
            val before = (offset / fade).coerceIn(0f, 1f)
            if (grid.pinned == 0 && before > 0) drawRect(
                Brush.horizontalGradient(listOf(Color.Black.copy(alpha = 1 - before), Color.Black), pinned, pinned + fade),
                Offset(pinned, 0f), Size(fade, size.height), blendMode = BlendMode.DstIn,
            )
            if (grid.pinned > 0) {
                drawRect(style.colors.outlineVariant, Offset(pinned, 0f), Size(1.dp.toPx(), size.height))
                val shade = 10.dp.toPx()
                if (before > 0) drawRect(
                    Brush.horizontalGradient(listOf(style.colors.scrim.copy(alpha = before * if (style.isDark) 0.35f else 0.1f), Color.Transparent), pinned, pinned + shade),
                    Offset(pinned, 0f), Size(shade, size.height),
                )
            }
        }
    }

private fun DrawScope.hairline(color: Color, y: Float, start: Float = 0f, end: Float = 0f) =
    drawLine(color, Offset(start, y), Offset(size.width - end, y), 1.dp.toPx())

/** [onSort] and [onFilter] are null when the header is only there to be read. */
@Composable
private fun HeaderRow(
    grid: Grid, lead: Dp, style: TableStyle, sort: List<SortBy>, filters: Map<String, Set<String>>, onSort: ((List<SortBy>) -> Unit)?, onFilter: ((String) -> Unit)?,
) {
    val type = style.type
    val height = remember(grid, type) {
        val wrapped = grid.columns.indices.filter { grid.natural[it].titleLines > 1 }.maxOfOrNull { i ->
            val column = grid.columns[i]
            val icon = if (column.isSortable && onSort != null) ARROW_ROOM else 0.dp
            type.height(AnnotatedString(grid.titleOf(i)), type.header, grid.widths[i] - type.px(CELL_PADDING + icon + EDGE_PADDING), grid.natural[i].titleLines)
        } ?: 0
        with(type.density) { maxOf(if (onSort == null) 36.dp else 44.dp, type.lineHeight(type.header) + 16.dp, wrapped.toDp() + 16.dp) }
    }
    val line = style.colors.outlineVariant
    Row(Modifier.fillMaxWidth().height(height).drawBehind { hairline(line, size.height - 0.5.dp.toPx()) }) {
        if (lead > 0.dp) Spacer(Modifier.width(lead))
        CellStrip(grid, Modifier.weight(1f).fillMaxHeight()) { i ->
            HeaderCell(grid, i, style, sort, !filters[grid.columns[i].name].isNullOrEmpty(), onSort, onFilter)
        }
    }
}

@Composable
private fun HeaderCell(
    grid: Grid, index: Int, style: TableStyle, sort: List<SortBy>, isFiltered: Boolean, onSort: ((List<SortBy>) -> Unit)?, onFilter: ((String) -> Unit)?,
) {
    val column = grid.columns[index]
    if (!column.hasHeader) return
    val by = sort.find { column.matches(it.name) }
    val sorted = stringResource(
        when (by?.isDescending) {
            null -> R.string.dash_table_not_sorted
            false -> R.string.dash_table_sorted_up
            true -> R.string.dash_table_sorted_down
        },
    )
    val colors = style.colors
    val canSort = onSort != null && column.isSortable
    val canFilter = onFilter != null && column.isFilterable
    var isOpen by remember { mutableStateOf(false) }
    // Sorting takes one tap. With filters there's more to choose from, and no room for a button in each column.
    val onTap: () -> Unit = { if (canFilter) isOpen = true else onSort?.invoke(nextSort(sort, column.name)) }
    val tap = if (!canSort && !canFilter) Modifier.semantics { heading() }
    else Modifier.clickable(onClickLabel = stringResource(if (canFilter) R.string.dash_table_sort_filter else R.string.dash_table_sort), onClick = onTap).semantics {
        heading()
        stateDescription = sorted
    }
    val marks: @Composable () -> Unit = {
        if (by != null) {
            val turn by animateFloatAsState(if (by.isDescending) 180f else 0f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "sort")
            Icon(Icons.Outlined.ArrowUpward, null, Modifier.padding(horizontal = 2.dp).size(14.dp).rotate(turn), tint = colors.primary)
        }
        if (isFiltered) Icon(Icons.Rounded.FilterAlt, stringResource(R.string.dash_table_filtered), Modifier.padding(horizontal = 2.dp).size(14.dp), tint = colors.primary)
    }
    Box(tap.fillMaxSize()) {
        Row(
            Modifier.fillMaxSize().padding(
                start = if (index == 0) EDGE_PADDING else CELL_PADDING, end = if (index == grid.columns.lastIndex) EDGE_PADDING else CELL_PADDING,
            ),
            when (column.align) {
                CellAlign.START -> Arrangement.Start
                CellAlign.CENTER -> Arrangement.Center
                CellAlign.END -> Arrangement.End
            },
            Alignment.CenterVertically,
        ) {
            // The name of a column of numbers ends where the numbers do.
            if (column.align == CellAlign.END) marks()
            BasicText(
                grid.titleOf(index), Modifier.weight(1f, fill = false),
                style = style.type.header.copy(color = if (by != null) colors.onSurface else colors.onSurfaceVariant, textAlign = textAlign(column.align)),
                maxLines = grid.natural[index].titleLines, softWrap = grid.natural[index].titleLines > 1, overflow = TextOverflow.Ellipsis,
            )
            if (column.align != CellAlign.END) marks()
        }
        if (isOpen) HeaderMenu(column, by, { isOpen = false }, if (canSort) onSort else null) { onFilter?.invoke(column.name) }
    }
}

/** What can be done with a column. Choosing the order it already has brings back that of the data. */
@Composable
private fun HeaderMenu(column: TableColumn, by: SortBy?, onDismiss: () -> Unit, onSort: ((List<SortBy>) -> Unit)?, onFilter: () -> Unit) {
    val (up, down) = when (column.field.type) {
        FieldType.TIME -> R.string.dash_table_oldest to R.string.dash_table_newest
        FieldType.STRING, FieldType.OTHER -> R.string.dash_table_a_to_z to R.string.dash_table_z_to_a
        else -> R.string.dash_table_lowest to R.string.dash_table_highest
    }
    DropdownMenu(true, onDismiss) {
        if (onSort != null) listOf(false to up, true to down).forEach { (isDescending, label) ->
            val isOn = by?.isDescending == isDescending
            DropdownMenuItem(
                { Text(stringResource(label)) },
                onClick = {
                    onDismiss()
                    onSort(if (isOn) emptyList() else listOf(SortBy(column.name, isDescending)))
                },
                leadingIcon = { Icon(if (isDescending) Icons.Outlined.ArrowDownward else Icons.Outlined.ArrowUpward, null, Modifier.size(20.dp)) },
                trailingIcon = if (isOn) { { Icon(Icons.Outlined.Check, null, Modifier.size(20.dp)) } } else null,
            )
        }
        DropdownMenuItem(
            { Text(stringResource(R.string.dash_table_filter_action)) },
            onClick = {
                onDismiss()
                onFilter()
            },
            leadingIcon = { Icon(Icons.Outlined.FilterAlt, null, Modifier.size(20.dp)) },
        )
    }
}

@Composable
private fun DataRow(
    grid: Grid, row: Int, style: TableStyle, minHeight: Dp, maxHeight: Float?, fillColumn: TableColumn?, modifier: Modifier = Modifier, hasLine: Boolean = true,
    lead: (@Composable () -> Unit)? = null, onOpen: (column: Int) -> Unit,
) {
    val density = LocalDensity.current
    val height = remember(grid, row, style, minHeight, maxHeight) {
        val wrapped = wrappedHeight(grid, row, style)
        if (wrapped == 0) minHeight else with(density) { (wrapped.toDp() + ROW_PADDING).coerceIn(minHeight, maxOf(minHeight, maxHeight?.dp ?: 240.dp)) }
    }
    val fill = remember(fillColumn, row) { fillColumn?.let { fillOf(it, row) } }
    val line = style.colors.outlineVariant.copy(alpha = 0.55f)
    var touched by remember { mutableIntStateOf(0) }
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val leadWidth = if (lead == null) 0.dp else EXPANDER
    val describe = stringResource(R.string.dash_table_open_link)
    Row(
        modifier.fillMaxWidth().height(height)
            .drawBehind {
                if (hasLine && fill == null) hairline(line, size.height - 0.5.dp.toPx())
                if (fill != null) drawTile(fill, (fillColumn?.look as CellLook.Filled).isGradient, style.isDark, 8.dp, 8.dp)
            }
            .pointerInput(grid, isRtl) {
                awaitEachGesture {
                    val x = awaitFirstDown(requireUnconsumed = false).position.x
                    val from = (if (isRtl) size.width - x else x) - leadWidth.toPx()
                    touched = grid.columnAt(from)
                }
            }
            .clickable(onClickLabel = stringResource(R.string.dash_table_details)) { onOpen(touched) },
    ) {
        if (lead != null) Box(Modifier.width(EXPANDER).fillMaxHeight(), contentAlignment = Alignment.Center) { lead() }
        CellStrip(
            grid,
            Modifier.weight(1f).fillMaxHeight().clearAndSetSemantics {
                contentDescription = describeRow(grid, row)
                customActions = grid.columns.filter { it.look != CellLook.Links }.mapNotNull { column ->
                    column.field.links(row).takeIf { it.isNotEmpty() }?.let { links ->
                        CustomAccessibilityAction("$describe: ${column.title}") {
                            style.host.openLinks(column.text(row), links)
                            true
                        }
                    }
                }
            },
        ) { i -> TableCell(grid, i, row, style, fill, height) }
    }
}

/** The first columns, by name. The rest is in the sheet a tap opens. */
private fun describeRow(grid: Grid, row: Int): String =
    grid.columns.take(12).mapNotNull { column -> column.text(row).takeIf { it.isNotEmpty() }?.let { "${column.title}: ${it.take(MAX_SPOKEN)}" } }.joinToString(", ")

private const val MAX_SPOKEN = 300

private fun Grid.columnAt(x: Float): Int {
    val place = if (x < pinnedWidth) x else x + scroll.offset
    return columns.indices.lastOrNull { start(it) <= place } ?: 0
}

@Composable
private fun Expander(isOpen: Boolean, onToggle: () -> Unit) {
    val turn by animateFloatAsState(if (isOpen) 90f else 0f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "expand")
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    IconButton(onToggle) {
        Icon(
            Icons.AutoMirrored.Outlined.KeyboardArrowRight, stringResource(if (isOpen) R.string.dash_table_close_row else R.string.dash_table_open_row),
            Modifier.rotate(if (isRtl) -turn else turn), tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** A header or a row of a table inside a row, on a sheet that runs from its first to its last part. */
@Composable
private fun LazyItemScope.SubPart(table: SubTable, width: Int, style: TableStyle, modifier: Modifier, isFirst: Boolean, isLast: Boolean, content: @Composable (Grid) -> Unit) {
    val density = LocalDensity.current
    val grid = remember(table, width, density) {
        Grid.of(table.columns, table.natural, width - with(density) { (SUB_START + SUB_END).roundToPx() }, 0, table.scroll, density)
    }
    SideEffect { table.scroll.limit(grid.overflow) }
    val top = if (isFirst) 16.dp else 0.dp
    val bottom = if (isLast) 16.dp else 0.dp
    Box(
        modifier.padding(start = SUB_START, end = SUB_END, bottom = if (isLast) 12.dp else 0.dp, top = if (isFirst) 4.dp else 0.dp)
            .background(style.colors.surfaceContainerHigh, RoundedCornerShape(top, top, bottom, bottom))
            .scrollable(
                table.scroll.state, Orientation.Horizontal, enabled = grid.overflow > 0,
                reverseDirection = ScrollableDefaults.reverseDirection(LocalLayoutDirection.current, Orientation.Horizontal, reverseScrolling = false),
            )
            .edges(grid, 0.dp, style),
    ) { content(grid) }
}

@Composable
private fun FooterRow(footer: List<List<FooterLine>>, grid: Grid, lead: Dp, style: TableStyle, maxHeight: Dp) {
    val type = style.type
    val lineHeight = maxOf(24.dp, type.lineHeight() + 4.dp)
    val wanted = footer.maxOf { it.size }
    if (wanted == 0) return
    val count = ((maxHeight - 12.dp) / lineHeight).toInt().coerceIn(1, wanted)
    // One label for the whole line when the first column has nothing to say itself.
    val names = footer.filter { it.isNotEmpty() }.map { lines -> lines.map { it.name } }.distinct().singleOrNull()?.takeIf { footer[0].isEmpty() }
    val line = style.colors.outlineVariant
    val label = type.label.copy(color = style.colors.onSurfaceVariant)
    Row(
        Modifier.fillMaxWidth().height(lineHeight * count + 12.dp).background(style.colors.surfaceContainerHigh).drawBehind { hairline(line, 0.5.dp.toPx()) },
    ) {
        if (lead > 0.dp) Spacer(Modifier.width(lead))
        CellStrip(grid, Modifier.weight(1f).fillMaxHeight()) { i ->
            val column = grid.columns[i]
            val lines = if (i == 0 && names != null) names.map { FooterLine(it, null) } else footer[i]
            Column(
                Modifier.fillMaxSize().padding(
                    start = if (i == 0) EDGE_PADDING else CELL_PADDING, end = if (i == grid.columns.lastIndex) EDGE_PADDING else CELL_PADDING, top = 6.dp, bottom = 6.dp,
                ).semantics(mergeDescendants = true) { if (i > 0 || names == null) contentDescription = column.title },
            ) {
                lines.take(count).forEach { part ->
                    // A name keeps close to its value, so that it's clear which column it's about.
                    val align = when (column.align) {
                        CellAlign.START -> if (column.look is CellLook.Gauge || column.look is CellLook.Spark) Alignment.End else Alignment.Start
                        CellAlign.CENTER -> Alignment.CenterHorizontally
                        CellAlign.END -> Alignment.End
                    }
                    Row(Modifier.height(lineHeight).fillMaxWidth(), Arrangement.spacedBy(LABEL_GAP, align), Alignment.CenterVertically) {
                        if (part.value != null && names == null || i == 0 && names != null) {
                            BasicText(part.name, Modifier.weight(1f, fill = false), style = label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (part.value != null) BasicText(
                            part.value, style = type.strong.copy(color = style.colors.onSurface),
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun NoRows(isFiltered: Boolean, onClearFilters: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(24.dp), Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally) {
        Text(
            stringResource(if (isFiltered) R.string.dash_table_no_match else R.string.dash_table_no_rows),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
        )
        if (isFiltered) TextButton(onClearFilters) { Text(stringResource(R.string.action_clear_filters)) }
    }
}

/** Shows how far down the list is while it moves. In full screen it can be dragged, to get through long tables. */
@Composable
private fun Thumb(list: LazyListState, count: Int, canDrag: Boolean, modifier: Modifier) {
    val isLong by remember(count) { derivedStateOf { count > 2 * list.layoutInfo.visibleItemsInfo.size && list.layoutInfo.visibleItemsInfo.isNotEmpty() } }
    if (!isLong) return
    var isDragging by remember { mutableStateOf(false) }
    val alpha by animateFloatAsState(if (isDragging || list.isScrollInProgress) 1f else if (canDrag) 0.35f else 0f, label = "thumb")
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Box(modifier) {
        val drag = if (!canDrag) Modifier else Modifier.pointerInput(count) {
            detectVerticalDragGestures({ isDragging = true }, { isDragging = false }, { isDragging = false }) { change, _ ->
                val length = thumbLength(list, count, size.height.toFloat())
                val part = ((change.position.y - length / 2) / (size.height - length)).coerceIn(0f, 1f)
                list.requestScrollToItem((part * (count - list.layoutInfo.visibleItemsInfo.size + 1)).toInt().coerceIn(0, count - 1))
            }
        }
        Spacer(
            Modifier.align(Alignment.CenterEnd).width(if (canDrag) 24.dp else 8.dp).fillMaxHeight().then(drag).drawBehind {
                if (alpha == 0f) return@drawBehind
                val length = thumbLength(list, count, size.height)
                val visible = list.layoutInfo.visibleItemsInfo.size
                val first = list.layoutInfo.visibleItemsInfo.firstOrNull() ?: return@drawBehind
                val at = (first.index - first.offset.toFloat() / first.size.coerceAtLeast(1)) / (count - visible + 1).coerceAtLeast(1)
                val wide = (if (isDragging) 6.dp else 3.dp).toPx()
                val x = if (layoutDirection == LayoutDirection.Rtl) 3.dp.toPx() else size.width - wide - 3.dp.toPx()
                drawRoundRect(color.copy(alpha = 0.5f * alpha), Offset(x, (size.height - length) * at.coerceIn(0f, 1f)), Size(wide, length), CornerRadius(wide / 2))
            },
        )
    }
}

private fun Density.thumbLength(list: LazyListState, count: Int, height: Float): Float =
    (height * list.layoutInfo.visibleItemsInfo.size / count).coerceAtLeast(40.dp.toPx()).coerceAtMost(height)

/** Which of several frames is shown. */
@Composable
private fun FramePicker(sources: List<TableSource>, index: Int, onPick: (Int) -> Unit) {
    var isOpen by remember { mutableStateOf(false) }
    val fallback = stringResource(R.string.dash_table_frame)
    fun name(i: Int) = frameName(sources[i].frame) ?: "$fallback ${i + 1}"
    Box {
        TextButton({ isOpen = true }, Modifier.padding(start = 4.dp)) {
            Text(name(index), Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(Icons.Outlined.ArrowDropDown, stringResource(R.string.dash_table_pick_frame), Modifier.size(20.dp))
        }
        DropdownMenu(isOpen, { isOpen = false }) {
            // A menu lays out all it has, and there can be a thousand series.
            Box(Modifier.width(280.dp).height((48.dp * sources.size).coerceAtMost(336.dp))) {
                LazyColumn(state = rememberLazyListState((index - 2).coerceAtLeast(0))) {
                    items(sources.size) { i ->
                        DropdownMenuItem(
                            { Text(name(i), maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = if (i == index) FontWeight.SemiBold else null) },
                            onClick = {
                                isOpen = false
                                onPick(i)
                            },
                            modifier = if (i == index) Modifier.background(MaterialTheme.colorScheme.secondaryContainer) else Modifier,
                        )
                    }
                }
            }
        }
    }
}

/** As Grafana calls it: its own name, or those of its columns. */
internal fun frameName(frame: DisplayFrame): String? = frame.name?.takeIf { it.isNotBlank() }
    ?: frame.fields.filter { it.type != FieldType.TIME }.takeIf { it.isNotEmpty() }?.joinToString(", ") { it.title }
    ?: frame.frame.refId?.takeIf { it.isNotBlank() }
