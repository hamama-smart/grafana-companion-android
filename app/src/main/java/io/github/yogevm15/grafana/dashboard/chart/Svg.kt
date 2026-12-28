package io.github.yogevm15.grafana.dashboard.chart

import android.graphics.Paint
import android.graphics.Typeface
import android.util.Xml
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.LinearGradientShader
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Paint as SheetPaint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.RadialGradientShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.PathParser
import io.github.yogevm15.grafana.dashboard.panels.content.cssColor
import java.io.StringReader
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan
import org.xmlpull.v1.XmlPullParser

// Reads and draws the simple part of SVG that icons and logos are made of. Files come from anywhere: nothing in them is run or fetched,
// and what is too large, or refers to itself, ends early.

private const val MAX_LENGTH = 2_000_000
private const val MAX_NODES = 20_000
private const val MAX_DEPTH = 48

/** A drawing that is sharp at any size. */
class SvgPicture internal constructor(
    /** How large it wants to be, in the px of a web page. */
    val width: Float,
    val height: Float,
    private val box: Rect,
    private val marks: List<SvgMark>,
) {
    internal val weight: Int get() = 1 + marks.sumOf { it.weight }

    internal fun draw(scope: DrawScope, size: Size, tint: Color?, alpha: Float) {
        val scale = minOf(size.width / box.width, size.height / box.height)
        if (!scale.isFinite() || scale <= 0f) return
        scope.withTransform({
            translate((size.width - box.width * scale) / 2, (size.height - box.height * scale) / 2)
            scale(scale, scale, Offset.Zero)
            translate(-box.left, -box.top)
        }) {
            for (mark in marks) mark.draw(this, tint, alpha)
        }
    }
}

/**
 * Draws [picture] as large as fits into [size] from the top left corner, in the middle of it. [tint] is the color of everything that has no
 * color of its own, as for an icon on a web page.
 */
fun DrawScope.drawSvg(picture: SvgPicture, size: Size = this.size, tint: Color? = null, alpha: Float = 1f) = picture.draw(this, size, tint, alpha)

class SvgPainter(private val picture: SvgPicture, private val tint: Color? = null) : Painter() {
    private var alpha = 1f
    override val intrinsicSize: Size get() = Size(picture.width, picture.height)
    override fun DrawScope.onDraw() = drawSvg(picture, size, tint, alpha)
    override fun applyAlpha(alpha: Float): Boolean {
        this.alpha = alpha
        return true
    }
    override fun applyColorFilter(colorFilter: ColorFilter?): Boolean = colorFilter == null
}

/** Null when it isn't an SVG, or has nothing in it that can be drawn. */
fun parseSvg(text: String): SvgPicture? {
    if (text.length > MAX_LENGTH || "<svg" !in text) return null
    return try {
        readTree(text)?.let { SvgReader(it).read() }
    } catch (_: Exception) {
        // Whatever is wrong with a file from outside, it only means that there's no picture.
        null
    }
}

// --- what is drawn ------------------------------------------------------------------------------------------------------------------------

internal sealed interface Ink {
    val alpha: Float

    /** The tint, or [color] when there's none. */
    class Tinted(val color: Color, override val alpha: Float) : Ink
    class Plain(val color: Color, override val alpha: Float) : Ink
    class Shaded(val brush: Brush, override val alpha: Float) : Ink
}

private fun Ink.color(tint: Color?): Color = when (this) {
    is Ink.Tinted -> tint ?: color
    is Ink.Plain -> color
    is Ink.Shaded -> Color.Black
}

private fun Ink.brush(tint: Color?): Brush = if (this is Ink.Shaded) brush else SolidColor(color(tint))

internal sealed interface SvgMark {
    val weight: Int get() = 1
    fun draw(scope: DrawScope, tint: Color?, alpha: Float)
}

/** Draws [content] on a sheet of its own, which is then put on the rest. */
private inline fun DrawScope.onSheet(box: Rect, mode: BlendMode = BlendMode.SrcOver, filter: ColorFilter? = null, content: () -> Unit) {
    drawContext.canvas.saveLayer(box, SheetPaint().apply { blendMode = mode; colorFilter = filter })
    content()
    drawContext.canvas.restore()
}

/** Shows of [marks] as much as [mask] is bright, or as it is opaque. */
private class MaskedMark(val marks: List<SvgMark>, val mask: List<SvgMark>, val box: Rect, val isByAlpha: Boolean) : SvgMark {
    override val weight: Int get() = 1 + marks.sumOf { it.weight } + mask.sumOf { it.weight }

    override fun draw(scope: DrawScope, tint: Color?, alpha: Float) = with(scope) {
        onSheet(box) {
            for (mark in marks) mark.draw(this, tint, alpha)
            onSheet(box, BlendMode.DstIn, if (isByAlpha) null else BRIGHTNESS) {
                // On black, what is half transparent is half as bright.
                if (!isByAlpha) drawRect(Color.Black, box.topLeft, box.size)
                for (mark in mask) mark.draw(this, null, 1f)
            }
        }
    }

    private companion object {
        val BRIGHTNESS = ColorFilter.colorMatrix(ColorMatrix(FloatArray(20).also { it[15] = 0.2126f; it[16] = 0.7152f; it[17] = 0.0722f }))
    }
}

private class FilteredMark(val marks: List<SvgMark>, val filter: ColorFilter, val box: Rect) : SvgMark {
    override val weight: Int get() = 1 + marks.sumOf { it.weight }

    override fun draw(scope: DrawScope, tint: Color?, alpha: Float) = with(scope) {
        onSheet(box, filter = filter) { for (mark in marks) mark.draw(this, tint, alpha) }
    }
}

private class ShapeMark(
    val path: Path, val place: Matrix, val fill: Ink?, val stroke: Ink?, val line: Stroke, val clip: Path?,
) : SvgMark {
    override fun draw(scope: DrawScope, tint: Color?, alpha: Float) = scope.withTransform({
        clip?.let { clipPath(it) }
        transform(place)
    }) {
        fill?.let { drawPath(path, it.brush(tint), alpha = alpha * it.alpha) }
        stroke?.let { drawPath(path, it.brush(tint), alpha = alpha * it.alpha, style = line) }
    }
}

private class TextMark(
    val text: String, val at: Offset, val place: Matrix, val ink: Ink, size: Float, isBold: Boolean, anchor: String?,
) : SvgMark {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        textSize = size
        typeface = if (isBold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        textAlign = when (anchor) {
            "middle" -> Paint.Align.CENTER
            "end" -> Paint.Align.RIGHT
            else -> Paint.Align.LEFT
        }
    }

    override fun draw(scope: DrawScope, tint: Color?, alpha: Float) = scope.withTransform({ transform(place) }) {
        val color = ink.color(tint)
        paint.color = color.copy(alpha = (color.alpha * ink.alpha * alpha).coerceIn(0f, 1f)).toArgb()
        drawContext.canvas.nativeCanvas.drawText(text, at.x, at.y, paint)
    }
}

/** x' = ax + cy + e, y' = bx + dy + f */
private class Affine(val a: Float, val b: Float, val c: Float, val d: Float, val e: Float, val f: Float) {
    /** First [o], then this. */
    operator fun times(o: Affine) = Affine(
        a * o.a + c * o.b, b * o.a + d * o.b, a * o.c + c * o.d, b * o.c + d * o.d, a * o.e + c * o.f + e, b * o.e + d * o.f + f,
    )

    fun toMatrix() = Matrix().also { m ->
        m.values[0] = a; m.values[1] = b; m.values[4] = c; m.values[5] = d; m.values[12] = e; m.values[13] = f
    }

    fun toAndroid() = android.graphics.Matrix().apply { setValues(floatArrayOf(a, c, e, b, d, f, 0f, 0f, 1f)) }

    companion object {
        val NONE = Affine(1f, 0f, 0f, 1f, 0f, 0f)
        fun move(x: Float, y: Float) = Affine(1f, 0f, 0f, 1f, x, y)
        fun scale(x: Float, y: Float) = Affine(x, 0f, 0f, y, 0f, 0f)
    }
}

// --- the file ----------------------------------------------------------------------------------------------------------------------------

private class Node(val name: String, val attributes: Map<String, String>, val depth: Int) {
    val children = ArrayList<Node>(4)
    val text = StringBuilder()

    fun all(): Sequence<Node> = sequence {
        yield(this@Node)
        for (child in children) yieldAll(child.all())
    }
}

/** For files of other sites. A few entities made of each other can stand for more text than fits into memory, so Android mustn't fill them in. */
internal fun foreignXml(): XmlPullParser = Xml.newPullParser().apply { setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false) }

private fun readTree(text: String): Node? {
    val xml = foreignXml()
    // Files made with drawing programs have entities of their own. They're left alone instead of being an error.
    runCatching { xml.setFeature("http://xmlpull.org/v1/doc/features.html#relaxed", true) }
    xml.setInput(StringReader(text.trimStart('\uFEFF', ' ', '\n', '\r', '\t')))
    val open = ArrayDeque<Node>()
    var count = 0
    while (true) {
        when (xml.next()) {
            XmlPullParser.END_DOCUMENT -> return null
            XmlPullParser.START_TAG -> {
                if (++count > MAX_NODES || open.size >= MAX_DEPTH) return null
                val attributes = HashMap<String, String>()
                for (i in 0 until xml.attributeCount) attributes[xml.getAttributeName(i).substringAfter(':')] = xml.getAttributeValue(i)
                val node = Node(xml.name.substringAfter(':'), attributes, open.size)
                if (open.isEmpty() && node.name != "svg") return null
                open.lastOrNull()?.children?.add(node)
                open.addLast(node)
            }
            XmlPullParser.TEXT -> open.lastOrNull()?.text?.append(xml.text.orEmpty())
            XmlPullParser.END_TAG -> open.removeLast().let { if (open.isEmpty()) return it }
        }
    }
}

/** What an element has from those around it. */
private data class Inherited(
    val values: Map<String, String>, val place: Affine, val alpha: Float, val clip: Path?, val uses: Int = 0,
)

private val HANDED_DOWN = setOf(
    "fill", "fill-opacity", "fill-rule", "stroke", "stroke-opacity", "stroke-width", "stroke-dasharray", "stroke-dashoffset", "stroke-linecap",
    "stroke-linejoin", "stroke-miterlimit", "color", "font-size", "font-weight", "text-anchor", "visibility", "clip-rule",
)
/** They only draw something when others refer to them. */
private val SILENT = setOf(
    "defs", "symbol", "clipPath", "mask", "marker", "pattern", "linearGradient", "radialGradient", "style", "script", "title", "desc", "metadata",
    "filter", "foreignObject", "image",
)
private const val NO_COLOR = "\u0000"

private class SvgReader(private val root: Node) {
    private val ids = HashMap<String, Node>().also { ids -> root.all().forEach { n -> n.attributes["id"]?.let { ids.putIfAbsent(it, n) } } }
    private val rules = root.all().filter { it.name == "style" }.flatMap { cssRules(it.text.toString()) }.toList()
    private var marks = ArrayList<SvgMark>()
    /** What a mask or filter covers. */
    private var whole = Rect.Zero
    /** Counts what is visited, for `use` can multiply it without end. */
    private var steps = 0

    fun read(): SvgPicture? {
        val view = root.attributes["viewBox"]?.let(::numbers)?.takeIf { it.size == 4 && it[2] > 0 && it[3] > 0 }
        val width = length(root.attributes["width"], 0f).takeIf { it > 0 }
        val height = length(root.attributes["height"], 0f).takeIf { it > 0 }
        val box = view?.let { Rect(Offset(it[0], it[1]), Size(it[2], it[3])) } ?: Rect(0f, 0f, width ?: 300f, height ?: 150f)
        val ratio = box.width / box.height
        whole = box
        val style = styleOf(root)
        // On a web page, the style of an icon wins over the color its file has as a whole.
        val fill = style["fill"]
        val own = style + mapOf("fill" to if (fill == null || fill == "currentColor") NO_COLOR else if (fill == "none") fill else NO_COLOR + fill)
        val start = Inherited(own.filterKeys { it in HANDED_DOWN }, Affine.NONE, opacity(style["opacity"]), null)
        root.children.forEach { visit(it, start, box) }
        if (marks.isEmpty()) return null
        return SvgPicture(
            width ?: height?.let { it * ratio } ?: box.width, height ?: width?.let { it / ratio } ?: box.height, box, marks,
        )
    }

    private fun styleOf(node: Node): Map<String, String> {
        val classes = node.attributes["class"]?.split(' ', '\n', '\t').orEmpty()
        val out = HashMap(node.attributes)
        // In the order of how much they count: names of elements, then classes, then ids.
        for (level in 0..2) for ((selector, values) in rules) {
            val fits = when (selector.firstOrNull()) {
                '.' -> level == 1 && selector.drop(1) in classes
                '#' -> level == 2 && selector.drop(1) == node.attributes["id"]
                else -> level == 0 && (selector == node.name || selector == "*")
            }
            if (fits) out.putAll(values)
        }
        node.attributes["style"]?.let { out.putAll(declarations(it)) }
        return out
    }

    private fun visit(node: Node, around: Inherited, box: Rect) {
        if (++steps > MAX_NODES || node.name in SILENT) return
        val style = styleOf(node)
        if (style["display"] == "none") return
        val values = around.values + style.filterKeys { it in HANDED_DOWN && style[it] != "inherit" }
        val place = around.place * transform(style["transform"])
        val alpha = around.alpha * opacity(style["opacity"])
        val clip = clipOf(style["clip-path"], place)?.let { own -> around.clip?.let { Path().apply { op(own, it, PathOperation.Intersect) } } ?: own } ?: around.clip
        val here = Inherited(values, place, alpha, clip, around.uses)
        val filter = filterOf(style["filter"])
        val mask = maskOf(style["mask"], here)
        if (filter == null && mask == null) return draw(node, here, style, box)
        var drawn = collected { draw(node, here, style, box) }
        if (drawn.isEmpty()) return
        if (filter != null) drawn = listOf(FilteredMark(drawn, filter, whole))
        marks += if (mask != null) MaskedMark(drawn, mask.first, whole, mask.second) else drawn.single()
    }

    /** What [draw] would add to the picture. */
    private inline fun collected(draw: () -> Unit): List<SvgMark> {
        val before = marks
        val inside = ArrayList<SvgMark>()
        marks = inside
        try {
            draw()
        } finally {
            marks = before
        }
        return inside
    }

    /** What is in a mask, and whether it counts by how opaque it is. Null when there is none, or one that can't be drawn: better too much of the picture than none of it. */
    private fun maskOf(value: String?, here: Inherited): Pair<List<SvgMark>, Boolean>? {
        val node = reference(value)?.takeIf { it.name == "mask" } ?: return null
        if (here.uses >= 8 || node.attributes["maskContentUnits"] == "objectBoundingBox" || node.all().any { it.name == "image" || it.name == "foreignObject" }) return null
        val style = styleOf(node)
        val inside = Inherited(mapOf("fill" to "black") + style.filterKeys { it in HANDED_DOWN }, here.place, 1f, null, here.uses + 1)
        return collected { node.children.forEach { visit(it, inside, whole) } } to (style["mask-type"] == "alpha")
    }

    /** Only those that change nothing but colors. */
    private fun filterOf(value: String?): ColorFilter? {
        val step = reference(value)?.takeIf { it.name == "filter" }?.children?.singleOrNull()?.takeIf { it.name == "feColorMatrix" } ?: return null
        if (step.attributes["type"].let { it != null && it != "matrix" }) return null
        val values = step.attributes["values"]?.let(::numbers)?.takeIf { it.size == 20 } ?: return null
        // The last of each row is added, and Android counts it up to 255.
        return ColorFilter.colorMatrix(ColorMatrix(FloatArray(20) { if (it % 5 == 4) values[it] * 255 else values[it] }))
    }

    private fun draw(node: Node, here: Inherited, style: Map<String, String>, box: Rect) {
        val (values, place, alpha, clip) = here
        when (node.name) {
            "g", "a", "switch" -> node.children.forEach { visit(it, here, box) }
            "svg" -> inner(node, here, length(style["x"], box.width), length(style["y"], box.height), style, box)
            "use" -> {
                val target = ids[style["href"].orEmpty().removePrefix("#")] ?: return
                if (here.uses >= 8) return
                val x = length(style["x"], box.width)
                val y = length(style["y"], box.height)
                val inside = Inherited(values, place, alpha, clip, here.uses + 1)
                if (target.name == "symbol" || target.name == "svg") inner(target, inside, x, y, style, box)
                else visit(target, Inherited(values, place * Affine.move(x, y), alpha, clip, here.uses + 1), box)
            }
            "text" -> text(node, here, style, box)
            else -> shapeOf(node, style, box)?.let { shape(it, here) }
        }
    }

    /** A drawing inside of the drawing, with its own coordinates. */
    private fun inner(node: Node, here: Inherited, x: Float, y: Float, size: Map<String, String>, box: Rect) {
        val view = node.attributes["viewBox"]?.let(::numbers)?.takeIf { it.size == 4 && it[2] > 0 && it[3] > 0 }
        val width = length(size["width"] ?: node.attributes["width"], box.width).takeIf { it > 0 } ?: view?.get(2) ?: box.width
        val height = length(size["height"] ?: node.attributes["height"], box.height).takeIf { it > 0 } ?: view?.get(3) ?: box.height
        var place = here.place * Affine.move(x, y)
        if (view != null) {
            val scale = minOf(width / view[2], height / view[3])
            place = place * Affine.move((width - view[2] * scale) / 2, (height - view[3] * scale) / 2) * Affine.scale(scale, scale) * Affine.move(-view[0], -view[1])
        }
        val inside = Inherited(here.values, place, here.alpha, here.clip, here.uses)
        val innerBox = view?.let { Rect(Offset(it[0], it[1]), Size(it[2], it[3])) } ?: Rect(0f, 0f, width, height)
        node.children.forEach { visit(it, inside, innerBox) }
    }

    private fun shape(path: Path, here: Inherited) {
        val values = here.values
        if (values["visibility"].let { it == "hidden" || it == "collapse" }) return
        path.fillType = if (values["fill-rule"] == "evenodd") PathFillType.EvenOdd else PathFillType.NonZero
        val bounds = path.getBounds()
        val fill = ink(values["fill"] ?: NO_COLOR, values, here.alpha * opacity(values["fill-opacity"]), bounds)
        val width = values["stroke-width"]?.let { length(it, 0f) } ?: 1f
        val stroke = values["stroke"]?.takeIf { width > 0 }?.let { ink(it, values, here.alpha * opacity(values["stroke-opacity"]), bounds) }
        if (fill == null && stroke == null) return
        val dashes = values["stroke-dasharray"]?.takeIf { it != "none" }?.let(::numbers)?.takeIf { all -> all.any { it > 0 } && all.none { it < 0 } }
        val line = Stroke(
            width, values["stroke-miterlimit"]?.toFloatOrNull() ?: 4f,
            when (values["stroke-linecap"]) {
                "round" -> StrokeCap.Round
                "square" -> StrokeCap.Square
                else -> StrokeCap.Butt
            },
            when (values["stroke-linejoin"]) {
                "round" -> StrokeJoin.Round
                "bevel" -> StrokeJoin.Bevel
                else -> StrokeJoin.Miter
            },
            dashes?.let { PathEffect.dashPathEffect((if (it.size % 2 == 0) it else it + it).toFloatArray(), length(values["stroke-dashoffset"], 0f)) },
        )
        marks += ShapeMark(path, here.place.toMatrix(), fill, stroke, line, here.clip)
    }

    /** Each piece of the text that has a place of its own is one mark. */
    private fun text(node: Node, here: Inherited, style: Map<String, String>, box: Rect) {
        var at = Offset(length(style["x"], box.width) + length(style["dx"], 0f), length(style["y"], box.height) + length(style["dy"], 0f))
        fun add(text: String, values: Map<String, String>) {
            val words = text.replace(Regex("\\s+"), " ").trim()
            val ink = if (words.isEmpty() || values["visibility"] == "hidden") null else ink(values["fill"] ?: NO_COLOR, values, here.alpha * opacity(values["fill-opacity"]), Rect.Zero)
            if (ink == null) return
            val weight = values["font-weight"]
            val size = values["font-size"]?.let { length(it, 16f) }?.takeIf { it > 0 } ?: 16f
            marks += TextMark(words.take(500), at, here.place.toMatrix(), ink, size, weight == "bold" || (weight?.toIntOrNull() ?: 0) >= 600, values["text-anchor"])
        }
        add(node.text.toString(), here.values)
        node.children.filter { it.name == "tspan" }.forEach { span ->
            val own = styleOf(span)
            at = Offset(
                (own["x"]?.let { length(it, box.width) } ?: at.x) + length(own["dx"], 0f), (own["y"]?.let { length(it, box.height) } ?: at.y) + length(own["dy"], 0f),
            )
            add(span.text.toString(), here.values + own.filterKeys { it in HANDED_DOWN })
        }
    }

    private fun shapeOf(node: Node, style: Map<String, String>, box: Rect): Path? {
        fun x(name: String) = length(style[name], box.width)
        fun y(name: String) = length(style[name], box.height)
        return when (node.name) {
            "path" -> style["d"]?.let(::pathOf)
            "rect" -> {
                val rect = Rect(Offset(x("x"), y("y")), Size(x("width"), y("height")))
                if (rect.width <= 0 || rect.height <= 0) return null
                val rx = (style["rx"]?.let { x("rx") } ?: y("ry")).coerceIn(0f, rect.width / 2)
                val ry = (style["ry"]?.let { y("ry") } ?: x("rx")).coerceIn(0f, rect.height / 2)
                Path().apply { addRoundRect(RoundRect(rect, CornerRadius(rx, ry))) }
            }
            "circle" -> length(style["r"], hypot(box.width, box.height) / sqrt(2f)).takeIf { it > 0 }?.let { r ->
                Path().apply { addOval(Rect(Offset(x("cx"), y("cy")), r)) }
            }
            "ellipse" -> {
                val rx = x("rx")
                val ry = y("ry")
                if (rx <= 0 || ry <= 0) null else Path().apply { addOval(Rect(x("cx") - rx, y("cy") - ry, x("cx") + rx, y("cy") + ry)) }
            }
            "line" -> Path().apply { moveTo(x("x1"), y("y1")); lineTo(x("x2"), y("y2")) }
            "polyline", "polygon" -> {
                val points = style["points"]?.let(::numbers).orEmpty()
                if (points.size < 4) null else Path().apply {
                    moveTo(points[0], points[1])
                    for (i in 2 until points.size - 1 step 2) lineTo(points[i], points[i + 1])
                    if (node.name == "polygon") close()
                }
            }
            else -> null
        }
    }

    private fun clipOf(value: String?, place: Affine): Path? {
        val node = reference(value)?.takeIf { it.name == "clipPath" } ?: return null
        // Rarely shares of the shape instead of its coordinates. Better the whole picture than an empty one.
        if (node.attributes["clipPathUnits"] == "objectBoundingBox") return null
        val clip = Path()
        node.children.take(200).forEach { child ->
            val style = styleOf(child)
            val shape = shapeOf(child, style, Rect(0f, 0f, 100f, 100f)) ?: return@forEach
            shape.transform((place * transform(node.attributes["transform"]) * transform(style["transform"])).toMatrix())
            if (style["clip-rule"] == "evenodd") shape.fillType = PathFillType.EvenOdd
            clip.addPath(shape)
        }
        return clip.takeIf { !it.isEmpty }
    }

    private fun reference(value: String?): Node? = value?.let { LINK.find(it) }?.let { ids[it.groupValues[1]] }

    private fun ink(value: String, values: Map<String, String>, alpha: Float, bounds: Rect): Ink? {
        if (value == "none" || alpha <= 0f) return null
        if (value.startsWith(NO_COLOR)) return Ink.Tinted(cssColor(value.drop(1)) ?: Color.Black, alpha)
        if (value == "currentColor") return Ink.Tinted(cssColor(values["color"]) ?: Color.Black, alpha)
        if (value.startsWith("url(")) {
            reference(value)?.let { node -> return gradient(node, bounds)?.let { Ink.Shaded(it, alpha) } }
            // What to take instead can follow.
            return cssColor(value.substringAfter(')'))?.let { Ink.Plain(it, alpha) }
        }
        val color = cssColor(value) ?: Color.Black
        return if (color.alpha == 0f) null else Ink.Plain(color, alpha)
    }

    private fun gradient(node: Node, bounds: Rect): Brush? {
        val isRadial = node.name == "radialGradient"
        if (!isRadial && node.name != "linearGradient") return null
        // One can be a variation of another.
        val chain = generateSequence(node) { ids[it.attributes["href"].orEmpty().removePrefix("#")] }.take(6).toList()
        fun attribute(name: String) = chain.firstNotNullOfOrNull { it.attributes[name] }
        val stops = chain.map { n -> n.children.filter { it.name == "stop" } }.firstOrNull { it.isNotEmpty() } ?: return null
        var last = 0f
        val colors = stops.map { stop ->
            val style = styleOf(stop)
            val color = cssColor(style["stop-color"]?.let { if (it == "currentColor") style["color"] else it }) ?: Color.Black
            last = (style["offset"]?.let { length(it, 1f) } ?: 0f).coerceIn(last, 1f)
            last to color.copy(alpha = color.alpha * opacity(style["stop-opacity"]))
        }.let { if (it.size == 1) it + it else it }
        val isShare = attribute("gradientUnits") != "userSpaceOnUse"
        if (isShare && (bounds.width <= 0 || bounds.height <= 0)) return SolidColor(colors.last().second)
        fun at(name: String, default: String, whole: Float) = length(attribute(name) ?: default, if (isShare) 1f else whole)
        val spread = when (attribute("spreadMethod")) {
            "reflect" -> TileMode.Mirror
            "repeat" -> TileMode.Repeated
            else -> TileMode.Clamp
        }
        val shader = if (isRadial) RadialGradientShader(
            Offset(at("cx", "50%", bounds.width), at("cy", "50%", bounds.height)), at("r", "50%", bounds.width).coerceAtLeast(1e-4f),
            colors.map { it.second }, colors.map { it.first }, spread,
        ) else LinearGradientShader(
            Offset(at("x1", "0%", bounds.width), at("y1", "0%", bounds.height)), Offset(at("x2", "100%", bounds.width), at("y2", "0%", bounds.height)),
            colors.map { it.second }, colors.map { it.first }, spread,
        )
        val own = transform(attribute("gradientTransform"))
        val place = if (isShare) Affine.move(bounds.left, bounds.top) * Affine.scale(bounds.width, bounds.height) * own else own
        shader.setLocalMatrix(place.toAndroid())
        return object : ShaderBrush() {
            override fun createShader(size: Size) = shader
        }
    }
}

private val LINK = Regex("url\\(\\s*['\"]?#([^'\")]+)['\"]?\\s*\\)")
private val COMMENT = Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL)
/** What comes before a rule starts where the last one ended: without that, a long text without rules takes forever. */
private val RULE = Regex("(?<![^{}])([^{}]+)\\{([^{}]*)\\}")
private val NUMBER = Regex("[-+]?(?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][-+]?\\d+)?")
private val LENGTH = Regex("^\\s*([-+]?(?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][-+]?\\d+)?)\\s*(px|pt|pc|mm|cm|in|em|rem|%)?\\s*$")
private val TRANSFORM = Regex("(matrix|translate|scale|rotate|skewX|skewY)\\s*\\(([^)]*)\\)")

private fun numbers(text: String): List<Float> = NUMBER.findAll(text).mapNotNull { m -> m.value.toFloatOrNull()?.takeIf { it.isFinite() } }.toList()

private fun length(text: String?, whole: Float): Float {
    val (number, unit) = LENGTH.find(text ?: return 0f)?.destructured ?: return 0f
    val n = number.toFloatOrNull()?.takeIf { it.isFinite() } ?: return 0f
    return when (unit) {
        "pt" -> n * 4 / 3
        "pc", "em", "rem" -> n * 16
        "mm" -> n * 96 / 25.4f
        "cm" -> n * 96 / 2.54f
        "in" -> n * 96
        "%" -> n / 100 * whole
        else -> n
    }
}

private fun opacity(text: String?): Float = (if (text == null) 1f else if (text.endsWith('%')) length(text, 1f) else text.trim().toFloatOrNull() ?: 1f).coerceIn(0f, 1f)

private fun declarations(text: String): Map<String, String> = text.split(';').mapNotNull { part ->
    val at = part.indexOf(':')
    if (at < 1) null else part.substring(0, at).trim() to part.substring(at + 1).replace("!important", "").trim()
}.toMap()

/** Rules for an element, a class or an id. Those that depend on what is around it are rare in drawings, and left out. */
private fun cssRules(text: String): List<Pair<String, Map<String, String>>> = RULE.findAll(text.replace(COMMENT, "")).take(2000).flatMap { m ->
    val values = declarations(m.groupValues[2])
    m.groupValues[1].split(',').map { it.trim() }.filter { it.isNotEmpty() && it.none { c -> c in " >+~:[@" } }.map { it to values }
}.toList()

private fun transform(text: String?): Affine {
    if (text.isNullOrBlank()) return Affine.NONE
    return TRANSFORM.findAll(text).fold(Affine.NONE) { all, m ->
        val n = numbers(m.groupValues[2])
        fun at(i: Int, default: Float = 0f) = n.getOrElse(i) { default }
        fun radians(i: Int) = Math.toRadians(at(i).toDouble()).toFloat()
        all * when (m.groupValues[1]) {
            "matrix" -> if (n.size == 6) Affine(n[0], n[1], n[2], n[3], n[4], n[5]) else Affine.NONE
            "translate" -> Affine.move(at(0), at(1))
            "scale" -> Affine.scale(at(0, 1f), at(1, at(0, 1f)))
            "rotate" -> radians(0).let { r ->
                Affine.move(at(1), at(2)) * Affine(cos(r), sin(r), -sin(r), cos(r), 0f, 0f) * Affine.move(-at(1), -at(2))
            }
            "skewX" -> Affine(1f, 0f, tan(radians(0)), 1f, 0f, 0f)
            else -> Affine(1f, tan(radians(0)), 0f, 1f, 0f, 0f)
        }
    }
}

/** The path of a `d` attribute. As in a browser, what comes before a mistake is drawn. */
private fun pathOf(d: String): Path? {
    val text = withSpacedArcs(d)
    fun parse(part: String) = runCatching { PathParser().parsePathString(part).toPath() }.getOrNull()?.takeIf { !it.isEmpty }
    parse(text)?.let { return it }
    val commands = Regex("[MmLlHhVvCcSsQqTtAaZz][^MmLlHhVvCcSsQqTtAaZz]*").findAll(text).map { it.value }.toList()
    var good = 0
    var bad = commands.size
    while (bad - good > 1) ((good + bad) / 2).let { if (parse(commands.take(it).joinToString("")) != null) good = it else bad = it }
    return if (good == 0) null else parse(commands.take(good).joinToString(""))
}

/** The two flags of an arc may stick to each other and to the next number: "a1 1 0 01.5.5". Here they get their spaces back. */
private fun withSpacedArcs(d: String): String {
    if ('a' !in d && 'A' !in d) return d
    val out = StringBuilder(d.length + 32)
    var i = 0
    /** Which of the seven numbers of an arc comes next, or -1 outside of arcs. */
    var part = -1
    while (i < d.length) {
        val c = d[i]
        when {
            c.isLetter() -> {
                part = if (c == 'a' || c == 'A') 0 else -1
                out.append(c)
                i++
            }
            part < 0 || c.isWhitespace() || c == ',' -> { out.append(c); i++ }
            part % 7 == 3 || part % 7 == 4 -> { out.append(' ').append(c).append(' '); i++; part++ }
            else -> {
                val number = NUMBER.matchAt(d, i) ?: return out.toString()
                out.append(' ').append(number.value)
                i = number.range.last + 1
                part++
            }
        }
    }
    return out.toString()
}
