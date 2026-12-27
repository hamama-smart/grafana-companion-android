package io.github.yogevm15.grafana.dashboard

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.dashboard.field.FieldEnv
import io.github.yogevm15.grafana.dashboard.field.processFields
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.model.Panel
import io.github.yogevm15.grafana.dashboard.model.parseFieldConfigSource
import io.github.yogevm15.grafana.dashboard.panels.PANEL_TYPES
import io.github.yogevm15.grafana.dashboard.panels.PanelHost
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import io.github.yogevm15.grafana.dashboard.query.Annotation
import io.github.yogevm15.grafana.dashboard.query.TimeWindow
import io.github.yogevm15.grafana.dashboard.state.ChartCursor
import io.github.yogevm15.grafana.ui.WallpaperDark
import io.github.yogevm15.grafana.ui.WallpaperLight
import io.github.yogevm15.grafana.ui.theme.GrafanaCompanionTheme
import java.io.File
import java.time.ZoneId
import org.json.JSONObject
import org.robolectric.shadows.ShadowLooper

// Helpers for tests of panels: data written in a line, and pictures of what is drawn.

/** 27 December 2026, 12:00 UTC. */
const val NOW = 1798372800000L
const val HOUR = 3600_000L
val UTC: ZoneId = ZoneId.of("UTC")

fun numbers(name: String, vararg values: Number?, labels: Map<String, String> = emptyMap()) =
    Field(name, FieldType.NUMBER, values.map { it?.toDouble() }, labels)

fun texts(name: String, vararg values: String?) = Field(name, FieldType.STRING, values.toList())

/** [count] times from [from] to [to]. */
fun times(count: Int, from: Long = NOW - 6 * HOUR, to: Long = NOW) =
    Field("Time", FieldType.TIME, List(count) { from + (to - from) * it / (count - 1).coerceAtLeast(1) })

/** One frame for each line, as from Prometheus. */
fun series(vararg lines: Pair<String, List<Double?>>): List<Frame> =
    lines.map { (name, values) -> Frame(name, "A", listOf(times(values.size), Field(name, FieldType.NUMBER, values, mapOf("instance" to name)))) }

/** A panel as in a dashboard's JSON. */
fun panel(type: String, options: String = "{}", fieldConfig: String = "{}", title: String = "Panel title") =
    Panel("panel-1", 1, type, title, options = JSONObject(options), fieldConfig = parseFieldConfigSource(JSONObject(fieldConfig)))

fun props(
    panel: Panel, frames: List<Frame>, isDark: Boolean = false, isExpanded: Boolean = false, window: TimeWindow = TimeWindow(NOW - 6 * HOUR, NOW),
    annotations: List<Annotation> = emptyList(), cursor: ChartCursor = ChartCursor(), host: PanelHost = PanelHost.None,
    exemplars: List<Annotation> = emptyList(),
) = PanelProps(
    panel.key, panel, processFields(frames, panel.fieldConfig, FieldEnv(isDark, UTC, from = window.from, to = window.to, panelType = panel.type)), window, UTC, isDark,
    annotations = annotations, exemplars = exemplars, isExpanded = isExpanded, cursor = cursor, host = host,
)

enum class Look(val isDark: Boolean, val hasWallpaper: Boolean) { LIGHT(false, false), DARK(true, false), BLUE_LIGHT(false, true), BLUE_DARK(true, true) }

@Composable
fun Themed(look: Look, content: @Composable () -> Unit) {
    val body = @Composable { Surface(Modifier.fillMaxSize(), content = content) }
    if (look.hasWallpaper) MaterialExpressiveTheme(if (look.isDark) WallpaperDark else WallpaperLight, content = body)
    else GrafanaCompanionTheme(look.isDark, wallpaperColors = false, content = body)
}

typealias Rule = AndroidComposeTestRule<*, ComponentActivity>

/** Several panels below each other in simple cards, each with a height, into build/dashboard-screens/[name].png. */
fun Rule.drawPanels(name: String, look: Look, vararg panels: Triple<Panel, List<Frame>, Dp>, isExpanded: Boolean = false, window: TimeWindow = TimeWindow(NOW - 6 * HOUR, NOW)) {
    setContent {
        Themed(look) {
            Column(Modifier.background(MaterialTheme.colorScheme.surface).padding(8.dp)) {
                panels.forEach { (panel, frames, height) ->
                    val type = PANEL_TYPES.getValue(panel.type)
                    Surface(Modifier.padding(4.dp), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                        Column {
                            Text(panel.title, Modifier.padding(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 4.dp), style = MaterialTheme.typography.titleSmall)
                            Box(Modifier.fillMaxWidth().height(height).padding(if (type.isFullBleed) 0.dp else 12.dp)) {
                                type.view(props(panel, frames, look.isDark, isExpanded, window), Modifier.fillMaxSize())
                            }
                        }
                    }
                }
            }
        }
    }
    save(name)
}

fun Rule.save(name: String) {
    repeat(3) {
        ShadowLooper.idleMainLooper()
        waitForIdle()
    }
    val file = File("build/dashboard-screens/$name.png")
    file.parentFile!!.mkdirs()
    val image = onRoot().captureToImage().asAndroidBitmap()
    file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
}
