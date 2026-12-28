package io.github.yogevm15.grafana.dashboard.field

import androidx.compose.ui.graphics.Color
import io.github.yogevm15.grafana.dashboard.model.FieldConfig
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt

// Grafana's colors. They differ between the dark and the light theme, so dashboards name them.

private val HUES = listOf("red", "orange", "yellow", "green", "blue", "purple")

/** From super-light to dark, and one more: the shades of the light theme are those of the dark one, a step darker. */
private val SHADES = listOf(
    longArrayOf(0xFFFFA6B0, 0xFFFF7383, 0xFFF2495C, 0xFFE02F44, 0xFFC4162A, 0xFFAD0317),
    longArrayOf(0xFFFFCB7D, 0xFFFFB357, 0xFFFF9830, 0xFFFF780A, 0xFFFA6400, 0xFFE55400),
    longArrayOf(0xFFFFF899, 0xFFFFEE52, 0xFFFADE2A, 0xFFF2CC0C, 0xFFE0B400, 0xFFCC9D00),
    longArrayOf(0xFFC8F2C2, 0xFF96D98D, 0xFF73BF69, 0xFF56A64B, 0xFF37872D, 0xFF19730E),
    longArrayOf(0xFFC0D8FF, 0xFF8AB8FF, 0xFF5794F2, 0xFF3274D9, 0xFF1F60C4, 0xFF1250B0),
    longArrayOf(0xFFDEB6F2, 0xFFCA95E5, 0xFFB877D9, 0xFFA352CC, 0xFF8F3BB8, 0xFF7C2EA3),
)
private val SHADE_NAMES = listOf("super-light-", "light-", "", "semi-dark-", "dark-")

private fun themeColors(isDark: Boolean): Map<String, Color> = buildMap {
    HUES.forEachIndexed { h, hue -> SHADE_NAMES.forEachIndexed { s, shade -> put(shade + hue, Color(SHADES[h][if (isDark) s else s + 1])) } }
    put("transparent", if (isDark) Color(0x00000000) else Color(0x00FFFFFF))
    put("panel-bg", if (isDark) Color(0xFF181B1F) else Color.White)
    put("text", if (isDark) Color(0xFFCCCCDC) else Color(0xFF24292E))
}

private val DARK = themeColors(true)
private val LIGHT = themeColors(false)

/** What Grafana takes when no color is given. */
internal val FALLBACK = Color(0xFF808080)

/**
 * Colors as written in dashboards: "green", "semi-dark-red", "#fff", "rgba(…)", "hsl(…)", "text", "transparent", or a name of CSS.
 * [Color.Unspecified] for anything else.
 */
fun namedColor(name: String?, isDark: Boolean): Color {
    if (name.isNullOrEmpty()) return Color.Unspecified
    (if (isDark) DARK else LIGHT)[name]?.let { return it }
    if (name[0] == '#') return hexColor(name)
    if (name.endsWith(')')) return functionColor(name)
    return CSS[name.trim().lowercase()] ?: Color.Unspecified
}

private fun hexColor(text: String): Color {
    val hex = text.substring(1).trim()
    val n = hex.toLongOrNull(16) ?: return Color.Unspecified
    fun double(shift: Int) = (n shr shift and 0xF).toInt() * 17
    return when (hex.length) {
        3 -> Color(double(8), double(4), double(0))
        4 -> Color(double(12), double(8), double(4), double(0))
        6 -> Color(0xFF000000 or n)
        8 -> Color((n and 0xFF shl 24) or (n shr 8))
        else -> Color.Unspecified
    }
}

/** rgb(1, 2, 3), rgba(1 2 3 / 50%), hsl(120deg, 50%, 50%)… */
private fun functionColor(text: String): Color {
    val open = text.indexOf('(')
    if (open < 0) return Color.Unspecified
    val parts = text.substring(open + 1, text.length - 1).split(',', ' ', '/').filter { it.isNotBlank() }.map { it.trim() }
    if (parts.size < 3) return Color.Unspecified
    fun number(i: Int, percentOf: Float) = parts[i].let { p ->
        if (p.endsWith("%")) p.dropLast(1).toFloatOrNull()?.let { it / 100 * percentOf } else p.removeSuffix("deg").toFloatOrNull()
    }
    val a = number(0, 255f) ?: return Color.Unspecified
    val alpha = (if (parts.size > 3) number(3, 1f) ?: 1f else 1f).coerceIn(0f, 1f)
    return when (text.substring(0, open).trim().lowercase()) {
        "rgb", "rgba" -> Color(
            (a / 255).coerceIn(0f, 1f), ((number(1, 255f) ?: 0f) / 255).coerceIn(0f, 1f), ((number(2, 255f) ?: 0f) / 255).coerceIn(0f, 1f), alpha,
        )
        "hsl", "hsla" -> hsl(a, (number(1, 1f) ?: 0f).coerceIn(0f, 1f), (number(2, 1f) ?: 0f).coerceIn(0f, 1f), alpha)
        else -> Color.Unspecified
    }
}

private fun hsl(hue: Float, saturation: Float, lightness: Float, alpha: Float = 1f) = Color.hsl(((hue % 360) + 360) % 360, saturation, lightness, alpha)

/** The color of the series at [index] in Grafana's own order. */
fun classicColor(index: Int, isDark: Boolean = true): Color = (if (isDark) CLASSIC_DARK else CLASSIC_LIGHT).let { it[Math.floorMod(index, it.size)] }

/** What dashboards call the colors that series get one after another. */
internal val CLASSIC_NAMES: List<String> = listOf(
    "green", "semi-dark-yellow", "blue", "orange", "red", "purple", "dark-green", "dark-yellow", "dark-blue", "dark-orange", "dark-red",
    "dark-purple", "super-light-green", "super-light-yellow", "super-light-blue", "super-light-orange", "super-light-red", "super-light-purple",
) + (
    "447EBC C15C17 890F02 0A437C 6D1F62 584477 B7DBAB F4D598 70DBED F9BA8F F29191 82B5D8 E5A8E2 AEA2E0 629E51 E5AC0E 64B0C8 E0752D BF1B00 " +
        "0A50A1 962D82 614D93 9AC48A F2C96D 65C5DB F9934E EA6460 5195CE D683CE 806EB7 3F6833 967302 2F575E 99440A 58140C 052B51 511749 " +
        "3F2B5B E0F9D7 FCEACA CFFAFF F9E2D2 FCE2DE BADFF4 F9D9F9 DEDAF7"
    ).split(' ').map { "#$it" }

private val CLASSIC_DARK = classic(true)
private val CLASSIC_LIGHT = classic(false)

private fun classic(isDark: Boolean): List<Color> = CLASSIC_NAMES.map { namedColor(it, isDark) }

private fun colors(hex: String): List<Color> = hex.split(' ').map { Color(0xFF000000 or it.toLong(16)) }

/** The colors that a palette gives to series one after another; null for other modes. */
internal fun palette(mode: String, isDark: Boolean): List<Color>? = when (mode) {
    "palette-classic" -> if (isDark) CLASSIC_DARK else CLASSIC_LIGHT
    "palette-classic-by-name" -> if (isDark) READABLE_DARK else READABLE_LIGHT
    "palette-colorblind" -> COLORBLIND.filter { isReadable(it, isDark) }
    "palette-categorical-next" -> NEXT_1
    "palette-categorical-next-2" -> NEXT_2
    "palette-categorical-next-3" -> NEXT_3
    else -> null
}

/** Whether a series in this color stands out from a panel in Grafana. */
private fun isReadable(color: Color, isDark: Boolean) = contrast(color, namedColor("panel-bg", isDark)) >= 3

private val READABLE_DARK by lazy(LazyThreadSafetyMode.PUBLICATION) { CLASSIC_DARK.filter { isReadable(it, true) } }
private val READABLE_LIGHT by lazy(LazyThreadSafetyMode.PUBLICATION) { CLASSIC_LIGHT.filter { isReadable(it, false) } }

/** By Wong (2011), "Points of view: Color blindness". */
private val COLORBLIND = colors("0072B2 E69F00 009E73 CC79A7 56B4E9 D55E00 F0E442 000000 FFFFFF")
private val NEXT_1 = colors(
    "D97E9B FFC554 41CD94 64A6D8 F79CFF E78A5F C9E1A6 00CFE3 9B93DF FFB2BE CEA82E 9CF2D6 8FC3FF CE84C1 FFC39D 89C862 41AEC7 CDB9FF EF8488 E7DB98 " +
        "00D8BE 759EE6 FFB1E1 EE9941 BAF2B8 54D3FF B78EE2 FF645A C0BD2F 8FFFF6 B4C7FF EB85B5 FFD49F 58DB89 46ABDE EABCFF FF8E6F DEED9F 00DFE5 959DF6",
)
private val NEXT_2 = colors(
    "63B564 DED188 84B1FF FFDBBC FFA8AA C986E6 FFC4D4 9BCB35 D3EFFF F8B4D2 A6B924 AFE8FF FF97DA AAA720 81E3FB F386E2 FFE397 84D6E1 D784DF FED283 " +
        "00D4DA F2E7FF F3C48A 00C9C0 E4DAFF FFAC74 00BEA7 D2CFFF FF9767 9DFFDF BDC4FF FE8260 93F4C5 A4BAFF EA796E 9FE3B3 74B6FF FFD8DD 89E04D 3BAFFE",
)
private val NEXT_3 = colors(
    "63B564 88DDFE CA94FF FFD8D3 CFCB00 00BEB5 C7D5FF FF8DC4 FFE5C7 9FDCB0 00BBFF F0D0FF FFA48B 9BAC32 7CE6E9 A3ABFF FFDAE4 E1C18A 1DC58A B7DFFF " +
        "F38EFC FFE7DD BED997 00C5D8 DEDCFF FFA4B3 C79E00 8BEBCC 7DBBFF FFDCF8 F5BB95 7DC053 9BEAFF C5ADFF EA777E E0D287 00CEB5 D5E4FF FFA1DC E88E29",
)

/** Lighter and darker neighbors of [base], the way "shades of a color" hands them out. */
internal fun shades(base: Color): List<Color> = listOf(base) + (1..5).flatMap { i ->
    val (h, s, l) = base.toHsl()
    val step = i / 6f
    val spun = hsl(h + step * 10, s, l)
    val more = (255 * step * 0.35f).roundToInt() / 255f
    listOf(
        Color((spun.red + more).coerceAtMost(1f), (spun.green + more).coerceAtMost(1f), (spun.blue + more).coerceAtMost(1f)),
        hsl(h - step * 10, s, (l - step * 0.35f).coerceAtLeast(0f)),
    )
}

private fun Color.toHsl(): Triple<Float, Float, Float> {
    val max = maxOf(red, green, blue)
    val min = minOf(red, green, blue)
    val l = (max + min) / 2
    val d = max - min
    if (d == 0f) return Triple(0f, 0f, l)
    val s = if (l > 0.5f) d / (2 - max - min) else d / (max + min)
    val h = when (max) {
        red -> (green - blue) / d + if (green < blue) 6 else 0
        green -> (blue - red) / d + 2
        else -> (red - green) / d + 4
    }
    return Triple(h * 60, s, l)
}

// Continuous scales.

// Seventeen samples of matplotlib's scales; what's between them is right to a few of 255 steps.
private val VIRIDIS = colors("440154 48186A 472D7B 424086 3B528B 33638D 2C728E 26828E 21918C 1FA088 28AE80 3FBC73 5EC962 84D44B ADDC30 D8E219 FDE725")
private val MAGMA = colors("000004 0A0822 1D1147 36106B 51127C 6A1C81 832681 9C2E7F B73779 D0416F E75263 F56B5C FC8961 FEA772 FEC488 FDE2A3 FCFDBF")
private val INFERNO = colors("000004 0B0724 210C4A 3D0965 57106E 71196E 8A226A A32C61 BC3754 D24644 E45A31 F1731D F98E09 FCAC11 F9CB35 F2EA69 FCFFA4")
private val PLASMA = colors("0D0887 310597 4C02A1 6600A7 7E03A8 9511A1 AA2395 BC3587 CC4778 DA5A6A E66C5C F0804E F89540 FDAC33 FDC527 F8DF25 F0F921")
private val CIVIDIS = colors("002051 012B65 11366C 26426E 3C4D6E 51586E 62646F 727071 7F7C75 8C8877 9A9478 A9A177 BBAF71 CEBD68 E2CB5C F3DA4F FDEA45")

/** The colors of a continuous color mode such as "continuous-GrYlRd", low to high and evenly spaced. Null for other modes. */
fun colorScale(mode: String, isDark: Boolean): List<Color>? {
    val names = when (mode.removePrefix("continuous-").takeIf { it.length < mode.length }) {
        "viridis" -> return VIRIDIS
        "magma" -> return MAGMA
        "inferno" -> return INFERNO
        "plasma" -> return PLASMA
        "cividis" -> return CIVIDIS
        "GrYlRd" -> arrayOf("green", "yellow", "red")
        "RdYlGr" -> arrayOf("red", "yellow", "green")
        "BlYlRd" -> arrayOf("dark-blue", "super-light-yellow", "dark-red")
        "YlRd" -> arrayOf("super-light-yellow", "dark-red")
        "BlPu" -> arrayOf("blue", "purple")
        "YlBl" -> arrayOf("super-light-yellow", "dark-blue")
        "blues" -> arrayOf("panel-bg", "dark-blue")
        "reds" -> arrayOf("panel-bg", "dark-red")
        "greens" -> arrayOf("panel-bg", "dark-green")
        "purples" -> arrayOf("panel-bg", "dark-purple")
        else -> return null
    }
    return names.map { namedColor(it, isDark) }
}

/** The color at [fraction] (0 to 1) of a scale, along a smooth curve through evenly spaced [colors] as d3's `interpolateRgbBasis` draws it. */
fun scaleColor(colors: List<Color>, fraction: Double): Color {
    if (colors.isEmpty()) return FALLBACK
    if (colors.size == 1) return colors[0]
    val last = colors.size - 1
    val t = if (fraction.isNaN()) 0.0 else fraction.coerceIn(0.0, 1.0)
    val i = floor(t * last).toInt().coerceAtMost(last - 1)
    val x = (t * last - i).toFloat()
    val x2 = x * x
    val x3 = x2 * x
    val a = 1 - 3 * x + 3 * x2 - x3
    val b = 4 - 6 * x2 + 3 * x3
    val c = 1 + 3 * x + 3 * x2 - 3 * x3
    val from = colors[i]
    val to = colors[i + 1]
    fun at(part: (Color) -> Float): Float {
        val p1 = part(from)
        val p2 = part(to)
        val p0 = if (i > 0) part(colors[i - 1]) else 2 * p1 - p2
        val p3 = if (i < last - 1) part(colors[i + 2]) else 2 * p2 - p1
        return ((a * p0 + b * p1 + c * p2 + x3 * p3) / 6).coerceIn(0f, 1f)
    }
    return Color(at { it.red }, at { it.green }, at { it.blue }, from.alpha + (to.alpha - from.alpha) * x)
}

/** A line for each of [steps] but the first. Below the first one that can't be seen they mean "less than", so a line has the color of what's below it. */
fun <T> thresholdLines(steps: List<Pair<T, Color>>): List<Pair<T, Color>> {
    val clear = steps.indexOfFirst { it.second.alpha == 0f }
    return (1 until steps.size).map { i -> steps[i].first to steps[if (i <= clear) i - 1 else i].second }
}

/**
 * Where each threshold starts, and its color; the first starts at minus infinity. Thresholds in percent are turned into values
 * when [min] and [max] are known, and stay percentages (0 to 100) when not.
 */
fun thresholdColors(config: FieldConfig, isDark: Boolean, min: Double? = config.min, max: Double? = config.max): List<Pair<Double, Color>> {
    val thresholds = config.thresholds ?: return emptyList()
    val from = min ?: 0.0
    val to = if (min == null && max == null) 100.0 else max ?: 100.0
    return thresholds.steps.map { step ->
        val value = if (thresholds.isPercentage && !step.value.isInfinite()) from + (to - from) * step.value / 100 else step.value
        value to namedColor(step.color, isDark).takeOrElse { FALLBACK }
    }
}

private inline fun Color.takeOrElse(other: () -> Color): Color = if (this != Color.Unspecified) this else other()

/** Black or white, whichever is easy to read on [background]. */
fun contrastText(background: Color): Color = if (contrast(Color.White, background) >= 3) Color.White else Color(0xFF111217)

/** WCAG's contrast ratio, 1 to 21. */
internal fun contrast(a: Color, b: Color): Double {
    val x = luminance(a)
    val y = luminance(b)
    return (maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05)
}

/** Rounded as Grafana does, for its palettes depend on it. */
private fun luminance(color: Color): Double {
    fun linear(v: Float) = if (v <= 0.03928f) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
    return Math.round((0.2126 * linear(color.red) + 0.7152 * linear(color.green) + 0.0722 * linear(color.blue)) * 1000) / 1000.0
}

/** The hash that gives series their color by name (the npm package string-hash). */
internal fun nameHash(text: String): Long {
    var hash = 5381
    for (i in text.indices.reversed()) hash = hash * 33 xor text[i].code
    return hash.toLong() and 0xFFFFFFFF
}

/** The hash that gives values their color. */
internal fun valueHash(text: String): Long {
    var h = 0x811C9DC5.toInt()
    for (c in text) h = (h xor c.code) * 0x01000193
    h = (h xor (h ushr 16)) * 0x85EBCA6B.toInt()
    h = (h xor (h ushr 13)) * 0xC2B2AE35.toInt()
    return (h xor (h ushr 16)).toLong() and 0xFFFFFFFF
}

/** The colors of CSS, but for those that are Grafana's own names. */
private val CSS: Map<String, Color> = (
    "aliceblue F0F8FF antiquewhite FAEBD7 aqua 00FFFF aquamarine 7FFFD4 azure F0FFFF beige F5F5DC bisque FFE4C4 black 000000 blanchedalmond FFEBCD " +
        "blue 0000FF blueviolet 8A2BE2 brown A52A2A burlywood DEB887 cadetblue 5F9EA0 chartreuse 7FFF00 chocolate D2691E coral FF7F50 " +
        "cornflowerblue 6495ED cornsilk FFF8DC crimson DC143C cyan 00FFFF darkblue 00008B darkcyan 008B8B darkgoldenrod B8860B darkgray A9A9A9 " +
        "darkgrey A9A9A9 darkgreen 006400 darkkhaki BDB76B darkmagenta 8B008B darkolivegreen 556B2F darkorange FF8C00 darkorchid 9932CC " +
        "darkred 8B0000 darksalmon E9967A darkseagreen 8FBC8F darkslateblue 483D8B darkslategray 2F4F4F darkslategrey 2F4F4F darkturquoise 00CED1 " +
        "darkviolet 9400D3 deeppink FF1493 deepskyblue 00BFFF dimgray 696969 dimgrey 696969 dodgerblue 1E90FF firebrick B22222 floralwhite FFFAF0 " +
        "forestgreen 228B22 fuchsia FF00FF gainsboro DCDCDC ghostwhite F8F8FF gold FFD700 goldenrod DAA520 gray 808080 grey 808080 green 008000 " +
        "greenyellow ADFF2F honeydew F0FFF0 hotpink FF69B4 indianred CD5C5C indigo 4B0082 ivory FFFFF0 khaki F0E68C lavender E6E6FA " +
        "lavenderblush FFF0F5 lawngreen 7CFC00 lemonchiffon FFFACD lightblue ADD8E6 lightcoral F08080 lightcyan E0FFFF " +
        "lightgoldenrodyellow FAFAD2 lightgray D3D3D3 lightgrey D3D3D3 lightgreen 90EE90 lightpink FFB6C1 lightsalmon FFA07A lightseagreen 20B2AA " +
        "lightskyblue 87CEFA lightslategray 778899 lightslategrey 778899 lightsteelblue B0C4DE lightyellow FFFFE0 lime 00FF00 limegreen 32CD32 " +
        "linen FAF0E6 magenta FF00FF maroon 800000 mediumaquamarine 66CDAA mediumblue 0000CD mediumorchid BA55D3 mediumpurple 9370DB " +
        "mediumseagreen 3CB371 mediumslateblue 7B68EE mediumspringgreen 00FA9A mediumturquoise 48D1CC mediumvioletred C71585 midnightblue 191970 " +
        "mintcream F5FFFA mistyrose FFE4E1 moccasin FFE4B5 navajowhite FFDEAD navy 000080 oldlace FDF5E6 olive 808000 olivedrab 6B8E23 " +
        "orange FFA500 orangered FF4500 orchid DA70D6 palegoldenrod EEE8AA palegreen 98FB98 paleturquoise AFEEEE palevioletred DB7093 " +
        "papayawhip FFEFD5 peachpuff FFDAB9 peru CD853F pink FFC0CB plum DDA0DD powderblue B0E0E6 purple 800080 rebeccapurple 663399 red FF0000 " +
        "rosybrown BC8F8F royalblue 4169E1 saddlebrown 8B4513 salmon FA8072 sandybrown F4A460 seagreen 2E8B57 seashell FFF5EE sienna A0522D " +
        "silver C0C0C0 skyblue 87CEEB slateblue 6A5ACD slategray 708090 slategrey 708090 snow FFFAFA springgreen 00FF7F steelblue 4682B4 " +
        "tan D2B48C teal 008080 thistle D8BFD8 tomato FF6347 turquoise 40E0D0 violet EE82EE wheat F5DEB3 white FFFFFF whitesmoke F5F5F5 " +
        "yellow FFFF00 yellowgreen 9ACD32"
    ).split(' ').chunked(2).associate { (name, hex) -> name to Color(0xFF000000 or hex.toLong(16)) }
