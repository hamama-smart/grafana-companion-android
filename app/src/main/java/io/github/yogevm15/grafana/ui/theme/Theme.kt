package io.github.yogevm15.grafana.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import io.github.yogevm15.grafana.data.ThemeMode

val GrafanaOrange = Color(0xFFFF9830)
val AccentGreen = Color(0xFF52C47C)
val DarkBackground = Color(0xFF111217)
val DarkSurface = Color(0xFF181B1F)
val DarkSurfaceVariant = Color(0xFF22252B)
val DarkOutline = Color(0xFF31353D)

private val DarkColors = darkColorScheme(
    primary = GrafanaOrange,
    onPrimary = Color(0xFF111217),
    primaryContainer = Color(0xFF42290D),
    onPrimaryContainer = Color(0xFFFFD8B0),
    secondary = AccentGreen,
    onSecondary = Color(0xFF0A2112),
    background = DarkBackground,
    onBackground = Color(0xFFECEEF2),
    surface = DarkSurface,
    onSurface = Color(0xFFECEEF2),
    surfaceVariant = DarkSurfaceVariant,
    onSurfaceVariant = Color(0xFFB3BAC6),
    outline = DarkOutline,
    error = Color(0xFFFF7A7A),
)

private val LightColors = lightColorScheme(
    primary = Color(0xFFD96B00),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFE5CC),
    onPrimaryContainer = Color(0xFF3D1C00),
    secondary = Color(0xFF1F8A4C),
    onSecondary = Color.White,
    background = Color(0xFFF6F7F9),
    onBackground = Color(0xFF14161B),
    surface = Color.White,
    onSurface = Color(0xFF14161B),
    surfaceVariant = Color(0xFFECEFF4),
    onSurfaceVariant = Color(0xFF4E5664),
    outline = Color(0xFFD0D6E0),
)

@Composable
fun shouldUseDarkTheme(mode: ThemeMode): Boolean = when (mode) {
    ThemeMode.SYSTEM -> isSystemInDarkTheme()
    ThemeMode.DARK -> true
    ThemeMode.LIGHT -> false
}

@Composable
fun GrafanaCompanionTheme(
    darkTheme: Boolean,
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        content = content,
    )
}
