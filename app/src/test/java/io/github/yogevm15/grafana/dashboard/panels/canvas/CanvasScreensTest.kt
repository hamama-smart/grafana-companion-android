package io.github.yogevm15.grafana.dashboard.panels.canvas

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.dashboard.Look as Theme
import io.github.yogevm15.grafana.dashboard.Themed
import io.github.yogevm15.grafana.dashboard.drawPanels
import io.github.yogevm15.grafana.dashboard.field.ResolvedLink
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.numbers
import io.github.yogevm15.grafana.dashboard.panel
import io.github.yogevm15.grafana.dashboard.panels.PanelHost
import io.github.yogevm15.grafana.dashboard.props
import io.github.yogevm15.grafana.dashboard.save
import io.github.yogevm15.grafana.dashboard.texts
import io.github.yogevm15.grafana.dashboard.times
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Pictures of a canvas in build/dashboard-screens, and that it can be touched. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class CanvasScreensTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun at(x: Int, y: Int, w: Int, h: Int, turn: Int = 0) = """"placement":{"left":$x,"top":$y,"width":$w,"height":$h,"rotation":$turn}"""
    private fun fixed(color: String) = """{"fixed":"$color"}"""
    private val house = "data:image/svg+xml,<svg viewBox='0 0 24 24'><path d='M12 3 2 12h3v8h5v-6h4v6h5v-8h3z'/></svg>"

    /** A pump station: a bit of everything. */
    private val station = """{"root":{"type":"frame","elements":[
        {"type":"text","name":"Title",${at(40, 20, 360, 40)},"config":{"text":{"fixed":"Pump station 4"},"size":28,"align":"left","color":${fixed("text")}}},
        {"type":"rectangle","name":"Tank",${at(40, 100, 180, 120)},"config":{"text":{"mode":"field","field":"level"},"size":32,"color":${fixed("#FFFFFF")}},
            "background":{"color":{"field":"level"}},"border":{"color":${fixed("dark-blue")},"width":4,"radius":16},
            "connections":[{"source":{"x":1,"y":0},"target":{"x":-1,"y":0},"targetName":"Pump","color":{"fixed":"blue"},"size":{"fixed":6},"direction":{"mode":"fixed","fixed":"forward"},"lineStyle":{"style":"dashed","animate":true}}]},
        {"type":"ellipse","name":"Pump",${at(360, 100, 160, 120)},"config":{"text":{"mode":"field","field":"state"},"size":22},"background":{"color":{"field":"state"}},
            "links":[{"title":"Manual","url":"https://example.com/pump","oneClick":true}],
            "connections":[{"source":{"x":0,"y":-1},"target":{"x":0,"y":1},"targetName":"Server","vertices":[{"x":0,"y":0.5},{"x":1,"y":0.5}],"radius":{"fixed":20},"size":{"fixed":2},"direction":"both"},
                {"source":{"x":1,"y":0},"target":{"x":-1,"y":0},"targetName":"Town","size":{"field":"flow","min":1,"max":10},"color":{"field":"flow"}}]},
        {"type":"cloud","name":"Town",${at(680, 90, 220, 130)},"config":{"text":{"fixed":"Town"},"size":24}},
        {"type":"triangle","name":"Alarm",${at(940, 110, 110, 100)},"config":{"text":{"fixed":"!"},"size":30,"valign":"bottom"},"background":{"color":${fixed("orange")}},"border":{"color":${fixed("red")},"width":3}},
        {"type":"parallelogram","name":"Log",${at(930, 300, 180, 70)},"config":{"text":{"fixed":"Archive"},"size":18},"background":{"color":${fixed("super-light-purple")}}},
        {"type":"server","name":"Database",${at(40, 280, 100, 100)},"config":{"type":"Database","statusColor":${fixed("green")},"bulbColor":${fixed("red")},"blinkRate":{"fixed":1}}},
        {"type":"server","name":"Stack",${at(170, 280, 100, 100)},"config":{"type":"Stack","statusColor":${fixed("transparent")}}},
        {"type":"server","name":"Terminal",${at(300, 280, 100, 100)},"config":{"type":"Terminal","statusColor":${fixed("semi-dark-blue")}}},
        {"type":"server","name":"Server",${at(560, 290, 100, 100)},"config":{"type":"Single","statusColor":${fixed("yellow")}}},
        {"type":"windTurbine","name":"Turbine",${at(700, 260, 100, 155)},"config":{"rpm":{"field":"flow"}}},
        {"type":"icon","name":"House",${at(820, 290, 80, 80)},"config":{"path":{"fixed":"$house"},"fill":${fixed("green")}}},
        {"type":"droneTop","name":"Drone",${at(40, 430, 110, 110)},"config":{"yawAngle":{"fixed":30},"fLeftRotorRPM":{"fixed":60}}},
        {"type":"droneFront","name":"Drone front",${at(180, 440, 130, 90)},"config":{"rollAngle":{"fixed":-12}}},
        {"type":"droneSide","name":"Drone side",${at(340, 440, 130, 90)},"config":{"pitchAngle":{"fixed":8}}},
        {"type":"button","name":"Reset",${at(520, 450, 150, 50)},"config":{"text":{"fixed":"Reset"},"size":18,"style":{"variant":"primary"},"api":{"endpoint":"https://example.com"}}},
        {"type":"text","name":"Turned",${at(1030, 420, 100, 40, 90)},"config":{"text":{"fixed":"Outlet"},"size":18},"border":{"color":${fixed("blue")},"width":2}},
        {"type":"somethingNew","name":"New",${at(720, 450, 180, 50)},"config":{"text":{"fixed":"Not known yet"}},"background":{"color":${fixed("light-blue")}}}
    ]}}"""
    private val settings = """{"defaults":{"thresholds":{"mode":"absolute","steps":[{"value":null,"color":"blue"},{"value":80,"color":"red"}]}},"overrides":[
        {"matcher":{"id":"byName","options":"level"},"properties":[{"id":"unit","value":"percent"}]},
        {"matcher":{"id":"byName","options":"flow"},"properties":[{"id":"unit","value":"rotrpm"}]},
        {"matcher":{"id":"byName","options":"state"},"properties":[{"id":"mappings","value":[{"type":"value","options":{"run":{"text":"Running","color":"green"},"off":{"text":"Stopped","color":"red"}}}]}]}]}"""
    private fun frame(level: Int = 62, state: String = "run") =
        listOf(Frame(fields = listOf(times(3), numbers("level", 20, 40, level), numbers("flow", 4, 20, 14), texts("state", "off", "off", state))))
    private val panel get() = panel("canvas", station, settings, "Pump station")

    @Test fun light() = rule.drawPanels("canvas_light", Theme.LIGHT, Triple(panel, frame(), 230.dp), Triple(panel, frame(94, "off"), 230.dp))
    @Test fun dark() = rule.drawPanels("canvas_dark", Theme.DARK, Triple(panel, frame(), 230.dp))
    @Test @Config(qualifiers = "iw-w411dp-h891dp-xhdpi", fontScale = 1.6f)
    fun hebrewLarge() = rule.drawPanels("canvas_hebrew_large", Theme.BLUE_DARK, Triple(panel, frame(), 230.dp))
    @Test @Config(qualifiers = "w1100dp-h700dp-mdpi")
    fun tablet() = rule.drawPanels("canvas_tablet", Theme.BLUE_LIGHT, Triple(panel, frame(), 600.dp))
    @Test @Config(qualifiers = "w891dp-h411dp-xhdpi")
    fun fullScreen() = rule.drawPanels("canvas_expanded", Theme.DARK, Triple(panel, frame(), 370.dp), isExpanded = true)

    private val opened = mutableListOf<ResolvedLink>()
    private val host = object : PanelHost by PanelHost.None {
        override fun openLinks(title: String, links: List<ResolvedLink>) { opened += links }
    }
    private val canvas get() = rule.onNode(hasContentDescription("Pump station 4", substring = true))

    private fun show(isExpanded: Boolean) = rule.setContent {
        Themed(Theme.LIGHT) { CanvasPanel(props(panel, frame(), isExpanded = isExpanded, host = host), Modifier.fillMaxSize()) }
    }

    /** A place of the canvas on the screen, when all of it is seen. */
    private fun androidx.compose.ui.test.TouchInjectionScope.spot(x: Float, y: Float): Offset {
        val view = planOf(rootOf(org.json.JSONObject(station)), 24, 8).view
        val scale = minOf(width / view.width, height / view.height)
        return Offset(width / 2 + (x - view.center.x) * scale, height / 2 + (y - view.center.y) * scale)
    }

    @Test fun tapsTellMoreOrOpenLinks() {
        show(isExpanded = false)
        canvas.performTouchInput { down(spot(130f, 160f)); up() }
        rule.onNodeWithText("62%").assertExists()
        rule.save("canvas_tip")
        canvas.performTouchInput { down(spot(440f, 160f)); up() }
        rule.waitForIdle()
        assertEquals(listOf("https://example.com/pump"), opened.map { it.url })
        canvas.performTouchInput { down(spot(595f, 475f)); up() }
        rule.onNodeWithText("This starts an action", substring = true).assertExists()
    }

    @Test fun zoomsOnTheWholeScreen() {
        show(isExpanded = true)
        canvas.performTouchInput {
            val at = spot(130f, 160f)
            down(at); up(); advanceEventTime(80); down(at); up()
        }
        rule.save("canvas_zoomed")
        canvas.performTouchInput { down(center); moveBy(Offset(-120f, 0f)); moveBy(Offset(-120f, 0f)); up() }
        rule.save("canvas_moved")
    }

    @Test fun valuesChange() {
        var data by mutableStateOf(frame())
        rule.setContent { Themed(Theme.LIGHT) { CanvasPanel(props(panel, data), Modifier.fillMaxSize()) } }
        rule.waitForIdle()
        data = frame(94, "off")
        rule.waitForIdle()
        canvas.assertExists()
        rule.onNode(hasContentDescription("94%", substring = true)).assertExists()
    }
}
