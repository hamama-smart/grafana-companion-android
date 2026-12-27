package io.github.yogevm15.grafana.dashboard

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.dashboard.field.FieldEnv
import io.github.yogevm15.grafana.dashboard.field.processFields
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.frame.FrameMeta
import io.github.yogevm15.grafana.dashboard.panels.PANEL_TYPES
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import java.util.Random
import kotlin.math.pow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Bar charts, pies and histograms in cards of all sizes, to look at in build/dashboard-screens. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h1400dp-xhdpi")
class CategoryScreensTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    /** A panel in a card of [w] by [h] dp; [taps] are places on it to touch, from 0 to 1. */
    private class Card(val type: String, val frames: List<Frame>, val options: String = "{}", val config: String = "{}", val w: Int = 395, val h: Int = 240, val title: String = type, val tap: Offset? = null)

    private fun cards(name: String, look: Look, vararg cards: Card, isExpanded: Boolean = false) {
        rule.setContent {
            Themed(look) {
                FlowRow(Modifier.background(MaterialTheme.colorScheme.surface).fillMaxSize().padding(8.dp), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
                    cards.forEachIndexed { i, c ->
                        Surface(Modifier.size(c.w.dp, (c.h + 36).dp), MaterialTheme.shapes.large, MaterialTheme.colorScheme.surfaceContainerLow) {
                            Column {
                                Text(c.title, Modifier.padding(start = 12.dp, top = 10.dp), style = MaterialTheme.typography.titleSmall, maxLines = 1)
                                Box(Modifier.padding(12.dp).fillMaxSize().testTag("panel")) {
                                    val panel = panel(c.type, c.options, c.config, c.title)
                                    PANEL_TYPES.getValue(c.type).view(
                                        props(panel, c.frames, look.isDark, isExpanded).let { p ->
                                            PanelProps(p.id, panel, processFields(c.frames, panel.fieldConfig, FieldEnv(look.isDark, UTC, panelType = c.type)), p.window, UTC, p.isDark, isExpanded = isExpanded)
                                        },
                                        Modifier.fillMaxSize(),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        rule.waitForIdle()
        cards.forEachIndexed { i, c ->
            c.tap?.let { t -> rule.onAllNodesWithTag("panel")[i].performTouchInput { down(Offset(width * t.x, height * t.y)); up() } }
        }
        rule.save("category-$name")
    }

    private val cities = Frame("table", "A", listOf(texts("city", "Stockholm", "New York", "London", "Negative", "Long value"), numbers("Stat1", 10, 19, 10, 15, 15), numbers("Stat2", 15, 5, 1, -5, 10)))
    private val one = Frame("table", "A", listOf(texts("city", "Stockholm", "New York", "London", "Berlin", "Tel Aviv"), numbers("Requests", 1240, 1890, 932, 410, 1510)))
    private val eight = Frame("t", "A", listOf(texts("g", "A", "B", "C")) + listOf(listOf(10, 19, 15), listOf(15, 5, 5), listOf(8, 8, 8), listOf(3, 3, 3), listOf(4, 4, 4), listOf(12, 12, 10), listOf(14, 14, 4), listOf(1, 6, 6)).mapIndexed { i, v -> numbers("series ${i + 1}", *v.toTypedArray()) })
    private val long = Frame("t", "A", listOf(
        texts("service", *Array(9) { "production/${listOf("checkout", "payments-gateway", "catalog", "user-profile", "search-indexer", "mail", "ledger", "recommendations", "auth")[it]}" }),
        numbers("Latency", 412, 388, 240, 199, 145, 98, 61, 44, 12),
    ))
    private val hours = Frame("t", "A", listOf(times(24, NOW - 23 * HOUR), numbers("Orders", *Array(24) { 20 + (it * 37) % 50 })))
    private fun many(n: Int) = Frame("t", "A", listOf(texts("pod", *Array(n) { "pod-${it.toString(16)}-worker" }), numbers("Restarts", *Array(n) { (it * 7919) % 97 })))
    private val rooms = listOf("Cellar" to 19.4, "Guest room" to 22.8, "Porch" to 19.2, "Bedroom" to 18.0, "Living room" to 20.5).map { (n, v) -> Frame(n, "A", listOf(times(2), numbers("Value", v, v))) }
    private fun shares(vararg v: Pair<String, Number?>) = v.map { (n, x) -> Frame(n, "A", listOf(times(1), numbers("Value", x))) }
    private val skewed = shares("GET /api/dashboards" to 5210, "GET /api/search" to 2214, "POST /api/ds/query" to 1290, "GET /login" to 311, "PUT /api/user" to 92, "DELETE /api/x" to 41, "OPTIONS" to 7)
    private fun normal(n: Int, mean: Double, sd: Double, seed: Long) = Random(seed).let { r -> Array<Number?>(n) { mean + sd * r.nextGaussian() } }
    private val heights = Frame("t", "A", listOf(times(2000), numbers("height", *normal(2000, 172.0, 9.0, 1))))
    private val two = Frame("t", "A", listOf(times(800), numbers("before", *normal(800, 120.0, 20.0, 2)), numbers("after", *normal(800, 90.0, 14.0, 3))))
    private val cells = (0 until 60).map { 0.001 * 2.0.pow(it / 8.0) }.let { mins ->
        Frame("t", "A", listOf(
            Field("yMin", FieldType.NUMBER, mins), Field("yMax", FieldType.NUMBER, mins.map { it * 2.0.pow(1 / 8.0) }),
            Field("count", FieldType.NUMBER, List(60) { i -> 100 * Math.exp(-((i - 25) / 8.0).pow(2)) + if (i > 50) 12.0 else 0.0 }),
        ), FrameMeta(type = "heatmap-cells"))
    }
    private val le = Frame("t", "A", listOf(times(3)) + listOf("0.005", "0.01", "0.025", "0.05", "0.1", "0.25", "0.5", "1", "+Inf").mapIndexed { i, n -> numbers(n, 12 * i * (9 - i), 3, 4) }, FrameMeta(type = "heatmap-rows"))

    private val multi = """"tooltip":{"mode":"multi"}"""
    private val palette = """{"defaults":{"color":{"mode":"palette-classic"}}}"""

    @Test fun barsLight() = cards(
        "bars-light", Look.LIGHT,
        Card("barchart", listOf(cities), "{$multi}", tap = Offset(0.3f, 0.4f)), Card("barchart", listOf(eight), h = 260), Card("barchart", listOf(eight), """{"stacking":"normal"}""", h = 280),
    )

    @Test fun barsDark() = cards(
        "bars-dark", Look.DARK,
        Card("barchart", listOf(eight), """{"stacking":"percent"}""", tap = Offset(0.5f, 0.3f)), Card("barchart", listOf(long)), Card("barchart", listOf(hours), """{"legend":{"showLegend":false}}""", h = 220),
    )

    @Test fun barsWallpaper() = cards(
        "bars-blue", Look.BLUE_LIGHT,
        Card("barchart", listOf(one), w = 192), Card("barchart", listOf(cities), w = 192), Card("barchart", listOf(long), w = 192), Card("barchart", listOf(hours), w = 192),
        Card("barchart", listOf(one), """{"orientation":"horizontal"}""", w = 192), Card("barchart", listOf(eight), """{"stacking":"normal"}""", w = 192), Card("barchart", listOf(many(150)), h = 170),
    )

    @Test fun barsOptions() = cards(
        "bars-options", Look.BLUE_DARK,
        Card("barchart", listOf(long), """{"orientation":"vertical","xTickLabelRotation":45,"xTickLabelMaxLength":12}""", w = 395),
        Card("barchart", listOf(long), """{"orientation":"vertical"}""", w = 395, h = 200),
        Card("barchart", listOf(cities), """{"orientation":"horizontal","showValue":"always","barRadius":0.5}""", """{"defaults":{"custom":{"fillOpacity":20,"lineWidth":1}}}""", w = 192),
        Card("barchart", listOf(cities), """{"stacking":"normal"}""", """{"defaults":{"custom":{"gradientMode":"opacity","axisLabel":"requests"}}}""", w = 192),
        Card("barchart", listOf(one), "{}", """{"defaults":{"unit":"bytes","custom":{"scaleDistribution":{"type":"log","log":10},"gradientMode":"hue"}}}""", w = 192),
        Card("barchart", listOf(cities), "{}", """{"defaults":{"custom":{"axisCenteredZero":true,"thresholdsStyle":{"mode":"dashed+area"}},"thresholds":{"mode":"absolute","steps":[{"value":null,"color":"green"},{"value":10,"color":"red"}]}}}""", w = 192),
    )

    private val steps = """"thresholds":{"mode":"absolute","steps":[{"value":null,"color":"green"},{"value":900,"color":"yellow"},{"value":1500,"color":"red"}]}"""

    @Test fun barsColors() = cards(
        "bars-colors", Look.LIGHT,
        Card("barchart", listOf(one), """{"legend":{"calcs":["max","mean"]}}""", """{"defaults":{"unit":"ms","color":{"mode":"thresholds"},$steps}}""", tap = Offset(0.9f, 0.5f)),
        Card("barchart", listOf(one), "{}", """{"defaults":{"color":{"mode":"palette-classic"},"mappings":[{"type":"range","options":{"from":0,"to":1000,"result":{"text":"low","color":"blue","index":0}}},{"type":"range","options":{"from":1000,"to":5000,"result":{"color":"purple","index":1}}}]}}"""),
        Card("barchart", listOf(one), "{}", """{"defaults":{"color":{"mode":"continuous-GrYlRd"},"custom":{"gradientMode":"scheme","axisPlacement":"right"},"links":[{"title":"Open the city","url":"/d/x"}]}}""", tap = Offset(0.2f, 0.8f)),
        Card("barchart", listOf(cities), """{"colorByField":"Stat2","tooltip":{"mode":"single"}}""", """{"defaults":{"color":{"mode":"thresholds"},"thresholds":{"mode":"absolute","steps":[{"value":null,"color":"blue"},{"value":5,"color":"orange"}]}}}""", w = 192),
        Card("piechart", listOf(one), """{"reduceOptions":{"values":true},"pieType":"donut","legend":{"values":["value"]}}""", """{"defaults":{"unit":"bytes","color":{"mode":"palette-classic"},"links":[{"title":"Details","url":"/d/x"}]}}""", w = 192, tap = Offset(0.8f, 0.3f)),
        Card("histogram", listOf(two), """{"legend":{"calcs":["mean"]}}""", """{"defaults":{"unit":"ms","color":{"mode":"palette-classic"}}}""", h = 200),
    )

    @Test @Config(qualifiers = "w1280dp-h900dp-land-mdpi") fun barsTablet() = cards(
        "bars-tablet", Look.LIGHT,
        Card("barchart", listOf(cities), """{"legend":{"placement":"right"}}""", w = 620, h = 300), Card("barchart", listOf(eight), w = 620, h = 300), Card("barchart", listOf(many(60)), w = 1200, h = 300),
    )

    @Test @Config(qualifiers = "iw-w411dp-h1400dp-xhdpi", fontScale = 1.6f) fun barsHebrewLarge() = cards(
        "bars-hebrew-large", Look.DARK,
        Card("barchart", listOf(Frame("t", "A", listOf(texts("עיר", "ירושלים", "תל אביב", "חיפה", "באר שבע"), numbers("בקשות", 120, 340, 95, 60)))), tap = Offset(0.4f, 0.6f)),
        Card("piechart", rooms, """{"displayLabels":["percent"],"legend":{"values":["percent"]}}""", h = 300), Card("histogram", listOf(two)),
    )

    @Test @Config(qualifiers = "w411dp-h800dp-xhdpi") fun barsExpanded() = cards("bars-expanded", Look.LIGHT, Card("barchart", listOf(many(150)), h = 740, tap = Offset(0.5f, 0.2f)), isExpanded = true)

    @Test fun piesLight() = cards(
        "pies-light", Look.LIGHT,
        Card("piechart", rooms, """{"displayLabels":["name","percent"],"legend":{"values":["percent"],"showLegend":true}}""", h = 220),
        Card("piechart", skewed, """{"pieType":"donut","legend":{"values":["value","percent"]}}""", h = 240, tap = Offset(0.15f, 0.8f)),
        Card("piechart", skewed, """{"pieType":"donut","legend":{"values":["value","percent"]}}""", h = 400),
    )

    @Test fun piesDark() = cards(
        "pies-dark", Look.DARK,
        Card("piechart", rooms, """{"displayLabels":["name","value"],"legend":{"showLegend":false}}""", h = 240),
        Card("piechart", skewed, """{"displayLabels":["name","percent"],"legend":{"showLegend":false}}""", h = 240),
        Card("piechart", skewed, """{"pieType":"donut","displayLabels":["percent"],"legend":{"values":["percent"]}}""", w = 192, h = 260),
        Card("piechart", rooms, """{"legend":{"values":[]}}""", w = 192, h = 260, tap = Offset(0.7f, 0.3f)),
    )

    @Test fun piesOdd() = cards(
        "pies-odd", Look.BLUE_LIGHT,
        Card("piechart", shares(*Array(50) { "slice number $it" to 100 - it * 2 }), """{"displayLabels":["percent"],"legend":{"values":["value"]}}""", h = 260),
        Card("piechart", shares("only" to 5), """{"pieType":"donut"}""", w = 192), Card("piechart", shares("only" to 5), """{"displayLabels":["name"]}""", w = 192),
        Card("piechart", shares("a" to 0, "b" to 0), """{"pieType":"donut","legend":{"values":["percent"]}}""", w = 192), Card("piechart", shares("up" to 10, "down" to -5, "none" to null, "tiny" to 0.01), """{"legend":{"values":["value","percent"]}}""", w = 192),
        Card("piechart", shares("only" to 5), """{"pieType":"donut","legend":{"showLegend":false}}""", w = 120, h = 90), Card("piechart", rooms, w = 250, h = 90),
    )

    @Test @Config(qualifiers = "w1280dp-h900dp-land-mdpi") fun piesTablet() = cards(
        "pies-tablet", Look.BLUE_DARK,
        Card("piechart", skewed, """{"pieType":"donut","displayLabels":["name","percent"],"legend":{"values":["value","percent"],"placement":"right"}}""", w = 800, h = 360),
        Card("piechart", rooms, """{"displayLabels":["name"],"legend":{"values":["percent"]}}""", w = 390, h = 360), Card("piechart", skewed, """{"displayLabels":["name","value","percent"],"legend":{"showLegend":false}}""", w = 600, h = 320),
    )

    @Test fun histogramsLight() = cards(
        "histograms-light", Look.LIGHT,
        Card("histogram", listOf(heights), "{}", """{"defaults":{"unit":"lengthcm"}}""", tap = Offset(0.6f, 0.6f)), Card("histogram", listOf(two), "{$multi}"), Card("histogram", listOf(two), """{"combine":true,"bucketSize":10}""", h = 200),
        Card("histogram", listOf(cells), """{"legend":{"showLegend":false}}""", """{"defaults":{"unit":"s"}}""", h = 180),
    )

    @Test fun histogramsDark() = cards(
        "histograms-dark", Look.BLUE_DARK,
        Card("histogram", listOf(two), "{}", """{"defaults":{"custom":{"stacking":{"mode":"normal"}}}}"""), Card("histogram", listOf(two), """{"bucketCount":10}""", """{"defaults":{"custom":{"stacking":{"mode":"percent"}}}}"""),
        Card("histogram", listOf(le), w = 192), Card("histogram", listOf(heights), "{}", """{"defaults":{"custom":{"fillOpacity":30,"gradientMode":"opacity"}}}""", w = 192),
        Card("histogram", listOf(Frame("t", "A", listOf(numbers("xMin", 0, 5, 15), numbers("xMax", 5, 10, 20), numbers("count", 3, 8, 2)))), w = 192), Card("histogram", listOf(Frame("t", "A", listOf(numbers("v", 4)))), w = 192),
    )

    @Test fun oddData() {
        val nothing = Frame("t", "A", listOf(texts("a"), numbers("b")))
        val holes = Frame("t", "A", listOf(texts("a", "x", null, "z"), numbers("b", Double.NaN, Double.POSITIVE_INFINITY, null)))
        val wide = Frame("t", "A", listOf(texts("a", "x", "y")) + List(1000) { numbers("s$it", it, -it) })
        val tall = Frame("t", "A", listOf(times(100_000), numbers("v", *normal(100_000, 5.0, 2.0, 5))))
        val zeros = Frame("t", "A", listOf(texts("a", "x", "x"), numbers("b", 0, 0)))
        val types = listOf("barchart", "piechart", "histogram")
        val all = types.flatMap { t -> listOf(emptyList(), listOf(nothing), listOf(holes), listOf(wide), listOf(tall), listOf(zeros), listOf(Frame())).map { Card(t, it, w = 122, h = 80) } }
        cards("odd", Look.LIGHT, *all.toTypedArray(), Card("barchart", listOf(wide), """{"stacking":"percent"}""", w = 122, h = 80), Card("barchart", listOf(cities), w = 40, h = 20), Card("histogram", listOf(two), w = 40, h = 20), Card("piechart", rooms, w = 40, h = 20))
    }
}
