package io.github.yogevm15.grafana.dashboard.panels.content

import io.github.yogevm15.grafana.assistant.ui.markdown.Align
import io.github.yogevm15.grafana.assistant.ui.markdown.Block
import io.github.yogevm15.grafana.assistant.ui.markdown.Inline
import io.github.yogevm15.grafana.assistant.ui.markdown.parseInline
import io.github.yogevm15.grafana.assistant.ui.markdown.parseMarkdown

// Dashboards mix HTML into their Markdown, so both become one HTML text, as in Grafana.
// The app's Markdown parser knows no HTML: every tag is swapped for a mark it leaves alone.

private const val MARK = 0xE100
private const val MARK_LOW = 0xE500
private const val LOW_BITS = 10
private val MARKS = Regex("[\uE100-\uE4FF][\uE500-\uE8FF]")

private val TAG = Regex("</?[a-zA-Z][a-zA-Z0-9-]*(?:\\s+(?:\"[^\"]*\"|'[^']*'|[^'\">]++)*)?/?>|<!--[\\s\\S]*?-->")
private val IMAGE = Regex("!\\[([^\\]\\n]*)]\\(\\s*<?([^\\s)>]+)>?(?:\\s+[\"'][^\"'\\n]*[\"'])?\\s*(?:=(\\d*)x(\\d*))?\\s*\\)")
private val BLOCK_START = Regex("^ {0,3}</?([a-zA-Z][a-zA-Z0-9]*)(?:[\\s/>]|$)")
/** What starts and ends in the same line is only a word of code. */
private val FENCE = Regex("^\\s*(`{3,}(?=[^`]*$)|~{3,})")
private val UNDERLINE = Regex("^ {0,3}(=+|-{2,})\\s*$")
private val NOT_A_TITLE = Regex("^\\s*([#>|`~]|[-*+]\\s|\\d+[.)]\\s)")

/** These keep their inside as it is until they're closed, also across empty lines. */
private val WHOLE = setOf("pre", "script", "style", "textarea", "svg")

internal fun markdownToHtml(markdown: String): String {
    val saved = Saved()
    val blocks = parseMarkdown(saved.takeHtml(markdown.replace("\r\n", "\n").replace(MARKS, "")))
    return buildString { blocks.forEach { saved.write(it, this) } }
}

private class Saved {
    private val sources = mutableListOf<String>()
    private val html = mutableListOf<String>()

    private fun save(source: String, asHtml: String = source): String {
        sources += source
        html += asHtml
        val i = sources.lastIndex
        return "${(MARK + (i shr LOW_BITS)).toChar()}${(MARK_LOW + (i and (1 shl LOW_BITS) - 1)).toChar()}"
    }

    private fun indexOf(mark: String) = (mark[0].code - MARK shl LOW_BITS) + mark[1].code - MARK_LOW

    /** Puts marks where HTML and images are. Inside code they become the text again. */
    fun takeHtml(markdown: String): String {
        val lines = markdown.split('\n')
        val out = mutableListOf<String>()
        val prose = mutableListOf<String>()
        fun flush() {
            if (prose.isEmpty()) return
            val text = IMAGE.replace(prose.joinToString("\n")) { m ->
                val (alt, src, width, height) = m.destructured
                val size = (if (width.isEmpty()) "" else " width=\"$width\"") + if (height.isEmpty()) "" else " height=\"$height\""
                save(m.value, "<img src=\"${escapeHtml(src)}\" alt=\"${escapeHtml(alt)}\"$size>")
            }
            out += TAG.replace(text) { save(it.value) }
            prose.clear()
        }
        var fence: String? = null
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val mark = FENCE.find(line)?.groupValues?.get(1)
            val tag = BLOCK_START.find(line)?.groupValues?.get(1)?.lowercase()
            when {
                fence != null -> {
                    if (mark != null && mark.startsWith(fence) && line.trim() == mark) fence = null
                    out += line
                }
                mark != null -> {
                    flush()
                    fence = mark
                    out += line
                }
                tag != null && (tag in WHOLE || tag in BLOCK_TAGS) -> {
                    flush()
                    val left = i until lines.size
                    val end = (if (tag in WHOLE) left.firstOrNull { lines[it].contains("</$tag", ignoreCase = true) }?.plus(1) else left.firstOrNull { lines[it].isBlank() })
                        ?: lines.size
                    out += listOf("", save(lines.subList(i, end).joinToString("\n")), "")
                    i = end
                    continue
                }
                // A title underlined with = or -.
                UNDERLINE.matches(line) && prose.lastOrNull()?.let { it.isNotBlank() && '|' !in it && !NOT_A_TITLE.containsMatchIn(it) } == true &&
                    (prose.size == 1 || prose[prose.size - 2].isBlank()) ->
                    prose += (if ('=' in line) "# " else "## ") + prose.removeAt(prose.lastIndex).trim()
                else -> prose += line
            }
            i++
        }
        flush()
        return out.joinToString("\n")
    }

    private fun source(text: String) = MARKS.replace(text) { sources.getOrNull(indexOf(it.value)).orEmpty() }

    private fun prose(text: String): String {
        val escaped = StringBuilder()
        text.forEachIndexed { i, c ->
            when {
                c == '<' -> escaped.append("&lt;")
                c == '&' && !ENTITY_AHEAD.matchesAt(text, i) -> escaped.append("&amp;")
                c == '\n' -> escaped.append("<br>")
                else -> escaped.append(c)
            }
        }
        return MARKS.replace(escaped) { html.getOrNull(indexOf(it.value)).orEmpty() }
    }

    fun write(block: Block, to: StringBuilder) {
        when (block) {
            is Block.Heading -> to.append("<h${block.level}>").append(inline(block.text)).append("</h${block.level}>")
            is Block.Paragraph -> {
                val alone = block.text.takeIf { it.length == 2 && MARKS.matches(it) }?.let { html[indexOf(it)] }?.takeIf { !it.startsWith("<img") }
                to.append(alone ?: "<p>${inline(block.text)}</p>")
            }
            is Block.Code -> to.append("<pre data-language=\"${escapeHtml(block.language)}\">").append(escapeHtml(source(block.code))).append("</pre>")
            is Block.Quote -> {
                to.append("<blockquote>")
                block.blocks.forEach { write(it, to) }
                to.append("</blockquote>")
            }
            is Block.Items -> {
                to.append(if (block.ordered) "<ol start=\"${block.start}\">" else "<ul>")
                block.items.forEach { item ->
                    to.append(if (item.checked == null) "<li>" else "<li data-checked=\"${item.checked}\">")
                    item.blocks.forEach { if (it is Block.Paragraph && !block.loose) to.append(inline(it.text)) else write(it, to) }
                    to.append("</li>")
                }
                to.append(if (block.ordered) "</ol>" else "</ul>")
            }
            is Block.Table -> {
                to.append("<table width=\"100%\">")
                (listOf(block.header) + block.rows).forEachIndexed { r, row ->
                    val tag = if (r == 0) "th" else "td"
                    to.append("<tr>")
                    row.forEachIndexed { c, cell ->
                        val align = when (block.aligns.getOrElse(c) { Align.Start }) {
                            Align.Start -> ""
                            Align.Center -> " align=\"center\""
                            Align.End -> " align=\"end\""
                        }
                        to.append("<$tag$align>").append(inline(cell)).append("</$tag>")
                    }
                    to.append("</tr>")
                }
                to.append("</table>")
            }
            Block.Rule -> to.append("<hr>")
        }
    }

    private fun inline(text: String): String = inline(parseInline(text))

    private fun inline(nodes: List<Inline>): String = nodes.joinToString("") { n ->
        when (n) {
            is Inline.Text -> prose(n.text)
            is Inline.Code -> "<code>${escapeHtml(source(n.text))}</code>"
            is Inline.Strong -> "<b>${inline(n.children)}</b>"
            is Inline.Emphasis -> "<i>${inline(n.children)}</i>"
            is Inline.Strike -> "<s>${inline(n.children)}</s>"
            is Inline.Link -> "<a href=\"${escapeHtml(source(n.url))}\">${inline(n.children)}</a>"
        }
    }

    private companion object {
        val ENTITY_AHEAD = Regex("&(#\\d+|#[xX][0-9a-fA-F]+|[a-zA-Z][a-zA-Z0-9]+);")
    }
}
