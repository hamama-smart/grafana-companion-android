package io.github.yogevm15.grafana.dashboard.panels.stat

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccessTime
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.HeartBroken
import androidx.compose.material.icons.rounded.HelpOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.RemoveCircle
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.ThumbDown
import androidx.compose.material.icons.rounded.ThumbUp
import androidx.compose.material.icons.rounded.TrendingDown
import androidx.compose.material.icons.rounded.TrendingUp
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.dashboard.field.ReducedValue
import io.github.yogevm15.grafana.dashboard.model.asDouble
import kotlin.math.ceil
import org.json.JSONObject

private const val UNIT_SIZE = 0.56f
private const val ICON_SPACE = 1.2f

/** How big numbers are written: tight, with digits of the same width so they don't jump while they count. */
@Composable
internal fun numberStyle(weight: FontWeight = FontWeight.Medium): TextStyle = MaterialTheme.typography.displaySmall.copy(
    fontWeight = weight, fontFeatureSettings = "tnum", letterSpacing = (-0.02).em, lineHeight = TextUnit.Unspecified,
    textDirection = TextDirection.ContentOrLtr,
)

/** How names and small values are written. */
@Composable
internal fun labelStyle(): TextStyle = MaterialTheme.typography.labelLarge.copy(
    fontFeatureSettings = "tnum", lineHeight = 1.25.em, textDirection = TextDirection.ContentOrLtr,
    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
)

private val JOINTS = Regex("[-_./:]")
private val SPACES = Regex("\\s+")
private val BREAKS = Regex("\\s+|(?<=[-_./:])")

/** Lets a name such as "backend-ops-01" go to the next line where its parts meet, instead of anywhere. */
internal fun String.breakable(): String = replace(JOINTS) { it.value + "\u200B" }

/** `options.text`: sizes someone chose. They still shrink when they don't fit. */
internal class TextSizes(val title: Dp? = null, val value: Dp? = null, val percent: Dp? = null) {
    companion object {
        fun of(options: JSONObject): TextSizes = options.obj("text").let { text ->
            fun size(key: String) = text?.opt(key).asDouble()?.toFloat()?.takeIf { it >= 1f }?.dp
            TextSizes(size("titleSize"), size("valueSize"), size("percentSize"))
        }
    }
}

/**
 * A name or a small value. More [lines] only break between words. One line gets a little smaller to fit, and if that isn't enough
 * its middle is left out, for names often differ at the end.
 */
internal fun TextMeasurer.label(
    density: Density, text: String, size: Float, room: Float, style: TextStyle, lines: Int = 1, align: TextAlign = TextAlign.Start,
): TextLayoutResult {
    fun shown(size: Float) = style.copy(fontSize = with(density) { size.toSp() }, textAlign = align)
    fun width(part: String) = measure(part, shown(size), maxLines = 1, softWrap = false).size.width
    val limits = Constraints(maxWidth = room.coerceIn(1f, 30_000f).toInt())
    val whole = width(text)
    if (whole > room && lines > 1 && width(text.split(BREAKS).maxBy { it.length }) <= room) {
        return measure(text.breakable(), shown(size), TextOverflow.Ellipsis, maxLines = lines, constraints = limits)
    }
    val factor = (room * 0.99f / whole.coerceAtLeast(1)).coerceAtMost(1f)
    // With only a few letters left, the start says more than both ends.
    val cut = if (room < size * 6) TextOverflow.Ellipsis else TextOverflow.MiddleEllipsis
    return measure(text, shown(if (factor >= 0.82f) size * factor else size), cut, softWrap = false, maxLines = 1, constraints = limits)
}

/** Writes a value with its unit smaller than the number, in one block that is measured and drawn at any size. */
internal class ValueWriter(private val measurer: TextMeasurer, private val style: TextStyle, private val density: Density) {
    /** The widths of the number and of its unit, for a font size of 1. */
    private val widths = HashMap<String, Pair<Float, Float>>()
    private val legible = with(density) { 10.5.dp.toPx() * fontScale.coerceAtMost(1.4f) }

    /** Smaller than the number, but not too small to read. */
    private fun unitSize(size: Float) = maxOf(size * UNIT_SIZE, minOf(size * 0.85f, legible))

    fun layout(value: ReducedValue, size: Float, text: String = value.text, maxLines: Int = 1, maxWidth: Float = Float.MAX_VALUE): TextLayoutResult {
        val small = with(density) { SpanStyle(fontSize = unitSize(size).toSp(), letterSpacing = 0.em) }
        val content = buildAnnotatedString {
            if (value.value.prefix.isNotBlank()) withStyle(small) { append(value.value.prefix) }
            append(text)
            if (value.value.suffix.isNotBlank()) withStyle(small) { append(value.value.suffix) }
        }
        // Without a limit nothing is ever cut: whoever asked made sure that it fits.
        val isLimited = maxWidth < Float.MAX_VALUE
        return measurer.measure(
            content,
            style.copy(fontSize = with(density) { size.toSp() }),
            if (isLimited) TextOverflow.Ellipsis else TextOverflow.Visible,
            softWrap = isLimited,
            maxLines = maxLines,
            constraints = if (isLimited) Constraints(maxWidth = ceil(maxWidth).toInt().coerceAtLeast(1)) else Constraints(),
        )
    }

    /** The width of the value in one line at a font size of [size]. */
    fun width(value: ReducedValue, size: Float): Float {
        val (number, unit) = widths.getOrPut(value.value.prefix + "\u0000" + value.text + "\u0000" + value.value.suffix) {
            fun of(text: String, spacing: TextUnit): Float {
                val large = style.copy(fontSize = with(density) { 100f.toSp() }, letterSpacing = spacing)
                return if (text.isEmpty()) 0f else measurer.measure(text, large, maxLines = 1, softWrap = false).size.width / 100f
            }
            of(value.text, style.letterSpacing) to of((value.value.prefix + value.value.suffix).takeIf { it.isNotBlank() }.orEmpty(), 0.em)
        }
        return (number + if (value.value.icon == null) 0f else ICON_SPACE) * size + unit * unitSize(size)
    }

    /** The biggest font size at which the value fits into a line of [width] and [height]. */
    fun fit(value: ReducedValue, width: Float, height: Float): Float {
        var size = height / LINE
        // The unit doesn't grow evenly with the number, so this takes a few steps.
        repeat(6) { this.width(value, size).let { if (it > width) size *= width * 0.995f / it } }
        return size.coerceAtLeast(1f)
    }

    /** The biggest font size at which no word of the value has to be broken in lines of [width]. */
    fun fitWords(value: ReducedValue, width: Float): Float {
        val word = value.text.split(SPACES).maxBy { it.length }
        return width / (measurer.measure(word, style.copy(fontSize = with(density) { 100f.toSp() }), maxLines = 1).size.width / 100f).coerceAtLeast(0.1f)
    }

    companion object {
        /** The height of a line for a font size of 1. */
        const val LINE = 1.18f
    }
}

/** The number of [value] as it is while it counts to [still]. Each text is only measured once. */
internal class CountingNumber(private val writer: ValueWriter, private val value: ReducedValue, private val size: Float, private val still: TextLayoutResult) {
    private var last: Pair<String, TextLayoutResult>? = null

    fun at(text: String): TextLayoutResult =
        if (text == value.text) still else last?.takeIf { it.first == text }?.second ?: writer.layout(value, size, text).also { last = text to it }
}

/** Draws a measured text at [topLeft], smaller when it's wider than [maxWidth], as numbers can be while they count. */
internal fun DrawScope.drawFitting(text: TextLayoutResult, color: Color, topLeft: Offset, maxWidth: Float, align: TextAlign = TextAlign.Left) {
    val factor = if (text.size.width > maxWidth && maxWidth > 0f) maxWidth / text.size.width else 1f
    val width = text.size.width * factor
    val x = when (align) {
        TextAlign.Center -> topLeft.x + (maxWidth - width) / 2
        TextAlign.Right -> topLeft.x + maxWidth - width
        else -> topLeft.x
    }
    if (factor == 1f) drawText(text, color, Offset(x, topLeft.y))
    else scale(factor, Offset(x, topLeft.y + text.firstBaseline)) { drawText(text, color, Offset(x, topLeft.y)) }
}

internal fun DrawScope.drawIcon(painter: Painter, color: Color, topLeft: Offset, side: Float) =
    translate(topLeft.x, topLeft.y) { with(painter) { draw(Size(side, side), colorFilter = ColorFilter.tint(color)) } }

@Composable
internal fun iconPainter(name: String?): Painter? {
    val icon = remember(name) { mappingIcon(name) } ?: return null
    return rememberVectorPainter(icon)
}

/** The icon a value mapping asks for, by its name or path in Grafana. */
internal fun mappingIcon(name: String?): ImageVector? = when (name?.substringAfterLast('/')?.removeSuffix(".svg")) {
    "check" -> Icons.Rounded.Check
    "check-circle" -> Icons.Rounded.CheckCircle
    "times" -> Icons.Rounded.Close
    "times-circle" -> Icons.Rounded.Cancel
    "minus-circle" -> Icons.Rounded.RemoveCircle
    "exclamation-triangle" -> Icons.Rounded.Warning
    "exclamation-circle", "exclamation" -> Icons.Rounded.Error
    "info", "info-circle" -> Icons.Rounded.Info
    "question-circle" -> Icons.Rounded.HelpOutline
    "heart" -> Icons.Rounded.Favorite
    "heart-break" -> Icons.Rounded.HeartBroken
    "arrow-up", "arrow-growth", "chart-line" -> Icons.Rounded.TrendingUp
    "arrow-down" -> Icons.Rounded.TrendingDown
    "bell" -> Icons.Rounded.NotificationsActive
    "bolt" -> Icons.Rounded.Bolt
    "clock-nine" -> Icons.Rounded.AccessTime
    "calendar-alt", "history" -> Icons.Rounded.Schedule
    "cloud" -> Icons.Rounded.Cloud
    "database", "server" -> Icons.Rounded.Storage
    "eye" -> Icons.Rounded.Visibility
    "favorite", "star" -> Icons.Rounded.Star
    "lock" -> Icons.Rounded.Lock
    "unlock" -> Icons.Rounded.LockOpen
    "pause" -> Icons.Rounded.Pause
    "play" -> Icons.Rounded.PlayArrow
    "power" -> Icons.Rounded.PowerSettingsNew
    "sync" -> Icons.Rounded.Sync
    "thumbs-up" -> Icons.Rounded.ThumbUp
    "thumbs-down" -> Icons.Rounded.ThumbDown
    else -> null
}
