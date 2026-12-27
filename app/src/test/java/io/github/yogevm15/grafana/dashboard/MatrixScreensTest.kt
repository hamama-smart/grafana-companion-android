package io.github.yogevm15.grafana.dashboard

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.dashboard.field.ResolvedLink
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.frame.FrameMeta
import io.github.yogevm15.grafana.dashboard.model.CursorSync
import io.github.yogevm15.grafana.dashboard.model.FieldConfig
import io.github.yogevm15.grafana.dashboard.model.Panel
import io.github.yogevm15.grafana.dashboard.panels.PANEL_TYPES
import io.github.yogevm15.grafana.dashboard.panels.PanelHost
import io.github.yogevm15.grafana.dashboard.query.Annotation
import io.github.yogevm15.grafana.dashboard.state.ChartCursor
import java.io.File
import java.util.Random
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val PHONE = "w411dp-h891dp-xhdpi"

/** Pictures of state timelines, status histories, heatmaps and scatter charts in build/dashboard-screens, and that they can be touched. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = PHONE)
class MatrixScreensTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    // Data

    private val thresholds = """"thresholds":{"mode":"absolute","steps":[{"value":null,"color":"green"},{"value":60,"color":"#EAB839"},{"value":80,"color":"red"}]}"""
    private val mappings = """"mappings":[{"type":"value","options":{"LOW":{"color":"blue","index":0},"NORMAL":{"color":"green","index":1},"HIGH":{"color":"orange","index":2},"CRITICAL":{"color":"red","index":3}}}]"""

    private fun walk(seed: Long, count: Int, from: Double, step: Double, low: Double = 0.0, high: Double = 100.0): List<Double?> {
        val random = Random(seed)
        var v = from
        return List(count) { v = (v + (random.nextDouble() - 0.5) * step).coerceIn(low, high); v }
    }

    private val sensors = Frame(
        "sensors", "A",
        listOf(
            times(7),
            texts("Living room", "LOW", "HIGH", "NORMAL", "NORMAL", "LOW", "NORMAL", "HIGH"),
            texts("Greenhouse", "NORMAL", "LOW", "LOW", "CRITICAL", "LOW", "NORMAL", "HIGH"),
            texts("Cellar", "NORMAL", "NORMAL", null, null, "CRITICAL", "LOW", "NORMAL"),
        ),
    )
    private val sensorPanel get() = panel(
        "state-timeline", """{"showValue":"auto","alignValue":"center","legend":{"showLegend":true}}""",
        """{"defaults":{"color":{"mode":"thresholds"},"custom":{"fillOpacity":80,"lineWidth":0},$mappings}}""", "Sensors",
    )
    /** Named as by a query's legend. */
    private fun named(vararg lines: Pair<String, List<Double?>>) = lines.map { (name, values) ->
        Frame(name, "A", listOf(times(values.size), Field("Value", FieldType.NUMBER, values, mapOf("pod" to name), FieldConfig(displayNameFromDS = name))))
    }
    private val load = named(
        "api-gateway-production-7d9f8b6c5d-x2k4j" to walk(1, 60, 50.0, 30.0), "checkout-service-production-5c6f7d8b9-abcde" to walk(2, 60, 70.0, 30.0),
        "db-0" to walk(3, 60, 30.0, 20.0),
    )
    private val loadPanel get() = panel("state-timeline", """{"mergeValues":true,"legend":{"showLegend":true}}""", """{"defaults":{"unit":"percent","color":{"mode":"thresholds"},$thresholds}}""", "CPU load")
    private fun many(count: Int) = named(*Array(count) { "pod-${it + 1}" to walk(it.toLong(), 40, 55.0, 60.0) })

    private fun history(columns: Int, rows: Int = 4) = Frame("h", "A", listOf(times(columns)) + List(rows) { Field("web-${it + 1}", FieldType.NUMBER, walk(it + 9L, columns, 60.0, 35.0)) })
    private fun historyPanel(color: String = "thresholds", options: String = """{"legend":{"showLegend":true}}""", title: String = "Status history") =
        panel("status-history", options, """{"defaults":{"decimals":0,"min":0,"max":100,"color":{"mode":"$color"},"custom":{"fillOpacity":70,"lineWidth":1},$thresholds}}""", title)

    /** Latencies as Prometheus counts them, already apart. */
    private fun buckets(columns: Int, bounds: List<String> = listOf("0.005", "0.01", "0.025", "0.05", "0.1", "0.25", "0.5", "1", "2.5", "+Inf")): Frame {
        val random = Random(5)
        return Frame(
            "latency", "A",
            listOf(times(columns)) + bounds.mapIndexed { row, le ->
                Field(le, FieldType.NUMBER, List(columns) { c ->
                    val middle = 3 + 2 * sin(c * 9.0 / columns) + if (c in columns * 6 / 10..columns * 7 / 10) 3 else 0
                    val v = 120 * exp(-(row - middle) * (row - middle) / 3) * (0.7 + random.nextDouble() * 0.6)
                    if (v < 2) 0.0 else v.toInt().toDouble()
                }, mapOf("le" to le))
            },
            FrameMeta(type = "heatmap-rows"),
        )
    }

    private fun heatPanel(color: String = """{"mode":"scheme","scheme":"Oranges","steps":64}""", more: String = "", title: String = "Request latency") =
        panel("heatmap", """{"calculate":false,"color":$color,"yAxis":{"unit":"s"},"legend":{"show":true}$more}""", title = title)

    private val noisy = List(3) { s -> Frame("s$s", "A", listOf(times(400), Field("s$s", FieldType.NUMBER, walk(s + 20L, 400, 40.0 + s * 10, 12.0)))) }

    private fun cars(): List<Frame> = listOf("USA" to 1, "Europe" to 2, "Japan" to 3).map { (name, seed) ->
        val random = Random(seed.toLong())
        val power = List(120) { 50 + random.nextGaussian().let { g -> kotlin.math.abs(g) } * (if (seed == 1) 55 else 25) }
        Frame(
            name, name.take(1),
            listOf(
                Field("Horsepower", FieldType.NUMBER, power),
                Field("mpg", FieldType.NUMBER, power.map { 48 - it / 5.5 + random.nextGaussian() * 4 }, config = FieldConfig(displayName = "Miles per gallon $name")),
                Field("Model", FieldType.STRING, List(120) { "Model $it" }),
            ),
        )
    }

    private val xyCustom = """"show":"points","pointSize":{"fixed":6},"fillOpacity":50,"pointStrokeWidth":1"""
    private fun xyPanel(options: String = """{"mapping":"auto","series":[{}],"legend":{"showLegend":true}}""", field: String = "", custom: String = xyCustom, title: String = "Power and consumption", overrides: String = "[]") =
        panel("xychart", options, """{"defaults":{"color":{"mode":"palette-classic"},$field"custom":{$custom}},"overrides":$overrides}""", title)

    private val cities: Frame get() {
        val random = Random(3)
        return Frame(
            "cities", "A",
            listOf(
                Field("Longitude", FieldType.NUMBER, List(24) { -120 + random.nextDouble() * 50 }), Field("Latitude", FieldType.NUMBER, List(24) { 26 + random.nextDouble() * 22 }),
                Field("Population", FieldType.NUMBER, List(24) { 1e5 + random.nextDouble() * 8e6 }), Field("Growth", FieldType.NUMBER, List(24) { random.nextGaussian() * 4 }),
                Field("City", FieldType.STRING, List(24) { "City $it" }),
            ),
        )
    }

    // Pictures

    @Test fun timelines() = timelines("matrix-timeline-light", Look.LIGHT)
    @Test fun timelinesDark() = timelines("matrix-timeline-dark", Look.DARK)
    @Test fun timelinesBlue() = timelines("matrix-timeline-blue", Look.BLUE_DARK)

    @Test
    @Config(qualifiers = "iw-w411dp-h891dp-xhdpi")
    fun timelinesHebrew() = timelines("matrix-timeline-rtl", Look.BLUE_LIGHT)

    private fun timelines(name: String, look: Look) =
        rule.drawPanels(name, look, Triple(sensorPanel, listOf(sensors), 220.dp), Triple(loadPanel, load, 220.dp), Triple(historyPanel(), listOf(history(14)), 210.dp))

    @Test
    fun timelinesLarge() {
        RuntimeEnvironment.setFontScale(1.8f)
        timelines("matrix-timeline-font", Look.LIGHT)
    }

    @Test
    @Config(qualifiers = "w1100dp-h800dp-land-mdpi")
    fun timelinesWide() = rule.drawPanels("matrix-timeline-wide", Look.DARK, Triple(loadPanel, load, 240.dp), Triple(historyPanel("continuous-GrYlRd"), listOf(history(30)), 320.dp))

    @Test
    fun timelineKinds() = rule.drawPanels(
        "matrix-timeline-kinds", Look.DARK,
        Triple(panel("state-timeline", "{}", """{"defaults":{"color":{"mode":"thresholds"},"custom":{"fillOpacity":20,"lineWidth":1}}}""", "Words without colors, with an end"), listOf(Frame("Channel 1", "A", listOf(
            Field("start", FieldType.TIME, listOf(NOW - 6 * HOUR, NOW - 4 * HOUR, NOW - HOUR)), Field("end", FieldType.TIME, listOf(NOW - 5 * HOUR, NOW - 2 * HOUR, null)), texts("Channel 1", "OK", "NO_DATA", "ERROR"),
        )), Frame("Channel 2", "B", listOf(times(5), Field("Channel 2", FieldType.BOOLEAN, listOf(true, false, true, true, false)))))
            , 190.dp),
        Triple(panel("state-timeline", """{"mergeValues":false}""", """{"defaults":{"color":{"mode":"continuous-GrYlRd"}}}""", "Gradual"), named("one" to walk(4, 30, 40.0, 60.0)), 170.dp),
        Triple(historyPanel("continuous-GrYlRd", title = "Many samples"), listOf(history(400, 3)), 200.dp),
        Triple(panel("state-timeline", "{}", """{"defaults":{"color":{"mode":"thresholds"},$thresholds}}""", "One series"), listOf(load[1]), 180.dp),
    )

    @Test
    fun timelineMany() = rule.drawPanels("matrix-timeline-many", Look.LIGHT, Triple(loadPanel, many(40), 300.dp), Triple(historyPanel(), listOf(history(20, 30)), 320.dp))

    @Test fun heatmaps() = heatmaps("matrix-heatmap-light", Look.LIGHT)
    @Test fun heatmapsDark() = heatmaps("matrix-heatmap-dark", Look.DARK)

    private fun heatmaps(name: String, look: Look) = rule.drawPanels(
        name, look,
        Triple(heatPanel(), listOf(buckets(36)), 250.dp),
        Triple(
            panel("heatmap", """{"calculate":true,"calculation":{"xBuckets":{"mode":"size","value":"15m"},"yBuckets":{"mode":"count","value":"12"}},"color":{"mode":"scheme","scheme":"Viridis"}}""", title = "Calculated"), noisy, 240.dp,
        ),
        Triple(heatPanel("""{"mode":"opacity","fill":"blue","exponent":0.5,"scale":"exponential"}""", ""","cellGap":2""", "Opacity"), listOf(buckets(12, listOf("1", "2", "4", "8", "16"))), 200.dp),
    )

    @Test
    fun heatmapKinds() {
        val random = Random(8)
        val cells = (0 until 60).flatMap { c -> (0 until 14).filter { random.nextInt(3) > 0 }.map { r -> Triple(NOW - 6 * HOUR + c * 360_000L, r - 8, (random.nextDouble() * 50 * exp(-(r - 7.0) * (r - 7) / 12))) } }
        val sparse = Frame(
            "cells", "A",
            listOf(
                Field("xMax", FieldType.TIME, cells.map { it.first + 360_000L }), Field("yMin", FieldType.NUMBER, cells.map { Math.pow(2.0, it.second / 2.0) }),
                Field("yMax", FieldType.NUMBER, cells.map { Math.pow(2.0, (it.second + 1) / 2.0) }), Field("count", FieldType.NUMBER, cells.map { it.third }),
            ),
            FrameMeta(type = "heatmap-cells"),
        )
        rule.drawPanels(
            "matrix-heatmap-kinds", Look.BLUE_DARK,
            Triple(heatPanel("""{"mode":"scheme","scheme":"Turbo"}""", title = "Native histogram"), listOf(sparse), 220.dp),
            Triple(heatPanel("""{"mode":"scheme","scheme":"Spectral"}""", ""","yAxis":{"reverse":true}""", "Dense"), listOf(buckets(700)), 220.dp),
            Triple(panel("heatmap", """{"color":{"scheme":"RdYlGn"}}""", title = "Names and numbers"), listOf(Frame("t", "A", listOf(numbers("x", 1, 2, 3, 5, 6), numbers("payments", 5, 9, 13, 7, 3), numbers("search", 13, 11, 4, 6, 5)))), 200.dp),
        )
    }

    @Test fun scatter() = scatter("matrix-xy-light", Look.LIGHT)
    @Test fun scatterDark() = scatter("matrix-xy-dark", Look.DARK)

    private fun scatter(name: String, look: Look) = rule.drawPanels(
        name, look,
        Triple(xyPanel(), cars(), 270.dp),
        Triple(
            xyPanel(
                """{"mapping":"manual","series":[{"frame":{"matcher":{"id":"byIndex","options":0}},"x":{"matcher":{"id":"byName","options":"Longitude"}},"y":{"matcher":{"id":"byName","options":"Latitude"}},"size":{"matcher":{"id":"byName","options":"Population"}},"color":{"matcher":{"id":"byName","options":"Growth"}}}]}""",
                custom = """"show":"points","pointSize":{"fixed":5,"min":5,"max":50},"fillOpacity":50,"pointStrokeWidth":1""", title = "Cities",
                overrides = """[{"matcher":{"id":"byName","options":"Growth"},"properties":[{"id":"color","value":{"mode":"continuous-BlYlRd"}},{"id":"decimals","value":1},{"id":"unit","value":"percent"}]}]""",
            ),
            listOf(cities), 290.dp,
        ),
    )

    @Test
    fun scatterKinds() {
        val x = List(80) { -8 + it * 0.2 }
        val functions = Frame("f", "A", listOf(Field("x", FieldType.NUMBER, x), Field("cos(x)", FieldType.NUMBER, x.map { 10 * cos(it) }), Field("x^2", FieldType.NUMBER, x.map { it * it })))
        val random = Random(4)
        val cloud = Frame("c", "A", listOf(Field("Request size", FieldType.NUMBER, List(20000) { exp(random.nextGaussian() * 2 + 9) }), Field("Duration", FieldType.NUMBER, List(20000) { exp(random.nextGaussian() - 3) })))
        rule.drawPanels(
            "matrix-xy-kinds", Look.BLUE_LIGHT,
            Triple(xyPanel(custom = """"show":"lines","lineWidth":2""", title = "Functions", overrides = """[{"matcher":{"id":"byName","options":"x^2"},"properties":[{"id":"custom.lineStyle","value":{"fill":"dash","dash":[10,10]}}]}]"""), listOf(functions), 250.dp),
            Triple(
                xyPanel(custom = """"pointSize":{"fixed":3},"fillOpacity":30,"pointStrokeWidth":0,"scaleDistribution":{"type":"log","log":10}""", title = "Logarithmic", overrides = """[{"matcher":{"id":"byName","options":"Duration"},"properties":[{"id":"unit","value":"s"}]},{"matcher":{"id":"byName","options":"Request size"},"properties":[{"id":"unit","value":"decbytes"}]}]"""),
                listOf(cloud), 260.dp,
            ),
        )
    }

    // Touching

    private fun touch(name: String, panel: Panel, frames: List<Frame>, x: Float, y: Float, cursor: ChartCursor = ChartCursor(), height: Int = 260, look: Look = Look.LIGHT, host: PanelHost = PanelHost.None, annotations: List<Annotation> = emptyList()) {
        val shown = props(panel, frames, look.isDark, cursor = cursor, host = host, annotations = annotations)
        rule.setContent {
            Themed(look) {
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerLow)) {
                    Box(Modifier.padding(16.dp).padding(bottom = (891 - 32 - height).dp).fillMaxSize()) { PANEL_TYPES.getValue(panel.type).view(shown, Modifier.fillMaxSize()) }
                }
            }
        }
        // Without a picture nothing is drawn, and only what was drawn can be touched.
        rule.save(name)
        rule.onRoot().performTouchInput { val at = Offset(x * density, y * density); down(at); up() }
        rule.waitForIdle()
        saveWithPopups(name)
    }

    /** The windows of tooltips as well. */
    private fun saveWithPopups(name: String) {
        val bitmap = rule.onAllNodes(isRoot())[0].captureToImage().asAndroidBitmap().copy(Bitmap.Config.ARGB_8888, true)
        val popups = rule.onAllNodes(isPopup())
        popups.fetchSemanticsNodes().forEachIndexed { i, node ->
            Canvas(bitmap).drawBitmap(popups[i].captureToImage().asAndroidBitmap(), node.positionOnScreen.x, node.positionOnScreen.y, Paint())
        }
        File("build/dashboard-screens/$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun touchTimeline() {
        val cursor = ChartCursor(CursorSync.CROSSHAIR)
        touch("matrix-touch-timeline", sensorPanel, listOf(sensors), 230f, 60f, cursor, annotations = listOf(Annotation(NOW - 5 * HOUR, NOW - 4 * HOUR, "Deploy", "", emptyList(), "purple", "x")))
        assertNotNull(cursor.time)
        assertEquals("panel-1", cursor.source)
        rule.onAllNodes(isRoot())[0].performTouchInput { val at = Offset(230f * density, 60f * density); down(at); up() }
        rule.waitForIdle()
        assertNull("A second tap puts it away", cursor.time)
    }

    @Test
    fun touchHistory() = touch(
        "matrix-touch-history", historyPanel(options = """{"tooltip":{"mode":"multi"}}"""), listOf(history(14)), 180f, 60f, look = Look.DARK,
    )

    @Test
    fun touchHeatmap() {
        val cursor = ChartCursor(CursorSync.CROSSHAIR)
        touch("matrix-touch-heatmap", heatPanel(more = ""","tooltip":{"mode":"single","yHistogram":true}"""), listOf(buckets(36)), 150f, 160f, cursor, height = 340)
        assertNotNull(cursor.time)
    }

    @Test
    fun touchPoint() = touch("matrix-touch-xy", xyPanel(), cars(), 150f, 120f, height = 320, look = Look.DARK)

    @Test
    fun touchLink() {
        val opened = mutableListOf<List<ResolvedLink>>()
        val host = object : PanelHost by PanelHost.None { override fun openLinks(title: String, links: List<ResolvedLink>) { opened += links } }
        touch("matrix-touch-link", panel("state-timeline", "{}", """{"defaults":{$mappings,"links":[{"title":"Runbook of this state","url":"https://example.com/x"}]}}"""), listOf(sensors), 230f, 60f, host = host)
    }

    @Test
    fun oddData() {
        val nothing = Field("v", FieldType.NUMBER, emptyList())
        val odd = listOf(
            emptyList(), listOf(Frame()), listOf(Frame(fields = listOf(Field("Time", FieldType.TIME, emptyList()), nothing))),
            listOf(Frame(fields = listOf(times(1), numbers("v", 1)))), listOf(Frame(fields = listOf(times(3), numbers("v", null, null, null)))),
            listOf(Frame(fields = listOf(times(4), numbers("v", Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, 0)))),
            listOf(Frame(fields = listOf(texts("a", "x", "y"), numbers("b", 1, 2)))), listOf(Frame(fields = listOf(numbers("a", 1, 1), numbers("b", 2, 2)))),
            listOf(Frame(fields = listOf(numbers("x", 0.0, 1e300), numbers("y", -1e300, 1e300)))),
        )
        val shown = androidx.compose.runtime.mutableStateOf(odd.first() to "heatmap")
        val size = androidx.compose.runtime.mutableStateOf(200.dp)
        rule.setContent {
            Themed(Look.LIGHT) {
                val (frames, type) = shown.value
                Box(Modifier.padding(16.dp).size(size.value)) { PANEL_TYPES.getValue(type).view(props(panel(type, if (type == "heatmap" && frames.size % 2 == 1) """{"calculate":true}""" else "{}"), frames), Modifier.fillMaxSize()) }
            }
        }
        for (type in listOf("state-timeline", "status-history", "heatmap", "xychart")) for (frames in odd) for (s in listOf(200, 30, 0)) {
            size.value = s.dp
            shown.value = frames to type
            rule.waitForIdle()
        }
    }
}
