package io.github.yogevm15.grafana.dashboard.panels.canvas

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.dashboard.model.DataLink
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.parseLinks
import io.github.yogevm15.grafana.dashboard.model.text
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import org.json.JSONObject

// The elements of a canvas and where they are, in the px of the web page it was made on.

/** What an element says about its place in one direction: distances from both ends, or its size, or percentages. */
internal class Span(val mode: String, val start: Float?, val end: Float?, val size: Float?) {
    /** From where to where it goes when the frame around it is [whole] long. */
    fun within(whole: Float): ClosedFloatingPointRange<Float> {
        val size = size ?: 100f
        val from = start ?: 0f
        val to = end ?: 0f
        val (low, high) = when (mode) {
            "right", "bottom" -> whole - to - size to whole - to
            "leftright", "topbottom" -> from to whole - to
            // Counted from the middle to the left, or up.
            "center" -> (whole / 2 - from).let { it - size / 2 to it + size / 2 }
            "scale" -> whole * from / 100 to whole * (1 - to / 100)
            else -> from to from + size
        }
        return low..maxOf(high, low + SMALLEST)
    }

    /** What the frame has to be long at least for this to have its place. */
    val needs: Float get() = when (mode) {
        "right", "bottom" -> (end ?: 0f) + (size ?: 100f)
        "leftright", "topbottom" -> (start ?: 0f) + (end ?: 0f) + SMALLEST
        "center" -> (size ?: 100f) + 2 * abs(start ?: 0f)
        "scale" -> 0f
        else -> (start ?: 0f) + (size ?: 100f)
    }

    private companion object {
        const val SMALLEST = 10f
    }
}

internal class Node(
    val name: String, val type: String, val config: JSONObject, val background: JSONObject?, val border: JSONObject?,
    val across: Span, val down: Span, val rotation: Float, val links: List<DataLink>, val wires: List<JSONObject>, val hasAction: Boolean,
    val children: List<Node>,
) {
    /** Empty when it can't be seen. */
    val borderWidth: Float = border?.takeIf { it.has("color") }?.opt("width").asDouble()?.toFloat()?.coerceIn(0f, 200f) ?: 0f
    val radius: Float = border?.opt("radius").asDouble()?.toFloat()?.coerceAtLeast(0f) ?: 0f

    /** Without anything set at all, such as a box that only holds the end of a line. */
    val isBare: Boolean by lazy {
        children.isEmpty() && type in setOf("text", "rectangle", "metric-value", "text-box", "frame") && borderWidth == 0f &&
            (background == null || !background.hasColor() && !background.hasImage()) &&
            config.obj("text").let { it == null || it.text("fixed") == null && it.text("field") == null }
    }

    companion object {
        private const val DEEPEST = 12

        fun of(json: JSONObject, depth: Int = 0): Node {
            val constraint = json.obj("constraint")
            val placement = json.obj("placement") ?: JSONObject()
            fun number(key: String) = placement.opt(key).asDouble()?.toFloat()?.takeIf { it.isFinite() }?.coerceIn(-FAR, FAR)
            val type = json.text("type").orEmpty()
            val config = json.obj("config") ?: JSONObject()
            // Ellipses of Grafana 11.0 and before kept their colors in the config.
            val old = config.takeIf { type == "ellipse" }
            val oldBorder = old?.obj("borderColor")?.let { JSONObject().put("color", it).put("width", old.opt("width").asDouble() ?: 0.0) }
            var links = parseLinks(json.arr("links"))
            if ((json.text("oneClickMode") == "link" || json.optBoolean("oneClickLinks")) && links.isNotEmpty()) {
                links = listOf(links.first().copy(oneClick = true)) + links.drop(1)
            }
            return Node(
                name = json.text("name").orEmpty(), type = type, config = config,
                background = old?.obj("backgroundColor")?.let { JSONObject().put("color", it) } ?: json.obj("background"),
                border = oldBorder ?: json.obj("border"),
                across = Span(constraint?.text("horizontal") ?: "left", number("left"), number("right"), number("width")),
                down = Span(constraint?.text("vertical") ?: "top", number("top"), number("bottom"), number("height")),
                rotation = number("rotation") ?: 0f, links = links, wires = json.arr("connections")?.objects().orEmpty(),
                hasAction = json.arr("actions")?.length()?.let { it > 0 } == true || config.obj("api")?.text("endpoint") != null,
                children = if (depth > DEEPEST) emptyList() else json.arr("elements")?.objects().orEmpty().map { of(it, depth + 1) },
            )
        }
    }
}

/** Beyond this, a place is a mistake. */
private const val FAR = 50_000f

internal fun JSONObject.hasImage(): Boolean = obj("image")?.let { it.text("fixed") != null && it.text("mode") != "field" || it.text("field") != null } == true
private fun JSONObject.hasColor(): Boolean = (obj("color") ?: this).let { it.text("field") != null || it.text("fixed").let { c -> c != null && c != "transparent" } }

/** An element at its place. */
internal class Spot(val node: Node, val center: Offset, val size: Size, /** In degrees, with that of the frames around it. */ val rotation: Float) {
    val corner: Offset get() = Offset(center.x - size.width / 2, center.y - size.height / 2)
    val box: Rect get() = Rect(corner, size)

    /** The place of a point of the element that isn't turned yet. [x] and [y] are from its middle. */
    fun place(x: Float, y: Float): Offset {
        if (rotation == 0f) return Offset(center.x + x, center.y + y)
        val r = Math.toRadians(rotation.toDouble())
        val c = cos(r).toFloat()
        val s = sin(r).toFloat()
        return Offset(center.x + x * c - y * s, center.y + x * s + y * c)
    }

    /** Where [at] is from its middle, before it's turned. */
    fun inside(at: Offset): Offset {
        val r = Math.toRadians(-rotation.toDouble())
        val c = cos(r).toFloat()
        val s = sin(r).toFloat()
        val d = at - center
        return Offset(d.x * c - d.y * s, d.x * s + d.y * c)
    }

    /** The box around it as it's drawn. */
    val bounds: Rect by lazy {
        val w = size.width / 2
        val h = size.height / 2
        val corners = listOf(place(-w, -h), place(w, -h), place(w, h), place(-w, h))
        Rect(corners.minOf { it.x }, corners.minOf { it.y }, corners.maxOf { it.x }, corners.maxOf { it.y })
    }
}

/** A canvas with everything in its place. */
internal class Plan(val root: Node, val size: Size, /** In the order they're drawn. */ val spots: List<Spot>, val wires: List<Wire>) {
    /** The part worth looking at. A canvas is as large as the panel on the web, and often half of it is empty. */
    val view: Rect
    private val content: Rect?

    /** The same with a background of [picture] pixels at [mode], which can end before the panel does. */
    fun view(picture: Size?, mode: String): Rect {
        if (picture == null || picture.width <= 0 || picture.height <= 0 || mode != "original" && mode != "contain") return view
        val scale = if (mode == "contain") minOf(size.width / picture.width, size.height / picture.height) else 1f
        fun end(whole: Float, drawn: Float, needed: Float?, all: Float) = if (drawn < whole) maxOf(drawn, needed ?: 0f) else all
        val seen = Rect(
            view.left, view.top, end(size.width, picture.width * scale, content?.right, view.right), end(size.height, picture.height * scale, content?.bottom, view.bottom),
        )
        return if (seen.width >= 1 && seen.height >= 1) seen else view
    }

    init {
        val shown = spots.filter { !it.node.isBare }.map { it.bounds.inflate(4f) } + wires.map { it.bounds.inflate(8f) }
        val all = shown.reduceOrNull { a, b -> Rect(minOf(a.left, b.left), minOf(a.top, b.top), maxOf(a.right, b.right), maxOf(a.bottom, b.bottom)) }
        val whole = Rect(Offset.Zero, size)
        content = all
        view = when {
            root.background?.hasImage() == true || all == null -> all?.let {
                Rect(minOf(it.left, 0f), minOf(it.top, 0f), maxOf(it.right, whole.right), maxOf(it.bottom, whole.bottom))
            } ?: whole
            else -> all.inflate(8f + maxOf(all.width, all.height) * 0.012f)
        }
    }
}

/** What a column of the dashboard is wide on the screens most dashboards are made on, and a row high. */
private const val COLUMN = 66f
private const val ROW = 38f
private const val TITLE = 44f

/**
 * Puts the elements where they are on the web, for a panel of [columns] by [rows]. Where they are on this screen is only a matter of scale
 * then, so nothing overlaps that didn't there.
 */
internal fun planOf(root: Node, columns: Int, rows: Int): Plan {
    // It was larger when something needs more room than that.
    val size = Size(
        maxOf(columns * COLUMN - 8, root.children.maxOfOrNull { it.across.needs } ?: 0f).coerceIn(50f, FAR),
        maxOf(rows * ROW - TITLE, root.children.maxOfOrNull { it.down.needs } ?: 0f).coerceIn(50f, FAR),
    )
    val spots = ArrayList<Spot>()
    fun put(nodes: List<Node>, frame: Spot) {
        // What is in a frame starts inside of its border.
        val edge = frame.node.borderWidth.takeIf { frame.node !== root } ?: 0f
        val width = frame.size.width - 2 * edge
        val height = frame.size.height - 2 * edge
        for (node in nodes) {
            val x = node.across.within(width)
            val y = node.down.within(height)
            val center = frame.place((x.start + x.endInclusive - width) / 2, (y.start + y.endInclusive - height) / 2)
            val spot = Spot(node, center, Size(x.endInclusive - x.start, y.endInclusive - y.start), node.rotation + frame.rotation)
            spots += spot
            put(node.children, spot)
        }
    }
    put(root.children, Spot(root, Offset(size.width / 2, size.height / 2), size, 0f))
    return Plan(root, size, spots, wiresOf(spots, size))
}

internal fun rootOf(options: JSONObject): Node = Node.of(options.obj("root") ?: JSONObject())

/** How wide the canvas is for its height, for a card to have that form too. */
internal fun canvasRatio(options: JSONObject, columns: Int, rows: Int): Float =
    planOf(rootOf(options), columns, rows).view.let { (it.width / it.height).takeIf { r -> r.isFinite() && r > 0 } ?: 1.6f }
