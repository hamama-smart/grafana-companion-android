package io.github.yogevm15.grafana.dashboard.panels.trace

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import kotlin.math.abs
import kotlin.math.sqrt

/** What the colors of a flame graph say. */
internal enum class FlameScheme { PACKAGE, VALUE, DIFF, DIFF_BLIND }

/** Hues that are easy to tell apart, none of them a clear red, which would look like an error. */
private val HUES = floatArrayOf(28f, 205f, 48f, 160f, 268f, 14f, 188f, 95f, 232f, 322f, 40f, 140f, 290f, 215f, 70f, 345f)

/** The colors of the functions of a profile. */
internal class FlameColors(private val profile: Profile, private val scheme: FlameScheme, isDark: Boolean) {
    private val saturation = if (isDark) 0.46f else 0.72f
    private val lightness = if (isDark) 0.64f else 0.76f
    private val palette = HUES.mapIndexed { i, hue -> Color.hsl(hue, saturation, lightness + if (i % 2 == 0) 0f else 0.04f) }
    // One after the other as they come up, for the first ones to have a color of their own.
    private val byPackage = HashMap<String, Color>().let { known -> profile.names.map { known.getOrPut(packageOf(it)) { palette[known.size % palette.size] } } }
    private val neutral = Color.hsl(220f, 0.06f, if (isDark) 0.6f else 0.8f)
    private val less = if (scheme == FlameScheme.DIFF_BLIND) Color.hsl(212f, 0.75f, 0.64f) else Color.hsl(135f, 0.45f, 0.56f)
    private val more = if (scheme == FlameScheme.DIFF_BLIND) Color.hsl(32f, 0.95f, 0.6f) else Color.hsl(4f, 0.8f, 0.68f)

    /** Dark enough to read on all of the above. */
    val ink = Color(0xFF15171C)

    fun ofFunction(label: Int): Color = byPackage[label]

    /** [visible] is the value of all that fits the screen. */
    fun of(flame: Flame, block: Int, visible: Double): Color = when (scheme) {
        FlameScheme.PACKAGE -> byPackage[flame.label[block]]
        FlameScheme.VALUE -> {
            val part = sqrt((flame.total[block] / visible).coerceIn(0.0, 1.0)).toFloat()
            Color.hsl(52f - 46f * part, saturation + 0.1f, lightness - 0.06f * part)
        }
        else -> ofChange(change(profile, flame.total[block], flame.right(block)))
    }

    /** For a change in percent. */
    fun ofChange(change: Double): Color =
        if (change.isNaN()) neutral else lerp(neutral, if (change < 0) less else more, (abs(change) / 100).coerceIn(0.0, 1.0).toFloat())

    val ends: List<Color> = when (scheme) {
        FlameScheme.PACKAGE -> palette.take(5)
        FlameScheme.VALUE -> List(5) { Color.hsl(52f - 46f * it / 4, saturation + 0.1f, lightness - 0.06f * it / 4) }
        else -> listOf(less, neutral, more)
    }
}

/** By how many percent the share in the second run is larger. NaN when there's nothing to compare. */
internal fun change(profile: Profile, total: Double, right: Double): Double {
    if (profile.sumRight <= 0 || profile.sum - profile.sumRight <= 0) return Double.NaN
    val (before, after) = profile.share(total, right)
    return if (before == 0.0) if (after == 0.0) 0.0 else Double.POSITIVE_INFINITY else (after - before) / before * 100
}

private val FILE = Regex("""\.(py|rb|php|jsx?|tsx?|mjs)\b""")

/** Where a function belongs, by how the languages write it: "net/http.(*conn).serve", "java/util/HashMap.get", "app/models/user.rb:12". */
internal fun packageOf(name: String): String {
    val file = FILE.find(name)
    if (file != null) return name.substring(0, file.range.first).let { if ('/' in it) it.substringBeforeLast('/') else it }
    if ("::" in name) return name.substringBefore("::")
    val end = name.indexOf('.', name.substringBefore('(').lastIndexOf('/') + 1)
    return when {
        end > 0 -> name.substring(0, end)
        ':' in name -> name.substringBefore(':')
        else -> name
    }
}

/** The name without the path in front of it. */
internal fun shortName(name: String): String = name.substring(name.substringBefore('(').lastIndexOf('/') + 1).ifEmpty { name }
