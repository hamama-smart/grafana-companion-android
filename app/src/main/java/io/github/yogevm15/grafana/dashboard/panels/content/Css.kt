package io.github.yogevm15.grafana.dashboard.panels.content

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import kotlin.math.max
import kotlin.math.min

// The few parts of CSS that matter for a text of a dashboard: colors and lengths.

private val NAMED: Map<String, Color> = (
    "aliceblue f0f8ff antiquewhite faebd7 aqua 00ffff aquamarine 7fffd4 azure f0ffff beige f5f5dc bisque ffe4c4 black 000000 blanchedalmond ffebcd blue " +
        "0000ff blueviolet 8a2be2 brown a52a2a burlywood deb887 cadetblue 5f9ea0 chartreuse 7fff00 chocolate d2691e coral ff7f50 cornflowerblue 6495ed " +
        "cornsilk fff8dc crimson dc143c cyan 00ffff darkblue 00008b darkcyan 008b8b darkgoldenrod b8860b darkgray a9a9a9 darkgreen 006400 darkgrey a9a9a9 " +
        "darkkhaki bdb76b darkmagenta 8b008b darkolivegreen 556b2f darkorange ff8c00 darkorchid 9932cc darkred 8b0000 darksalmon e9967a darkseagreen " +
        "8fbc8f darkslateblue 483d8b darkslategray 2f4f4f darkslategrey 2f4f4f darkturquoise 00ced1 darkviolet 9400d3 deeppink ff1493 deepskyblue 00bfff " +
        "dimgray 696969 dimgrey 696969 dodgerblue 1e90ff firebrick b22222 floralwhite fffaf0 forestgreen 228b22 fuchsia ff00ff gainsboro dcdcdc " +
        "ghostwhite f8f8ff gold ffd700 goldenrod daa520 gray 808080 green 008000 greenyellow adff2f grey 808080 honeydew f0fff0 hotpink ff69b4 indianred " +
        "cd5c5c indigo 4b0082 ivory fffff0 khaki f0e68c lavender e6e6fa lavenderblush fff0f5 lawngreen 7cfc00 lemonchiffon fffacd lightblue add8e6 " +
        "lightcoral f08080 lightcyan e0ffff lightgoldenrodyellow fafad2 lightgray d3d3d3 lightgreen 90ee90 lightgrey d3d3d3 lightpink ffb6c1 lightsalmon " +
        "ffa07a lightseagreen 20b2aa lightskyblue 87cefa lightslategray 778899 lightslategrey 778899 lightsteelblue b0c4de lightyellow ffffe0 lime 00ff00 " +
        "limegreen 32cd32 linen faf0e6 magenta ff00ff maroon 800000 mediumaquamarine 66cdaa mediumblue 0000cd mediumorchid ba55d3 mediumpurple 9370db " +
        "mediumseagreen 3cb371 mediumslateblue 7b68ee mediumspringgreen 00fa9a mediumturquoise 48d1cc mediumvioletred c71585 midnightblue 191970 " +
        "mintcream f5fffa mistyrose ffe4e1 moccasin ffe4b5 navajowhite ffdead navy 000080 oldlace fdf5e6 olive 808000 olivedrab 6b8e23 orange ffa500 " +
        "orangered ff4500 orchid da70d6 palegoldenrod eee8aa palegreen 98fb98 paleturquoise afeeee palevioletred db7093 papayawhip ffefd5 peachpuff ffdab9 " +
        "peru cd853f pink ffc0cb plum dda0dd powderblue b0e0e6 purple 800080 rebeccapurple 663399 red ff0000 rosybrown bc8f8f royalblue 4169e1 " +
        "saddlebrown 8b4513 salmon fa8072 sandybrown f4a460 seagreen 2e8b57 seashell fff5ee sienna a0522d silver c0c0c0 skyblue 87ceeb slateblue 6a5acd " +
        "slategray 708090 slategrey 708090 snow fffafa springgreen 00ff7f steelblue 4682b4 tan d2b48c teal 008080 thistle d8bfd8 tomato ff6347 turquoise " +
        "40e0d0 violet ee82ee wheat f5deb3 white ffffff whitesmoke f5f5f5 yellow ffff00 yellowgreen 9acd32"
    ).split(' ').chunked(2).associate { (name, hex) -> name to Color(hex.toLong(16) or 0xFF000000) }

private val FUNCTION = Regex("^(rgb|hsl)a?\\(([^)]*)\\)$")

internal fun cssColor(text: String?): Color? {
    val value = text?.trim()?.lowercase() ?: return null
    NAMED[value]?.let { return it }
    if (value == "transparent") return Color.Transparent
    if (value.startsWith("#")) return hexColor(value.drop(1))
    val (kind, inside) = FUNCTION.find(value)?.destructured ?: return null
    val parts = inside.split(',', '/', ' ').filter { it.isNotBlank() }
    if (parts.size < 3) return null
    fun number(i: Int, of: Float): Float? = parts[i].let { p ->
        if (p.endsWith("%")) p.dropLast(1).toFloatOrNull()?.div(100) else p.removeSuffix("deg").toFloatOrNull()?.div(of)
    }?.coerceIn(0f, 1f)
    val alpha = if (parts.size > 3) number(3, 1f) ?: return null else 1f
    if (kind == "rgb") return Color(number(0, 255f) ?: return null, number(1, 255f) ?: return null, number(2, 255f) ?: return null, alpha)
    val hue = parts[0].removeSuffix("deg").toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
    return Color.hsl(hue.mod(360f), number(1, 100f) ?: return null, number(2, 100f) ?: return null, alpha)
}

private fun hexColor(hex: String): Color? {
    if (hex.any { it !in "0123456789abcdef" }) return null
    val full = when (hex.length) {
        3, 4 -> hex.map { "$it$it" }.joinToString("")
        6, 8 -> hex
        else -> return null
    }
    val argb = if (full.length == 6) "ff$full" else full.takeLast(2) + full.take(6)
    return Color(argb.toLong(16))
}

/** One color, or those of a gradient. */
internal class Fill(val colors: List<Color>, val isHorizontal: Boolean = false)

private val GRADIENT = Regex("^(?:repeating-)?(linear|radial)-gradient\\((.*)\\)$", RegexOption.IGNORE_CASE)
private val COLOR = Regex("#[0-9a-fA-F]{3,8}\\b|(?:rgb|hsl)a?\\([^)]*\\)|\\b[a-zA-Z]+\\b")

internal fun cssFill(text: String?): Fill? {
    val value = text?.trim() ?: return null
    cssColor(value)?.let { return if (it.alpha == 0f) null else Fill(listOf(it)) }
    GRADIENT.find(value)?.let { m ->
        val inside = m.groupValues[2]
        val colors = COLOR.findAll(inside).mapNotNull { cssColor(it.value) }.toList()
        val isHorizontal = Regex("^\\s*(to (left|right)|(90|270)deg)").containsMatchIn(inside)
        return if (colors.isEmpty()) null else Fill(colors, isHorizontal)
    }
    // "background: #333 no-repeat" and the like.
    return COLOR.findAll(value).firstNotNullOfOrNull { cssColor(it.value) }?.takeIf { it.alpha > 0f }?.let { Fill(listOf(it)) }
}

private val LENGTH = Regex("^(-?\\d*\\.?\\d+)(px|em|rem|pt|ch|ex|%)?$")
private const val ROOT_SIZE = 14f

/** In px, which stand for dp and sp here. [em] is the size of the text, [whole] what 100% is. */
internal fun cssLength(text: String?, em: Float = ROOT_SIZE, whole: Float? = null): Float? {
    val (number, unit) = LENGTH.find(text?.trim()?.lowercase() ?: return null)?.destructured ?: return null
    val n = number.toFloatOrNull() ?: return null
    return when (unit) {
        "em" -> n * em
        "rem" -> n * ROOT_SIZE
        "pt" -> n * 4 / 3
        "ch", "ex" -> n * em / 2
        "%" -> n / 100 * (whole ?: return null)
        else -> n
    }
}

private val SIZES = mapOf(
    "xx-small" to 9f, "x-small" to 10f, "small" to 12f, "medium" to 14f, "large" to 18f, "x-large" to 22f, "xx-large" to 28f, "xxx-large" to 36f,
)

internal fun cssFontSize(text: String?, now: Float): Float? = when (val value = text?.trim()?.lowercase()) {
    null -> null
    "smaller" -> now * 0.85f
    "larger" -> now * 1.2f
    else -> SIZES[value] ?: cssLength(value, em = now, whole = now)?.takeIf { it > 0 }
}?.let(::fitting)

/** Text made for a wall of screens would show a letter per line on a phone. */
private fun fitting(size: Float): Float = (if (size > 32) 32 + (size - 32) / 2 else size).coerceIn(9f, 56f)

/** The four values of padding, margin or border-width: top, end, bottom, start. */
internal data class Sides(val top: Float = 0f, val end: Float = 0f, val bottom: Float = 0f, val start: Float = 0f) {
    val isEmpty: Boolean get() = top == 0f && end == 0f && bottom == 0f && start == 0f
}

internal fun cssSides(style: Map<String, String>, name: String, em: Float, before: Sides = Sides()): Sides {
    val all = style[name]?.split(Regex("\\s+"))?.map { cssLength(it, em) ?: 0f }.orEmpty()
    val s = if (all.isEmpty()) before else Sides(
        all[0], all.getOrElse(1) { all[0] }, all.getOrElse(2) { all[0] }, all.getOrElse(3) { all.getOrElse(1) { all[0] } },
    )
    return Sides(
        cssLength(style["$name-top"], em) ?: s.top,
        cssLength(style["$name-right"] ?: style["$name-inline-end"], em) ?: s.end,
        cssLength(style["$name-bottom"], em) ?: s.bottom,
        cssLength(style["$name-left"] ?: style["$name-inline-start"], em) ?: s.start,
    )
}

internal class Border(val width: Float, val color: Color?)

/** Such as "1px solid #ccc"; null when there's none. */
internal fun cssBorder(text: String?): Border? {
    val value = text?.lowercase() ?: return null
    if (value.isBlank() || "none" in value || "hidden" in value) return null
    val width = value.split(' ').firstNotNullOfOrNull { cssLength(it) } ?: if ("thick" in value) 4f else if ("solid" in value) 2f else return null
    if (width <= 0f) return null
    return Border(width.coerceAtMost(16f), COLOR.findAll(value).firstNotNullOfOrNull { cssColor(it.value) })
}

internal fun contrast(a: Color, b: Color): Float {
    val x = a.luminance()
    val y = b.luminance()
    return (max(x, y) + 0.05f) / (min(x, y) + 0.05f)
}

private const val READABLE = 3.5f

/**
 * [color] for text on [ground], moved towards [text] when it can't be read there: dashboards are made for
 * one theme, and white text of a dark one would be gone on a light card.
 */
internal fun readable(color: Color, ground: Color, text: Color): Color {
    if (color.alpha == 0f) return color
    val shown = color.compositeOver(ground)
    if (contrast(shown, ground) >= READABLE) return color
    val spread = max(shown.red, max(shown.green, shown.blue)) - min(shown.red, min(shown.green, shown.blue))
    if (spread < 0.12f) return text
    return (1..10).firstNotNullOfOrNull { step -> lerp(shown, text, step / 10f).takeIf { contrast(it, ground) >= READABLE } } ?: text
}

/** The color of plain text on a [ground] that a dashboard chose. */
internal fun textOn(ground: Color, text: Color): Color = when {
    contrast(text, ground) >= 4f -> text
    ground.luminance() > 0.35f -> Color(0xFF1B1B1F)
    else -> Color.White
}
