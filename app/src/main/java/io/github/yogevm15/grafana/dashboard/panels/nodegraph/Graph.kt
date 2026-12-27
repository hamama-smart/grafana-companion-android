package io.github.yogevm15.grafana.dashboard.panels.nodegraph

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.dashboard.chart.TooltipRow
import io.github.yogevm15.grafana.dashboard.field.DisplayField
import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.field.DisplayValue
import io.github.yogevm15.grafana.dashboard.field.ResolvedLink
import io.github.yogevm15.grafana.dashboard.field.classicColor
import io.github.yogevm15.grafana.dashboard.field.colorScale
import io.github.yogevm15.grafana.dashboard.field.displayField
import io.github.yogevm15.grafana.dashboard.field.namedColor
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.model.FieldConfig
import io.github.yogevm15.grafana.dashboard.model.text
import java.util.PriorityQueue
import org.json.JSONObject

/** The size of a circle when the data doesn't say it. Everything in a graph is measured in this unit; the zoom turns it into dp. */
internal const val RADIUS = 40f

internal class GraphNode(
    val id: String,
    val title: String,
    val subtitle: String = "",
    val main: DisplayValue? = null,
    val secondary: DisplayValue? = null,
    /** What part of the ring each of [Graph.arcs] takes, together 1 at most. */
    val arcs: FloatArray = NO_ARCS,
    /** Of the ring when it has no arcs. */
    val color: Color = Color.Unspecified,
    val icon: String? = null,
    val radius: Float = RADIUS,
    val isHighlighted: Boolean = false,
    /** Whether it reports about itself, or is only known from those that call it. */
    val isInstrumented: Boolean = true,
    /** Where the data wants it. */
    val fixed: Offset? = null,
    val details: () -> List<TooltipRow> = { emptyList() },
    val links: () -> List<ResolvedLink> = { emptyList() },
)

/** [from] and [to] are places in [Graph.nodes]. */
internal class GraphEdge(
    val id: String,
    val from: Int,
    val to: Int,
    val main: String = "",
    val secondary: String = "",
    val thickness: Float = 1f,
    val color: Color = Color.Unspecified,
    val dash: List<Float> = emptyList(),
    val isHighlighted: Boolean = false,
    val details: () -> List<TooltipRow> = { emptyList() },
    val links: () -> List<ResolvedLink> = { emptyList() },
) {
    fun between(from: Int, to: Int) = GraphEdge(id, from, to, main, secondary, thickness, color, dash, isHighlighted, details, links)
}

internal class ArcPart(val name: String, val color: Color)

/** What the colors of the nodes stand for, when they come from a number. */
internal class ColorRange(val colors: List<Color>, val low: String, val high: String)

internal class Graph(val nodes: List<GraphNode>, val edges: List<GraphEdge>, val arcs: List<ArcPart> = emptyList(), val colors: ColorRange? = null) {
    /** The edges of each node, a loop only once. */
    val edgesOf: Array<IntArray> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val counts = IntArray(nodes.size)
        for (e in edges) { counts[e.from]++; if (e.to != e.from) counts[e.to]++ }
        val all = Array(nodes.size) { IntArray(counts[it]) }
        edges.forEachIndexed { i, e ->
            all[e.from][--counts[e.from]] = i
            if (e.to != e.from) all[e.to][--counts[e.to]] = i
        }
        all
    }

    fun other(edge: Int, node: Int): Int = edges[edge].let { if (it.from == node) it.to else it.from }

    /** The nodes next to one, each once. */
    fun neighbours(node: Int): List<Int> = edgesOf[node].map { other(it, node) }.distinct().filter { it != node }

    /** How much one matters: how many others it's connected to, and whether the data points at it. */
    val weights: IntArray by lazy(LazyThreadSafetyMode.PUBLICATION) {
        IntArray(nodes.size) { neighbours(it).size + if (nodes[it].isHighlighted) 3 else 0 }
    }

    val hasFixedPlaces: Boolean get() = nodes.isNotEmpty() && nodes.all { it.fixed != null }

    fun only(kept: List<Int>): Graph {
        val place = IntArray(nodes.size) { -1 }
        kept.forEachIndexed { i, old -> place[old] = i }
        return Graph(
            kept.map { nodes[it] }, edges.mapNotNull { e -> if (place[e.from] < 0 || place[e.to] < 0) null else e.between(place[e.from], place[e.to]) }, arcs, colors,
        )
    }

    /**
     * At most [limit] nodes that belong together: the most connected one, then always the most connected of those next to what's there.
     * Around the nodes [open], all neighbours are there too. In the order of the data.
     */
    fun most(limit: Int, open: Set<String> = emptySet()): List<Int> {
        if (nodes.size <= limit) return nodes.indices.toList()
        val isIn = BooleanArray(nodes.size)
        val isNear = BooleanArray(nodes.size)
        val byWeight = compareByDescending<Int> { weights[it] }.thenBy { it }
        val near = PriorityQueue(byWeight)
        val all = nodes.indices.sortedWith(byWeight).iterator()
        var count = 0
        while (count < limit) {
            val next = near.poll() ?: all.next()
            if (isIn[next]) continue
            isIn[next] = true
            count++
            for (n in neighbours(next)) if (!isNear[n]) { isNear[n] = true; near += n }
        }
        if (open.isNotEmpty()) nodes.forEachIndexed { i, node -> if (node.id in open) { isIn[i] = true; neighbours(i).forEach { isIn[it] = true } } }
        return isIn.indices.filter { isIn[it] }
    }
}

private val NO_ARCS = FloatArray(0)

private fun DisplayFrame.find(name: String): DisplayField? = fields.firstOrNull { it.field.name.equals(name, ignoreCase = true) }

private fun DisplayFrame.isEdges() = find("source") != null && find("target") != null || name.equals("edges", ignoreCase = true)

/** The frames that describe a graph: marked as one, named so, or with the right columns. */
private fun DisplayFrame.isGraph() = frame.meta.preferredVisualization == "nodeGraph" || name.isGraphName() || frame.refId.isGraphName() ||
    find("id") != null || isEdges()

private fun String?.isGraphName() = equals("nodes", ignoreCase = true) || equals("edges", ignoreCase = true)

/** Those that look or place a node, and aren't a value of it. */
private val LOOKS = setOf(
    "id", "title", "subtitle", "color", "icon", "noderadius", "highlighted", "fixedx", "fixedy", "source", "target", "thickness", "strokedasharray", "isinstrumented",
)

private fun DisplayFrame.mainStat(): DisplayField? = find("mainstat") ?: fields.firstOrNull { f ->
    val name = f.field.name.lowercase()
    f.type == FieldType.NUMBER && name !in LOOKS && name != "secondarystat" && !name.startsWith("arc__") && !name.startsWith("detail__")
}

private fun DisplayField.inUnit(unit: String?): DisplayField {
    val from = origin
    return if (unit == null || from == null) this else displayField(field, config.copy(unit = unit), from, name)
}

/** What a column is called when only its technical name is known. */
private fun DisplayField.label(): String =
    config.displayName ?: config.displayNameFromDS ?: field.name.removePrefix("arc__").removePrefix("detail__")

private fun DisplayField.stat(row: Int): DisplayValue? {
    val value = field.values.getOrNull(row) ?: return null
    if (value is Double && !value.isFinite()) return null
    return display(value).takeIf { it.full.isNotBlank() }
}

private fun DisplayField.words(row: Int): String = if (field.values.getOrNull(row) == null) "" else idOf(field.values[row])

/** Ids can be numbers, which mustn't get digits or units. */
private fun idOf(value: Any?): String = when (value) {
    null -> ""
    is Double -> if (value % 1.0 == 0.0 && value in -1e15..1e15) value.toLong().toString() else value.toString()
    else -> value.toString()
}

private fun DisplayField.isTrue(row: Int): Boolean? = when (val v = field.values.getOrNull(row)) {
    is Boolean -> v
    is Number -> v.toDouble() != 0.0
    is String -> v.equals("true", ignoreCase = true)
    else -> null
}

/** A color by name, or a number on a scale. */
private fun DisplayField.colorAt(row: Int, isDark: Boolean): Color = when (val v = field.values.getOrNull(row)) {
    null -> Color.Unspecified
    is String -> if (field.config.color == null || namedColor(v, isDark) != Color.Unspecified) namedColor(v, isDark) else display(v).color
    else -> if (field.config.color == null && config.thresholds?.steps.isNullOrEmpty()) Color.Unspecified else display(v).color
}

/** An arc, and where its values and color come from. */
private class ArcField(val field: DisplayField, val color: Color)

private fun arcFields(frame: DisplayFrame, options: JSONObject, isDark: Boolean): List<ArcField> {
    val chosen = options.obj("nodes")?.arr("arcs")?.objects().orEmpty().mapNotNull { a -> a.text("field")?.let { it.lowercase() to a.text("color") } }.toMap()
    val found = frame.fields.filter { f -> f.field.name.lowercase().let { it.startsWith("arc__") || it in chosen } && f.type == FieldType.NUMBER }
    return found.mapIndexed { i, f ->
        val color = namedColor(chosen[f.field.name.lowercase()] ?: f.config.color?.fixedColor, isDark)
        ArcField(f, if (color == Color.Unspecified) classicColor(i, isDark) else color)
    }
}

/** Parts of a whole. Counts instead of parts are turned into parts. */
private fun arcsAt(row: Int, fields: List<ArcField>, places: IntArray, total: Int): FloatArray {
    val values = DoubleArray(fields.size) { i -> fields[i].field.field.numbers.getOrElse(row) { Double.NaN }.let { if (it.isFinite() && it > 0) it else 0.0 } }
    val sum = values.sum()
    val whole = if (sum > 1.0) sum else 1.0
    val result = FloatArray(total)
    values.forEachIndexed { i, v -> result[places[i]] += (v / whole).toFloat() }
    return result
}

/** Everything there is to know about a row, for its card. [taken] are the columns that are shown elsewhere. */
private fun detailsOf(frame: DisplayFrame, row: Int, main: DisplayField?, secondary: DisplayField?, arcs: List<ArcField>): List<TooltipRow> {
    val rows = ArrayList<TooltipRow>()
    listOfNotNull(main, secondary).forEach { f -> f.stat(row)?.let { rows += TooltipRow(f.label(), it.full, isEmphasized = f === main) } }
    for (a in arcs) {
        val value = a.field.field.numbers.getOrElse(row) { Double.NaN }
        if (value.isNaN()) continue
        rows += TooltipRow(a.field.label(), if (a.field.config.unit == null && value in 0.0..1.0) percent(value) else a.field.at(row).full, a.color)
    }
    for (f in frame.fields) {
        val name = f.field.name.lowercase()
        if (name in LOOKS || f.field === main?.field || f.field === secondary?.field || arcs.any { it.field === f } || f.type == FieldType.FRAMES) continue
        f.stat(row)?.let { rows += TooltipRow(f.label(), it.full) }
    }
    return rows
}

private fun percent(part: Double): String = (part * 100).let { if (it == 0.0 || it >= 10) Math.round(it).toString() else (Math.round(it * 10) / 10.0).toString() } + "%"

private fun linksOf(frame: DisplayFrame, row: Int): List<ResolvedLink> = frame.fields.flatMap { it.links(row) }.distinct()

private fun dashOf(text: String): List<Float> =
    text.split(' ', ',').mapNotNull { it.trim().toFloatOrNull() }.filter { it >= 0 && it.isFinite() }.let { if (it.sum() > 0) it else emptyList() }

/** Null when the data isn't a graph at all. Nodes that only edges mention are made up from their id. */
internal fun graphOf(frames: List<DisplayFrame>, options: JSONObject, isDark: Boolean): Graph? {
    val (edgeFrames, nodeFrames) = frames.filter { it.isGraph() }.partition { it.isEdges() }
    val nodes = LinkedHashMap<String, GraphNode>()
    val arcs = LinkedHashMap<String, ArcPart>()
    val arcFields = nodeFrames.map { arcFields(it, options, isDark) }
    arcFields.flatten().forEach { a -> arcs.getOrPut(a.field.label()) { ArcPart(a.field.label(), a.color) } }
    val arcNames = arcs.keys.toList()
    var colors: ColorRange? = null
    nodeFrames.forEachIndexed { n, frame ->
        val ids = frame.find("id") ?: return@forEachIndexed
        val title = frame.find("title")
        val subtitle = frame.find("subtitle")
        val main = frame.mainStat()?.inUnit(options.obj("nodes")?.text("mainStatUnit"))
        val secondary = frame.find("secondarystat")?.inUnit(options.obj("nodes")?.text("secondaryStatUnit"))
        val color = frame.find("color")
        val icon = frame.find("icon")
        val radius = frame.find("noderadius")
        val highlighted = frame.find("highlighted")
        val instrumented = frame.find("isinstrumented")
        val x = frame.find("fixedx")?.field?.numbers
        val y = frame.find("fixedy")?.field?.numbers
        val parts = arcFields[n]
        val places = IntArray(parts.size) { arcNames.indexOf(parts[it].field.label()) }
        if (parts.isEmpty()) colors = colors ?: color?.let { rangeOf(it, isDark) }
        for (row in 0 until ids.field.size) {
            val id = ids.words(row)
            if (id.isEmpty()) continue
            val fx = x?.getOrNull(row) ?: Double.NaN
            val fy = y?.getOrNull(row) ?: Double.NaN
            nodes[id] = GraphNode(
                id, title?.stat(row)?.full ?: id, subtitle?.stat(row)?.full.orEmpty(), main?.stat(row), secondary?.stat(row),
                arcsAt(row, parts, places, arcNames.size), color?.colorAt(row, isDark) ?: Color.Unspecified, icon?.words(row)?.ifEmpty { null },
                radius?.field?.numbers?.getOrNull(row)?.takeIf { it > 0 && it.isFinite() }?.toFloat()?.coerceIn(16f, 160f) ?: RADIUS,
                highlighted?.isTrue(row) == true, instrumented?.isTrue(row) != false,
                if (fx.isFinite() && fy.isFinite()) Offset(fx.toFloat(), fy.toFloat()) else null,
                { detailsOf(frame, row, main, secondary, parts) }, { linksOf(frame, row) },
            )
        }
    }
    val known = nodes.size
    val edges = ArrayList<GraphEdge>()
    val places = HashMap<String, Int>()
    nodes.keys.forEach { places[it] = places.size }
    val asked = Sums()
    for (frame in edgeFrames) {
        val source = frame.find("source") ?: continue
        val target = frame.find("target") ?: continue
        val ids = frame.find("id")
        val main = frame.mainStat()?.inUnit(options.obj("edges")?.text("mainStatUnit"))
        val secondary = frame.find("secondarystat")?.inUnit(options.obj("edges")?.text("secondaryStatUnit"))
        val thickness = frame.find("thickness")?.field?.numbers
        val color = frame.find("color")
        val dash = frame.find("strokedasharray")
        val highlighted = frame.find("highlighted")
        for (row in 0 until minOf(source.field.size, target.field.size)) {
            val from = source.words(row)
            val to = target.words(row)
            if (from.isEmpty() || to.isEmpty()) continue
            fun place(id: String) = places.getOrPut(id) { nodes[id] = GraphNode(id, id); places.size }
            val a = place(from)
            val b = place(to)
            if (b >= known) asked.add(b, main, secondary, row)
            edges += GraphEdge(
                ids?.words(row)?.ifEmpty { null } ?: "$from $to", a, b, main?.stat(row)?.full.orEmpty(), secondary?.stat(row)?.full.orEmpty(),
                thickness?.getOrNull(row)?.takeIf { it > 0 && it.isFinite() }?.toFloat()?.coerceAtMost(30f) ?: 1f,
                color?.colorAt(row, isDark) ?: Color.Unspecified, dash?.words(row)?.let(::dashOf).orEmpty(), highlighted?.isTrue(row) == true,
                { detailsOf(frame, row, main, secondary, emptyList()) }, { linksOf(frame, row) },
            )
        }
    }
    if (nodes.isEmpty()) return null
    val all = nodes.values.toTypedArray()
    for (i in known until all.size) all[i] = asked.on(i, all[i])
    return Graph(all.asList(), edges, arcs.values.toList(), colors)
}

/** Nodes that are only known from edges get what the edges to them have, added up. */
private class Sums {
    private class Sum(val field: DisplayField) { var value = 0.0 }

    private val main = HashMap<Int, Sum>()
    private val secondary = HashMap<Int, Sum>()

    fun add(node: Int, main: DisplayField?, secondary: DisplayField?, row: Int) {
        add(this.main, node, main, row)
        add(this.secondary, node, secondary, row)
    }

    private fun add(to: HashMap<Int, Sum>, node: Int, field: DisplayField?, row: Int) {
        if (field?.type != FieldType.NUMBER) return
        val value = field.field.numbers[row].takeIf { it.isFinite() } ?: return
        to.getOrPut(node) { Sum(field) }.value += value
    }

    fun on(node: Int, old: GraphNode): GraphNode {
        val sums = listOf(main[node], secondary[node])
        val (first, second) = sums.map { s -> s?.field?.display?.invoke(s.value) }
        return GraphNode(
            old.id, old.title, main = first, secondary = second,
            details = { sums.filterNotNull().map { TooltipRow(it.field.label(), it.field.display(it.value).full, isEmphasized = it === sums[0]) } },
        )
    }
}

private fun rangeOf(field: DisplayField, isDark: Boolean): ColorRange? {
    val config: FieldConfig = field.config
    val scale = field.field.config.color?.mode?.let { colorScale(it, isDark) }
    if (field.type != FieldType.NUMBER || scale == null || field.field.size == 0) return null
    return ColorRange(if (config.color?.reverse == true) scale.reversed() else scale, field.display(field.min).full, field.display(field.max).full)
}

