package io.github.yogevm15.grafana.dashboard.panels.community

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import kotlin.math.max

// Flowcharts as Mermaid writes them: `graph LR; a[Web] -->|calls| b((DB))`. Its other kinds of diagrams aren't read here.

internal enum class NodeShape { BOX, ROUND, PILL, CIRCLE, DIAMOND, HEXAGON, CYLINDER, SLANTED }

internal class FlowNode(val id: String) {
    var text: String = id
    var shape: NodeShape = NodeShape.BOX
    var group: FlowGroup? = null
    val classes = mutableSetOf<String>()
    /** CSS of its own and of its classes. */
    val style = LinkedHashMap<String, String>()
}

internal class FlowEdge(val from: FlowNode, val to: FlowNode, val text: String?, val isDotted: Boolean, val isThick: Boolean, val hasStart: Boolean, val hasEnd: Boolean)

internal class FlowGroup(val title: String, val parent: FlowGroup?)

internal class Flowchart(val direction: String, val nodes: List<FlowNode>, val edges: List<FlowEdge>, val groups: List<FlowGroup>)

private val HEAD = Regex("^\\s*(?:graph|flowchart(?:-elk)?)(?:\\s+(TB|TD|BT|RL|LR))?\\s*(?=[;\\n]|$)", RegexOption.IGNORE_CASE)
private val COMMENT = Regex("(?m)^\\s*%%.*$")
private val FRONT = Regex("^\\s*---\\n.*?\\n---\\n", RegexOption.DOT_MATCHES_ALL)

internal fun isFlowchart(source: String): Boolean = HEAD.containsMatchIn(clean(source))

private fun clean(source: String) = COMMENT.replace(FRONT.replace(source.replace("\r\n", "\n"), ""), "").trimStart('\n', ' ', ';')

/** Null when it's something else, or has something in it that this doesn't know. */
internal fun parseFlowchart(source: String): Flowchart? {
    val text = clean(source)
    val head = HEAD.find(text) ?: return null
    return FlowParser().read(text.substring(head.range.last + 1), head.groupValues[1].uppercase().ifEmpty { "TB" })
}

private class FlowParser {
    private val nodes = LinkedHashMap<String, FlowNode>()
    private val edges = mutableListOf<FlowEdge>()
    private val groups = mutableListOf<FlowGroup>()
    private val styles = HashMap<String, Map<String, String>>()
    private var group: FlowGroup? = null

    fun read(body: String, direction: String): Flowchart? {
        for (statement in statements(body)) if (!statement(statement.trim().trim(',').trim())) return null
        for (node in nodes.values) {
            val own = node.style.toMap()
            node.style.clear()
            styles["default"]?.let(node.style::putAll)
            node.classes.forEach { name -> styles[name]?.let(node.style::putAll) }
            node.style.putAll(own)
        }
        // The names of groups may stand at the ends of lines; as plain nodes they'd be there twice.
        return if (nodes.isEmpty()) null else Flowchart(direction, nodes.values.toList(), edges, groups)
    }

    /** Lines and what is between semicolons, but not inside of quotes. */
    private fun statements(body: String): List<String> {
        val all = mutableListOf<String>()
        val now = StringBuilder()
        var isQuoted = false
        for (c in body) {
            if (c == '"') isQuoted = !isQuoted
            if (c == '\n' || c == ';' && !isQuoted && !ENTITY.containsMatchIn(now)) {
                all += now.toString()
                now.clear()
                if (c == '\n') isQuoted = false
            } else now.append(c)
        }
        return all + now.toString()
    }

    private fun statement(line: String): Boolean {
        val word = line.substringBefore(' ')
        val rest = line.substringAfter(' ', "").trim()
        when (word) {
            "" -> return true
            "subgraph" -> {
                val open = rest.indexOf('[')
                val title = if (open > 0 && rest.endsWith("]")) rest.substring(open + 1, rest.length - 1) else rest
                group = FlowGroup(plain(title), group).also { groups += it }
                return true
            }
            "end" -> { group = group?.parent; return true }
            "direction", "click", "linkStyle", "accTitle:", "accDescr:" -> return true
            "classDef" -> { rest.substringBefore(' ').split(',').forEach { styles[it] = css(rest.substringAfter(' ', "")) }; return true }
            "class" -> { rest.substringBeforeLast(' ').split(',').forEach { nodes[it.trim()]?.classes?.add(rest.substringAfterLast(' ')) }; return true }
            "style" -> { nodes[rest.substringBefore(' ')]?.style?.putAll(css(rest.substringAfter(' ', ""))); return true }
        }
        return Chain(line).read()
    }

    private fun css(text: String) = text.split(',').mapNotNull { p -> p.split(':', limit = 2).takeIf { it.size == 2 }?.let { it[0].trim() to it[1].trim() } }.toMap()

    /** `a[Text] & b --> c -- why --> d` */
    private inner class Chain(private val s: String) {
        private var at = 0

        private fun skip() { while (at < s.length && s[at].isWhitespace()) at++ }

        fun read(): Boolean {
            var before = nodes() ?: return false
            while (true) {
                skip()
                if (at >= s.length) return true
                val link = LINK.matchAt(s, at) ?: return false
                at = link.range.last + 1
                val start = link.groupValues[1]
                // The words are either between the two halves of the line, or after it between bars.
                val inside = link.groupValues[2]
                val end = link.groupValues[3].ifEmpty { link.groupValues[4] }
                skip()
                var words = plain(inside).ifEmpty { null }
                if (s.getOrNull(at) == '|') {
                    val close = s.indexOf('|', at + 1)
                    if (close < 0) return false
                    words = plain(s.substring(at + 1, close))
                    at = close + 1
                }
                val after = nodes() ?: return false
                val line = link.value
                if ("~~~" !in line) for (a in before) for (b in after) {
                    edges += FlowEdge(a, b, words, '.' in line.replace(inside, ""), "==" in line, start.isNotEmpty(), end.last() in ">xo")
                }
                before = after
            }
        }

        private fun nodes(): List<FlowNode>? {
            val all = mutableListOf(node() ?: return null)
            while (true) {
                skip()
                if (s.getOrNull(at) != '&') return all
                at++
                all += node() ?: return null
            }
        }

        private fun node(): FlowNode? {
            skip()
            val id = ID.matchAt(s, at)?.value ?: return null
            at += id.length
            val node = this@FlowParser.nodes.getOrPut(id) { FlowNode(id) }
            if (node.group == null) node.group = group
            for ((open, close, shape) in SHAPES) {
                if (!s.startsWith(open, at)) continue
                val quoted = s.getOrNull(at + open.length) == '"'
                val from = if (quoted) s.indexOf('"', at + open.length + 1) else at + open.length
                val end = if (from < 0) -1 else s.indexOf(close, from)
                if (end < 0) continue
                node.text = plain(s.substring(at + open.length, end))
                node.shape = shape
                at = end + close.length
                break
            }
            if (s.startsWith(":::", at)) CLASS.matchAt(s, at + 3)?.let { node.classes += it.value; at += 3 + it.value.length }
            return node
        }
    }

    private companion object {
        val ENTITY = Regex("[&#]\\w+$")
        // A dash belongs to a name unless a line starts there.
        val ID = Regex("(?:[\\p{L}\\p{N}_.*/\\\\$:+](?<!:::)|-(?![-.])|:(?!::))+?(?=\\s|[\\[({>&,;]|--|-\\.|==|:::|<--|$)")
        val CLASS = Regex("[\\w-]+")
        val LINK = Regex("(<|[xo](?=[-=]))?(?:(?:--+|==+|-\\.+-?)(?:\\s+|(?=[^\\s>\\-=.|xo]))(.*?)\\s*(--+[->xo]|==+[=>xo]|\\.+-[>xo]?)|(--+[->xo]|==+[=>xo]|-\\.+-[>xo]?|~~~+))")
        val SHAPES = listOf(
            Triple("(((", ")))", NodeShape.CIRCLE), Triple("((", "))", NodeShape.CIRCLE), Triple("([", "])", NodeShape.PILL), Triple("[(", ")]", NodeShape.CYLINDER),
            Triple("[[", "]]", NodeShape.BOX), Triple("[/", "/]", NodeShape.SLANTED), Triple("[/", "\\]", NodeShape.SLANTED), Triple("[\\", "\\]", NodeShape.SLANTED), Triple("[\\", "/]", NodeShape.SLANTED),
            Triple("{{", "}}", NodeShape.HEXAGON), Triple("[", "]", NodeShape.BOX), Triple("(", ")", NodeShape.ROUND), Triple("{", "}", NodeShape.DIAMOND), Triple(">", "]", NodeShape.BOX),
        )
    }
}

private val BREAK = Regex("<br\\s*/?>|\\\\n", RegexOption.IGNORE_CASE)
private val TAG = Regex("</?[a-zA-Z][^>]*>")
private val ICON = Regex("\\bfa[bsrl]?:fa-[\\w-]+\\s*")

private fun plain(text: String): String = ICON.replace(TAG.replace(BREAK.replace(text.trim().removeSurrounding("\"").trim('`'), "\n"), ""), "").trim()

/** A flowchart with a place for everything. */
internal class FlowPlan(val size: Size, val nodes: Map<FlowNode, Rect>, val edges: List<Pair<FlowEdge, List<Offset>>>, val groups: List<Pair<FlowGroup, Rect>>)

/**
 * Puts the nodes in layers, so that lines go one way, and orders each layer so that few of them cross (after Sugiyama). [sizes] are
 * those of the nodes, [isAcross] lets the layers follow each other from left to right.
 */
internal fun plan(chart: Flowchart, sizes: Map<FlowNode, Size>, isAcross: Boolean, isTurned: Boolean, layerGap: Float, gap: Float, groupPad: Float, titleHeight: Float): FlowPlan {
    /** A node, or a bend of a line that passes a layer. */
    class Spot(val node: FlowNode?, val layer: Int, /** Along and across the way. */ val length: Float, val breadth: Float) {
        val before = mutableListOf<Spot>()
        val after = mutableListOf<Spot>()
        var at = 0f
        val group: FlowGroup? get() = node?.group
    }

    val out = chart.nodes.associateWith { mutableListOf<FlowNode>() }
    chart.edges.forEach { if (it.from !== it.to) out.getValue(it.from) += it.to }
    // Lines that close a circle count the other way round.
    val state = HashMap<FlowNode, Int>()
    val backwards = HashSet<Pair<FlowNode, FlowNode>>()
    fun visit(start: FlowNode) {
        val stack = ArrayDeque(listOf(start to out.getValue(start).iterator()))
        state[start] = 1
        while (stack.isNotEmpty()) {
            val (node, next) = stack.last()
            if (!next.hasNext()) { state[node] = 2; stack.removeLast(); continue }
            val to = next.next()
            when (state[to]) {
                1 -> backwards += node to to
                null -> { state[to] = 1; stack += to to out.getValue(to).iterator() }
            }
        }
    }
    val hasIn = chart.edges.filter { it.from !== it.to }.mapTo(HashSet()) { it.to }
    (chart.nodes.filter { it !in hasIn } + chart.nodes).forEach { if (state[it] == null) visit(it) }
    val ways = chart.edges.filter { it.from !== it.to }.map { if (it.from to it.to in backwards) it.to to it.from else it.from to it.to }
    val layer = chart.nodes.associateWithTo(HashMap()) { 0 }
    // Longest way first; there are no circles left, so this ends.
    repeat(chart.nodes.size) { var moved = false; for ((a, b) in ways) if (layer.getValue(b) <= layer.getValue(a)) { layer[b] = layer.getValue(a) + 1; moved = true }; if (!moved) return@repeat }
    // Those without anything before them stand right before what they lead to.
    for (n in chart.nodes) if (ways.none { it.second === n }) ways.filter { it.first === n }.minOfOrNull { layer.getValue(it.second) }?.let { layer[n] = max(0, it - 1) }

    fun length(s: Size) = if (isAcross) s.width else s.height
    fun breadth(s: Size) = if (isAcross) s.height else s.width
    val spots = chart.nodes.associateWith { Spot(it, layer.getValue(it), length(sizes.getValue(it)), breadth(sizes.getValue(it))) }
    val layers = List(layer.values.max() + 1) { mutableListOf<Spot>() }
    chart.nodes.forEach { layers[layer.getValue(it)] += spots.getValue(it) }
    val paths = chart.edges.map { e ->
        if (e.from === e.to) return@map listOf(spots.getValue(e.from))
        val isBack = e.from to e.to in backwards
        val a = spots.getValue(if (isBack) e.to else e.from)
        val b = spots.getValue(if (isBack) e.from else e.to)
        val way = listOf(a) + (a.layer + 1 until b.layer).map { l -> Spot(null, l, 0f, gap / 2).also { layers[l] += it } } + b
        way.zipWithNext { x, y -> x.after += y; y.before += x }
        if (isBack) way.reversed() else way
    }
    fun order(list: MutableList<Spot>, beside: (Spot) -> List<Spot>, index: Map<Spot, Int>) {
        val own = HashMap<Spot, Double>()
        list.forEachIndexed { i, s -> own[s] = beside(s).map { index.getValue(it) }.ifEmpty { listOf(i) }.average() }
        // What belongs to a group stays together.
        val groups = list.groupBy { it.group }.mapValues { (_, all) -> all.map(own::getValue).average() }
        list.sortWith(compareBy({ s -> s.group?.let { groups.getValue(it) } ?: own.getValue(s) }, { it.group?.let(chart.groups::indexOf) ?: -1 }, { own.getValue(it) }))
    }
    repeat(6) { round ->
        val down = round % 2 == 0
        for (l in if (down) 1..layers.lastIndex else layers.lastIndex - 1 downTo 0) {
            val index = HashMap<Spot, Int>()
            layers[if (down) l - 1 else l + 1].forEachIndexed { i, s -> index[s] = i }
            order(layers[l], { s -> if (down) s.before else s.after }, index)
        }
    }
    // Side by side first, then each as near to what it's connected with as its neighbors let it.
    fun space(a: Spot, b: Spot) = (a.breadth + b.breadth) / 2 + gap + if (a.group !== b.group && (a.group != null || b.group != null)) groupPad * 2 else 0f
    for (list in layers) list.forEachIndexed { i, s -> s.at = if (i == 0) s.breadth / 2 else list[i - 1].at + space(list[i - 1], s) }
    repeat(12) { round ->
        val down = round % 2 == 0
        for (list in if (down) layers else layers.asReversed()) {
            val wanted = list.map { s -> (if (down) s.before else s.after).ifEmpty { if (down) s.after else s.before }.map { it.at }.ifEmpty { listOf(s.at) }.average().toFloat() }
            // Pushed apart from the left and from the right, the middle of both is fair to all.
            val low = FloatArray(list.size)
            val high = FloatArray(list.size)
            for (i in list.indices) low[i] = if (i == 0) wanted[0] else max(wanted[i], low[i - 1] + space(list[i - 1], list[i]))
            for (i in list.indices.reversed()) high[i] = if (i == list.lastIndex) wanted[i] else minOf(wanted[i], high[i + 1] - space(list[i], list[i + 1]))
            list.forEachIndexed { i, s -> s.at = (low[i] + high[i]) / 2 }
        }
    }
    val starts = FloatArray(layers.size)
    val lengths = FloatArray(layers.size) { l -> layers[l].maxOfOrNull { it.length } ?: 0f }
    val hasGroups = chart.groups.isNotEmpty()
    for (l in 1 until layers.size) starts[l] = starts[l - 1] + lengths[l - 1] + layerGap + if (hasGroups) groupPad + (if (isAcross) 0f else titleHeight / 2) else 0f
    val whole = starts.last() + lengths.last()
    fun place(s: Spot): Offset = (starts[s.layer] + lengths[s.layer] / 2).let { if (isTurned) whole - it else it }.let { along -> if (isAcross) Offset(along, s.at) else Offset(s.at, along) }

    val rects = chart.nodes.associateWith { n -> sizes.getValue(n).let { s -> place(spots.getValue(n)).let { c -> Rect(c.x - s.width / 2, c.y - s.height / 2, c.x + s.width / 2, c.y + s.height / 2) } } }
    fun inside(g: FlowGroup): List<Rect> = rects.filterKeys { n -> generateSequence(n.group) { it.parent }.any { it === g } }.values.toList()
    val frames = chart.groups.mapNotNull { g ->
        val all = inside(g).ifEmpty { return@mapNotNull null }
        // Groups around others need a little more room.
        val pad = groupPad * (1 + 0.6f * chart.groups.count { o -> generateSequence(o.parent) { it.parent }.any { it === g } }.coerceAtMost(3))
        g to Rect(all.minOf { it.left } - pad, all.minOf { it.top } - pad - titleHeight, all.maxOf { it.right } + pad, all.maxOf { it.bottom } + pad)
    }
    val lines = chart.edges.mapIndexed { i, e -> e to paths[i].map(::place) }
    val all = rects.values + frames.map { it.second }
    val shift = Offset(-minOf(all.minOf { it.left }, lines.minOfOrNull { l -> l.second.minOf { it.x } } ?: 0f), -minOf(all.minOf { it.top }, lines.minOfOrNull { l -> l.second.minOf { it.y } } ?: 0f))
    val size = Size(maxOf(all.maxOf { it.right }, lines.maxOfOrNull { l -> l.second.maxOf { it.x } } ?: 0f) + shift.x, maxOf(all.maxOf { it.bottom }, lines.maxOfOrNull { l -> l.second.maxOf { it.y } } ?: 0f) + shift.y)
    return FlowPlan(size, rects.mapValues { it.value.translate(shift) }, lines.map { (e, p) -> e to p.map { it + shift } }, frames.map { (g, r) -> g to r.translate(shift) })
}
