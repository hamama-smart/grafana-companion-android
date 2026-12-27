package io.github.yogevm15.grafana.dashboard

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.dashboard.Metrics.lines
import io.github.yogevm15.grafana.dashboard.Metrics.walk
import io.github.yogevm15.grafana.dashboard.field.ResolvedLink
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.model.CursorSync
import io.github.yogevm15.grafana.dashboard.model.Panel
import io.github.yogevm15.grafana.dashboard.panels.PANEL_TYPES
import io.github.yogevm15.grafana.dashboard.panels.PanelHost
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import io.github.yogevm15.grafana.dashboard.query.Annotation
import io.github.yogevm15.grafana.dashboard.query.Exemplar
import io.github.yogevm15.grafana.dashboard.query.TimeWindow
import io.github.yogevm15.grafana.dashboard.state.ChartCursor
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** What charts do when they are touched, with pictures of it in build/dashboard-screens. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class ChartTouchTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val zooms = ArrayList<Pair<Long, Long>>()
    private val opened = ArrayList<List<ResolvedLink>>()
    private val host = object : PanelHost by PanelHost.None {
        override fun zoom(from: Long, to: Long) { zooms += from to to }
        override fun openLinks(title: String, links: List<ResolvedLink>) { opened += links }
    }
    private val cursor = ChartCursor(CursorSync.TOOLTIP)

    private fun show(look: Look, vararg panels: Triple<Panel, List<Frame>, Dp>, isExpanded: Boolean = false, annotations: List<Annotation> = emptyList()) = rule.setContent {
        Themed(look) {
            Column(Modifier.background(MaterialTheme.colorScheme.surface).padding(8.dp).verticalScroll(rememberScrollState())) {
                panels.forEachIndexed { i, (panel, frames, height) ->
                    Surface(Modifier.padding(4.dp), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                        Column {
                            Text(panel.title, Modifier.padding(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 4.dp), style = MaterialTheme.typography.titleSmall)
                            Box(Modifier.fillMaxWidth().height(height).padding(12.dp).testTag("chart$i")) {
                                val own = Panel("panel-$i", i, panel.type, panel.title, options = panel.options, fieldConfig = panel.fieldConfig)
                                PANEL_TYPES.getValue(panel.type).view(props(own, frames, look.isDark, isExpanded, annotations = annotations, cursor = cursor, host = host), Modifier.fillMaxSize())
                            }
                        }
                    }
                }
            }
        }
    }

    /** Everything on the screen, with the windows above it. */
    private fun save(name: String) {
        repeat(3) { ShadowLooper.idleMainLooper(); rule.waitForIdle() }
        val whole = rule.onAllNodes(isRoot())[0].captureToImage()
        val bitmap = whole.asAndroidBitmap().copy(Bitmap.Config.ARGB_8888, true)
        for (matcher in listOf(isPopup(), isDialog())) rule.onAllNodes(matcher).let { nodes ->
            nodes.fetchSemanticsNodes().indices.forEach { i ->
                val at = nodes[i].fetchSemanticsNode().positionOnScreen
                Canvas(bitmap).drawBitmap(nodes[i].captureToImage().asAndroidBitmap(), at.x, at.y, Paint())
            }
        }
        File("build/dashboard-screens/$name.png").apply { parentFile!!.mkdirs() }.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private val requests = Triple(
        panel("timeseries", """{"tooltip":{"mode":"multi","sort":"desc"}}""", """{"defaults":{"unit":"reqps","links":[{"title":"Logs of this service","url":"/explore"}],"custom":{"showPoints":"never"}}}""", "Requests"),
        lines(*Array(12) { "service-$it" to walk(it + 10, start = 200.0 + it * 60, step = 12.0) }), 230.dp,
    )
    private val memory = Triple(
        panel("timeseries", "{}", """{"defaults":{"unit":"bytes","custom":{"fillOpacity":30,"stacking":{"mode":"normal"},"showPoints":"never"}}}""", "Memory"),
        lines(*Array(4) { "node-$it" to walk(it + 30, start = 3e9, step = 9e7) }), 230.dp,
    )

    @Test fun `a tap pins a tooltip and shows the moment on other charts`() {
        show(Look.LIGHT, requests, memory)
        rule.onNodeWithTag("chart0").performTouchInput { down(Offset(width * 0.4f, height * 0.3f)); up() }
        save("touch-tooltip")
        assertEquals("panel-0", cursor.source)
        assertTrue(cursor.time!! in NOW - 6 * HOUR..NOW)
        rule.onNodeWithText("Logs of this service").performClick()
        assertEquals("/explore", opened.single().single().url)
        rule.onNodeWithTag("chart0").performTouchInput { down(Offset(width * 0.4f, height * 0.3f)); up() }
        rule.waitForIdle()
        assertNull(cursor.time)
    }

    @Test fun `a sideways drag moves the crosshair`() {
        show(Look.DARK, memory, requests)
        rule.onNodeWithTag("chart0").performTouchInput {
            down(Offset(width * 0.5f, height * 0.4f))
            repeat(10) { moveBy(Offset(20f, 0f)) }
        }
        val first = cursor.time!!
        rule.onNodeWithTag("chart0").performTouchInput { repeat(5) { moveBy(Offset(20f, 3f)) } }
        assertTrue(cursor.time!! > first)
        save("touch-drag")
    }

    @Test fun `scrolling the page is not a touch of the chart`() {
        show(Look.LIGHT, requests, memory, requests, memory)
        rule.onNodeWithTag("chart0").performTouchInput {
            down(center)
            repeat(10) { moveBy(Offset(4f, -30f)) }
            up()
        }
        rule.waitForIdle()
        assertNull(cursor.time)
    }

    @Test fun `two fingers zoom into a part`() {
        show(Look.LIGHT, requests)
        rule.onNodeWithTag("chart0").performTouchInput { pinch(center - Offset(50f, 0f), center - Offset(200f, 0f), center + Offset(50f, 0f), center + Offset(200f, 0f)) }
        rule.waitForIdle()
        val (from, to) = zooms.single()
        assertTrue(from > NOW - 6 * HOUR && to < NOW && to - from < 4 * HOUR)
    }

    @Test fun `zooming the big chart waits for a button`() {
        show(Look.BLUE_DARK, Triple(requests.first, requests.second, 640.dp), isExpanded = true)
        rule.onNodeWithTag("chart0").performTouchInput { pinch(center - Offset(50f, 0f), center - Offset(200f, 0f), center + Offset(50f, 0f), center + Offset(200f, 0f)) }
        save("touch-zoomed")
        assertTrue(zooms.isEmpty())
        rule.onNodeWithText("Use this time range").performClick()
        assertEquals(1, zooms.size)
    }

    @Test fun `annotations tell what happened`() {
        val annotations = listOf(
            Annotation(NOW - 4 * HOUR, NOW - 4 * HOUR, "Deployment", "Version <b>2.4.1</b> by <a href=\"https://example.org\">the pipeline</a>", listOf("deploy", "production"), "blue", "Deploys"),
            Annotation(NOW - 2 * HOUR, NOW - HOUR, null, "Maintenance of the database", listOf("planned"), "orange", "Work"),
        )
        show(Look.LIGHT, memory, annotations = annotations)
        rule.onNodeWithTag("chart0").performTouchInput { down(Offset(width * 0.42f, height - 56.dp.toPx())); up() }
        save("touch-annotation")
        rule.onNodeWithText("Deployment").assertExists()
    }

    @Test fun `an exemplar tells about its request`() {
        val exemplars = List(200) { i ->
            val at = NOW - 6 * HOUR + i % 25 * 15 * 60_000L
            Annotation(at, at, null, "", emptyList(), null, "", exemplar = Exemplar(i / 25 * 1.7e9, listOf("traceID" to "4bf92f3577b34da6a3ce929d0e0e473$i", "node" to "node-1"), listOf(ResolvedLink("Tempo", "/explore?trace=$i"))))
        }
        rule.setContent { Themed(Look.DARK) { Column { Box(Modifier.height(260.dp).padding(12.dp).testTag("chart0")) { PANEL_TYPES.getValue("timeseries").view(props(memory.first, memory.second, true, exemplars = exemplars, host = host), Modifier.fillMaxSize()) } } } }
        save("touch-exemplars")
        // They are everywhere, so any tap finds one.
        rule.onNodeWithTag("chart0").performTouchInput { down(Offset(width * 0.55f, height * 0.4f)); up() }
        save("touch-exemplar")
        rule.onNodeWithText("Tempo").performClick()
        assertEquals("Tempo", opened.single().single().title)
    }

    @Test fun `annotations open on state timelines and heatmaps too`() {
        val annotations = listOf(Annotation(NOW - 3 * HOUR, NOW - 3 * HOUR, "Deployment", "Version 2", emptyList(), "blue", "Deploys"))
        val states = panel("state-timeline") to listOf(Frame(fields = listOf(times(6), texts("api", "up", "up", "down", "up", "up", "down"))))
        val buckets = panel("heatmap") to listOf(Frame(fields = listOf(times(20)) + listOf(1, 2, 5).map { b -> Field("$b", FieldType.NUMBER, List(20) { (it * b % 7).toDouble() }) }))
        var now by mutableStateOf(states)
        rule.setContent { Themed(Look.LIGHT) { Column { Box(Modifier.height(240.dp).testTag("chart0")) { PANEL_TYPES.getValue(now.first.type).view(props(now.first, now.second, annotations = annotations, host = host), Modifier.fillMaxSize()) } } } }
        for (one in listOf(states, buckets)) {
            now = one
            save("touch-${one.first.type}")
            for (x in 48..60 step 3) if (runCatching { rule.onNodeWithText("Deployment").assertExists() }.isFailure) {
                rule.onNodeWithTag("chart0").performTouchInput { down(Offset(width * x / 100f, height - 48.dp.toPx())); up() }
                rule.waitForIdle()
            }
            save("touch-${one.first.type}-mark")
            rule.onNodeWithText("Deployment").assertExists()
        }
    }

    @Test fun `the legend isolates a series and opens as a whole`() {
        show(Look.LIGHT, requests)
        rule.onNodeWithText("service-1", useUnmergedTree = true).performClick()
        save("touch-isolated")
        rule.onNodeWithText("service-1", useUnmergedTree = true).performClick()
        rule.onNodeWithText("more", substring = true).performClick()
        save("touch-legend")
    }

    @Test fun `all hidden series come back at once`() {
        show(Look.LIGHT, Triple(panel("timeseries"), lines(*Array(12) { "service-$it" to walk(it) }), 220.dp))
        for (name in listOf("service-0", "service-1")) rule.onNodeWithText(name).performTouchInput { longClick() }
        save("touch-hidden-two")
        rule.onAllNodes(hasStateDescription("Hidden")).assertCountEquals(2)
        rule.onNodeWithText("+", substring = true).performClick()
        rule.onNodeWithText("Show all").performClick()
        rule.waitForIdle()
        rule.onAllNodes(hasStateDescription("Hidden")).assertCountEquals(0)
    }

    @Test @Config(sdk = [35], qualifiers = "iw-rIL-ldrtl-w411dp-h891dp-xhdpi") fun `candles say their prices`() {
        val close = walk(77, 48, start = 120.0, step = 4.0)
        val frame = Frame(
            fields = listOf(
                times(48), Field("open", FieldType.NUMBER, close.map { it - 1 }), Field("high", FieldType.NUMBER, close.map { it + 2 }), Field("low", FieldType.NUMBER, close.map { it - 2 }),
                Field("close", FieldType.NUMBER, close), Field("volume", FieldType.NUMBER, walk(78, 48, start = 4000.0, step = 900.0)),
            ),
        )
        show(Look.BLUE_LIGHT, Triple(panel("candlestick", fieldConfig = """{"defaults":{"unit":"currencyUSD"}}""", title = "ETH"), listOf(frame), 260.dp))
        rule.onNodeWithTag("chart0").performTouchInput { down(Offset(width * 0.6f, height * 0.3f)); up() }
        save("touch-candles")
        rule.onNodeWithText("+0.9", substring = true).assertExists()
    }

    @Test fun `new data glides in and keeps the crosshair`() {
        val values = walk(5, 300, start = 50.0, step = 3.0)
        fun at(end: Long, from: Int) = listOf(Frame(fields = listOf(times(240, end - 6 * HOUR, end), Field("CPU", FieldType.NUMBER, values.subList(from, from + 240)))))
        val panel = panel("timeseries", "{}", """{"defaults":{"unit":"percent","custom":{"fillOpacity":15}}}""", "CPU")
        val minute = 6 * HOUR / 239
        var now by mutableStateOf(props(panel, at(NOW, 0), cursor = cursor))
        rule.setContent { Themed(Look.LIGHT) { Box(Modifier.height(240.dp).padding(12.dp).testTag("chart0")) { PANEL_TYPES.getValue("timeseries").view(now, Modifier.fillMaxSize()) } } }
        rule.onNodeWithTag("chart0").performTouchInput { down(Offset(width * 0.7f, height * 0.4f)); up() }
        rule.waitForIdle()
        val before = cursor.time!!
        rule.mainClock.autoAdvance = false
        val later = NOW + minute * 20
        now = props(panel, at(later, 20), cursor = cursor, window = TimeWindow(later - 6 * HOUR, later))
        rule.mainClock.advanceTimeBy(100)
        rule.mainClock.autoAdvance = true
        save("touch-refreshed")
        assertEquals(before, cursor.time)
    }

    @Test fun `no line stays on other charts when a refresh closes a tooltip`() {
        fun at(end: Long) = mapOf(
            "state-timeline" to listOf(Frame(fields = listOf(times(6, end - 6 * HOUR, end), texts("api", "up", "up", "down", "up", "up", "down")))),
            "heatmap" to listOf(Frame(fields = listOf(times(20, end - 6 * HOUR, end)) + listOf(1, 2, 5).map { b -> Field("$b", FieldType.NUMBER, List(20) { 1.0 + it % 7 }) })),
            "xychart" to listOf(Frame(fields = listOf(Field("t", FieldType.TIME, List(20) { end - it * HOUR / 4 }.reversed()), Field("a", FieldType.NUMBER, List(20) { 5.0 })))),
        )
        val options = mapOf("xychart" to """{"mapping":"manual","series":[{"x":{"matcher":{"id":"byName","options":"t"}},"y":{"matcher":{"id":"byName","options":"a"}}}]}""")
        for (type in at(NOW).keys) {
            val panel = panel(type, options[type] ?: "{}")
            shown = props(panel, at(NOW).getValue(type), cursor = cursor)
            if (type == "state-timeline") rule.setContent {
                Themed(Look.LIGHT) { key(shown!!.panel.type) { Box(Modifier.height(240.dp).padding(12.dp).testTag("chart0")) { PANEL_TYPES.getValue(shown!!.panel.type).view(shown!!, Modifier.fillMaxSize()) } } }
            }
            save("touch-before-refresh")
            rule.onNodeWithTag("chart0").performTouchInput { down(Offset(width * 0.6f, height * 0.47f)); up() }
            rule.waitForIdle()
            assertTrue(type, cursor.time != null)
            shown = props(panel, at(NOW + 60_000).getValue(type), cursor = cursor, window = TimeWindow(NOW + 60_000 - 6 * HOUR, NOW + 60_000))
            rule.waitForIdle()
            assertNull(type, cursor.time)
        }
    }

    private var shown by mutableStateOf<PanelProps?>(null)

    @Test fun `a refresh keeps the zoom of the big chart, another time range doesn't`() {
        fun at(end: Long, span: Long) = props(
            panel("timeseries"), listOf(Frame(fields = listOf(times(100, end - span, end), Field("CPU", FieldType.NUMBER, walk(5, 100))))),
            isExpanded = true, window = TimeWindow(end - span, end), host = host,
        )
        var now by mutableStateOf(at(NOW, 6 * HOUR))
        rule.setContent { Themed(Look.LIGHT) { Box(Modifier.height(400.dp).testTag("chart0")) { PANEL_TYPES.getValue("timeseries").view(now, Modifier.fillMaxSize()) } } }
        rule.onNodeWithTag("chart0").performTouchInput { pinch(center - Offset(50f, 0f), center - Offset(200f, 0f), center + Offset(50f, 0f), center + Offset(200f, 0f)) }
        rule.onNodeWithText("Use this time range").assertExists()
        now = at(NOW + 30_000, 6 * HOUR)
        rule.onNodeWithText("Use this time range").assertExists()
        now = at(NOW, HOUR)
        rule.onNodeWithText("Use this time range").assertDoesNotExist()
    }

    private fun TouchInjectionScope.pinch(a0: Offset, a1: Offset, b0: Offset, b1: Offset) {
        down(0, a0)
        down(1, b0)
        for (i in 1..10) { updatePointerTo(0, a0 + (a1 - a0) * (i / 10f)); updatePointerTo(1, b0 + (b1 - b0) * (i / 10f)); move() }
        up(0)
        up(1)
    }
}
