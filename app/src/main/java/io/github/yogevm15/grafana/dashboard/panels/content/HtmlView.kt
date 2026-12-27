package io.github.yogevm15.grafana.dashboard.panels.content

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckBox
import androidx.compose.material.icons.outlined.CheckBoxOutlineBlank
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.WebAsset
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.ui.markdown.highlight
import io.github.yogevm15.grafana.dashboard.chart.SvgPainter
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** What the drawn text needs from around it. */
@Immutable
internal class HtmlActions(val rest: GrafanaRest?, val openUrl: (String) -> Unit)

/** Boxes and lines below each other. As in a browser, of two margins that meet the larger one counts. */
@Composable
internal fun Flows(flows: List<Flow>, actions: HtmlActions, modifier: Modifier = Modifier) {
    Column(modifier) {
        flows.forEachIndexed { i, flow ->
            if (i > 0) {
                val gap = maxOf(flows[i - 1].box.margin.bottom, flow.box.margin.top)
                if (gap > 0) Spacer(Modifier.height(gap.dp))
            }
            FlowView(flow, actions)
        }
    }
}

@Composable
private fun FlowView(flow: Flow, actions: HtmlActions, isInRow: Boolean = false) {
    val modifier = Modifier.box(flow.box, isInRow)
    when (flow) {
        is Lines -> if (flow.isCode) CodeView(flow, modifier) else LinesView(flow, actions, modifier)
        is Stack -> if (flow.flex != null) FlexRow(flow.children, flow.flex, actions, modifier) else Flows(flow.children, actions, modifier)
        is Items -> ItemsView(flow, actions, modifier)
        is HtmlTable -> TableView(flow, actions, modifier)
        is Picture -> PictureView(flow, actions, modifier, isInRow)
        is Embed -> EmbedView(flow, actions, modifier)
        is Fold -> FoldView(flow, actions, modifier)
        is Divider -> HorizontalDivider(modifier.fillMaxWidth())
    }
}

/** The size, ground and edges of a box. In a row, the row decides how wide it is. */
private fun Modifier.box(box: BoxStyle, isInRow: Boolean): Modifier {
    val shape = if (box.isRound) CircleShape else RoundedCornerShape(box.radius.dp)
    var m = this
    if (!isInRow) {
        if (box.margin.start > 0 || box.margin.end > 0) m = m.padding(start = box.margin.start.dp, end = box.margin.end.dp)
        val isNarrow = box.width != null || box.widthShare != null || box.maxWidth != null
        if (isNarrow && (box.isCentered || box.isPushed)) {
            m = m.fillMaxWidth().wrapContentWidth(if (box.isCentered) Alignment.CenterHorizontally else Alignment.End)
        }
        if (box.maxWidth != null) m = m.widthIn(max = box.maxWidth.dp)
        if (box.widthShare != null) m = m.fillMaxWidth(box.widthShare)
        else if (box.width != null) m = m.width(box.width.dp)
        else if (box.hasEdge) m = m.fillMaxWidth()
    }
    if (box.height != null) m = m.heightIn(min = box.height.dp)
    if (box.opacity < 1f) m = m.alpha(box.opacity)
    if (box.fill != null) m = m.background(box.fill.brush(), shape)
    val edges = listOf(box.top, box.end, box.bottom, box.start)
    if (edges.any { it != null }) {
        val first = edges[0]
        if (first != null && edges.all { it?.width == first.width && it.color == first.color }) m = m.border(
            first.width.dp, first.color ?: EDGE, shape,
        )
        else m = m.clip(shape).drawBehind { edges(box) }
        m = m.padding(
            start = (box.start?.width ?: 0f).dp, top = (box.top?.width ?: 0f).dp, end = (box.end?.width ?: 0f).dp,
            bottom = (box.bottom?.width ?: 0f).dp,
        )
    }
    return if (box.padding.isEmpty) m else m.padding(box.padding.start.dp, box.padding.top.dp, box.padding.end.dp, box.padding.bottom.dp)
}

/** For an edge without a color of its own; visible on light and dark. */
private val EDGE = Color(0x66808080)

private fun Fill.brush(): Brush = when {
    colors.size == 1 -> SolidColor(colors[0])
    isHorizontal -> Brush.horizontalGradient(colors)
    else -> Brush.verticalGradient(colors)
}

private fun DrawScope.edges(box: BoxStyle) {
    val isRtl = layoutDirection == LayoutDirection.Rtl
    fun draw(edge: Border?, at: (Float) -> Pair<Offset, Size>) = edge?.let {
        val (offset, size) = at(it.width.dp.toPx())
        drawRect(it.color ?: EDGE, offset, size)
    }
    val right = { w: Float -> Offset(size.width - w, 0f) to Size(w, size.height) }
    val left = { w: Float -> Offset.Zero to Size(w, size.height) }
    draw(box.top) { Offset.Zero to Size(size.width, it) }
    draw(box.bottom) { Offset(0f, size.height - it) to Size(size.width, it) }
    draw(box.start, if (isRtl) right else left)
    draw(box.end, if (isRtl) left else right)
}

// --- text -----------------------------------------------------------------------------------------

private const val LINE_HEIGHT = 1.43f

private class BadgeRange(val badge: Badge, val start: Int, val end: Int, val size: Float)

@Composable
private fun LinesView(lines: Lines, actions: HtmlActions, modifier: Modifier) {
    val (text, badges) = remember(lines, actions) { annotate(lines.runs, actions.openUrl) }
    val first = lines.runs.first().look
    val size = lines.runs.maxOf { it.look.size }
    val isHeading = first.weight >= 600 && first.size >= 17f && lines.runs.all { it.look.weight >= 600 }
    var layout by remember(text) { mutableStateOf<TextLayoutResult?>(null) }
    val wraps = first.wraps
    Text(
        text,
        modifier.then(if (isHeading) Modifier.semantics { heading() } else Modifier)
            .then(if (wraps) Modifier else Modifier.horizontalScroll(rememberScrollState()))
            .then(if (badges.isEmpty()) Modifier else Modifier.drawBehind { layout?.let { badges(it, badges) } })
            // Centered text needs room to be centered in.
            .then(if (lines.align == TextAlign.Start) Modifier else Modifier.fillMaxWidth()),
        style = TextStyle(
            color = first.color, fontSize = size.sp,
            lineHeight = (size * if (first.mono && first.keepsSpace) 1.3f else if (size > 18) 1.25f else LINE_HEIGHT).sp,
            textAlign = lines.align, textDirection = if (first.keepsSpace && first.mono) TextDirection.Ltr else TextDirection.Content,
        ),
        softWrap = wraps,
        onTextLayout = { layout = it },
    )
}

private fun annotate(runs: List<Run>, openUrl: (String) -> Unit): Pair<AnnotatedString, List<BadgeRange>> {
    val badges = mutableListOf<BadgeRange>()
    val text = buildAnnotatedString {
        runs.forEachIndexed { i, run ->
            val look = run.look
            val badge = look.badge
            val style = look.span()
            val starts = badge != null && runs.getOrNull(i - 1)?.look?.badge !== badge
            val ends = badge != null && runs.getOrNull(i + 1)?.look?.badge !== badge
            if (starts) append(EDGE_SPACE)
            val from = length
            if (look.link == null) withStyle(style) { append(run.text) }
            else withLink(LinkAnnotation.Clickable(
                look.link, TextLinkStyles(style, pressedStyle = SpanStyle(background = look.color.copy(alpha = 0.2f))),
            ) { openUrl(look.link) }) { append(run.text) }
            if (badge != null) badges += BadgeRange(badge, if (starts) from - 1 else from, if (ends) length + 1 else length, look.size)
            if (ends) append(EDGE_SPACE)
        }
    }
    // One ground for a badge made of several runs.
    val merged = badges.fold(mutableListOf<BadgeRange>()) { out, b ->
        val last = out.lastOrNull()
        if (last?.badge === b.badge) out[out.lastIndex] = BadgeRange(b.badge, last.start, b.end, maxOf(last.size, b.size)) else out += b
        out
    }
    return text to merged
}

/** Room for the ends of a badge. It doesn't break off the word. */
private const val EDGE_SPACE = "\u202F"

private fun TextLook.span() = SpanStyle(
    color = color, fontSize = size.sp, fontWeight = FontWeight(weight), fontStyle = if (italic) FontStyle.Italic else null,
    fontFamily = if (mono) FontFamily.Monospace else null, letterSpacing = if (spacing == 0f) TextUnit.Unspecified else spacing.sp,
    baselineShift = if (shift == 0) null else if (shift > 0) BaselineShift.Superscript else BaselineShift.Subscript,
    textDecoration = listOfNotNull(
        TextDecoration.Underline.takeIf { underline }, TextDecoration.LineThrough.takeIf { strike },
    ).takeIf { it.isNotEmpty() }?.let(TextDecoration::combine),
)

private fun DrawScope.badges(layout: TextLayoutResult, badges: List<BadgeRange>) {
    val length = layout.layoutInput.text.length
    for (b in badges) {
        val end = b.end.coerceAtMost(length)
        if (b.start >= end) continue
        val first = layout.getLineForOffset(b.start)
        for (line in first..layout.getLineForOffset(end - 1)) {
            val from = maxOf(b.start, layout.getLineStart(line))
            val to = minOf(end, layout.getLineEnd(line, visibleEnd = true))
            // Only the room behind the last word, when that didn't fit into its line.
            if (from >= to || line > first && (from until to).all { layout.layoutInput.text[it] == EDGE_SPACE[0] }) continue
            val a = layout.getBoundingBox(from)
            val z = layout.getBoundingBox(to - 1)
            val em = b.size.sp.toPx()
            val top = layout.getLineBaseline(line) - em * 1.02f
            val at = Offset(minOf(a.left, z.left), top)
            val size = Size(maxOf(a.right, z.right) - at.x, em * 1.36f)
            val corner = CornerRadius(minOf(b.badge.radius.dp.toPx(), size.height / 2))
            drawRoundRect(b.badge.fill, at, size, corner)
            b.badge.border?.let { drawRoundRect(it, at, size, corner, style = Stroke(1.dp.toPx())) }
        }
    }
}

@Composable
private fun CodeView(code: Lines, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val source = remember(code) { code.runs.joinToString("") { it.text } }
    val text = remember(source, code.language, colors) { highlight(source, code.language.orEmpty(), colors) }
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = colors.surfaceContainerHigh) {
        Text(
            text, Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 10.dp),
            style = MaterialTheme.typography.bodySmall.copy(
                fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr,
            ), color = colors.onSurface, softWrap = false,
        )
    }
}

@Composable
private fun ItemsView(list: Items, actions: HtmlActions, modifier: Modifier) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    val hasNumbers = list.items.any { it.marker.endsWith('.') }
    Column(modifier) {
        list.items.forEachIndexed { i, item ->
            if (i > 0) Spacer(Modifier.height(4.dp))
            Row {
                if (item.isDone != null) {
                    Icon(
                        if (item.isDone) Icons.Outlined.CheckBox else Icons.Outlined.CheckBoxOutlineBlank,
                        stringResource(if (item.isDone) R.string.assistant_task_done else R.string.assistant_task_todo),
                        Modifier.padding(end = 8.dp).size(20.dp), tint = if (item.isDone) MaterialTheme.colorScheme.primary else quiet,
                    )
                } else if (item.marker.isNotEmpty()) {
                    Text(
                        item.marker, Modifier.widthIn(min = if (hasNumbers) 24.dp else 16.dp).padding(end = 6.dp),
                        style = TextStyle(
                            quiet, 14.sp, FontWeight.SemiBold, lineHeight = (14 * LINE_HEIGHT).sp, fontFeatureSettings = "tnum",
                        ),
                    )
                }
                Flows(item.children, actions, Modifier.weight(1f))
            }
        }
    }
}

// --- side by side ---------------------------------------------------------------------------------

/**
 * Boxes next to each other. Those that say so share the room that's left. What doesn't fit goes
 * to the next line even when it shouldn't: these rows were made for a wide screen.
 */
@Composable
private fun FlexRow(children: List<Flow>, flex: Flex, actions: HtmlActions, modifier: Modifier) {
    Layout(
        { children.forEach { flow -> Box(propagateMinConstraints = true) { FlowView(flow, actions, isInRow = true) } } }, modifier,
    ) { measurables, constraints ->
        val gap = flex.gap.dp.roundToPx()
        val room = if (constraints.hasBoundedWidth) constraints.maxWidth
        else measurables.sumOf { it.maxIntrinsicWidth(Constraints.Infinity) } + gap * children.size
        val least = IntArray(children.size)
        val wanted = IntArray(children.size) { i ->
            val box = children[i].box
            val fixed = (box.widthShare?.let { it * room } ?: box.width?.dp?.toPx())?.toInt()?.coerceAtMost(room)
            least[i] = maxOf(
                fixed ?: measurables[i].minIntrinsicWidth(Constraints.Infinity), box.minWidth.dp.roundToPx(),
            ).coerceAtMost(room)
            maxOf(least[i], fixed ?: if (box.grow > 0) 0 else measurables[i].maxIntrinsicWidth(Constraints.Infinity)).coerceAtMost(room)
        }
        val needed = if (flex.wraps) wanted else least
        val lines = mutableListOf(mutableListOf<Int>())
        var used = 0
        children.indices.forEach { i ->
            if (lines.last().isNotEmpty() && used + gap + needed[i] > room) {
                lines += mutableListOf<Int>()
                used = 0
            }
            used += needed[i] + if (lines.last().isEmpty()) 0 else gap
            lines.last() += i
        }
        val placeables = arrayOfNulls<Placeable>(children.size)
        val lineHeights = lines.map { line ->
            shareOut(line, wanted, least, children, room - gap * (line.size - 1))
            val isStretched = flex.align == "stretch"
            val height = if (isStretched && line.size > 1) line.maxOf { measurables[it].maxIntrinsicHeight(wanted[it]) } else 0
            val least = if (lines.size == 1 && constraints.minHeight > 0) constraints.minHeight else 0
            maxOf(
                least,
                line.maxOfOrNull { i -> measurables[i].measure(Constraints(
                    wanted[i], wanted[i], height, Constraints.Infinity,
                )).also { placeables[i] = it }.height } ?: 0,
            )
        }
        val width = if (constraints.hasBoundedWidth) room else lines.maxOf { line -> line.sumOf { wanted[it] } + gap * (line.size - 1) }
        layout(width, lineHeights.sum() + gap * (lines.size - 1)) {
            var y = 0
            lines.forEachIndexed { n, line ->
                val spare = (width - line.sumOf { wanted[it] } - gap * (line.size - 1)).coerceAtLeast(0)
                val pushed = line.firstOrNull { children[it].box.isPushed }
                var between = gap
                var x = if (pushed != null) 0 else when (flex.justify) {
                    "center" -> spare / 2
                    "end", "right" -> spare
                    "space-around" -> { between += spare / line.size; spare / line.size / 2 }
                    "space-evenly" -> { between += spare / (line.size + 1); spare / (line.size + 1) }
                    "space-between" -> { if (line.size > 1) between += spare / (line.size - 1); 0 }
                    else -> 0
                }
                for (i in line) {
                    if (i == pushed) x += spare
                    val placeable = placeables[i] ?: continue
                    val below = lineHeights[n] - placeable.height
                    placeable.placeRelative(
                        x,
                        y + if (flex.align == "center" || flex.align == "baseline") below / 2 else if (flex.align == "end") below else 0,
                    )
                    x += placeable.width + between
                }
                y += lineHeights[n] + gap
            }
        }
    }
}

/** Fits the [wanted] widths of one line into [room]: grows those that may grow, or shrinks all towards the [least]. */
private fun shareOut(line: List<Int>, wanted: IntArray, least: IntArray, children: List<Flow>, room: Int) {
    val growing = line.filter { children[it].box.grow > 0 }
    val spare = room - line.sumOf { wanted[it] }
    if (spare > 0 && growing.isNotEmpty()) {
        val shared = spare + growing.sumOf { wanted[it] }
        val parts = growing.sumOf { children[it].box.grow.toDouble() }
        val fair = growing.associateWith { (shared * children[it].box.grow / parts).toInt() }
        // Where one needs more than its share, all only grow by the same amount.
        if (fair.all { (i, width) -> width >= wanted[i] }) fair.forEach { (i, width) -> wanted[i] = width }
        else growing.forEach { wanted[it] += (spare * children[it].box.grow / parts).toInt() }
    } else if (spare < 0) {
        val give = line.sumOf { wanted[it] - least[it] }
        if (give > 0) line.forEach { wanted[it] -= ((wanted[it] - least[it]).toLong() * -spare / give).toInt().coerceAtMost(wanted[it] - least[it]) }
    }
}

// --- tables ---------------------------------------------------------------------------------------

private val MAX_COLUMN = 240.dp

/** As wide as its content; scrolls sideways when even its narrowest form doesn't fit. */
@Composable
private fun TableView(table: HtmlTable, actions: HtmlActions, modifier: Modifier) {
    val line = MaterialTheme.colorScheme.outlineVariant
    val header = MaterialTheme.colorScheme.surfaceContainerHigh
    val cells = remember(table) { table.places() }
    val columns = remember(table) { cells.maxOf { it.column + it.cell.span } }
    val room = remember { intArrayOf(0) }
    val edge = if (table.hasLines) 10.dp else 6.dp
    val shape = MaterialTheme.shapes.small
    val content: @Composable () -> Unit = {
        cells.forEach { place ->
            val cell = place.cell
            val fill = cell.fill?.let { Modifier.background(it.brush()) } ?: if (cell.isHeader && table.hasLines) Modifier.background(header) else Modifier
            val rule = if (table.hasLines && place.row > 0) Modifier.drawBehind { drawLine(
                line, Offset.Zero, Offset(size.width, 0f), 1.dp.toPx(),
            ) } else Modifier
            Box(fill.then(rule).padding(horizontal = edge, vertical = if (table.hasLines) 7.dp else 4.dp), Alignment.CenterStart) {
                Flows(cell.children, actions, Modifier.fillMaxWidth())
            }
        }
    }
    val frame = if (table.hasLines) Modifier.border(1.dp, line, shape).clip(shape) else Modifier
    Box(
        modifier.layout { measurable, constraints ->
            room[0] = if (constraints.hasBoundedWidth) constraints.maxWidth else Constraints.Infinity
            measurable.measure(constraints).run { layout(width, height) { place(0, 0) } }
        }.then(frame).horizontalScroll(rememberScrollState()),
    ) {
        Layout(content) { measurables, _ ->
            val widths = columnWidths(
                columns, cells.map { it.column to it.cell.span }, room[0], table.isWide, MAX_COLUMN.roundToPx(),
                { measurables[it].minIntrinsicWidth(Constraints.Infinity) },
            ) {
                measurables[it].maxIntrinsicWidth(Constraints.Infinity)
            }
            val starts = widths.runningFold(0, Int::plus)
            val across = cells.map { starts[minOf(it.column + it.cell.span, columns)] - starts[it.column] }
            val heights = IntArray(table.rows.size)
            fun rows(place: HtmlTable.Place) = place.row until minOf(place.row + place.cell.down, heights.size)
            // Those over several rows come last: the lowest of these gets what is still missing.
            cells.indices.sortedBy { rows(cells[it]).last - cells[it].row }.forEach { i ->
                val own = rows(cells[i])
                heights[own.last] += (measurables[i].minIntrinsicHeight(across[i]) - own.sumOf { heights[it] }).coerceAtLeast(0)
            }
            val placeables = cells.mapIndexed { i, place -> measurables[i].measure(Constraints.fixed(across[i], rows(place).sumOf { heights[it] })) }
            val tops = heights.toList().runningFold(0, Int::plus)
            layout(widths.sum(), heights.sum()) { cells.forEachIndexed { i, place -> placeables[i].placeRelative(starts[place.column], tops[place.row]) } }
        }
    }
}

/** [cells] are the first column and the number of columns of each. Those over several columns fit in where they can. */
internal fun columnWidths(
    columns: Int, cells: List<Pair<Int, Int>>, room: Int, isWide: Boolean, cap: Int, min: (Int) -> Int, max: (Int) -> Int,
): IntArray {
    val least = IntArray(columns)
    val most = IntArray(columns)
    cells.forEachIndexed { i, (c, span) ->
        if (span > 1) return@forEachIndexed
        least[c] = maxOf(least[c], min(i).coerceAtMost(cap))
        most[c] = maxOf(most[c], max(i).coerceAtMost(maxOf(cap, least[c])))
    }
    cells.forEachIndexed { i, (c, span) ->
        val own = c until minOf(c + span, columns)
        val missing = min(i).coerceAtMost(cap) - own.sumOf { most[it] }
        if (span > 1 && missing > 0) own.forEach { most[it] += missing / span + 1; least[it] = maxOf(least[it], most[it]) }
    }
    val spare = room - most.sum()
    return when {
        room == Constraints.Infinity -> most
        spare >= 0 -> IntArray(columns) { if (isWide) most[it] + spare / columns + (if (it < spare % columns) 1 else 0) else most[it] }
        least.sum() <= room -> {
            val give = (most.sum() - least.sum()).coerceAtLeast(1)
            val widths = IntArray(columns) { most[it] - ((most[it] - least[it]).toLong() * -spare / give).toInt() }
            // What rounding left over.
            widths[widths.indices.maxBy { widths[it] - least[it] }] -= (widths.sum() - room).coerceAtLeast(0)
            widths
        }
        else -> least
    }
}

// --- pictures and other pages ---------------------------------------------------------------------

private sealed interface Loaded {
    data object Not : Loaded
    data object Failed : Loaded
    class Ready(val picture: AnyPicture) : Loaded
}

@Composable
private fun PictureView(picture: Picture, actions: HtmlActions, modifier: Modifier, isInRow: Boolean) {
    val address = remember(picture.src, actions.rest) { fullAddress(picture.src, actions.rest) }
    val state = key(address) {
        produceState(address?.let(::cachedAnyPicture)?.let(Loaded::Ready) ?: if (address == null) Loaded.Failed else Loaded.Not) {
            if (value is Loaded.Not) value = address?.let { loadAnyPicture(it, actions.rest) }?.let(Loaded::Ready) ?: Loaded.Failed
        }.value
    }
    val target = picture.link ?: address?.takeIf { !it.startsWith("data:") }
    val file = address?.toHttpUrlOrNull()?.pathSegments?.lastOrNull { it.isNotEmpty() }
    val label = picture.alt.ifEmpty { file ?: stringResource(R.string.dash_content_picture) }
    val aside = when (picture.align) {
        TextAlign.Center -> Alignment.CenterHorizontally
        TextAlign.End -> Alignment.End
        else -> Alignment.Start
    }
    val frame = if (isInRow) modifier else modifier.fillMaxWidth().wrapContentWidth(aside)
    when (state) {
        is Loaded.Ready -> {
            val shown = state.picture
            val ratio = shown.width / shown.height.coerceAtLeast(0.01f)
            val height = picture.height ?: picture.width?.let { it / ratio } ?: shown.height
            val painter = remember(shown) {
                when (shown) {
                    is AnyPicture.Pixels -> BitmapPainter(shown.image)
                    is AnyPicture.Shapes -> SvgPainter(shown.drawing)
                }
            }
            val width = (picture.width ?: (height * ratio)).coerceAtMost(4000f)
            Image(
                painter, picture.alt.ifEmpty { null },
                frame.width(width.dp).fittingHeight(width / height.coerceAtLeast(1f))
                    .then(if (picture.link == null) Modifier else Modifier.clickable(role = Role.Image) { actions.openUrl(picture.link) }),
                contentScale = ContentScale.Fit,
            )
        }
        Loaded.Not -> Box(
            frame.size(
                (picture.width ?: 120f).coerceAtMost(600f).dp,
                (picture.height ?: picture.width?.let { it / 3 } ?: 40f).coerceAtMost(320f).dp,
            )
                .background(MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.shapes.small),
        )
        Loaded.Failed -> LinkChip(
            { Icon(Icons.Outlined.Image, null, Modifier.size(18.dp)) }, label, frame, target?.let { { actions.openUrl(it) } },
        )
    }
}

/** As high as the width that was given allows, so a picture that had to shrink leaves no gap. */
private fun Modifier.fittingHeight(ratio: Float) = layout { measurable, constraints ->
    val width = constraints.maxWidth
    val height = (width / ratio.coerceAtLeast(0.01f)).toInt().coerceIn(1, 20_000)
    measurable.measure(Constraints.fixed(width, height)).run { layout(width, height) { place(0, 0) } }
}

/** Stands for something that can't be shown here but can be opened. */
@Composable
private fun LinkChip(icon: @Composable () -> Unit, label: String, modifier: Modifier, onClick: (() -> Unit)?) {
    val content = @Composable {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            icon()
            Spacer(Modifier.width(8.dp))
            Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    val color = MaterialTheme.colorScheme.surfaceContainerHigh
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    if (onClick == null) Surface(modifier, MaterialTheme.shapes.medium, color, quiet, content = content)
    else Surface(onClick, modifier, shape = MaterialTheme.shapes.medium, color = color, contentColor = quiet, content = content)
}

@Composable
private fun EmbedView(embed: Embed, actions: HtmlActions, modifier: Modifier) {
    val address = remember(embed.url, actions.rest) { fullAddress(embed.url, actions.rest) }
    val place = address?.toHttpUrlOrNull()?.let { it.host + it.encodedPath.trimEnd('/') }
    val label = embed.title.ifEmpty { place ?: stringResource(R.string.dash_content_embedded) }
    LinkChip(
        { Icon(Icons.Outlined.WebAsset, stringResource(R.string.dash_content_embedded), Modifier.size(18.dp)) }, label, modifier,
        address?.let { { actions.openUrl(it) } },
    )
}

@Composable
private fun FoldView(fold: Fold, actions: HtmlActions, modifier: Modifier) {
    var isOpen by rememberSaveable { mutableStateOf(fold.isOpen) }
    val state = stringResource(if (isOpen) R.string.assistant_expanded else R.string.assistant_collapsed)
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).clickable(
                onClickLabel = state, role = Role.Button,
            ) { isOpen = !isOpen }.heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (fold.summary.isEmpty()) Text(
                stringResource(R.string.assistant_show_details), Modifier.weight(1f),
            ) else Flows(fold.summary, actions, Modifier.weight(1f))
            Icon(
                Icons.Rounded.ExpandMore, state, Modifier.rotate(if (isOpen) 180f else 0f),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        AnimatedVisibility(isOpen) { Flows(fold.children, actions, Modifier.fillMaxWidth().padding(bottom = 8.dp)) }
    }
}
