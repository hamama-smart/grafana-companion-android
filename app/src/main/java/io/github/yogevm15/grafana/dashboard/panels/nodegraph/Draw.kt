package io.github.yogevm15.grafana.dashboard.panels.nodegraph

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** What's picked, and what belongs to it. Everything else steps back. */
internal class Focus(scene: Scene, val node: Int? = null, val edge: Int? = null, nodes: List<Int>, val edges: List<Int>) {
    val hasNode = BooleanArray(scene.size).also { all -> nodes.forEach { all[it] = true } }
}

/** One node or edge while it's picked, with all it's connected to. */
internal fun focusOn(scene: Scene, node: Int?, edge: Int?): Focus? {
    val graph = scene.graph
    if (node != null) return Focus(scene, node, null, graph.neighbours(node) + node, graph.edgesOf[node].asList())
    return edge?.let { e -> Focus(scene, null, e, listOf(graph.edges[e].from, graph.edges[e].to), listOf(e)) }
}

/** All that have some of one color in their ring. */
internal fun focusOnArc(scene: Scene, arc: String): Focus? {
    val i = scene.graph.arcs.indexOfFirst { it.name == arc }
    if (i < 0) return null
    return Focus(scene, nodes = scene.graph.nodes.indices.filter { scene.graph.nodes[it].arcs.getOrElse(i) { 0f } > 0f }, edges = emptyList())
}

/** Edges that look the same, in one go. */
private class Strokes(val color: Color, val width: Float, val dash: List<Float>) {
    val lines = Path()
    val arrows = Path()
}

/** Words on an edge, in a pill. */
internal class EdgeWords(val edge: Int, val text: TextLayoutResult)

/** Draws a [scene] in units of the graph and texts in dp. Made anew only when the scene or the colors change. */
internal class Picture(
    private val scene: Scene, private val scheme: ColorScheme, /** What's behind it all. */ private val back: Color, private val icons: Map<String, Painter>,
    private val badges: List<TextLayoutResult?>,
) {
    private val quiet = lerp(back, scheme.outline, if (scene.graph.edges.size > 600) 0.45f else 0.8f)
    private val all = if (scene.showsEdges) scene.graph.edges.indices.toList() else emptyList()
    private val still: List<Strokes> by lazy(LazyThreadSafetyMode.NONE) { strokes(all) { scene.curves[it] } }
    private val rim = Stroke(5 * scene.density, join = StrokeJoin.Round)
    private val xs = FloatArray(scene.size)
    private val ys = FloatArray(scene.size)

    private fun colorOf(e: GraphEdge) = if (e.color != Color.Unspecified) e.color else if (e.isHighlighted) scheme.error else quiet

    private fun strokes(edges: List<Int>, curve: (Int) -> Curve): List<Strokes> {
        val groups = LinkedHashMap<Any, Strokes>()
        for (i in edges) {
            val e = scene.graph.edges[i]
            val color = colorOf(e)
            val group = groups.getOrPut(Triple(color, e.thickness, e.dash)) { Strokes(color, e.thickness, e.dash) }
            curve(i).let { it.addTo(group.lines); it.addArrowTo(group.arrows) }
        }
        return groups.values.toList()
    }

    /**
     * [appear] goes from 0 to 1 the first time, [move] when the data has changed, [dim] when something is picked. [before] is what was
     * picked while that fades away.
     */
    fun DrawScope.draw(camera: Camera, appear: Float, move: Float, dim: Float, focus: Focus?, words: List<EdgeWords>, title: TextLayoutResult?) {
        val density = this.density
        val scale = camera.scale
        if (scale <= 0f || scene.size == 0) return
        val origin = Offset(size.width / 2, size.height / 2) - camera.center * scale
        val past = scene.past?.takeIf { move < 1f }
        for (i in xs.indices) {
            val at = scene.at(i).let { now -> past?.get(i)?.let { lerp(it.at, now, move) } ?: now }
            xs[i] = at.x
            ys[i] = at.y
        }
        val curve: (Int) -> Curve = if (past == null) { i -> scene.curves[i] } else { i -> moved(i, past, move) }
        val near = Rect(-40f, -60 * density, size.width + 40, size.height + 40)

        focus?.node?.let {
            drawCircle(scheme.primary, scene.graph.nodes[it].radius * scale + 9.dp.toPx(), Offset(xs[it], ys[it]) * scale + origin, 0.28f * dim)
        }
        withTransform({ translate(origin.x, origin.y); scale(scale, scale, Offset.Zero) }) {
            val thinnest = (if (all.size > 600) 0.7f else 1.2f) / camera.zoom
            val seen = ((appear - 0.35f) / 0.65f).coerceIn(0f, 1f)
            for (s in if (past == null) still else strokes(all, curve)) drawEdges(s, thinnest, s.color.copy(alpha = s.color.alpha * seen * (1 - 0.85f * dim)), camera.zoom)
            if (focus != null && dim > 0f) for (s in strokes(focus.edges, curve)) {
                val color = if (s.color == quiet) scheme.primary else s.color
                drawEdges(s, thinnest * 1.5f, color.copy(alpha = color.alpha * dim), camera.zoom)
            }
        }

        val by = textScale(camera.zoom)
        for (i in xs.indices) {
            val at = Offset(xs[i], ys[i]) * scale + origin
            val r = scene.graph.nodes[i].radius * scale
            if (i == focus?.node && dim > 0.5f || !near.inflate(r + 60 * density).contains(at)) continue
            val alpha = presence(i, appear, past, move) * (1 - 0.75f * dim * out(focus, i))
            // What belongs to the picked one is worth being a bit closer together.
            val least = scene.titleFrom[i] * if (focus?.node != null && focus.hasNode[i]) 0.85f else 1f
            drawTexts(scene.texts[i], at, r, by, alpha * roomFrom(least, camera.zoom), alpha * roomFrom(scene.subtitleFrom[i], camera.zoom))
        }
        for (i in xs.indices) if (i != focus?.node) drawNode(i, Offset(xs[i], ys[i]) * scale + origin, near, scale, by, appear, past, move, dim * out(focus, i))
        drawWords(words, curve, focus, origin, scale, by, dim)
        val picked = focus?.node ?: return
        val at = Offset(xs[picked], ys[picked]) * scale + origin
        drawNode(picked, at, near, scale, by, appear, past, move, 0f)
        val r = scene.graph.nodes[picked].radius * scale
        // The whole title, whatever is around.
        if (title != null) {
            val width = title.size.width * by
            val top = at + Offset(-width / 2, r + 11.dp.toPx())
            val pad = 4.dp.toPx()
            drawRoundRect(back, top - Offset(pad * 1.5f, pad / 2), Size(width + pad * 3, title.size.height * by + pad), CornerRadius(pad * 2), alpha = 0.92f * dim)
            drawAt(title, top, by, scheme.onSurface, dim)
        }
    }

    /** Texts fade in while their room grows. */
    private fun roomFrom(least: Float, zoom: Float) = if (least == 0f) 1f else ((zoom / least - 1) * 30).coerceIn(0f, 1f)

    private fun out(focus: Focus?, node: Int) = if (focus == null || focus.hasNode[node]) 0f else 1f

    /** How much of a node is there while the graph appears, one after the other, or while a new one joins. */
    private fun presence(i: Int, appear: Float, past: List<Past?>?, move: Float): Float =
        if (past != null && past[i] == null) move else (appear * 1.6f - scene.turns[i] * 0.6f).coerceIn(0f, 1f)

    /** The line of an edge whose ends are on their way. Its bends come along. */
    private fun moved(edge: Int, past: List<Past?>, move: Float): Curve {
        val e = scene.graph.edges[edge]
        fun off(node: Int) = past[node]?.let { (it.at - scene.at(node)) * (1 - move) } ?: Offset.Zero
        val a = off(e.from)
        val b = off(e.to)
        val bends = scene.placement.bends[edge]?.let { all ->
            FloatArray(all.size) { i ->
                val by = lerp(a, b, (i / 2 + 1f) / (all.size / 2 + 1))
                all[i] + if (i % 2 == 0) by.x else by.y
            }
        }
        return scene.curve(edge, scene.at(e.from) + a, scene.at(e.to) + b, bends)
    }

    private fun DrawScope.drawEdges(s: Strokes, thinnest: Float, color: Color, zoom: Float) {
        if (color.alpha < 0.01f) return
        // An odd number of lengths would be refused.
        val lengths = if (s.dash.size % 2 == 0) s.dash else s.dash + s.dash
        val dash = if (lengths.isEmpty()) null else PathEffect.dashPathEffect(FloatArray(lengths.size) { lengths[it].coerceAtLeast(0.1f) })
        val cap = if (dash == null) StrokeCap.Round else StrokeCap.Butt
        drawPath(s.lines, color, style = Stroke(max(s.width, thinnest), cap = cap, join = StrokeJoin.Round, pathEffect = dash))
        if (zoom > 0.15f) drawPath(s.arrows, color, style = Fill)
    }

    private fun DrawScope.drawNode(i: Int, at: Offset, near: Rect, scale: Float, by: Float, appear: Float, past: List<Past?>?, move: Float, dim: Float) {
        val node = scene.graph.nodes[i]
        val present = presence(i, appear, past, move)
        val r = node.radius * scale * (0.6f + 0.4f * present)
        if (present <= 0f || !near.inflate(r).contains(at)) return
        fun Color.quiet() = lerp(back, this, present * (1 - 0.8f * dim))
        val ring = max(node.radius * 0.11f * scale, 1.5f * density)
        val fill = if (node.isHighlighted) scheme.errorContainer else scheme.surfaceContainerHighest
        val ink = if (node.isHighlighted) scheme.onErrorContainer else scheme.onSurface
        drawCircle(back, r + ring / 2 + density, at)
        drawCircle(fill.quiet(), r, at)
        val total = node.arcs.sum()
        val inside = Stroke(ring)
        if (total < 0.999f) {
            val color = when {
                node.color != Color.Unspecified -> node.color
                node.isHighlighted -> scheme.error
                total > 0 -> scheme.outlineVariant
                else -> scheme.outline
            }
            // Only known from others: not quite there.
            val dashed = Stroke(ring, pathEffect = PathEffect.dashPathEffect(floatArrayOf(r * 0.35f, r * 0.25f)))
            drawCircle(color.quiet(), r, at, style = if (node.isInstrumented) inside else dashed)
        }
        if (total > 0f) {
            val old = past?.get(i)?.arcs
            var from = -90f
            node.arcs.forEachIndexed { k, part ->
                val now = if (old == null) part else lerp(old[k], part, move)
                val sweep = 360 * now * present
                if (sweep > 0) drawArc(scene.graph.arcs[k].color.quiet(), from, sweep, false, at - Offset(r, r), Size(r * 2, r * 2), style = inside)
                from += sweep
            }
        }
        drawInside(i, at, r - ring, by, ink, present * (1 - 0.75f * dim))
        val badge = badges.getOrNull(i) ?: return
        if (r < 12.dp.toPx()) return
        val middle = at + Offset(r * 0.72f, -r * 0.78f)
        fun pill(color: Color, rim: Float) {
            val box = Size(badge.size.width * by + 10.dp.toPx() + rim, badge.size.height * by + 2.dp.toPx() + rim)
            drawRoundRect(color, middle - Offset(box.width / 2, box.height / 2), box, CornerRadius(box.height / 2))
        }
        pill(back, 4.dp.toPx())
        pill(scheme.secondaryContainer.quiet(), 0f)
        drawAt(badge, middle - Offset(badge.size.width * by / 2, badge.size.height * by / 2), by, scheme.onSecondaryContainer, present * (1 - 0.75f * dim))
    }

    /** An icon, or the values, as large as they fit. */
    private fun DrawScope.drawInside(i: Int, at: Offset, room: Float, by: Float, ink: Color, alpha: Float) {
        val node = scene.graph.nodes[i]
        val main = scene.texts[i].main
        val second = scene.texts[i].secondary
        val icon = node.icon?.let { icons[it] }
        if (icon != null) {
            val below = fitting(main, room * 0.18f, room, by)
            val side = if (below != null) room * 0.8f else room * 1.1f
            translate(at.x - side / 2, at.y - side / 2 - if (below != null) room * 0.3f else 0f) { with(icon) { draw(Size(side, side), alpha, ColorFilter.tint(ink)) } }
            below?.draw(this, at, ink, alpha)
            return
        }
        val high = (main.firstOrNull()?.size?.height ?: 0) * by
        val more = (second.firstOrNull()?.size?.height ?: 0) * by
        val top = -(high + more) / 2
        val first = if (high > 0 && more > 0 && high + more < room * 1.75f) fitting(main, top, room, by) else null
        val other = if (first == null) null else fitting(second, top + high, room, by)
        when {
            other != null -> {
                first!!.draw(this, at, ink, alpha)
                other.draw(this, at, if (node.isHighlighted) ink else scheme.onSurfaceVariant, alpha)
            }
            high > 0 -> fitting(main, -high / 2, room, by)?.draw(this, at, ink, alpha)
            else -> fitting(second, -more / 2, room, by)?.draw(this, at, ink, alpha)
        }
    }

    private inner class Fitting(val text: TextLayoutResult, val top: Float, val by: Float) {
        fun draw(scope: DrawScope, at: Offset, color: Color, alpha: Float) = with(scope) { drawAt(text, at + Offset(-text.size.width * by / 2, top), by, color, alpha) }
    }

    /** The longest of [texts] that fits in a circle [top] below its middle. A little smaller is fine too. */
    private fun fitting(texts: List<TextLayoutResult>, top: Float, radius: Float, by: Float): Fitting? {
        for (text in texts) {
            val high = text.size.height * by
            // Letters don't reach the corners of their line.
            val width = roomIn(radius, max(abs(top), abs(top + high)) - high * 0.22f)
            val fits = min(1f, width / (text.size.width * by))
            if (fits >= 0.82f) return Fitting(text, top + high * (1 - fits) / 2, by * fits)
        }
        return null
    }

    private fun DrawScope.drawTexts(text: NodeText, at: Offset, r: Float, by: Float, title: Float, subtitle: Float) {
        val top = at.y + r + TEXT_GAP.dp.toPx()
        drawApart(text.title, Offset(at.x - text.title.size.width * by / 2, top), by, scheme.onSurface, title)
        text.subtitle?.let { drawApart(it, Offset(at.x - it.size.width * by / 2, top + text.high * by), by, scheme.onSurfaceVariant, subtitle) }
    }

    /** With a rim in the color behind it, so that lines don't touch the letters. */
    private fun DrawScope.drawApart(text: TextLayoutResult, topLeft: Offset, by: Float, color: Color, alpha: Float) {
        if (alpha <= 0.02f) return
        withTransform({ translate(topLeft.x, topLeft.y); scale(by, by, Offset.Zero) }) {
            drawText(text, back, alpha = alpha, drawStyle = rim)
            drawText(text, color, alpha = alpha, drawStyle = Fill)
        }
    }

    private fun DrawScope.drawAt(text: TextLayoutResult, topLeft: Offset, by: Float, color: Color, alpha: Float) {
        if (alpha <= 0.02f) return
        withTransform({ translate(topLeft.x, topLeft.y); scale(by, by, Offset.Zero) }) { drawText(text, color, alpha = alpha, drawStyle = Fill) }
    }

    private fun DrawScope.drawWords(words: List<EdgeWords>, curve: (Int) -> Curve, focus: Focus?, origin: Offset, scale: Float, by: Float, alpha: Float) {
        if (alpha < 0.05f) return
        val taken = ArrayList<Rect>()
        // Not over the node itself. Its neighbours and other words matter less than the number.
        focus?.node?.let { taken += Rect(Offset(xs[it], ys[it]) * scale + origin, scene.graph.nodes[it].radius * scale) }
        for (w in words) {
            val at = curve(w.edge).middle * scale + origin
            val size = Size(w.text.size.width * by + 14.dp.toPx(), w.text.size.height * by + 4.dp.toPx())
            val box = Rect(at - Offset(size.width / 2, size.height / 2), size)
            if (taken.any { it.overlaps(box) }) continue
            taken += box
            drawRoundRect(scheme.inverseSurface, box.topLeft, box.size, CornerRadius(box.height / 2), alpha = alpha)
            drawAt(w.text, box.topLeft + Offset(7.dp.toPx(), 2.dp.toPx()), by, scheme.inverseOnSurface, alpha)
        }
    }
}
