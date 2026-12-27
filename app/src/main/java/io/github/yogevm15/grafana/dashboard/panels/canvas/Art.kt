package io.github.yogevm15.grafana.dashboard.panels.canvas

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp

// The shapes and machines of a canvas. The machines are drawn on a square of 100 by 100, or as high as they need.

/** The outline of an element that isn't a rectangle. */
internal fun shapePath(type: String, box: Rect): Path? {
    fun x(part: Float) = box.left + box.width * part
    fun y(part: Float) = box.top + box.height * part
    return when (type) {
        "ellipse" -> Path().apply { addOval(box) }
        "triangle" -> Path().apply { moveTo(x(0.5f), box.top); lineTo(box.right, box.bottom); lineTo(box.left, box.bottom); close() }
        "parallelogram" -> Path().apply {
            moveTo(x(0.2f), box.top); lineTo(box.right, box.top); lineTo(x(0.8f), box.bottom); lineTo(box.left, box.bottom); close()
        }
        // Three puffs on a flat base.
        "cloud" -> Path().apply {
            addRoundRect(RoundRect(Rect(x(0f), y(0.48f), x(1f), y(1f)), CornerRadius(box.width * 0.22f, box.height * 0.26f)))
            fun puff(left: Float, top: Float, right: Float, bottom: Float) {
                op(this, Path().apply { addOval(Rect(x(left), y(top), x(right), y(bottom))) }, PathOperation.Union)
            }
            puff(0.1f, 0.22f, 0.48f, 0.9f)
            puff(0.3f, 0f, 0.72f, 0.85f)
            puff(0.6f, 0.2f, 0.92f, 0.85f)
        }
        else -> null
    }
}

/** Draws [content] on a sheet of 100 by [height], as large as fits into the middle of [box]. */
private inline fun DrawScope.onSheet(box: Rect, height: Float = 100f, content: DrawScope.() -> Unit) {
    val scale = minOf(box.width / 100, box.height / height)
    withTransform({
        translate(box.left + (box.width - 100 * scale) / 2, box.top + (box.height - height * scale) / 2)
        scale(scale, scale, Offset.Zero)
    }) { content() }
}

private val Line = Stroke(4.5f, cap = StrokeCap.Round, join = StrokeJoin.Round)

/** A server: its body in the color of its state, and a lamp that can blink. */
internal fun DrawScope.drawServer(kind: String, box: Rect, ink: Color, status: Color, bulb: Color, isLit: Boolean) = onSheet(box) {
    val detail = ink.copy(alpha = ink.alpha * 0.55f)
    val lamp = if (isLit) bulb else bulb.copy(alpha = bulb.alpha * 0.15f)
    fun body(rect: Rect, corner: Float) {
        drawRoundRect(status, rect.topLeft, rect.size, CornerRadius(corner))
        drawRoundRect(ink, rect.topLeft, rect.size, CornerRadius(corner), style = Line)
    }
    fun lamp(x: Float, y: Float, radius: Float) {
        drawCircle(lamp, radius, Offset(x, y))
        drawCircle(ink, radius, Offset(x, y), style = Stroke(2f))
    }
    when (kind) {
        "Stack" -> repeat(3) { i ->
            val top = 12f + i * 27
            body(Rect(9f, top, 91f, top + 21), 6f)
            drawLine(detail, Offset(21f, top + 10.5f), Offset(52f, top + 10.5f), 4f, StrokeCap.Round)
            lamp(78f, top + 10.5f, 4.5f)
        }
        "Database" -> {
            val side = Path().apply {
                moveTo(17f, 22f)
                lineTo(17f, 78f)
                cubicTo(17f, 95f, 83f, 95f, 83f, 78f)
                lineTo(83f, 22f)
                cubicTo(83f, 39f, 17f, 39f, 17f, 22f)
                close()
            }
            drawPath(side, status)
            drawPath(side, ink, style = Line)
            drawOval(status, Offset(17f, 9f), Size(66f, 26f))
            drawOval(ink, Offset(17f, 9f), Size(66f, 26f), style = Line)
            for (y in listOf(41f, 60f)) drawPath(Path().apply { moveTo(17f, y); cubicTo(17f, y + 17, 83f, y + 17, 83f, y) }, detail, style = Stroke(3.5f))
            lamp(68f, 76f, 4.5f)
        }
        "Terminal" -> {
            body(Rect(8f, 13f, 92f, 73f), 8f)
            drawPath(Path().apply { moveTo(23f, 30f); lineTo(35f, 41f); lineTo(23f, 52f) }, ink, style = Line)
            drawLine(ink, Offset(43f, 53f), Offset(59f, 53f), 4.5f, StrokeCap.Round)
            drawLine(ink, Offset(50f, 74f), Offset(50f, 88f), 6f)
            drawLine(ink, Offset(31f, 89f), Offset(69f, 89f), 5f, StrokeCap.Round)
            lamp(80f, 61f, 4f)
        }
        else -> {
            body(Rect(25f, 7f, 75f, 93f), 8f)
            for (y in listOf(22f, 34f)) drawLine(ink, Offset(37f, y), Offset(63f, y), 4.5f, StrokeCap.Round)
            for (row in 0..1) for (column in 0..3) drawCircle(detail, 1.8f, Offset(39f + column * 7.3f, 48f + row * 7))
            lamp(50f, 76f, 6f)
        }
    }
}

private const val TURBINE = 155f
private val Shell = Color(0xFFF3F5F8)

private val Blade = Path().apply {
    moveTo(-1.6f, 0f)
    cubicTo(-5.5f, -10f, -3.6f, -26f, 0.4f, -45f)
    cubicTo(2.2f, -28f, 3.2f, -12f, 1.8f, 0f)
    close()
}

private val Tower = Path().apply { moveTo(48f, 50f); lineTo(52f, 50f); lineTo(55f, 150f); lineTo(45f, 150f); close() }

/** A wind turbine whose rotor has turned by [turn] (1 is once around). [ink] is for the edge, as thick as [hairline] at least, so white is seen on white. */
internal fun DrawScope.drawTurbine(box: Rect, ink: Color, hairline: Float, turn: Float) = onSheet(box, TURBINE) {
    val edge = ink.copy(alpha = 0.55f)
    val thin = Stroke(maxOf(0.9f, hairline * 0.7f / minOf(box.width / 100, box.height / TURBINE)), join = StrokeJoin.Round)
    drawPath(Tower, lerp(Shell, Color(0xFF8D98A8), 0.18f))
    drawPath(Tower, edge, style = thin)
    drawRoundRect(lerp(Shell, Color(0xFF8D98A8), 0.35f), Offset(39f, 149f), Size(22f, 5f), CornerRadius(2.5f))
    translate(50f, 48f) {
        repeat(3) { i ->
            rotate(turn * 360 + i * 120, Offset.Zero) {
                drawPath(Blade, Shell)
                drawPath(Blade, edge, style = thin)
            }
        }
        drawCircle(Shell, 4.6f, Offset.Zero)
        drawCircle(edge, 4.6f, Offset.Zero, style = thin)
        drawCircle(Color(0xFF8D98A8), 1.6f, Offset.Zero)
    }
}

private val RotorsAt = listOf(Offset(21f, 21f), Offset(79f, 21f), Offset(21f, 79f), Offset(79f, 79f))

/** A drone from above, its nose up, turned by [yaw]. [turns] are those of its rotors so far. */
internal fun DrawScope.drawDroneTop(box: Rect, ink: Color, accent: Color, yaw: Float, turns: (Int) -> Float) = onSheet(box) {
    rotate(yaw, Offset(50f, 50f)) {
        for (at in RotorsAt) drawLine(ink, Offset(50f, 50f), at, 5f, StrokeCap.Round)
        RotorsAt.forEachIndexed { i, at ->
            drawCircle(ink.copy(alpha = 0.12f), 18f, at)
            drawCircle(ink.copy(alpha = 0.4f), 18f, at, style = Stroke(1.2f))
            // Neighbours turn against each other.
            rotate((if (i == 0 || i == 3) 1 else -1) * turns(i) * 360 + 30 * i, at) {
                drawOval(ink, Offset(at.x - 17, at.y - 2), Size(34f, 4f))
            }
            drawCircle(accent, 3f, at)
        }
        drawRoundRect(ink, Offset(38f, 31f), Size(24f, 38f), CornerRadius(11f))
        drawRoundRect(accent, Offset(44f, 35f), Size(12f, 5f), CornerRadius(2.5f))
    }
}

/** A drone from the [isFront] or the side, leaning by [angle]. */
internal fun DrawScope.drawDroneLevel(box: Rect, ink: Color, accent: Color, angle: Float, isFront: Boolean) = onSheet(box, 60f) {
    rotate(angle, Offset(50f, 28f)) {
        drawLine(ink, Offset(14f, 23f), Offset(86f, 23f), 4f, StrokeCap.Round)
        for (x in listOf(14f, 86f)) {
            drawLine(ink, Offset(x, 14f), Offset(x, 27f), 5f, StrokeCap.Round)
            drawOval(ink.copy(alpha = 0.3f), Offset(x - 14, 10f), Size(28f, 5f))
            drawLine(ink, Offset(x - 11, 12.5f), Offset(x + 11, 12.5f), 1.8f, StrokeCap.Round)
        }
        if (isFront) {
            drawRoundRect(ink, Offset(34f, 17f), Size(32f, 18f), CornerRadius(9f))
            drawCircle(accent, 5f, Offset(50f, 27f))
        } else {
            // The nose points to the right.
            drawPath(
                Path().apply { moveTo(26f, 21f); lineTo(58f, 16f); cubicTo(74f, 16f, 78f, 24f, 74f, 32f); lineTo(34f, 34f); close() }, ink,
            )
            drawCircle(accent, 4f, Offset(67f, 26f))
        }
        for ((x, foot) in listOf(38f to 31f, 62f to 69f)) {
            drawLine(ink, Offset(x, 34f), Offset(foot, 49f), 3f, StrokeCap.Round)
            drawLine(ink, Offset(foot - 6, 50f), Offset(foot + 6, 50f), 3f, StrokeCap.Round)
        }
    }
}

