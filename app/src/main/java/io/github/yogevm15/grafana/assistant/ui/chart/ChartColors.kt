package io.github.yogevm15.grafana.assistant.ui.chart

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance

/**
 * Colors for data. One series wears the theme's primary color. Several need
 * hues that stay apart for everyone, which a dynamic theme can't promise, so
 * they come from a fixed order checked for color blindness on light and dark
 * surfaces. Series beyond it share a neutral color and are told apart by name.
 */
@Immutable
class ChartColors(private val single: Color, private val palette: List<Color>, val other: Color) {
    fun of(index: Int, count: Int): Color = if (count == 1) single else palette.getOrElse(index) { other }
    val size: Int get() = palette.size
}

private val LIGHT = listOf(0xFF257DE0, 0xFFF47230, 0xFF00B894, 0xFFF2A600, 0xFFEE7FAC, 0xFF008A17, 0xFF6A4CE2, 0xFFEC4647).map { Color(it) }
private val DARK = listOf(0xFF338CED, 0xFFE76624, 0xFF00A888, 0xFFD28E05, 0xFFE24D8B, 0xFF0AAC23, 0xFF9887EF, 0xFFEB6263).map { Color(it) }

@Composable
fun chartColors(): ChartColors {
    val c = MaterialTheme.colorScheme
    return ChartColors(c.primary, if (c.surface.luminance() < 0.5f) DARK else LIGHT, lerp(c.surfaceContainerLow, c.onSurfaceVariant, 0.65f))
}
