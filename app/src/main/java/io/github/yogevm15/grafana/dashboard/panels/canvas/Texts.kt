package io.github.yogevm15.grafana.dashboard.panels.canvas

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import io.github.yogevm15.grafana.dashboard.panels.stat.countBetween
import kotlin.math.ceil
import kotlin.math.floor

/** The text of an element, laid out in pixels of the screen, and where it goes within the element's box. */
internal class Written(val layout: TextLayoutResult, val at: Offset)

/** The part of a shape's box that text fits into. */
private fun roomFor(type: String): Float = when (type) {
    "ellipse", "cloud" -> 0.84f
    "parallelogram" -> 0.8f
    else -> 1f
}

/**
 * Lays out the text of an element for [scale] pixels per px of the web page. A canvas made for a large screen has tiny text on a phone, so it's made
 * larger than planned where its box has the room and none of the [others] is in the way, up to what can be read.
 */
internal fun TextMeasurer.write(
    spot: Spot, look: Look, text: String, scale: Float, style: TextStyle, density: Density, others: List<Rect>,
): Written? {
    if (text.isBlank()) return null
    val hasEdge = look.fill.alpha > 0.1f || spot.node.borderWidth > 0
    val share = roomFor(spot.node.type)
    val side = if (look.align == "center" || !hasEdge) 0f else 4 * scale
    val box = Size(spot.size.width * scale, spot.size.height * scale)
    val width = (box.width * share - side * 2).coerceAtLeast(1f)
    val planned = look.textSize * scale
    val align = when (look.align) {
        "left" -> TextAlign.Left
        "right" -> TextAlign.Right
        else -> TextAlign.Center
    }
    fun layout(size: Float, most: Float) = measure(
        text.take(MOST_TEXT), style.copy(fontSize = with(density) { size.coerceAtLeast(1f).toSp() }, textAlign = align),
        constraints = Constraints(maxWidth = ceil(most).toInt().coerceIn(1, 20_000)),
    )
    fun TextLayoutResult.longestWord() = multiParagraph.intrinsics.minIntrinsicWidth
    fun placed(shown: TextLayoutResult): Written {
        val x = when (look.align) {
            "left" -> side + box.width * (1 - share) / 2
            "right" -> box.width * (1 + share) / 2 - side - shown.size.width
            else -> (box.width - shown.size.width) / 2
        }
        val edge = spot.node.borderWidth * scale
        val y = when (look.valign) {
            "top" -> edge
            "bottom" -> box.height - shown.size.height - edge
            else -> (box.height - shown.size.height) / 2
        }
        return Written(shown, Offset(floor(x), floor(y)))
    }

    val normal = layout(planned, width)
    val fits = normal.size.height <= box.height * 1.12f && normal.longestWord() <= width + 1
    if (!fits) {
        // A bit smaller than planned is still better than out of the box.
        for (step in 1..3) layout(planned * (1 - step * 0.08f), width).let { if (it.size.height <= box.height * 1.12f && it.longestWord() <= width + 1) return placed(it) }
        return placed(if (normal.longestWord() <= width + 1) normal else layout(planned, normal.longestWord() + 1))
    }
    var size = minOf(planned * MOST_ENLARGED, with(density) { READABLE.sp.toPx() })
    while (size > planned) {
        val large = layout(size, width)
        val hasRoom = large.size.height <= box.height && large.longestWord() <= width * 0.94f && large.lineCount <= normal.lineCount
        if (hasRoom) placed(large).let { if (!isInWay(spot, it, scale, others)) return it }
        size *= 0.92f
    }
    return placed(normal)
}

/** Whether a text would grow over something else. A label often stands in the free part of a large box with other elements in it. */
private fun isInWay(spot: Spot, written: Written, scale: Float, others: List<Rect>): Boolean {
    val across = written.layout.size.width / scale
    val down = written.layout.size.height / scale
    val middle = spot.place(
        written.at.x / scale + across / 2 - spot.size.width / 2, written.at.y / scale + down / 2 - spot.size.height / 2,
    )
    val isUpright = spot.rotation % 180 != 0f
    val room = Rect(
        middle - Offset(if (isUpright) down else across, if (isUpright) across else down) / 2f, Size(if (isUpright) down else across, if (isUpright) across else down),
    )
    return others.any { it != spot.bounds && it.overlaps(room) && !(it.contains(room.topLeft) && it.contains(room.bottomRight)) }
}

/** So that texts that were alike still look alike when only some of them have room. */
private const val MOST_ENLARGED = 1.45f
private const val READABLE = 9.5f
private const val MOST_TEXT = 2000

/** A value on its way from one to another. */
internal fun between(from: Look, to: Look, progress: Float): String {
    val a = from.value ?: return to.text
    val b = to.value ?: return to.text
    // From 999 KB to 1.1 MB would go backwards.
    if (progress >= 1f || a.prefix != b.prefix || a.suffix != b.suffix || a.numeric.isNaN()) return b.full
    return b.prefix + countBetween(a.text, b.text, progress) + b.suffix
}
