package io.github.yogevm15.grafana.dashboard.panels.content

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import io.github.yogevm15.grafana.dashboard.field.namedColor

private val MACRO = Regex("\\\$\\{__theme\\.([\\w.]+)\\}")

/** Fills in `${__theme.colors.success.text}` and the like: Grafana's own colors for states, the app's for surfaces and texts. */
internal fun fillTheme(text: String, scheme: ColorScheme, isDark: Boolean): String {
    if ("\${__theme." !in text) return text
    return MACRO.replace(text) { m -> themeValue(m.groupValues[1].split('.'), scheme, isDark) ?: m.value }
}

private fun themeValue(path: List<String>, scheme: ColorScheme, isDark: Boolean): String? = when (path[0]) {
    "name" -> if (isDark) "Dark" else "Light"
    "isDark" -> "$isDark"
    "isLight" -> "${!isDark}"
    "colors" -> if (path.getOrNull(1) == "mode") (if (isDark) "dark" else "light") else color(path.drop(1), scheme, isDark)?.let(::css)
    "visualization" -> hue(path, isDark)
    else -> SIZES[path.joinToString(".")]
}

private val SIZES = mapOf(
    "typography.fontFamily" to "'Inter', sans-serif", "typography.fontFamilyMonospace" to "'Roboto Mono', monospace", "typography.fontSize" to "14",
    "typography.fontWeightLight" to "300", "typography.fontWeightRegular" to "400", "typography.fontWeightMedium" to "500",
    "typography.fontWeightBold" to "500", "typography.size.base" to "14px", "typography.size.xs" to "10px", "typography.size.sm" to "12px",
    "typography.size.md" to "14px", "typography.size.lg" to "18px", "shape.radius.default" to "6px", "shape.radius.sm" to "4px",
    "shape.radius.md" to "6px", "shape.radius.lg" to "10px", "shape.radius.pill" to "9999px", "shape.radius.circle" to "100%",
    "shadows.z1" to "none", "shadows.z2" to "none", "shadows.z3" to "none",
)

private fun color(path: List<String>, scheme: ColorScheme, isDark: Boolean): Color? = when (path.joinToString(".")) {
    "background.canvas" -> scheme.surface
    "background.primary" -> scheme.surfaceContainerLow
    "background.secondary" -> scheme.surfaceContainerHigh
    "background.elevated" -> scheme.surfaceContainerHighest
    "text.primary" -> scheme.onSurface
    "text.secondary" -> scheme.onSurfaceVariant
    "text.disabled" -> scheme.onSurface.copy(alpha = 0.6f)
    "text.link" -> scheme.primary
    "text.maxContrast" -> if (isDark) Color.White else Color.Black
    "border.weak" -> scheme.outlineVariant.copy(alpha = 0.6f)
    "border.medium" -> scheme.outlineVariant
    "border.strong" -> scheme.outline
    else -> when (path.firstOrNull()) {
        "primary" -> shade(path.getOrNull(1), scheme.primary, scheme.primary, scheme.onPrimary, isDark)
        "secondary" -> shade(path.getOrNull(1), scheme.surfaceContainerHighest, scheme.onSurface, scheme.onSurface, isDark)
        "info" -> if (isDark) shade(path.getOrNull(1), Color(0xFF3D71D9), Color(0xFF6E9FFF), Color.White, true)
        else shade(path.getOrNull(1), Color(0xFF3871DC), Color(0xFF1F62E0), Color.White, false)
        "success" -> if (isDark) shade(path.getOrNull(1), Color(0xFF1A7F4B), Color(0xFF6CCF8E), Color.White, true)
        else shade(path.getOrNull(1), Color(0xFF1B855E), Color(0xFF0A764E), Color.White, false)
        "warning" -> if (isDark) shade(path.getOrNull(1), Color(0xFFFF9900), Color(0xFFFBAD37), Color.Black, true)
        else shade(path.getOrNull(1), Color(0xFFFF9900), Color(0xFFB5510D), Color.Black, false)
        "error" -> if (isDark) shade(path.getOrNull(1), Color(0xFFD10E5C), Color(0xFFFF5286), Color.White, true)
        else shade(path.getOrNull(1), Color(0xFFE0226E), Color(0xFFCF0E5B), Color.White, false)
        else -> null
    }
}

private fun shade(name: String?, main: Color, text: Color, onMain: Color, isDark: Boolean): Color? = when (name) {
    "main" -> main
    "shade" -> lerp(main, if (isDark) Color.White else Color.Black, 0.15f)
    "text", "border" -> text
    "transparent" -> main.copy(alpha = 0.15f)
    "borderTransparent" -> text.copy(alpha = 0.25f)
    "contrastText" -> onMain
    else -> null
}

private val HUES = listOf("red", "orange", "yellow", "green", "blue", "purple")
private val SHADES = listOf("super-light-", "light-", "", "semi-dark-", "dark-")

/** `visualization.hues.0.shades.2.color`, or its name. */
private fun hue(path: List<String>, isDark: Boolean): String? {
    val hue = HUES.getOrNull(path.getOrNull(2)?.toIntOrNull() ?: return null) ?: return null
    if (path.getOrNull(3) == "name") return hue
    val shade = SHADES.getOrNull(path.getOrNull(4)?.toIntOrNull() ?: return null) ?: return null
    return if (path.getOrNull(5) == "name") shade + hue else css(namedColor(shade + hue, isDark))
}

/** With the transparency at the end, as in CSS. */
private fun css(color: Color): String {
    val argb = color.toArgb()
    val rgb = "#%06x".format(argb and 0xFFFFFF)
    return if (color.alpha == 1f) rgb else rgb + "%02x".format(argb ushr 24)
}
