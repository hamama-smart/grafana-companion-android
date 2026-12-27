package io.github.yogevm15.grafana.assistant.ui.markdown

// A small Markdown parser for answers: the parts of GitHub's Markdown that
// models write. HTML is shown as text and images become links, so an answer
// can't load anything by itself.

sealed interface Block {
    data class Heading(val level: Int, val text: String) : Block
    data class Paragraph(val text: String) : Block
    /** [closed] is false while the block is still being written. */
    data class Code(val language: String, val code: String, val closed: Boolean = true) : Block
    data class Quote(val blocks: List<Block>) : Block
    data class Items(val ordered: Boolean, val start: Int, val items: List<Item>, val loose: Boolean) : Block
    data class Table(val header: List<String>, val aligns: List<Align>, val rows: List<List<String>>) : Block
    data object Rule : Block
}

data class Item(val blocks: List<Block>, /** Null unless it's a task. */ val checked: Boolean? = null)

enum class Align { Start, Center, End }

private val FENCE = Regex("^ {0,3}(`{3,}|~{3,})\\s*([^`]*)$")
private val HEADING = Regex("^ {0,3}(#{1,6})(?:\\s+(.*?))?(?:\\s+#+)?\\s*$")
private val BULLET = Regex("^( *)([-*+]|\\d{1,9}[.)])(\\s+|$)(.*)$")
private val TASK = Regex("^\\[([ xX])]\\s+(.*)$")
private val DELIMITER_CELL = Regex("^:?-+:?$")

fun parseMarkdown(text: String): List<Block> = parseLines(markTabs(text.replace("\r\n", "\n").split('\n')))

/** Stands for a tab inside code while the lines around it are measured in spaces. */
private const val CODE_TAB = '\uE009'

/** A fence, also in a list or a quote; its first group is what stands before it. */
private val ANY_FENCE = Regex("^((?:[ >]|[-*+] |\\d{1,9}[.)] ){0,60})(`{3,}|~{3,})([^`]*)$")

/** Turns tabs into spaces, which say how deep a line is, except in code, which must stay as it is. */
private fun markTabs(lines: List<String>): List<String> {
    if (lines.none { '\t' in it }) return lines
    var fence: MatchResult? = null
    return lines.map { line ->
        val open = fence
        if (open == null) {
            line.replace("\t", "    ").also { fence = ANY_FENCE.find(it) }
        } else {
            val mark = open.groupValues[2]
            val rest = line.trimStart(' ', '\t', '>').trimEnd()
            if (rest.length >= mark.length && rest.all { it == mark[0] }) {
                fence = null
                line.replace("\t", "    ")
            } else {
                // Up to where the fence stands it is indentation, after that code.
                val depth = open.groupValues[1].length
                var i = 0
                val indent = buildString { while (length < depth && i < line.length && line[i] in " \t>") append(if (line[i] == '\t') "    " else line[i]).also { i++ } }
                indent + line.substring(i).replace('\t', CODE_TAB)
            }
        }
    }
}

/** Blocks and marks inside each other deeper than this are shown as text. */
private const val MAX_DEPTH = 8

private fun parseLines(lines: List<String>, depth: Int = 0): List<Block> {
    if (depth > MAX_DEPTH) return listOf(Block.Paragraph(joinLines(lines)))
    val out = mutableListOf<Block>()
    val paragraph = mutableListOf<String>()
    fun flush() {
        if (paragraph.isNotEmpty()) out += Block.Paragraph(joinLines(paragraph))
        paragraph.clear()
    }
    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        val fence = FENCE.find(line)
        val bullet = BULLET.find(line)
        when {
            line.isBlank() -> { flush(); i++ }
            fence != null -> {
                flush()
                val (mark, info) = fence.destructured
                val indent = line.length - line.trimStart().length
                val close = Regex("^ {0,3}" + Regex.escape(mark.take(1)) + "{" + mark.length + ",}\\s*$")
                val end = (i + 1 until lines.size).firstOrNull { close.matches(lines[it]) }
                val body = lines.subList(i + 1, end ?: lines.size).map { l -> l.drop(minOf(indent, l.length - l.trimStart().length)) }
                out += Block.Code(info.trim().substringBefore(' ').lowercase(), body.joinToString("\n").trimEnd('\n').replace(CODE_TAB, '\t'), end != null)
                i = (end ?: lines.size) + 1
            }
            HEADING.matches(line) -> {
                flush()
                val (marks, title) = HEADING.find(line)!!.destructured
                if (title.isNotBlank()) out += Block.Heading(marks.length, title)
                i++
            }
            isRule(line) -> { flush(); out += Block.Rule; i++ }
            line.trimStart().startsWith(">") && indentOf(line) < 4 -> {
                flush()
                val quoted = mutableListOf<String>()
                while (i < lines.size && lines[i].isNotBlank()) {
                    val t = lines[i].trimStart()
                    // Lines without the mark still belong to the quoted paragraph.
                    if (!t.startsWith(">") && startsBlock(lines[i])) break
                    quoted += if (t.startsWith(">")) t.drop(1).removePrefix(" ") else t
                    i++
                }
                out += Block.Quote(parseLines(quoted, depth + 1))
            }
            '|' in line && i + 1 < lines.size && isDelimiterRow(lines[i + 1], cells(line).size) -> {
                flush()
                val header = cells(line)
                val aligns = cells(lines[i + 1]).map {
                    when {
                        it.startsWith(":") && it.endsWith(":") && it.length > 1 -> Align.Center
                        it.endsWith(":") -> Align.End
                        else -> Align.Start
                    }
                }
                val rows = mutableListOf<List<String>>()
                i += 2
                while (i < lines.size && lines[i].isNotBlank() && !FENCE.matches(lines[i])) {
                    val row = cells(lines[i])
                    rows += List(header.size) { row.getOrElse(it) { "" } }
                    i++
                }
                out += Block.Table(header, aligns, rows)
            }
            // A number other than 1 in running text ("…in\n2019. Then") doesn't start a list.
            bullet != null && indentOf(line) < 4 && (paragraph.isEmpty() || bullet.groupValues[2].let { it.length == 1 || it.dropLast(1) == "1" }) -> {
                flush()
                i = parseList(lines, i, out, depth)
            }
            else -> { paragraph += line; i++ }
        }
    }
    flush()
    return out
}

private fun startsBlock(line: String) =
    FENCE.matches(line) || HEADING.matches(line) || isRule(line) || BULLET.matches(line)

/** Three or more of the same mark and nothing else. Not a regular expression: a long line of marks would overflow its stack. */
private fun isRule(line: String): Boolean {
    val marks = line.filterNot { it.isWhitespace() }
    return marks.length >= 3 && marks[0] in "*-_" && marks.all { it == marks[0] } && indentOf(line) < 4
}

private fun isDelimiterRow(line: String, columns: Int): Boolean =
    '-' in line && cells(line).let { it.size == columns && it.all(DELIMITER_CELL::matches) }

private fun indentOf(line: String) = line.length - line.trimStart().length

/** Reads a list starting at line [from] and returns the line after it. */
private fun parseList(lines: List<String>, from: Int, out: MutableList<Block>, depth: Int): Int {
    val first = BULLET.find(lines[from])!!
    val ordered = first.groupValues[2].length > 1
    val base = first.groupValues[1].length
    val items = mutableListOf<Item>()
    var loose = false
    var i = from
    while (i < lines.size) {
        val m = BULLET.find(lines[i]) ?: break
        if (m.groupValues[1].length !in base..base + 1 || (m.groupValues[2].length > 1) != ordered || isRule(lines[i])) break
        val content = m.groupValues[1].length + m.groupValues[2].length + m.groupValues[3].length.coerceIn(1, 4)
        val body = mutableListOf(m.groupValues[4])
        i++
        while (i < lines.size) {
            val line = lines[i]
            if (line.isBlank()) {
                // A blank line stays in the item only when an indented line follows.
                val next = (i until lines.size).firstOrNull { lines[it].isNotBlank() } ?: break
                if (indentOf(lines[next]) <= base + 1) break
                loose = true
                body += ""
            } else if (indentOf(line) > base + 1) {
                body += line.drop(minOf(content, indentOf(line)))
            } else {
                if (startsBlock(line)) break
                body += line.trimStart()
            }
            i++
        }
        val task = TASK.find(body[0])
        if (task != null) body[0] = task.groupValues[2]
        items += Item(parseLines(body, depth + 1), task?.let { it.groupValues[1] != " " })
        // Blank lines between items.
        val next = (i until lines.size).firstOrNull { lines[it].isNotBlank() } ?: break
        if (next > i) {
            val after = BULLET.find(lines[next])
            if (after == null || after.groupValues[1].length !in base..base + 1 || (after.groupValues[2].length > 1) != ordered) break
            loose = true
            i = next
        }
    }
    out += Block.Items(ordered, first.groupValues[2].dropLast(1).toIntOrNull() ?: 1, items, loose)
    return i
}

/** Joins a paragraph's lines; two spaces or a backslash at the end of a line break it. */
private fun joinLines(lines: List<String>): String = buildString {
    lines.forEachIndexed { i, l ->
        val last = i == lines.lastIndex
        when {
            last -> append(l.trim())
            l.endsWith("  ") -> append(l.trim()).append('\n')
            l.endsWith("\\") -> append(l.dropLast(1).trim()).append('\n')
            else -> append(l.trim()).append(' ')
        }
    }
}

/** The cells of a table row; pipes in code or after a backslash don't separate cells. */
private fun cells(row: String): List<String> {
    val out = mutableListOf<String>()
    val cell = StringBuilder()
    var code = false
    var i = 0
    val t = row.trim().removePrefix("|")
    while (i < t.length) {
        val c = t[i]
        when {
            c == '\\' && t.getOrNull(i + 1) == '|' -> { cell.append('|'); i++ }
            c == '`' -> { code = !code; cell.append(c) }
            c == '|' && !code -> { out += cell.toString().trim(); cell.setLength(0) }
            else -> cell.append(c)
        }
        i++
    }
    if (cell.isNotBlank() || !t.endsWith("|")) out += cell.toString().trim()
    return out
}

// --- inline ----------------------------------------------------------------------

sealed interface Inline {
    data class Text(val text: String) : Inline
    data class Code(val text: String) : Inline
    data class Strong(val children: List<Inline>) : Inline
    data class Emphasis(val children: List<Inline>) : Inline
    data class Strike(val children: List<Inline>) : Inline
    data class Link(val children: List<Inline>, val url: String) : Inline
}

private val AUTOLINK = Regex("https?://[^\\s<>\"]+")
private const val ESCAPABLE = "\\`*_{}[]()#+-.!|~>\"'<$:/=&%@^,;?"
private val BREAK = Regex("^<br\\s*/?>", RegexOption.IGNORE_CASE)

/**
 * Parses the text of a block. With [open], text that is still being written:
 * marks that aren't closed yet already apply, instead of showing as marks.
 */
fun parseInline(text: String, open: Boolean = false): List<Inline> = InlineParser(text.replace(CODE_TAB, ' '), open).parse(0, text.length)

private class InlineParser(private val s: String, private val open: Boolean) {
    private var depth = 0

    fun parse(from: Int, to: Int): List<Inline> {
        if (depth > MAX_DEPTH) return listOf(Inline.Text(s.substring(from, to)))
        depth++
        return try { parseAll(from, to) } finally { depth-- }
    }

    private fun parseAll(from: Int, to: Int): List<Inline> {
        val out = mutableListOf<Inline>()
        val plain = StringBuilder()
        fun flush() {
            if (plain.isNotEmpty()) out += Inline.Text(plain.toString())
            plain.setLength(0)
        }
        fun add(node: Inline, next: Int): Int {
            flush()
            out += node
            return next
        }
        var i = from
        while (i < to) {
            val c = s[i]
            i = when {
                c == '\\' && i + 1 < to && s[i + 1] in ESCAPABLE -> { plain.append(s[i + 1]); i + 2 }
                c == '`' -> code(i, to)?.let { (text, next) -> add(Inline.Code(text), next) } ?: run {
                    var n = i
                    while (n < to && s[n] == '`') { plain.append('`'); n++ }
                    n
                }
                c == '*' || c == '_' || c == '~' -> span(i, to)?.let { (node, next) -> if (node == null) next else add(node, next) }
                    ?: run {
                        var n = i
                        while (n < to && s[n] == c) { plain.append(c); n++ }
                        n
                    }
                c == '!' && i + 1 < to && s[i + 1] == '[' -> link(i + 1, to, image = true)?.let { (node, next) -> add(node, next) }
                    ?: run { plain.append(c); i + 1 }
                c == '[' -> link(i, to, image = false)?.let { (node, next) -> add(node, next) } ?: run { plain.append(c); i + 1 }
                c == '<' && i + 1 < to -> {
                    val br = BREAK.find(s.substring(i, minOf(to, i + 8)))
                    val auto = AUTOLINK.matchAt(s, i + 1)?.takeIf { it.range.last + 1 < to && s[it.range.last + 1] == '>' }
                    when {
                        br != null -> { plain.append('\n'); i + br.value.length }
                        auto != null -> add(Inline.Link(listOf(Inline.Text(auto.value)), auto.value), auto.range.last + 2)
                        else -> { plain.append(c); i + 1 }
                    }
                }
                c == 'h' && (i == from || !s[i - 1].isLetterOrDigit()) -> {
                    val url = AUTOLINK.matchAt(s, i)?.value?.take(to - i)?.let(::withoutEnd)
                    if (url != null && url.length > 10) add(Inline.Link(listOf(Inline.Text(url)), url), i + url.length)
                    else { plain.append(c); i + 1 }
                }
                else -> { plain.append(c); i + 1 }
            }
        }
        flush()
        return out
    }

    /** An address without what follows it in a sentence: marks, and brackets that were opened before it. */
    private fun withoutEnd(address: String): String {
        var url = address
        var extra = url.count { it == ')' } - url.count { it == '(' }
        while (true) {
            url = url.trimEnd('.', ',', ';', ':', '!', '?', '*', '_', '~', '\'')
            if (extra-- <= 0 || !url.endsWith(")")) return url
            url = url.dropLast(1)
        }
    }

    private fun run(at: Int, to: Int): Int {
        var n = at
        while (n < to && s[n] == s[at]) n++
        return n - at
    }

    private fun code(at: Int, to: Int): Pair<String, Int>? {
        val n = run(at, to)
        var i = at + n
        while (i < to) {
            if (s[i] == '`') {
                val m = run(i, to)
                if (m == n) return trimCode(s.substring(at + n, i)) to i + m
                i += m
            } else i++
        }
        return if (open && at + n < to) trimCode(s.substring(at + n, to)) to to else null
    }

    private fun trimCode(t: String): String {
        val one = t.replace('\n', ' ')
        return if (one.length > 2 && one.startsWith(' ') && one.endsWith(' ') && one.isNotBlank()) one.substring(1, one.length - 1) else one
    }

    /** Bold, italic and strikethrough. A null node means the mark is hidden for now. */
    private fun span(at: Int, to: Int): Pair<Inline?, Int>? {
        val mark = s[at]
        val n = run(at, to)
        if (mark == '~' && n != 2) return null
        if (at + n >= to) return if (open && n <= 3) null to to else null
        if (s[at + n].isWhitespace()) return null
        // snake_case isn't emphasis.
        if (mark == '_' && at > 0 && s[at - 1].isLetterOrDigit()) return null
        val width = if (n >= 2) 2 else 1
        if (n > 3) return null
        val start = at + n
        var i = start
        var end = -1
        while (i < to) {
            when {
                s[i] == '\\' -> i += 2
                s[i] == '`' -> i = code(i, to)?.second ?: (i + run(i, to))
                s[i] == mark -> {
                    val m = run(i, to)
                    val closes = !s[i - 1].isWhitespace() && m >= n && (mark != '_' || i + m >= to || !s[i + m].isLetterOrDigit())
                    // A longer run also closes marks inside: "**a *b***".
                    if (closes && (n != 1 || m != 2)) { end = i + m - n; break }
                    i += m
                }
                else -> i++
            }
        }
        if (end < 0 && !open) return null
        // While the text is being written, a single * may as well be a plain asterisk.
        if (end < 0 && n == 1) return null
        val children = parse(start, if (end < 0) to else end)
        val node = when {
            mark == '~' -> Inline.Strike(children)
            n == 3 -> Inline.Strong(listOf(Inline.Emphasis(children)))
            width == 2 -> Inline.Strong(children)
            else -> Inline.Emphasis(children)
        }
        return node to if (end < 0) to else end + n
    }

    private fun link(at: Int, to: Int, image: Boolean): Pair<Inline, Int>? {
        var depth = 0
        var i = at
        while (i < to) {
            when (s[i]) {
                '\\' -> i++
                '[' -> depth++
                ']' -> if (--depth == 0) break
            }
            i++
        }
        if (i >= to) return null
        if (i + 1 >= to || s[i + 1] != '(') return null
        val label = parse(at + 1, i)
        var parens = 0
        var end = i + 1
        while (end < to) {
            if (s[end] == '(') parens++
            if (s[end] == ')' && --parens == 0) break
            end++
        }
        // The address is still coming in: show only the text.
        if (end >= to) return if (open) Inline.Link(label, "") to to else null
        val url = s.substring(i + 2, end).trim().removeSurrounding("<", ">").replace(Regex("\\s+[\"'(].*$"), "").trim()
        val children = when {
            !image -> label
            // An image is loaded as soon as it's shown and its address could carry data out: show the address instead.
            else -> (label + Inline.Text(if (label.isEmpty()) url else " ($url)"))
        }
        return Inline.Link(children, url) to end + 1
    }
}

fun plainText(nodes: List<Inline>): String = nodes.joinToString("") {
    when (it) {
        is Inline.Text -> it.text
        is Inline.Code -> it.text
        is Inline.Strong -> plainText(it.children)
        is Inline.Emphasis -> plainText(it.children)
        is Inline.Strike -> plainText(it.children)
        is Inline.Link -> plainText(it.children)
    }
}

// --- direction -----------------------------------------------------------------------

private val NOT_PROSE = Regex("`[^`]*`|\\]\\([^)]*\\)|https?://\\S+")

/**
 * Whether text reads right to left: by the share of right-to-left letters, so
 * a Hebrew sentence that starts with "Grafana" still does. Code and addresses
 * don't count. Null when there are no letters to go by.
 */
fun isRtl(text: String): Boolean? {
    var rtl = 0
    var ltr = 0
    var first: Boolean? = null
    for (c in NOT_PROSE.replace(text, " ")) {
        when (Character.getDirectionality(c)) {
            Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> { rtl++; if (first == null) first = true }
            Character.DIRECTIONALITY_LEFT_TO_RIGHT -> { ltr++; if (first == null) first = false }
        }
    }
    val f = first ?: return null
    return rtl.toFloat() / (rtl + ltr) > if (f) 0.2f else 0.4f
}

/** A block's own text, for finding the direction of a list, quote or table as a whole. */
fun Block.prose(): String = when (this) {
    is Block.Heading -> text
    is Block.Paragraph -> text
    is Block.Code, Block.Rule -> ""
    is Block.Quote -> blocks.joinToString(" ") { it.prose() }
    is Block.Items -> items.joinToString(" ") { i -> i.blocks.joinToString(" ") { it.prose() } }
    is Block.Table -> (header + rows.flatten()).joinToString(" ")
}
