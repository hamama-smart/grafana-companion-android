package io.github.yogevm15.grafana.dashboard.panels.content

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.text.style.TextAlign
import kotlin.math.max

// Turns HTML elements into the boxes and lines to draw. All lengths are CSS px, used as dp and sp.

@Immutable
internal data class HtmlPalette(
    val text: Color, val quiet: Color, val link: Color, /** What is behind the text. */ val ground: Color, val code: Color, val line: Color,
)

/** A colored, rounded ground behind a few words. Runs with the same instance share it. */
internal class Badge(val fill: Color, val radius: Float, val border: Color? = null)

internal data class TextLook(
    val size: Float = 14f, val weight: Int = 400, val color: Color, /** Of text without a color of its own. */ val plain: Color,
    val ground: Color,
    val italic: Boolean = false, val underline: Boolean = false, val strike: Boolean = false, val mono: Boolean = false, /** 1 up,
    -1 down. */ val shift: Int = 0,
    val spacing: Float = 0f, val case: String? = null, val keepsSpace: Boolean = false, val wraps: Boolean = true,
    val link: String? = null, val badge: Badge? = null,
)

internal class Run(val text: String, val look: TextLook)

internal data class BoxStyle(
    val margin: Sides = Sides(), val padding: Sides = Sides(), val fill: Fill? = null,
    val top: Border? = null, val end: Border? = null, val bottom: Border? = null, val start: Border? = null,
    val radius: Float = 0f, val isRound: Boolean = false,
    val width: Float? = null, /** 0 to 1. */ val widthShare: Float? = null, val minWidth: Float = 0f, val maxWidth: Float? = null,
    val height: Float? = null,
    val opacity: Float = 1f, /** In the middle of what is around it. */ val isCentered: Boolean = false,
    /** At the end of its row. */ val isPushed: Boolean = false,
    val grow: Float = 0f,
) {
    val hasEdge: Boolean get() = fill != null || top != null || end != null || bottom != null || start != null || !padding.isEmpty || height != null
}

internal class Flex(val gap: Float, val wraps: Boolean, val justify: String, val align: String)

internal sealed interface Flow { val box: BoxStyle }

internal class Lines(override val box: BoxStyle, val runs: List<Run>, val align: TextAlign, val language: String? = null) : Flow {
    val isCode: Boolean get() = language != null
}

internal class Stack(
    override val box: BoxStyle, val children: List<Flow>, /** Side by side instead of below each other. */ val flex: Flex? = null,
    val isGroup: Boolean = false,
) : Flow
internal class ListItem(val marker: String, val isDone: Boolean?, val children: List<Flow>)
internal class Items(override val box: BoxStyle, val items: List<ListItem>) : Flow
internal class Cell(
    val children: List<Flow>, val isHeader: Boolean, val fill: Fill?, val span: Int, /** Over how many rows it goes. */ val down: Int,
    val align: TextAlign, val color: Color,
)
internal class HtmlTable(override val box: BoxStyle, val rows: List<List<Cell>>, val hasLines: Boolean, val isWide: Boolean) : Flow {
    class Place(val row: Int, val column: Int, val cell: Cell)

    /** Each cell with its first row and column. What reaches down from the rows above keeps its columns. */
    fun places(): List<Place> = buildList {
        val taken = HashMap<Int, Int>()
        rows.forEachIndexed { r, row ->
            var c = 0
            row.forEach { cell ->
                while ((taken[c] ?: 0) > r) c++
                add(Place(r, c, cell))
                if (cell.down > 1) for (i in c until c + cell.span) taken[i] = r + cell.down
                c += cell.span
            }
        }
    }
}
internal class Picture(
    override val box: BoxStyle, val src: String, val alt: String, val width: Float?, val height: Float?, val link: String?,
    val align: TextAlign,
) : Flow {
    val isSmall: Boolean get() = (height ?: width ?: Float.MAX_VALUE) <= 48f
}
internal class Embed(override val box: BoxStyle, val url: String, val title: String) : Flow
internal class Fold(override val box: BoxStyle, val summary: List<Flow>, val isOpen: Boolean, val children: List<Flow>) : Flow
internal class Divider(override val box: BoxStyle) : Flow

internal class HtmlPage(
    val flows: List<Flow>,
    /** The author wants it in the middle of the panel. */
    val isCentered: Boolean,
    /** To find the direction it's read in. */
    val words: String,
)

internal fun layOut(root: Element, palette: HtmlPalette): HtmlPage {
    val only = root.children.filter { it is Element || (it as TextNode).text.isNotBlank() }.singleOrNull() as? Element
    val isCentered = only != null && ("center-vh" in only.classes || "align-items" in only.style && only.style["height"]?.trim()?.endsWith("0%") == true)
    val look = TextLook(color = palette.text, plain = palette.text, ground = palette.ground)
    return HtmlPage(FlowBuilder(palette).flows(root.children, look, TextAlign.Start), isCentered, buildString { words(root, this) })
}

private fun words(node: Node, to: StringBuilder) {
    if (to.length > 2000) return
    if (node is TextNode) to.append(node.text).append(' ')
    else if (node is Element && node.tag !in setOf("pre", "code")) node.children.forEach { words(it, to) }
}

private val Element.classes: List<String> get() = attributes["class"]?.split(' ').orEmpty()

private val HEADINGS = mapOf("h1" to 24f, "h2" to 20f, "h3" to 17f, "h4" to 15f, "h5" to 14f, "h6" to 13f)
private val BULLETS = listOf("•", "–")
private val SPACES = Regex("[ \\t\\r\\n\\u000C]+")

/** A line break that was asked for, apart from those that are only in the source. */
private const val BREAK = "\u2028"

/** Where the font tag's old sizes 1 to 7 lead. */
private val FONT_SIZES = floatArrayOf(10f, 12f, 14f, 17f, 22f, 28f, 36f)

private class FlowBuilder(private val palette: HtmlPalette) {

    /** What was read of a line of text so far: runs and pictures. */
    private inner class Sink(val align: TextAlign) {
        val out = mutableListOf<Flow>()
        val line = mutableListOf<Any>()

        fun endLine() {
            if (line.isEmpty()) return
            val flows = mutableListOf<Flow>()
            var runs = mutableListOf<Run>()
            fun endRuns() {
                tidy(runs).takeIf { it.isNotEmpty() }?.let { flows += Lines(BoxStyle(), it, align) }
                runs = mutableListOf()
            }
            for (part in line) {
                if (part is Run) runs += part else if (part is Picture) {
                    endRuns()
                    flows += part
                }
            }
            endRuns()
            val breaks = line.count { it is Run && it.text == BREAK }
            line.clear()
            when {
                flows.isEmpty() -> {
                    // Line breaks between blocks are there to keep them apart.
                    if (breaks > 0) out += Stack(BoxStyle(height = (breaks * 10f).coerceAtMost(60f)), emptyList())
                }
                flows.size == 1 -> out += flows
                flows.all { it is Picture } || flows.all { it !is Picture || it.isSmall } ->
                    out += Stack(BoxStyle(), flows, Flex(8f, flows.all { it is Picture }, justifyOf(align), "center"))
                else -> out += flows
            }
        }

        /** Next to the one before it, when that is of the same kind. */
        fun beside(flow: Flow) {
            endLine()
            val group = (out.lastOrNull() as? Stack)?.takeIf { it.isGroup }
            if (group != null) out.removeAt(out.lastIndex)
            out += Stack(
                BoxStyle(margin = Sides(bottom = 8f)), group?.children.orEmpty() + flow, Flex(8f, true, justifyOf(align), "start"),
                isGroup = true,
            )
        }
    }

    fun flows(nodes: List<Node>, look: TextLook, align: TextAlign, depth: Int = 0): List<Flow> {
        val sink = Sink(align)
        nodes.forEach { walk(it, look, sink, depth) }
        sink.endLine()
        return sink.out
    }

    private fun walk(node: Node, look: TextLook, sink: Sink, depth: Int) {
        if (node is TextNode) {
            sink.line += Run(cased(node.text, look.case), look)
            return
        }
        node as Element
        val style = node.style
        val display = style["display"]
        if (display == "none" || style["visibility"] == "hidden" || "hidden" in node.attributes) return
        when (node.tag) {
            "br" -> { sink.line += Run(BREAK, look); return }
            "img" -> { picture(node, look, sink.align)?.let { sink.line += it }; return }
            "input" -> { if (node.attributes["type"] == "checkbox") sink.line += Run(
                if ("checked" in node.attributes) "☑ " else "☐ ", look,
            ); return }
        }
        val floats = style["float"]?.takeIf { it == "left" || it == "right" }
        val isSized = "width" in style || "height" in style
        val isBlock = if (node.tag in BLOCK_TAGS) display != "inline" else display in setOf(
            "block", "flex", "grid", "table",
        ) || isSized && display == "inline-block"
        when {
            !isBlock -> {
                val inner = inline(node, look)
                if (node.tag == "q") sink.line += Run("“", inner)
                node.children.forEach { walk(it, inner, sink, depth) }
                if (node.tag == "q") sink.line += Run("”", inner)
            }
            floats != null || display == "inline-block" || display == "inline-flex" ->
                sink.beside(block(node, look, sink.align, depth, isPushed = floats == "right"))
            else -> {
                sink.endLine()
                sink.out += block(node, look, sink.align, depth)
            }
        }
    }

    // --- text --------------------------------------------------------------------------------

    private fun inline(e: Element, look: TextLook): TextLook {
        val a = e.attributes
        val tagged = when (e.tag) {
            "b", "strong" -> look.copy(weight = 700)
            "i", "em", "cite", "var", "dfn" -> look.copy(italic = true)
            "u", "ins" -> look.copy(underline = true)
            "s", "strike", "del" -> look.copy(strike = true)
            "small" -> look.copy(size = look.size * 0.85f)
            "big" -> look.copy(size = look.size * 1.2f)
            "sup" -> look.copy(size = look.size * 0.75f, shift = 1)
            "sub" -> look.copy(size = look.size * 0.75f, shift = -1)
            "code", "tt", "samp", "kbd" -> if (look.keepsSpace) look.copy(mono = true) else look.copy(
                mono = true, size = look.size * 0.92f, badge = Badge(palette.code, 5f),
            )
            "mark" -> look.copy(badge = Badge(Color(0xFFFFE27A), 3f), color = Color(0xFF1B1B1F))
            "a" -> a["href"]?.trim()?.takeIf { it.isNotEmpty() && !it.startsWith("javascript:", true) }?.let { look.copy(
                link = it, color = readable(palette.link, look.ground, look.plain),
            ) } ?: look
            "font" -> look.copy(
                color = cssColor(a["color"])?.let { readable(it, look.ground, look.plain) } ?: look.color,
                size = a["size"]?.toIntOrNull()?.let { FONT_SIZES[(if (a["size"]!![0] in "+-") 3 + it else it).coerceIn(1, 7) - 1] } ?: look.size,
            )
            else -> look
        }
        val style = e.style
        if (style.isEmpty()) return tagged
        val fill = cssFill(style["background-color"] ?: style["background"])
        val border = cssBorder(style["border"])
        if (fill == null && border == null) return styled(tagged, style)
        val ground = (fill?.colors?.first() ?: Color.Transparent).compositeOver(tagged.ground)
        val plain = textOn(ground, tagged.plain)
        val radius = if (style["border-radius"]?.contains('%') == true) 99f else cssLength(style["border-radius"]) ?: 3f
        val badge = Badge(fill?.colors?.first() ?: Color.Transparent, radius, border?.let { it.color ?: palette.line })
        return styled(
            tagged.copy(
                ground = ground, plain = plain, color = if (tagged.link != null) readable(tagged.color, ground, plain) else plain,
                badge = badge,
            ),
            style,
        )
    }

    private fun styled(look: TextLook, style: Map<String, String>): TextLook {
        if (style.isEmpty()) return look
        val decoration = style["text-decoration"] ?: style["text-decoration-line"]
        val family = style["font-family"]?.lowercase() ?: style["font"]?.lowercase()
        val space = style["white-space"]
        val short = style["font"]?.split(' ', '/')
        return look.copy(
            color = cssColor(style["color"])?.let { readable(it, look.ground, look.plain) } ?: look.color,
            size = cssFontSize(style["font-size"], look.size) ?: short?.firstNotNullOfOrNull { cssFontSize(it, look.size) } ?: look.size,
            weight = when (val w = style["font-weight"] ?: short?.firstOrNull { it == "bold" }) {
                null -> look.weight
                "bold", "bolder" -> 700
                "normal", "lighter" -> 400
                else -> w.toFloatOrNull()?.toInt()?.coerceIn(100, 900) ?: look.weight
            },
            italic = style["font-style"]?.let { it == "italic" || it == "oblique" } ?: look.italic,
            underline = decoration?.let { "underline" in it } ?: look.underline,
            strike = decoration?.let { "line-through" in it } ?: look.strike,
            mono = family?.let { f -> listOf("mono", "courier", "consolas", "menlo").any { it in f } } ?: look.mono,
            spacing = cssLength(style["letter-spacing"], look.size)?.coerceIn(-2f, 8f) ?: look.spacing,
            case = style["text-transform"] ?: look.case,
            keepsSpace = space?.startsWith("pre") ?: look.keepsSpace,
            wraps = space?.let { it != "nowrap" && it != "pre" } ?: look.wraps,
        )
    }

    private fun cased(text: String, case: String?) = when (case) {
        "uppercase" -> text.uppercase()
        "lowercase" -> text.lowercase()
        "capitalize" -> Regex("(?<![\\p{L}\\p{N}'’])\\p{L}").replace(text) { it.value.uppercase() }
        else -> text
    }

    /** Spaces and line breaks as a browser shows them: one space for many, none at the ends of a line. */
    private fun tidy(runs: List<Run>): List<Run> {
        val out = mutableListOf<Run>()
        var isAtSpace = true
        for (run in runs) {
            var text = if (run.text == BREAK) "\n" else run.text
            if (!run.look.keepsSpace && run.text != BREAK) {
                text = SPACES.replace(text, " ")
                if (isAtSpace) text = text.trimStart(' ')
            }
            if (text.isEmpty()) continue
            if (run.text == BREAK && out.isNotEmpty()) trimEnd(out)
            isAtSpace = !run.look.keepsSpace && text.last() in " \n"
            out += Run(text, run.look)
        }
        while (out.lastOrNull()?.let { !it.look.keepsSpace && it.text.isEmptyLine() } == true) out.removeAt(out.lastIndex)
        while (out.isNotEmpty() && out.first().text == "\n" && !out.first().look.keepsSpace) out.removeAt(0)
        trimEnd(out)
        return if (out.all { it.text.isEmptyLine() }) emptyList() else out
    }

    /** A hard space is there on purpose, often to keep a line empty. */
    private fun String.isEmptyLine() = isBlank() && '\u00A0' !in this

    private fun trimEnd(runs: MutableList<Run>) {
        val last = runs.lastOrNull() ?: return
        if (!last.look.keepsSpace && last.text.endsWith(' ')) runs[runs.lastIndex] = Run(last.text.trimEnd(' '), last.look)
        if (runs.last().text.isEmpty()) runs.removeAt(runs.lastIndex)
    }

    // --- boxes -------------------------------------------------------------------------------

    private fun block(e: Element, outer: TextLook, outerAlign: TextAlign, depth: Int, isPushed: Boolean = false): Flow {
        val style = e.style
        val heading = HEADINGS[e.tag]
        val fill = cssFill(style["background-color"] ?: style["background"] ?: e.attributes["bgcolor"])
        val base = when {
            heading != null -> outer.copy(size = heading, weight = 600)
            e.tag == "blockquote" -> outer.copy(color = if (outer.color == outer.plain) palette.quiet else outer.color)
            e.tag == "dt" || e.tag == "summary" || e.tag == "legend" -> outer.copy(weight = 600)
            e.tag == "figcaption" || e.tag == "caption" -> outer.copy(size = 12f, color = palette.quiet)
            e.tag == "pre" -> outer.copy(mono = true, keepsSpace = true, wraps = false, size = 12.5f)
            else -> outer
        }
        val look = styled(if (fill == null) base else on(fill, base), style)
        val centers = e.tag == "center" || e.classes.any { it == "center-vh" || it == "text-center" }
        val align = when (style["text-align"] ?: e.attributes["align"] ?: if (centers) "center" else null) {
            "center" -> TextAlign.Center
            "right", "end" -> TextAlign.End
            "left", "start" -> TextAlign.Start
            "justify" -> TextAlign.Justify
            else -> outerAlign
        }
        val box = box(e, fill, look.size, isPushed)
        return when (e.tag) {
            "hr" -> Divider(box)
            "iframe" -> Embed(box, e.attributes["src"].orEmpty(), e.attributes["title"].orEmpty())
            "pre" -> pre(e, look, box, align)
            "ul", "ol", "menu" -> list(e, look, align, box, depth)
            "table" -> table(e, look, align, box, depth)
            "details" -> {
                val summary = e.elements().firstOrNull { it.tag == "summary" }
                Fold(
                    box, flows(summary?.children.orEmpty(), look.copy(weight = 600), TextAlign.Start, depth), "open" in e.attributes,
                    flows(e.children.filter { it !== summary }, look, align, depth),
                )
            }
            else -> {
                val children = flows(e.children, look, align, depth)
                val display = style["display"]
                val isRow = (display == "flex" || display == "inline-flex") && style["flex-direction"]?.startsWith("column") != true || display == "grid"
                if (isRow) return Stack(
                    box, if (display == "grid") gridCells(children, style) else children, flex(style, display == "grid"),
                )
                if (box.hasEdge) return Stack(box, children)
                // The margins of what is inside reach through a box without an edge.
                Stack(
                    box.copy(margin = box.margin.copy(
                        top = max(box.margin.top, children.firstOrNull()?.box?.margin?.top ?: 0f),
                        bottom = max(box.margin.bottom, children.lastOrNull()?.box?.margin?.bottom ?: 0f),
                    )),
                    children,
                )
            }
        }
    }

    private fun on(fill: Fill, look: TextLook): TextLook {
        val ground = fill.colors[fill.colors.size / 2].compositeOver(look.ground)
        val plain = textOn(ground, look.plain)
        return look.copy(
            ground = ground, plain = plain, color = if (look.color == look.plain) plain else readable(look.color, ground, plain),
        )
    }

    private fun box(e: Element, fill: Fill?, em: Float, isPushed: Boolean): BoxStyle {
        val style = e.style
        val default = when (e.tag) {
            "h1", "h2" -> Sides(top = 14f, bottom = 6f)
            "h3", "h4", "h5", "h6" -> Sides(top = 12f, bottom = 4f)
            "p", "pre", "blockquote", "table", "ul", "ol", "dl", "figure", "details", "iframe" -> Sides(top = 8f, bottom = 8f)
            "hr" -> Sides(top = 12f, bottom = 12f)
            "dd" -> Sides(bottom = 4f, start = 16f)
            else -> Sides()
        }
        val read = cssSides(style, "margin", em, default)
        val margin = Sides(
            read.top.coerceIn(0f, 64f), read.end.coerceIn(0f, 32f), read.bottom.coerceIn(0f, 64f), read.start.coerceIn(0f, 32f),
        )
        val isAuto = style["margin"]?.contains("auto") == true
        val all = cssBorder(style["border"])
        fun side(name: String) = if ("border-$name" in style) cssBorder(style["border-$name"]) else all
        val isQuote = e.tag == "blockquote" && all == null
        val width = style["width"] ?: e.attributes["width"].takeIf { e.tag != "table" && e.tag != "hr" && e.tag != "iframe" }
        val basis = style["flex-basis"]?.takeIf { it != "0" && it != "auto" }
        val flex = style["flex"]?.trim()?.split(' ')
        return BoxStyle(
            margin = margin,
            padding = cssSides(
                style, "padding", em, if (isQuote) Sides(2f, 0f, 2f, 12f) else Sides(),
            ).let { Sides(it.top.coerceIn(0f, 48f), it.end.coerceIn(0f, 48f), it.bottom.coerceIn(0f, 48f), it.start.coerceIn(0f, 48f)) },
            fill = fill, top = side("top"), end = side("right"), bottom = side("bottom"),
            start = side("left") ?: if (isQuote) Border(3f, palette.line) else null,
            radius = (cssLength(style["border-radius"]?.substringBefore(' ')) ?: 0f).coerceIn(0f, 999f),
            isRound = style["border-radius"]?.trim()?.let { it.endsWith("%") && it != "0%" } == true,
            width = cssLength(width ?: basis, em)?.takeIf { it > 0 },
            widthShare = (width ?: basis)?.takeIf { it.trim().endsWith("%") }?.let { cssLength(it, whole = 1f) }?.coerceIn(0f, 1f),
            minWidth = cssLength(style["min-width"], em) ?: 0f,
            maxWidth = cssLength(style["max-width"], em)?.takeIf { it > 0 },
            height = cssLength(style["height"] ?: style["min-height"], em)?.takeIf { it > 0 }?.coerceAtMost(600f),
            opacity = style["opacity"]?.toFloatOrNull()?.coerceIn(0f, 1f) ?: 1f,
            isCentered = isAuto || style["margin-left"] == "auto" && style["margin-right"] == "auto",
            isPushed = isPushed || style["margin-left"] == "auto" && style["margin-right"] != "auto",
            grow = style["flex-grow"]?.toFloatOrNull() ?: flex?.first()?.toFloatOrNull() ?: if (flex?.first() == "auto") 1f else 0f,
        )
    }

    private fun flex(style: Map<String, String>, isGrid: Boolean) = Flex(
        gap = cssLength((style["gap"] ?: style["column-gap"] ?: style["grid-gap"])?.substringBefore(' '))?.coerceIn(0f, 48f) ?: if (isGrid) 8f else 0f,
        wraps = isGrid || style["flex-wrap"]?.startsWith("wrap") == true,
        justify = style["justify-content"]?.removePrefix("flex-") ?: "start",
        align = style["align-items"]?.removePrefix("flex-") ?: "stretch",
    )

    /** A grid's cells share the width by the number of columns it asks for. */
    private fun gridCells(children: List<Flow>, style: Map<String, String>): List<Flow> {
        val template = style["grid-template-columns"].orEmpty()
        val columns = Regex("repeat\\(\\s*(\\d+)").find(template)?.groupValues?.get(1)?.toIntOrNull()
            ?: Regex("[^\\s(]+(\\([^)]*\\))?").findAll(template).count()
        val min = (300f / columns.coerceIn(1, 4)).coerceAtLeast(72f)
        return children.map { if (it is Stack) Stack(
            it.box.copy(grow = 1f, minWidth = max(min, it.box.minWidth)), it.children, it.flex,
        ) else it }
    }

    private fun pre(e: Element, look: TextLook, box: BoxStyle, align: TextAlign): Flow {
        val language = e.attributes["data-language"]
            ?: e.elements().firstOrNull { it.tag == "code" }?.attributes?.get("class")?.substringAfter("language-", "")?.ifEmpty { null }
        val runs = flows(e.children, look, align).filterIsInstance<Lines>().flatMap { it.runs }.toMutableList()
        if (runs.isEmpty()) return Stack(box, emptyList())
        runs[0] = Run(runs[0].text.removePrefix("\n"), runs[0].look)
        runs[runs.lastIndex] = Run(runs.last().text.trimEnd('\n', ' '), runs.last().look)
        val isPlain = runs.all { it.look.color == look.color } && !box.hasEdge
        return Lines(box, runs, align, language = if (isPlain) language.orEmpty() else null)
    }

    private fun list(e: Element, look: TextLook, align: TextAlign, box: BoxStyle, depth: Int): Flow {
        var number = e.attributes["start"]?.toIntOrNull() ?: 1
        val type = e.style["list-style"] ?: e.style["list-style-type"]
        val items = e.children.filter { it is Element || (it as TextNode).text.isNotBlank() }.map { node ->
            val item = node as? Element
            val done = item?.attributes?.get("data-checked")
            val marker = when {
                item?.tag != "li" || type?.contains("none") == true || item.style["list-style"]?.contains("none") == true -> ""
                e.tag == "ol" -> "${number++}."
                else -> BULLETS[depth % BULLETS.size]
            }
            ListItem(
                marker, done?.let { it == "true" },
                if (item?.tag == "li") listOf(block(item, look, align, depth + 1)) else flows(listOf(node), look, align, depth + 1),
            )
        }
        val margin = if (depth > 0) box.margin.copy(top = 4f, bottom = 0f) else box.margin
        return Items(
            box.copy(
                margin = margin.copy(start = 0f),
                padding = if ("padding" in e.style || "padding-left" in e.style) box.padding.copy(start = 0f) else box.padding,
            ),
            items,
        )
    }

    private fun table(e: Element, look: TextLook, align: TextAlign, box: BoxStyle, depth: Int): Flow {
        val rows = mutableListOf<List<Cell>>()
        var hasBorder = false
        fun row(tr: Element, look: TextLook) {
            val rowFill = cssFill(tr.style["background-color"] ?: tr.style["background"] ?: tr.attributes["bgcolor"])
            val rowLook = styled(if (rowFill == null) look else on(rowFill, look), tr.style)
            rows += tr.elements().filter { it.tag == "td" || it.tag == "th" }.map { cell ->
                val isHeader = cell.tag == "th"
                val fill = cssFill(cell.style["background-color"] ?: cell.style["background"] ?: cell.attributes["bgcolor"])
                val cellLook = styled(
                    (if (fill == null) rowLook else on(fill, rowLook)).let { if (isHeader) it.copy(weight = 600) else it }, cell.style,
                )
                val cellAlign = when (cell.style["text-align"] ?: cell.attributes["align"] ?: tr.attributes["align"]) {
                    "center" -> TextAlign.Center
                    "right", "end" -> TextAlign.End
                    else -> TextAlign.Start
                }
                if (cssBorder(cell.style["border"]) != null) hasBorder = true
                Cell(
                    flows(cell.children, cellLook, cellAlign, depth), isHeader, fill ?: rowFill,
                    cell.attributes["colspan"]?.toIntOrNull()?.coerceIn(1, 50) ?: 1, cell.attributes["rowspan"]?.toIntOrNull()?.coerceIn(1, 1000) ?: 1,
                    cellAlign, cellLook.color,
                )
            }
        }
        e.elements().forEach { child ->
            when (child.tag) {
                "tr" -> row(child, look)
                "thead", "tbody", "tfoot" -> child.elements().filter { it.tag == "tr" }.forEach { row(it, styled(look, child.style)) }
            }
        }
        val shown = rows.filter { it.isNotEmpty() }
        if (shown.isEmpty()) return Stack(
            box, flows(e.children.filter { it !is TextNode }.flatMap { (it as Element).children }, look, align, depth),
        )
        val border = e.attributes["border"]
        val hasLines = border != "0" && e.style["border"]?.contains("none") != true &&
            (hasBorder || border != null || shown.any { row -> row.any { it.isHeader } })
        val width = e.style["width"] ?: e.attributes["width"]
        val table = HtmlTable(
            box.copy(width = null, widthShare = null, height = null), shown, hasLines, isWide = width?.trim()?.endsWith("%") == true,
        )
        val caption = e.elements().firstOrNull { it.tag == "caption" } ?: return table
        return Stack(BoxStyle(margin = box.margin), listOf(block(caption, look, TextAlign.Start, depth), table))
    }

    private fun picture(e: Element, look: TextLook, align: TextAlign): Picture? {
        val src = e.attributes["src"]?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return Picture(
            box(e, null, look.size, isPushed = false).copy(
                width = null, widthShare = null, height = null,
            ), src, (e.attributes["alt"] ?: e.attributes["title"]).orEmpty().trim(),
            cssLength(e.style["width"] ?: e.attributes["width"] ?: e.style["max-width"])?.takeIf { it > 0 },
            cssLength(e.style["height"] ?: e.attributes["height"] ?: e.style["max-height"])?.takeIf { it > 0 }, look.link, align,
        )
    }

    private fun justifyOf(align: TextAlign) = when (align) {
        TextAlign.Center -> "center"
        TextAlign.End -> "end"
        else -> "start"
    }
}
