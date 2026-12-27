package io.github.yogevm15.grafana.dashboard.panels.canvas

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import io.github.yogevm15.grafana.dashboard.chart.drawSvg
import io.github.yogevm15.grafana.dashboard.panels.content.AnyPicture
import kotlin.math.ceil
import kotlin.math.roundToInt

/** All that is prepared for drawing a scene at one scale: [scale] is how many pixels a px of the web page gets. */
internal class Prepared(val scene: Scene, val scale: Float, density: Float, val texts: List<Written?>) {
    private val spots = scene.plan.spots
    /** Lines thinner than this in px of the web page couldn't be seen. */
    val hairline = density / scale
    val shapes: List<Path?> = spots.map { shapePath(it.node.type, Rect(Offset.Zero, it.size)) }
    val outlines: List<Path?> = spots.mapIndexed { i, spot -> shapes[i] ?: Path().apply { addRoundRect(RoundRect(Rect(Offset.Zero, spot.size), corner(spot))) } }
    val borders: List<Float> = spots.map { if (it.node.borderWidth > 0) maxOf(it.node.borderWidth, hairline) else 0f }
    val lines: List<Line> = scene.wires.mapIndexed { i, look -> Line(scene.plan.wires[i], look, density) }

    fun corner(spot: Spot): CornerRadius = CornerRadius(spot.node.radius.coerceAtMost(minOf(spot.size.width, spot.size.height) / 2))

    inner class Line(val wire: Wire, look: WireLook, density: Float) {
        private val width = maxOf(look.width, hairline * 1.2f)
        /** Arrows grow with the line, but not without end, and are always seen. */
        private val arrow = maxOf(6 + 5 * look.width, 7 * density / scale).coerceAtMost(maxOf(10 * width, 7 * density / scale))
        private val gap = maxOf(1f, 3 * hairline / 8)
        val dash: Float = if (wire.dash == "dotted") 3 * gap else 8 * gap
        val path = linePath(wire.points, look.radius, if (look.direction.atStart) arrow * 0.7f else 0f, if (look.direction.atEnd) arrow * 0.7f else 0f)
        val arrows: List<Path> = listOfNotNull(
            if (look.direction.atStart) arrowPath(wire.points.first(), wire.points[1], arrow) else null,
            if (look.direction.atEnd) arrowPath(wire.points.last(), wire.points[wire.points.lastIndex - 1], arrow) else null,
        )
        private val isDashed = wire.dash == "dashed" || wire.dash == "dotted"
        private val isBack = look.direction == Direction.REVERSE

        /** [shift] is how far dashes have moved, in px. */
        fun stroke(shift: Float) = Stroke(
            width, join = StrokeJoin.Round, cap = StrokeCap.Butt,
            pathEffect = if (!isDashed) null else PathEffect.dashPathEffect(floatArrayOf(dash, dash), (if (isBack) shift else -shift).mod(2 * dash)),
        )

        val still = stroke(0f)
    }
}

/** The pictures that are there by now. */
internal typealias Pictures = (String?) -> AnyPicture?

/** What only is known while drawing. */
internal class Moment(
    /** From the values before to those of now, 0 to 1. */
    val progress: Float,
    /** In seconds, for what moves all the time. */
    val time: Float,
    /** How often something has turned so far. */
    val turns: (spot: Int, part: Int) -> Float,
    val before: (spot: Int) -> Look?,
    val wireBefore: (wire: Int) -> WireLook?,
    /** The text while its number changes. */
    val counting: (spot: Int) -> Written?,
)

internal class ButtonColors(val fill: Color, val text: Color)

/** Draws the canvas in px of the web page. The caller has moved and scaled everything to where it's seen. */
internal fun DrawScope.drawScene(now: Prepared, moment: Moment, pictures: Pictures, button: (String?) -> ButtonColors, accent: Color) {
    now.scene.plan.spots.forEachIndexed { i, spot ->
        withTransform({
            translate(spot.corner.x, spot.corner.y)
            if (spot.rotation != 0f) rotate(spot.rotation, Offset(spot.size.width / 2, spot.size.height / 2))
        }) { drawSpot(now, i, spot, moment, pictures, button, accent) }
    }
    now.lines.forEachIndexed { i, line ->
        val look = now.scene.wires[i]
        val color = moment.wireBefore(i)?.let { lerp(it.color, look.color, moment.progress) } ?: look.color
        drawPath(line.path, color, style = if (line.wire.isMoving) line.stroke(moment.time * 20) else line.still)
        line.arrows.forEach { drawPath(it, color) }
    }
}

private fun DrawScope.drawSpot(
    now: Prepared, i: Int, spot: Spot, moment: Moment, pictures: Pictures, button: (String?) -> ButtonColors, accent: Color,
) {
    val node = spot.node
    val look = now.scene.looks[i]
    val before = moment.before(i)
    fun color(of: (Look) -> Color): Color {
        val to = of(look)
        val from = before?.let(of) ?: return to
        return if (from.isSpecified && to.isSpecified && moment.progress < 1f) lerp(from, to, moment.progress) else to
    }
    val box = Rect(Offset.Zero, spot.size)
    val outline = now.outlines[i]!!
    val style = if (node.type == "button") button(node.config.optJSONObject("style")?.optString("variant")) else null
    val fill = style?.fill ?: color { it.fill }
    if (style != null) drawRoundRect(fill, size = spot.size, cornerRadius = CornerRadius(minOf(spot.size.width, spot.size.height) * 0.3f))
    else if (fill.alpha > 0f) drawPath(outline, fill)
    val border = now.borders[i]
    pictures(look.image)?.let { picture ->
        // Pictures are inside of the border.
        clipPath(outline) { drawPicture(picture, if (node.type in SHAPES) "cover" else look.imageSize, box.deflate(border.coerceAtMost(box.minDimension / 2))) }
    }
    when (node.type) {
        "icon" -> pictures(look.icon)?.let { picture ->
            val tint = color { it.iconColor }
            val inside = box.deflate(border.coerceAtMost(box.minDimension / 2 - 1).coerceAtLeast(0f))
            translate(inside.left, inside.top) {
                if (picture is AnyPicture.Shapes) drawSvg(picture.drawing, inside.size, tint)
                else drawPicture(picture, "contain", Rect(Offset.Zero, inside.size), isCentered = true)
            }
        }
        "server" -> {
            val rate = look.speeds.firstOrNull() ?: 0f
            drawServer(node.config.optString("type"), box, look.ink, color { it.status }, color { it.bulb }, rate <= 0f || (moment.time * rate) % 1f < 0.5f)
        }
        "windTurbine" -> drawTurbine(box, look.ink, now.hairline, moment.turns(i, 0))
        "droneTop" -> drawDroneTop(box, look.ink, accent, between(before?.angle, look.angle, moment.progress)) { moment.turns(i, it) }
        "droneFront", "droneSide" -> drawDroneLevel(box, look.ink, accent, between(before?.angle, look.angle, moment.progress), node.type == "droneFront")
    }
    if (border > 0f) {
        val edge = color { it.borderColor }
        // Drawn twice as wide, and only its inner half is seen, so that nothing reaches out of the box.
        if (edge.alpha > 0f) clipPath(outline) { drawPath(outline, edge, style = Stroke(border * 2)) }
    }
    val written = (if (moment.progress < 1f) moment.counting(i) else null) ?: now.texts[i] ?: return
    val ink = style?.text ?: color { it.textColor }
    withTransform({ scale(1 / now.scale, 1 / now.scale, Offset.Zero) }) { drawText(written.layout, ink, written.at) }
}

private fun between(from: Float?, to: Float, progress: Float): Float = if (from == null) to else from + (to - from) * progress

private const val MOST_TILES = 400

/** Fills [box] with a picture the way a web page does: from the upper left corner, unless it [isCentered]. */
internal fun DrawScope.drawPicture(picture: AnyPicture, size: String, box: Rect, isCentered: Boolean = false) {
    if (box.width <= 0 || box.height <= 0 || picture.width <= 0 || picture.height <= 0) return
    val across = box.width / picture.width
    val down = box.height / picture.height
    fun draw(at: Offset, width: Float, height: Float) = translate(at.x, at.y) {
        when (picture) {
            is AnyPicture.Pixels -> drawImage(
                picture.image, IntOffset.Zero, IntSize(picture.image.width, picture.image.height), IntOffset.Zero,
                IntSize(width.roundToInt().coerceAtLeast(1), height.roundToInt().coerceAtLeast(1)), filterQuality = FilterQuality.Medium,
            )
            is AnyPicture.Shapes -> withTransform({ scale(width / picture.width, height / picture.height, Offset.Zero) }) {
                drawSvg(picture.drawing, Size(picture.width, picture.height))
            }
        }
    }
    clipRect(box.left, box.top, box.right, box.bottom) {
        when (size) {
            "original" -> draw(box.topLeft, picture.width, picture.height)
            "fill" -> draw(box.topLeft, box.width, box.height)
            "tile" -> {
                val columns = ceil(box.width / picture.width).toInt()
                val rows = ceil(box.height / picture.height).toInt()
                if (columns.toLong() * rows > MOST_TILES) draw(box.topLeft, box.width, box.height)
                else for (row in 0 until rows) for (column in 0 until columns) {
                    draw(box.topLeft + Offset(column * picture.width, row * picture.height), picture.width, picture.height)
                }
            }
            else -> {
                val scale = if (size == "cover") maxOf(across, down) else minOf(across, down)
                val width = picture.width * scale
                val height = picture.height * scale
                draw(if (isCentered) box.topLeft + Offset((box.width - width) / 2, (box.height - height) / 2) else box.topLeft, width, height)
            }
        }
    }
}
