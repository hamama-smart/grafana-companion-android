package io.github.yogevm15.grafana.dashboard.panels.content

// Reads the HTML that people put into text panels: forgiving like a browser, and
// harmless, as nothing here can run, load or style anything outside its own text.

internal sealed interface Node

internal class TextNode(val text: String) : Node

internal class Element(val tag: String, val attributes: Map<String, String> = emptyMap()) : Node {
    val children = mutableListOf<Node>()
    val style: Map<String, String> by lazy { parseStyle(attributes["style"].orEmpty()) }

    fun elements(): List<Element> = children.filterIsInstance<Element>()
}

private const val MAX_LENGTH = 300_000

/** Elements deeper than this are kept, but side by side, so odd input can't exhaust the stack. */
private const val MAX_DEPTH = 40

private val VOID = setOf("br", "hr", "img", "input", "meta", "link", "area", "base", "col", "embed", "source", "track", "wbr")

/** Left out with everything in them. */
private val DROPPED = setOf(
    "script", "style", "title", "head", "noscript", "template", "textarea", "select", "object", "svg", "math", "canvas", "video", "audio",
)

internal val BLOCK_TAGS = setOf(
    "address", "article", "aside", "blockquote", "center", "dd", "details", "dialog", "div", "dl", "dt", "fieldset", "figcaption", "figure", "footer",
    "form", "h1", "h2", "h3", "h4", "h5", "h6", "header", "hr", "iframe", "legend", "li", "main", "menu", "nav", "ol", "p", "pre", "section", "summary",
    "table", "caption", "thead", "tbody", "tfoot", "tr", "td", "th", "ul",
)

/** What an opening tag closes when it's still open, and where to stop looking for it. */
private val CLOSES: Map<String, Pair<Set<String>, Set<String>>> = buildMap {
    put("li", setOf("li") to setOf("ul", "ol", "menu"))
    listOf("dt", "dd").forEach { put(it, setOf("dt", "dd") to setOf("dl")) }
    listOf("td", "th").forEach { put(it, setOf("td", "th") to setOf("tr", "table")) }
    put("tr", setOf("tr", "td", "th") to setOf("table"))
    listOf("thead", "tbody", "tfoot").forEach { put(it, setOf("thead", "tbody", "tfoot", "tr", "td", "th") to setOf("table")) }
}

private val ATTRIBUTE = Regex("([^\\s=/>\"']+)(?:\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+)))?")

internal fun parseHtml(source: String): Element = HtmlParser(source.take(MAX_LENGTH)).parse()

private class HtmlParser(private val s: String) {
    private val root = Element("body")
    private val open = mutableListOf(root)
    private val text = StringBuilder()

    fun parse(): Element {
        var i = 0
        while (i < s.length) {
            val lt = s.indexOf('<', i).let { if (it < 0) s.length else it }
            text.append(s, i, lt)
            if (lt == s.length) break
            i = markup(lt)
        }
        flush()
        return root
    }

    private fun flush() {
        if (text.isNotEmpty()) open.last().children += TextNode(decodeEntities(text.toString()))
        text.setLength(0)
    }

    /** Reads what starts with "<" at [at] and returns where to go on. */
    private fun markup(at: Int): Int {
        val next = s.getOrNull(at + 1)
        return when {
            s.startsWith("<!--", at) -> s.indexOf("-->", at + 4).let { if (it < 0) s.length else it + 3 }
            next == '!' || next == '?' -> s.indexOf('>', at).let { if (it < 0) s.length else it + 1 }
            next == '/' && s.getOrNull(at + 2)?.isLetter() == true -> {
                val end = s.indexOf('>', at).let { if (it < 0) s.length else it }
                flush()
                close(s.substring(at + 2, end).trim().lowercase())
                end + 1
            }
            next != null && next in 'a'..'z' || next != null && next in 'A'..'Z' -> {
                flush()
                start(at)
            }
            else -> {
                text.append('<')
                at + 1
            }
        }
    }

    private fun start(at: Int): Int {
        val end = tagEnd(at)
        var nameEnd = at + 1
        while (nameEnd < end && (s[nameEnd].isLetterOrDigit() || s[nameEnd] in "-:")) nameEnd++
        val tag = s.substring(at + 1, nameEnd).lowercase()
        val hasSlash = s.getOrNull(end - 1) == '/'
        if (tag in DROPPED) return if (hasSlash) end + 1 else after("</$tag", end)
        val attributes = LinkedHashMap<String, String>()
        // As the end of an address without quotes the slash belongs to it.
        val last = if (hasSlash && tag in VOID) end - 1 else end
        for (m in ATTRIBUTE.findAll(s.substring(nameEnd, last.coerceAtLeast(nameEnd)))) {
            val (name, a, b, c) = m.destructured
            attributes.putIfAbsent(name.lowercase(), decodeEntities(a.ifEmpty { b.ifEmpty { c } }))
        }
        if (tag in BLOCK_TAGS) closeOpen(setOf("p"), setOf("td", "th", "table", "li", "div"))
        CLOSES[tag]?.let { (closed, until) -> closeOpen(closed, until) }
        val element = Element(tag, attributes)
        open.last().children += element
        if (tag == "iframe") return if (hasSlash) end + 1 else after("</iframe", end)
        // Browsers don't care about the slash: the text after <a href="…"/> is the link's.
        if (tag !in VOID && open.size < MAX_DEPTH) open += element
        return end + 1
    }

    /** The ">" that ends the tag, not one inside a quoted value. */
    private fun tagEnd(at: Int): Int {
        var quote: Char? = null
        for (i in at until s.length) {
            val c = s[i]
            when {
                quote != null -> if (c == quote) quote = null
                (c == '"' || c == '\'') && s.lastIndexNotBlank(i - 1) == '=' -> quote = c
                c == '>' -> return i
            }
        }
        return s.indexOf('>', at).let { if (it < 0) s.length else it }
    }

    private fun String.lastIndexNotBlank(from: Int): Char? {
        var i = from
        while (i >= 0 && this[i].isWhitespace()) i--
        return getOrNull(i)
    }

    private fun after(closing: String, from: Int): Int {
        val start = s.indexOf(closing, from, ignoreCase = true)
        return if (start < 0) s.length else s.indexOf('>', start).let { if (it < 0) s.length else it + 1 }
    }

    private fun closeOpen(tags: Set<String>, until: Set<String>) {
        var found = -1
        for (i in open.indices.reversed()) {
            if (i == 0 || open[i].tag in until && open[i].tag !in tags) break
            if (open[i].tag in tags) found = i
        }
        if (found > 0) while (open.size > found) open.removeAt(open.lastIndex)
    }

    private fun close(tag: String) {
        val isTablePart = tag in setOf("table", "thead", "tbody", "tfoot", "tr", "td", "th")
        for (i in open.indices.reversed()) {
            if (i == 0) return
            if (open[i].tag == tag) {
                while (open.size > i) open.removeAt(open.lastIndex)
                return
            }
            // A stray closing tag in a cell doesn't end what is around the table.
            if (!isTablePart && open[i].tag in setOf("td", "th", "table")) return
        }
    }
}

private val ENTITY = Regex("&(#\\d{1,7}|#[xX][0-9a-fA-F]{1,6}|[a-zA-Z][a-zA-Z0-9]{1,9});")

/** The letters of Western Europe, in the order of Unicode from "À" on. */
private val LETTERS = (
    "Agrave Aacute Acirc Atilde Auml Aring AElig Ccedil Egrave Eacute Ecirc Euml Igrave Iacute Icirc Iuml ETH Ntilde Ograve Oacute Ocirc Otilde Ouml times " +
        "Oslash Ugrave Uacute Ucirc Uuml Yacute THORN szlig agrave aacute acirc atilde auml aring aelig ccedil egrave eacute ecirc euml igrave iacute icirc " +
        "iuml eth ntilde ograve oacute ocirc otilde ouml divide oslash ugrave uacute ucirc uuml yacute thorn yuml"
    ).split(' ')

private val ENTITIES: Map<String, String> = (
    "amp & lt < gt > quot \" apos ' nbsp \u00A0 copy © reg ® trade ™ hellip … mdash — ndash – lsquo ‘ rsquo ’ ldquo “ rdquo ” sbquo ‚ bdquo „ bull • " +
        "middot · deg ° plusmn ± times × divide ÷ micro µ euro € pound £ yen ¥ cent ¢ sect § para ¶ laquo « raquo » lsaquo ‹ rsaquo › larr ← rarr → uarr ↑ " +
        "darr ↓ harr ↔ lArr ⇐ rArr ⇒ infin ∞ asymp ≈ ne ≠ le ≤ ge ≥ sum ∑ radic √ prop ∝ frac12 ½ frac14 ¼ frac34 ¾ sup1 ¹ sup2 ² sup3 ³ iexcl ¡ iquest ¿ " +
        "ensp \u2002 emsp \u2003 thinsp \u2009 zwnj \u200C zwj \u200D lrm \u200E rlm \u200F shy \u00AD alpha α beta β gamma γ delta δ epsilon ε lambda λ mu μ " +
        "pi π sigma σ tau τ phi φ omega ω Delta Δ Sigma Σ Omega Ω check ✓ cross ✗ star ☆ starf ★ hearts ♥ spades ♠ clubs ♣ diams ♦ loz ◊ dagger † permil ‰ " +
        "theta θ rho ρ"
    ).split(' ').chunked(2).associate { (name, text) -> name to text } + LETTERS.withIndex().associate { (i, name) -> name to (0xC0 + i).toChar().toString() }

internal fun decodeEntities(text: String): String {
    if ('&' !in text) return text
    return ENTITY.replace(text) { m ->
        val name = m.groupValues[1]
        when {
            name.startsWith("#x") || name.startsWith("#X") -> character(name.drop(2).toIntOrNull(16))
            name.startsWith("#") -> character(name.drop(1).toIntOrNull())
            else -> ENTITIES[name]
        } ?: m.value
    }
}

private fun character(code: Int?): String? = code?.takeIf { it > 0 && Character.isValidCodePoint(it) }?.let { String(Character.toChars(it)) }

internal fun escapeHtml(text: String): String =
    if (text.none { it in "&<>\"" }) text else text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

/** The declarations of a style attribute. What would load something is left out. */
internal fun parseStyle(style: String): Map<String, String> {
    if (style.isBlank()) return emptyMap()
    val out = LinkedHashMap<String, String>()
    var from = 0
    var depth = 0
    for (i in 0..style.length) {
        val c = style.getOrNull(i)
        if (c == '(') depth++
        if (c == ')') depth--
        if (c != null && (c != ';' || depth > 0)) continue
        val declaration = style.substring(from, i)
        from = i + 1
        val colon = declaration.indexOf(':')
        val value = declaration.substring(colon + 1).substringBefore("!important").trim()
        if (colon > 0 && value.isNotEmpty() && "url(" !in value) out[declaration.take(colon).trim().lowercase()] = value
    }
    return out
}
