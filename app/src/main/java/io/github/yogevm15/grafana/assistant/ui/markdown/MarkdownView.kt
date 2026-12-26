package io.github.yogevm15.grafana.assistant.ui.markdown

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckBox
import androidx.compose.material.icons.outlined.CheckBoxOutlineBlank
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.ui.LocalContentActions
import kotlinx.coroutines.delay

/** A whole Markdown text. The chat list shows [MarkdownBlock]s one by one instead, so long answers stay cheap. */
@Composable
fun Markdown(text: String, modifier: Modifier = Modifier) {
    val blocks = remember(text) { parseMarkdown(text) }
    val rtl = remember(text) { isRtl(text) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        blocks.forEach { MarkdownBlock(it, rtl) }
    }
}

/**
 * The whole answer as one text, to select any part of it: a selection can't
 * keep the line breaks between separate texts. Links are only words here.
 */
@Composable
fun SelectableAnswer(text: String) {
    val type = MaterialTheme.typography
    val code = SpanStyle(fontFamily = FontFamily.Monospace, fontSize = 0.9.em)
    val whole = remember(text, type) {
        buildAnnotatedString {
            fun inline(raw: String) = append(parseInline(raw, true), false, code, TextLinkStyles(SpanStyle())) {}
            fun blocks(list: List<Block>, indent: String, tight: Boolean = false) {
                list.forEachIndexed { i, b ->
                    if (i > 0) append(if (tight) "\n$indent" else "\n\n$indent")
                    when (b) {
                        is Block.Heading -> withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, fontSize = type.titleMedium.fontSize)) { inline(b.text) }
                        is Block.Paragraph -> inline(b.text)
                        is Block.Code -> withStyle(code) { append(b.code) }
                        is Block.Quote -> blocks(b.blocks, indent)
                        is Block.Items -> b.items.forEachIndexed { n, item ->
                            if (n > 0) append("\n$indent")
                            append(if (item.checked != null) (if (item.checked) "☑ " else "☐ ") else if (b.ordered) "${b.start + n}. " else "• ")
                            blocks(item.blocks, "$indent    ", tight = true)
                        }
                        is Block.Table -> (listOf(b.header) + b.rows).forEachIndexed { n, row ->
                            if (n > 0) append("\n$indent")
                            row.forEachIndexed { c, cell -> if (c > 0) append(" | "); inline(cell) }
                        }
                        Block.Rule -> append("———")
                    }
                }
            }
            blocks(parseMarkdown(text), "")
        }
    }
    SelectionContainer {
        // Every paragraph finds its own direction.
        Text(whole, Modifier.fillMaxWidth(), style = type.bodyLarge.copy(textDirection = TextDirection.Content))
    }
}

/**
 * One block. [fallbackRtl] is the direction of the whole answer, for blocks
 * without letters of their own. [open]: this block is still being written.
 */
@Composable
fun MarkdownBlock(block: Block, fallbackRtl: Boolean? = null, open: Boolean = false, modifier: Modifier = Modifier) {
    val rtl = remember(block, fallbackRtl) { isRtl(block.prose()) ?: fallbackRtl }
        ?: (LocalLayoutDirection.current == LayoutDirection.Rtl)
    val direction = if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr
    when (block) {
        // Code reads left to right in every language.
        is Block.Code -> CodeBlock(block, modifier)
        else -> CompositionLocalProvider(LocalLayoutDirection provides direction) {
            when (block) {
                is Block.Heading -> InlineText(block.text, headingStyle(block.level), open, modifier.fillMaxWidth().padding(top = 4.dp).semantics { heading() })
                is Block.Paragraph -> InlineText(block.text, MaterialTheme.typography.bodyLarge, open, modifier.fillMaxWidth())
                is Block.Quote -> Quote(block, open, modifier)
                is Block.Items -> ItemList(block, open, modifier)
                is Block.Table -> Table(block, modifier)
                Block.Rule -> HorizontalDivider(modifier.padding(vertical = 4.dp))
                is Block.Code -> Unit
            }
        }
    }
}

@Composable
private fun headingStyle(level: Int): TextStyle = when (level) {
    1 -> MaterialTheme.typography.headlineSmall
    2 -> MaterialTheme.typography.titleLarge
    3 -> MaterialTheme.typography.titleMedium
    else -> MaterialTheme.typography.titleSmall
}.copy(fontWeight = FontWeight.SemiBold)

/** Text of one block, in its own direction but on the side its surroundings ask for. */
@Composable
private fun InlineText(text: String, style: TextStyle, open: Boolean, modifier: Modifier = Modifier, align: TextAlign? = null) {
    val outer = LocalLayoutDirection.current == LayoutDirection.Rtl
    val rtl = remember(text, outer) { isRtl(text) ?: outer }
    val nodes = remember(text, open) { parseInline(text, open) }
    SelectionContainer {
        Text(
            text = annotated(nodes, rtl),
            modifier = modifier,
            style = style.copy(
                textDirection = if (rtl) TextDirection.Rtl else TextDirection.Ltr,
                textAlign = align ?: if (outer) TextAlign.Right else TextAlign.Left,
            ),
        )
    }
}

@Composable
private fun annotated(nodes: List<Inline>, rtl: Boolean): AnnotatedString {
    val openUrl = LocalContentActions.current.openUrl
    val code = SpanStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = 0.9.em,
        background = MaterialTheme.colorScheme.surfaceContainerHighest,
    )
    val link = TextLinkStyles(
        SpanStyle(color = MaterialTheme.colorScheme.primary, textDecoration = TextDecoration.Underline),
        pressedStyle = SpanStyle(background = MaterialTheme.colorScheme.primaryContainer),
    )
    return remember(nodes, rtl, code, link, openUrl) {
        buildAnnotatedString { append(nodes, rtl, code, link, openUrl) }
    }
}

private fun AnnotatedString.Builder.append(
    nodes: List<Inline>, rtl: Boolean, code: SpanStyle, link: TextLinkStyles, openUrl: (String) -> Unit,
) {
    fun inner(children: List<Inline>) = append(children, rtl, code, link, openUrl)
    for (n in nodes) when (n) {
        is Inline.Text -> append(n.text)
        // Isolated left to right, so brackets and operators keep their order inside right-to-left text.
        is Inline.Code -> withStyle(code) { append(if (rtl) "\u2066${n.text}\u2069" else n.text) }
        is Inline.Strong -> withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { inner(n.children) }
        is Inline.Emphasis -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { inner(n.children) }
        is Inline.Strike -> withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) { inner(n.children) }
        is Inline.Link ->
            if (n.url.isEmpty()) withStyle(link.style!!) { inner(n.children) }
            else withLink(LinkAnnotation.Clickable(n.url, link) { openUrl(n.url) }) { inner(n.children) }
    }
}

@Composable
private fun Quote(block: Block.Quote, open: Boolean, modifier: Modifier) {
    val bar = MaterialTheme.colorScheme.outlineVariant
    // Drawn, not laid out beside the text: a table can't say how tall it would be, which a bar of the same height needs.
    val beside = Modifier.drawBehind {
        val width = 4.dp.toPx()
        val x = if (layoutDirection == LayoutDirection.Rtl) size.width - width else 0f
        drawRoundRect(bar, Offset(x, 0f), Size(width, size.height), CornerRadius(width / 2))
    }
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurfaceVariant) {
        Column(modifier.fillMaxWidth().then(beside).padding(start = 16.dp, top = 4.dp, bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            block.blocks.forEachIndexed { i, b -> MarkdownBlock(b, open = open && i == block.blocks.lastIndex) }
        }
    }
}

@Composable
private fun ItemList(block: Block.Items, open: Boolean, modifier: Modifier) {
    val done = stringResource(R.string.assistant_task_done)
    val todo = stringResource(R.string.assistant_task_todo)
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(if (block.loose) 10.dp else 6.dp)) {
        block.items.forEachIndexed { i, item ->
            Row {
                val text = MaterialTheme.typography.bodyLarge
                when (item.checked) {
                    null -> Text(
                        if (block.ordered) "${block.start + i}." else "•",
                        Modifier.widthIn(min = if (block.ordered) 28.dp else 20.dp).padding(end = 8.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = text,
                    )
                    else -> Icon(
                        if (item.checked) Icons.Outlined.CheckBox else Icons.Outlined.CheckBoxOutlineBlank,
                        contentDescription = if (item.checked) done else todo,
                        modifier = Modifier.padding(end = 8.dp, top = 2.dp).size(20.dp),
                        tint = if (item.checked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    item.blocks.forEachIndexed { n, b ->
                        val last = open && i == block.items.lastIndex && n == item.blocks.lastIndex
                        // Text keeps the list's side; nested blocks find their own.
                        if (b is Block.Paragraph) InlineText(b.text, text, last, Modifier.fillMaxWidth())
                        else MarkdownBlock(b, LocalLayoutDirection.current == LayoutDirection.Rtl, last)
                    }
                }
            }
        }
    }
}

@Composable
private fun CodeBlock(block: Block.Code, modifier: Modifier) {
    val actions = LocalContentActions.current
    val colors = MaterialTheme.colorScheme
    val text = remember(block, colors) { highlight(block.code, block.language, colors) }
    val explore = remember(block, actions) { if (block.closed) actions.explorePath(block.language, block.code) else null }
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = colors.surfaceContainerHigh) {
            Column {
                Row(Modifier.padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        languageLabel(block.language),
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.onSurfaceVariant,
                    )
                    if (explore != null) {
                        IconButton({ actions.openPath(explore) }) {
                            Icon(Icons.Outlined.Explore, stringResource(R.string.assistant_open_explore), Modifier.size(20.dp), tint = colors.onSurfaceVariant)
                        }
                    }
                    CopyButton(stringResource(R.string.assistant_copy_code)) { actions.copy(block.code) }
                }
                SelectionContainer {
                    Text(
                        text,
                        Modifier.horizontalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                        style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr),
                        softWrap = false,
                    )
                }
            }
        }
    }
}

/** A copy button that shows a check for a moment. */
@Composable
fun CopyButton(label: String, modifier: Modifier = Modifier, onCopy: () -> Unit) {
    var copied by remember { mutableStateOf(false) }
    if (copied) LaunchedEffect(Unit) {
        delay(1500)
        copied = false
    }
    IconButton({ onCopy(); copied = true }, modifier) {
        Icon(
            if (copied) Icons.Outlined.Check else Icons.Outlined.ContentCopy,
            if (copied) stringResource(R.string.assistant_copied) else label,
            Modifier.size(20.dp),
            tint = if (copied) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun languageLabel(language: String): String = when (language) {
    "" -> ""
    "sql", "json", "yaml", "xml", "html", "css" -> language.uppercase()
    "promql" -> "PromQL"
    "logql" -> "LogQL"
    "traceql" -> "TraceQL"
    "postgresql", "postgres" -> "PostgreSQL"
    else -> language.replaceFirstChar { it.uppercase() }
}

@Composable
private fun Table(table: Block.Table, modifier: Modifier) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    TableLayout(table.rows.size + 1, table.header.size, modifier) { r, c ->
        val style = MaterialTheme.typography.bodyMedium
        InlineText(
            if (r == 0) table.header[c] else table.rows[r - 1][c],
            if (r == 0) style.copy(fontWeight = FontWeight.SemiBold) else style,
            open = false,
            align = when (table.aligns.getOrElse(c) { Align.Start }) {
                Align.Center -> TextAlign.Center
                Align.End -> if (rtl) TextAlign.Left else TextAlign.Right
                Align.Start -> null
            },
        )
    }
}

/** A table as wide as its content, scrolling sideways when that is more than the screen. The first row is the header. */
@Composable
fun TableLayout(rows: Int, columns: Int, modifier: Modifier = Modifier, cell: @Composable (row: Int, column: Int) -> Unit) {
    val line = MaterialTheme.colorScheme.outlineVariant
    val header = MaterialTheme.colorScheme.surfaceContainerHigh
    Surface(
        modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = Color.Transparent,
        border = BorderStroke(1.dp, line),
    ) {
        BoxWithConstraints {
            val available = constraints.maxWidth
            var bottoms by remember { mutableStateOf(IntArray(0)) }
            Layout(
                content = {
                    repeat(rows * columns) { i ->
                        Box(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), propagateMinConstraints = true) { cell(i / columns, i % columns) }
                    }
                },
                modifier = Modifier
                    .horizontalScroll(rememberScrollState())
                    .drawBehind {
                        if (bottoms.isEmpty()) return@drawBehind
                        drawRect(header, size = size.copy(height = bottoms[0].toFloat()))
                        bottoms.dropLast(1).forEach { y -> drawLine(line, Offset(0f, y.toFloat()), Offset(size.width, y.toFloat()), 1.dp.toPx()) }
                    },
            ) { measurables, _ ->
                val cap = 240.dp.roundToPx()
                val widths = IntArray(columns) { c ->
                    (c until measurables.size step columns).maxOf { measurables[it].maxIntrinsicWidth(Constraints.Infinity) }.coerceAtMost(cap)
                }
                // Room left over is shared out.
                val spare = available - widths.sum()
                if (spare > 0) widths.indices.forEach { widths[it] += spare / columns + if (it < spare % columns) 1 else 0 }
                val placeables = measurables.mapIndexed { i, m -> m.measure(Constraints.fixedWidth(widths[i % columns])) }
                val ends = placeables.chunked(columns).map { row -> row.maxOf { it.height } }.runningReduce(Int::plus).toIntArray()
                if (!ends.contentEquals(bottoms)) bottoms = ends
                val starts = widths.runningFold(0, Int::plus)
                layout(widths.sum(), ends.last()) {
                    placeables.forEachIndexed { i, p ->
                        p.placeRelative(starts[i % columns], if (i < columns) 0 else ends[i / columns - 1])
                    }
                }
            }
        }
    }
}
