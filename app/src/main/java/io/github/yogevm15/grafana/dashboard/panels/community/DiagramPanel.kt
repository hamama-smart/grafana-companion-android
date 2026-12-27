package io.github.yogevm15.grafana.dashboard.panels.community

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.CacheDrawScope
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.assistant.engine.strings
import io.github.yogevm15.grafana.dashboard.chart.TooltipRow
import io.github.yogevm15.grafana.dashboard.chart.rememberScreenEdges
import io.github.yogevm15.grafana.dashboard.field.DisplayField
import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.field.DisplayValue
import io.github.yogevm15.grafana.dashboard.field.reduce
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import io.github.yogevm15.grafana.dashboard.panels.category.Note
import io.github.yogevm15.grafana.dashboard.panels.content.cssColor
import io.github.yogevm15.grafana.dashboard.panels.matrix.Picked
import io.github.yogevm15.grafana.dashboard.panels.matrix.Tip
import io.github.yogevm15.grafana.dashboard.panels.matrix.pointing
import io.github.yogevm15.grafana.dashboard.panels.matrix.rememberReveal
import io.github.yogevm15.grafana.dashboard.panels.stat.content
import io.github.yogevm15.grafana.dashboard.panels.stat.labelStyle
import io.github.yogevm15.grafana.dashboard.panels.stat.readableOn
import io.github.yogevm15.grafana.dashboard.vars.JsRegex
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import org.json.JSONObject

/** What a series says about the node or line of its name. */
internal class NodeValue(val value: DisplayValue, val field: DisplayField, /** The series it's from, for a group of them. */ val source: String?)

private val ODD = Regex("[\",;=:{}/]")

/** The values by the names nodes have: series by their name without letters Mermaid can't take, and groups by the largest or smallest in them. */
internal fun nodeValues(frames: List<DisplayFrame>, options: JSONObject): Map<String, NodeValue> {
    val calc = when (val name = options.text("valueName") ?: "last") {
        "avg" -> "mean"
        "current" -> "last"
        "total" -> "sum"
        else -> name
    }
    val replacements = options.arr("metricCharacterReplacements")?.objects().orEmpty()
    val own = LinkedHashMap<String, NodeValue>()
    for (frame in frames) for (field in frame.fields) {
        if (field.type != FieldType.NUMBER) continue
        val name = replacements.fold(ODD.replace(field.name, "_")) { text, r ->
            val pattern = r.text("replacementPattern") ?: return@fold text
            val with = r.text("replaceWithText").orEmpty()
            if (pattern.startsWith("/")) JsRegex.parseOrNull(pattern)?.replace(text, with) ?: text else text.replaceFirst(pattern, with)
        }
        own[name] = NodeValue(field.display(reduce(field.field, calc)), field, null)
    }
    for (group in options.arr("composites")?.objects().orEmpty()) {
        val members = group.arr("members")?.let { list -> list.strings().ifEmpty { list.objects().mapNotNull { it.text("seriesName") } } }.orEmpty().mapNotNull { name -> own[name]?.let { name to it } }
        fun number(v: NodeValue) = v.value.numeric.let { if (it.isNaN()) 0.0 else it }
        val (name, chosen) = (if (group.optBoolean("showLowestValue")) members.minByOrNull { number(it.second) } else members.maxByOrNull { number(it.second) }) ?: continue
        group.text("name")?.let { own[it] = NodeValue(chosen.value, chosen.field, name) }
    }
    return own
}

/** A flowchart whose boxes show values. */
@Composable
fun DiagramPanel(props: PanelProps, modifier: Modifier = Modifier) {
    val options = props.panel.options
    val source = remember(options, props.interpolator) { props.interpolator.replace(options.text("content").orEmpty()) }
    val chart = remember(source) { parseFlowchart(source) } ?: return Note(stringResource(R.string.dash_community_diagram_unknown), modifier)
    val values = remember(props.frames, options) { nodeValues(props.frames, options) }
    val description = stringResource(R.string.dash_community_diagram_description, chart.nodes.take(30).joinToString { n -> listOfNotNull(n.text, values.of(n)?.value?.full).joinToString(" ") })
    val picked = remember(chart) { Picked<Pair<FlowNode, Offset>>() }
    Box(modifier.semantics { contentDescription = description }) {
        Flow(chart, values, options, props, { picked.now?.first }) { node, at -> picked.pick(if (node == null || picked.recent()?.first === node) null else node to at) }
        picked.now?.let { (node, at) ->
            val value = values.of(node)
            val links = remember(node, value) { value?.field?.let { f -> f.links(f.field.values.lastIndex) }.orEmpty() }
            Tip(null, listOf(TooltipRow(value?.source ?: node.text.replace('\n', ' '), value?.value?.full.orEmpty(), value?.value?.color ?: Color.Unspecified)), at, picked::close, links, { props.open(node.text, links) })
        }
    }
}

private fun Map<String, NodeValue>.of(node: FlowNode): NodeValue? = this[node.id] ?: this[node.text]

private class NodeText(val name: TextLayoutResult, val value: TextLayoutResult?, val size: Size)

private class Drawing(val plan: FlowPlan, val scale: Float, val origin: Offset, /** Its layers go from left to right. */ val isAcross: Boolean)

private fun CacheDrawScope.nodeText(node: FlowNode, value: NodeValue?, measurer: TextMeasurer, style: TextStyle): NodeText {
    val room = Constraints(maxWidth = 150.dp.toPx().toInt())
    val name = measurer.measure(node.text, style, TextOverflow.Ellipsis, maxLines = 4, constraints = room)
    val shown = value?.value?.full?.let { measurer.measure(it, style.copy(fontSize = 15.sp, fontWeight = FontWeight.Bold), TextOverflow.Ellipsis, maxLines = 1, constraints = room) }
    val width = maxOf(name.size.width, shown?.size?.width ?: 0) + 24.dp.toPx()
    val height = name.size.height + (shown?.size?.height ?: 0) + 14.dp.toPx()
    val size = when (node.shape) {
        NodeShape.CIRCLE -> sqrt(width * width + height * height).let { max(it * 0.92f, height) }.let { Size(it, it) }
        NodeShape.DIAMOND -> Size(width * 1.55f, height * 1.75f)
        NodeShape.HEXAGON, NodeShape.SLANTED -> Size(width + height * 0.5f, height)
        NodeShape.CYLINDER -> Size(width, height + 12.dp.toPx())
        else -> Size(max(width, 48.dp.toPx()), height)
    }
    return NodeText(name, shown, size)
}

@Composable
private fun Flow(chart: Flowchart, values: Map<String, NodeValue>, options: JSONObject, props: PanelProps, touched: () -> FlowNode?, onTouch: (FlowNode?, Offset) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val measurer = rememberTextMeasurer(128)
    val style = labelStyle().copy(fontSize = 13.sp, textAlign = TextAlign.Center)
    val small = MaterialTheme.typography.labelSmall.copy(textAlign = TextAlign.Center)
    val reveal = rememberReveal()
    val touch by rememberUpdatedState(onTouch)
    val shown = remember { arrayOfNulls<Drawing>(1) }
    // On the whole screen it can be moved and enlarged.
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    val hasGround = options.optBoolean("useBackground")
    fun nodeAt(at: Offset): FlowNode? = shown[0]?.let { d ->
        val place = ((at - pan) / zoom - d.origin) / d.scale
        d.plan.nodes.entries.firstOrNull { it.value.inflate(6f).contains(place) }?.key
    }
    val edges = rememberScreenEdges()
    val moving = if (!props.isExpanded) Modifier else edges.place.pointerInput(edges) {
        awaitEachGesture {
            val down = awaitFirstDown()
            var moved = Offset.Zero
            var isMoving = false
            while (true) {
                val event = awaitPointerEvent()
                val fingers = event.changes.count { it.pressed }
                if (fingers == 0 || event.changes.any { it.isConsumed }) return@awaitEachGesture
                val by = event.calculatePan()
                moved += by
                if (!isMoving && fingers == 1) {
                    if (moved.getDistance() <= viewConfiguration.touchSlop) continue
                    if (edges.isLeaving(down.position, moved)) return@awaitEachGesture
                }
                isMoving = true
                val centroid = event.calculateCentroid(useCurrent = false)
                if (centroid != Offset.Unspecified) {
                    val now = (zoom * event.calculateZoom()).coerceIn(1f, 6f)
                    pan = centroid - (centroid - pan) * (now / zoom) + by
                    pan = Offset(pan.x.coerceIn(size.width * (1 - now) - 40, 40f), pan.y.coerceIn(size.height * (1 - now) - 40, 40f))
                    zoom = now
                }
                event.changes.forEach { if (it.positionChanged()) it.consume() }
            }
        }
    }
    Spacer(
        // What is inside hears of a touch first, and moving goes before pointing.
        Modifier.fillMaxSize().clipToBounds().pointing(onTap = { touch(nodeAt(it), it) }, onPoint = { false }).then(moving).drawWithCache {
            val texts = chart.nodes.associateWith { nodeText(it, values.of(it), measurer, style) }
            val sizes = texts.mapValues { it.value.size }
            val words = chart.edges.map { edge ->
                val value = edge.text?.let(values::get)
                listOfNotNull(edge.text, value?.value?.full).joinToString("\n").ifEmpty { null }?.let { measurer.measure(it, small, constraints = Constraints(maxWidth = 120.dp.toPx().toInt())) to value }
            }
            fun drawing(isAcross: Boolean): Drawing {
                // Between two layers there's room for what stands on the lines, and for some of the line with its arrowhead.
                val longest = words.maxOfOrNull { w -> w?.first?.size?.let { if (isAcross) it.width else it.height } ?: 0 } ?: 0
                val gap = if (longest == 0) 26.dp.toPx() else longest + 30.dp.toPx()
                val plan = plan(chart, sizes, isAcross, chart.direction == "RL" || chart.direction == "BT", gap, 14.dp.toPx(), 10.dp.toPx(), 18.dp.toPx())
                val scale = min(min(size.width / plan.size.width, size.height / plan.size.height), 1.25f)
                return Drawing(plan, scale, Offset((size.width - plan.size.width * scale) / 2, (size.height - plan.size.height * scale) / 2), isAcross)
            }
            val isAcross = chart.direction == "LR" || chart.direction == "RL"
            // A long row on a narrow card can't be read. The same flow from top to bottom often can.
            val drawing = drawing(isAcross).let { own -> if (own.scale > 0.75f) own else drawing(!isAcross).let { other -> if (other.scale > own.scale * 1.05f) other else own } }
            shown[0] = drawing
            val shapes = drawing.plan.nodes.mapValues { (node, rect) -> outline(node.shape, rect) }
            val lines = drawing.plan.edges.map { (edge, way) -> line(edge, way, drawing.plan, drawing.isAcross) }
            val dots = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx()))
            val labels = drawing.plan.edges.mapIndexed { i, (_, way) ->
                val (text, value) = words[i] ?: return@mapIndexed null
                val middle = way.size / 2
                val at = if (way.size % 2 == 1 && way.size > 1) way[middle] else (way[(middle - 1).coerceAtLeast(0)] + way[middle.coerceAtMost(way.lastIndex)]) / 2f
                Triple(text, at, value)
            }
            val titles = drawing.plan.groups.map { (group, rect) -> measurer.measure(group.title, small.copy(fontWeight = FontWeight.SemiBold), TextOverflow.Ellipsis, maxLines = 1, constraints = Constraints(maxWidth = (rect.width - 12.dp.toPx()).toInt().coerceAtLeast(1))) }
            onDrawBehind {
                val alpha = reveal()
                withTransform({
                    translate(pan.x, pan.y)
                    scale(zoom, zoom, Offset.Zero)
                    translate(drawing.origin.x, drawing.origin.y)
                    scale(drawing.scale, drawing.scale, Offset.Zero)
                }) {
                    drawing.plan.groups.forEachIndexed { i, (_, rect) ->
                        drawRoundRect(scheme.surfaceContainerHigh.copy(alpha = 0.6f * alpha), rect.topLeft, rect.size, CornerRadius(12.dp.toPx()))
                        drawText(titles[i], scheme.onSurfaceVariant, Offset(rect.left + 10.dp.toPx(), rect.top + 4.dp.toPx()), alpha)
                    }
                    lines.forEachIndexed { i, (path, heads) ->
                        val edge = drawing.plan.edges[i].first
                        drawPath(path, scheme.outline, alpha, Stroke((if (edge.isThick) 3.dp else 1.5.dp).toPx(), join = StrokeJoin.Round, pathEffect = dots.takeIf { edge.isDotted }))
                        for (head in heads) drawPath(head, scheme.outline, alpha)
                    }
                    for ((text, at, value) in labels.filterNotNull()) {
                        val pad = 4.dp.toPx()
                        val ground = value?.value?.color?.takeIf { hasGround && it != Color.Unspecified } ?: scheme.surfaceContainerLow
                        drawRoundRect(ground, Offset(at.x - text.size.width / 2f - pad, at.y - text.size.height / 2f), Size(text.size.width + 2 * pad, text.size.height.toFloat()), CornerRadius(pad), alpha = alpha)
                        drawText(text, if (ground == scheme.surfaceContainerLow) value?.value?.color?.takeIf { it != Color.Unspecified }?.readableOn(ground) ?: scheme.onSurfaceVariant else ground.content(), Offset(at.x - text.size.width / 2f, at.y - text.size.height / 2f), alpha)
                    }
                    for ((node, rect) in drawing.plan.nodes) {
                        val text = texts.getValue(node)
                        val color = values.of(node)?.value?.color?.takeIf { it != Color.Unspecified }
                        val fill = color?.takeIf { hasGround } ?: cssColor(node.style["fill"]) ?: scheme.surfaceContainerHighest
                        val shape = shapes.getValue(node)
                        drawPath(shape, fill, alpha)
                        drawPath(shape, if (node === touched()) scheme.onSurface else color?.takeIf { !hasGround } ?: cssColor(node.style["stroke"]) ?: scheme.outlineVariant, alpha, Stroke((if (node === touched()) 2.5.dp else 1.5.dp).toPx()))
                        if (node.shape == NodeShape.CYLINDER) drawArc(scheme.outlineVariant, 0f, 180f, false, rect.topLeft, Size(rect.width, 12.dp.toPx()), alpha, Stroke(1.5.dp.toPx()))
                        val isPlain = fill == scheme.surfaceContainerHighest
                        val ink = if (isPlain) scheme.onSurface else fill.content()
                        val height = text.name.size.height + (text.value?.size?.height ?: 0)
                        var y = rect.center.y - height / 2f + if (node.shape == NodeShape.CYLINDER) 5.dp.toPx() else 0f
                        drawText(text.name, ink, Offset(rect.center.x - text.name.size.width / 2f, y), alpha)
                        y += text.name.size.height
                        text.value?.let { drawText(it, if (isPlain && color != null) color.readableOn(fill) else ink, Offset(rect.center.x - it.size.width / 2f, y), alpha) }
                    }
                }
            }
        },
    )
}

private fun CacheDrawScope.outline(shape: NodeShape, r: Rect): Path = Path().apply {
    fun polygon(points: List<Offset>) { points.forEachIndexed { i, p -> if (i == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y) }; close() }
    fun round(corner: Float) = addRoundRect(RoundRect(r, CornerRadius(corner)))
    val cut = r.height * 0.28f
    when (shape) {
        NodeShape.BOX -> round(4.dp.toPx())
        NodeShape.ROUND -> round(10.dp.toPx())
        NodeShape.PILL -> round(r.height / 2)
        NodeShape.CIRCLE -> addOval(r)
        NodeShape.DIAMOND -> polygon(listOf(r.topCenter, r.centerRight, r.bottomCenter, r.centerLeft))
        NodeShape.HEXAGON -> polygon(listOf(Offset(r.left + cut, r.top), Offset(r.right - cut, r.top), r.centerRight, Offset(r.right - cut, r.bottom), Offset(r.left + cut, r.bottom), r.centerLeft))
        NodeShape.SLANTED -> polygon(listOf(Offset(r.left + cut, r.top), r.topRight, Offset(r.right - cut, r.bottom), r.bottomLeft))
        NodeShape.CYLINDER -> {
            val cap = 6.dp.toPx()
            moveTo(r.left, r.top + cap)
            cubicTo(r.left, r.top - cap * 0.35f, r.right, r.top - cap * 0.35f, r.right, r.top + cap)
            lineTo(r.right, r.bottom - cap)
            cubicTo(r.right, r.bottom + cap * 0.35f, r.left, r.bottom + cap * 0.35f, r.left, r.bottom - cap)
            close()
        }
    }
}

/** Where the way from the middle of a node to [to] leaves it. */
private fun border(node: FlowNode, r: Rect, to: Offset): Offset {
    val d = to - r.center
    if (d == Offset.Zero) return r.center
    val part = when (node.shape) {
        NodeShape.CIRCLE -> r.width / 2 / d.getDistance()
        NodeShape.DIAMOND -> 1 / (abs(d.x) / (r.width / 2) + abs(d.y) / (r.height / 2))
        else -> min(if (d.x == 0f) Float.MAX_VALUE else r.width / 2 / abs(d.x), if (d.y == 0f) Float.MAX_VALUE else r.height / 2 / abs(d.y))
    }
    return r.center + d * min(part, 1f)
}

/** A soft line through all bends of its way, with its arrowheads. */
private fun CacheDrawScope.line(edge: FlowEdge, way: List<Offset>, plan: FlowPlan, isAcross: Boolean): Pair<Path, List<Path>> {
    val from = plan.nodes.getValue(edge.from)
    val to = plan.nodes.getValue(edge.to)
    if (way.size < 2) {
        // To itself: a loop at its corner.
        val r = 12.dp.toPx()
        return Path().apply { addArc(Rect(Offset(from.right, from.top), r), 180f, 270f) } to emptyList()
    }
    val start = border(edge.from, from, way[1])
    val end = border(edge.to, to, way[way.lastIndex - 1])
    val points = listOf(start) + way.subList(1, way.lastIndex) + end
    val path = Path().apply {
        moveTo(start.x, start.y)
        for (i in 1 until points.size) {
            val a = points[i - 1]
            val b = points[i]
            if (points.size == 2) lineTo(b.x, b.y)
            else if (isAcross) ((a.x + b.x) / 2).let { cubicTo(it, a.y, it, b.y, b.x, b.y) }
            else ((a.y + b.y) / 2).let { cubicTo(a.x, it, b.x, it, b.x, b.y) }
        }
    }
    fun head(tip: Offset, before: Offset) = Path().apply {
        val length = 9.dp.toPx()
        val angle = if (points.size == 2) atan2(tip.y - before.y, tip.x - before.x) else if (isAcross) atan2(0f, tip.x - before.x) else atan2(tip.y - before.y, 0f)
        moveTo(tip.x, tip.y)
        for (side in listOf(0.42f, -0.42f)) lineTo(tip.x - length * cos(angle + side), tip.y - length * sin(angle + side))
        close()
    }
    return path to listOfNotNull(if (edge.hasEnd) head(end, points[points.lastIndex - 1]) else null, if (edge.hasStart) head(start, points[1]) else null)
}
