package io.github.yogevm15.grafana.dashboard.panels.community

import io.github.yogevm15.grafana.dashboard.panels.content.Element
import io.github.yogevm15.grafana.dashboard.panels.content.TextNode
import io.github.yogevm15.grafana.dashboard.panels.content.parseStyle

// The style sheet of a Business Text panel, as far as it's about elements, classes and ids. It becomes the style attributes the text
// view already knows. States such as :hover, sizes of screens and animations are left out.

private class Compound(val tag: String?, val id: String?, val classes: Set<String>, /** Straight inside the one before. */ val isChild: Boolean) {
    fun fits(e: Element): Boolean = (tag == null || tag == e.tag) && (id == null || id == e.attributes["id"]) &&
        (classes.isEmpty() || e.attributes["class"]?.split(' ')?.containsAll(classes) == true)
}

private class Rule(val path: List<Compound>, val style: Map<String, String>) {
    val weight: Int = path.sumOf { (if (it.id != null) 10_000 else 0) + it.classes.size * 100 + if (it.tag != null) 1 else 0 }

    /** [around] are the elements around it, the innermost last. */
    fun fits(e: Element, around: List<Element>): Boolean = path.last().fits(e) && fits(path.lastIndex, around)

    private fun fits(done: Int, around: List<Element>): Boolean {
        if (done == 0) return true
        val next = path[done - 1]
        val last = around.lastIndex
        if (path[done].isChild) return last >= 0 && next.fits(around[last]) && fits(done - 1, around.subList(0, last))
        return (last downTo 0).any { next.fits(around[it]) && fits(done - 1, around.subList(0, it)) }
    }
}

internal class Stylesheet private constructor(private val rules: List<Rule>) {
    /** A copy of [root] whose elements carry what the rules say about them. Their own style attributes win. */
    fun applyTo(root: Element): Element = styled(root, emptyList(), false)

    private fun styled(e: Element, around: List<Element>, isInFlex: Boolean): Element {
        val style = LinkedHashMap<String, String>()
        for (rule in rules) if (rule.fits(e, around)) style += rule.style
        style += e.style
        // Whatever stands in a flex box is a box of its own.
        val copy = Element(if (isInFlex && e.tag in INLINE) "div" else e.tag, if (style.isEmpty()) e.attributes else e.attributes + ("style" to style.entries.joinToString(";") { "${it.key}:${it.value}" }))
        val inside = around + e
        e.children.mapTo(copy.children) { if (it is Element) styled(it, inside, "flex" in style["display"].orEmpty()) else it as TextNode }
        return copy
    }

    companion object {
        private const val MOST = 1000
        private val INLINE = setOf("span", "label")
        private val COMMENT = Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL)
        private val PART = Regex("(>)?\\s*([a-zA-Z][a-zA-Z0-9]*|\\*)?((?:[.#][-\\w]+)*)")
        private val NAME = Regex("([.#])([-\\w]+)")

        fun parse(css: String): Stylesheet {
            val rules = mutableListOf<Rule>()
            read(COMMENT.replace(css, " "), "", rules)
            return Stylesheet(rules.take(MOST).sortedBy { it.weight })
        }

        /** Rules may stand inside of others, as in the plugin: `.card { .title { … } &.new { … } }` */
        private fun read(css: String, around: String, rules: MutableList<Rule>, depth: Int = 0) {
            var from = 0
            val own = StringBuilder()
            while (from < css.length) {
                val brace = css.indexOf('{', from)
                val end = css.indexOf(';', from)
                if (brace < 0 || end in 0 until brace) {
                    val stop = if (end < 0) css.length else end + 1
                    own.append(css, from, stop)
                    from = stop
                    continue
                }
                val selector = css.substring(from, brace).trim()
                val close = closing(css, brace)
                if (!selector.startsWith("@") && depth < 6) {
                    for (one in selector.split(',')) {
                        val full = if (around.isEmpty()) one.trim() else if ('&' in one) one.replace("&", around).trim() else "$around ${one.trim()}"
                        read(css.substring(brace + 1, close), full, rules, depth + 1)
                    }
                }
                from = close + 1
            }
            if (around.isEmpty()) return
            val style = parseStyle(own.toString())
            if (style.isNotEmpty()) path(around)?.let { rules += Rule(it, style) }
        }

        private fun closing(css: String, brace: Int): Int {
            var depth = 0
            for (i in brace until css.length) if (css[i] == '{') depth++ else if (css[i] == '}' && --depth == 0) return i
            return css.length
        }

        /** Null for what is beyond this, such as states and attributes. The page itself isn't part of the panel. */
        private fun path(selector: String): List<Compound>? {
            val spaced = selector.replace(">", " >").replace(Regex(">\\s+"), ">").trim()
            val parts = spaced.split(Regex("\\s+")).map { part ->
                val m = PART.matchEntire(part) ?: return null
                val names = NAME.findAll(m.groupValues[3]).toList()
                Compound(
                    m.groupValues[2].lowercase().takeIf { it.isNotEmpty() && it != "*" }, names.firstOrNull { it.groupValues[1] == "#" }?.groupValues?.get(2),
                    names.filter { it.groupValues[1] == "." }.mapTo(mutableSetOf()) { it.groupValues[2] }, m.groupValues[1].isNotEmpty(),
                )
            }.filterNot { it.tag == "body" || it.tag == "html" }
            return parts.ifEmpty { null }
        }
    }
}
