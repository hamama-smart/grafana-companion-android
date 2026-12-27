package io.github.yogevm15.grafana.dashboard

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.dashboard.Metrics.lines
import io.github.yogevm15.grafana.dashboard.Metrics.walk
import io.github.yogevm15.grafana.dashboard.Metrics.wave
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.frame.earlier
import io.github.yogevm15.grafana.dashboard.model.Panel
import io.github.yogevm15.grafana.dashboard.model.QueryOptions
import io.github.yogevm15.grafana.dashboard.panels.timeseries.TimeSeriesPanel
import io.github.yogevm15.grafana.dashboard.query.Annotation
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val PHONE = "w411dp-h891dp-xhdpi"

/** Made-up metrics. */
internal object Metrics {
    /** A walk that looks like a metric. */
    fun walk(seed: Int, count: Int = 240, start: Double = 50.0, step: Double = 2.0, low: Double = 0.0): List<Double> {
        val random = Random(seed)
        var v = start
        return List(count) { v = (v + (random.nextDouble() - 0.5) * 2 * step).coerceAtLeast(low); v }
    }

    fun wave(count: Int, height: Double, middle: Double, turns: Double, phase: Double = 0.0) =
        List(count) { middle + height * sin(2 * PI * turns * it / (count - 1) + phase) }

    /** One frame for each line, called just that. */
    fun lines(vararg lines: Pair<String, List<Double?>>): List<Frame> =
        lines.map { (name, values) -> Frame(fields = listOf(times(values.size), Field(name, FieldType.NUMBER, values))) }
}

/** Looks of the time series panel to build/dashboard-screens, which imitate Grafana's own test dashboards. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = PHONE)
class TimeSeriesScreensTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun custom(json: String, rest: String = "") = """{"defaults":{$rest${if (rest.isEmpty()) "" else ","}"custom":{$json}}}"""

    private val everyday: Array<Triple<Panel, List<Frame>, Dp>> = arrayOf(
        Triple(
            panel("timeseries", """{"legend":{"calcs":["lastNotNull"]}}""", custom(""""fillOpacity":18,"gradientMode":"opacity","lineWidth":2,"showPoints":"never"""", """"unit":"percent""""), "CPU usage"),
            lines("CPU" to walk(3, step = 4.0)), 200.dp,
        ),
        Triple(
            panel("timeseries", """{"tooltip":{"mode":"multi"}}""", custom(""""lineWidth":1,"showPoints":"never"""", """"unit":"short""""), "Requests"),
            lines(*Array(5) { "GET /api/v$it/items" to walk(it + 10, start = 200.0 + it * 90, step = 12.0) }), 210.dp,
        ),
        Triple(
            panel("timeseries", """{"legend":{"displayMode":"table","calcs":["lastNotNull","mean","max"]}}""", custom(""""stacking":{"mode":"normal"},"fillOpacity":40,"lineWidth":1,"showPoints":"never"""", """"unit":"bytes""""), "Memory"),
            lines(*Array(4) { "node-$it.example.org:9100" to walk(it + 30, start = 3e9 + it * 1e9, step = 9e7) }), 260.dp,
        ),
    )

    @Test fun light() = rule.drawPanels("timeseries-light", Look.LIGHT, *everyday)
    @Test fun dark() = rule.drawPanels("timeseries-dark", Look.DARK, *everyday)
    @Test fun blueDark() = rule.drawPanels("timeseries-blue-dark", Look.BLUE_DARK, *everyday)

    @Test @Config(sdk = [35], qualifiers = "iw-rIL-ldrtl-$PHONE") fun rtl() = rule.drawPanels("timeseries-rtl", Look.BLUE_LIGHT, *everyday)

    @Test @Config(sdk = [35], qualifiers = PHONE, fontScale = 1.6f) fun largeFont() = rule.drawPanels("timeseries-large-font", Look.LIGHT, *everyday)

    @Test fun styles() = rule.drawPanels(
        "timeseries-styles", Look.LIGHT,
        Triple(panel("timeseries", "{}", custom(""""drawStyle":"bars","fillOpacity":70,"lineWidth":1"""), "Bars"), lines("jobs" to walk(4, 24, step = 20.0)), 130.dp),
        Triple(panel("timeseries", "{}", custom(""""lineInterpolation":"smooth","fillOpacity":20,"lineWidth":2"""), "Smooth with points"), lines("a" to walk(5, 14, step = 20.0), "b" to walk(6, 14, step = 20.0)), 130.dp),
        Triple(panel("timeseries", "{}", custom(""""lineInterpolation":"stepAfter","lineWidth":2,"lineStyle":{"fill":"dash","dash":[10,10]}"""), "Dashed steps"), lines("a" to walk(7, 20, step = 20.0)), 130.dp),
        Triple(panel("timeseries", "{}", custom(""""drawStyle":"points","pointSize":6"""), "Points"), lines("a" to walk(8, 60, step = 20.0), "b" to walk(9, 60, step = 20.0)), 130.dp),
    )

    @Test fun gaps() = rule.drawPanels(
        "timeseries-gaps", Look.DARK,
        Triple(panel("timeseries", "{}", custom(""""fillOpacity":15"""), "Null through all"), lines("a" to listOf(1.0, 20.0, 90.0, null, 5.0, 0.0, null, 40.0, null, null, 60.0, 61.0)), 130.dp),
        Triple(panel("timeseries", "{}", custom(""""spanNulls":true"""), "Connected"), lines("a" to listOf(1.0, 20.0, 90.0, null, 5.0, 0.0, null, 40.0, null, null, 60.0, 61.0)), 130.dp),
        Triple(
            panel("timeseries", "{}", custom(""""fillOpacity":20,"stacking":{"mode":"normal"}"""), "Stacked on nulls, both ways"),
            lines("+100" to listOf(50.0, 50.0, 50.0, 50.0, null, 50.0), "+50" to listOf(25.0, 25.0, null, 25.0, null, 25.0), "-50" to listOf(-50.0, null, -50.0, -50.0, -50.0, -50.0), "-25" to listOf(-25.0, -25.0, null, -25.0, -30.0, -25.0)), 150.dp,
        ),
        Triple(panel("timeseries", "{}", custom("", """"unit":"s""""), "One point"), listOf(Frame("x", "A", listOf(Field("Time", FieldType.TIME, listOf(NOW - 2 * HOUR)), numbers("one", 95)))), 130.dp),
    )

    @Test fun stacks() = rule.drawPanels(
        "timeseries-stacks", Look.LIGHT,
        Triple(panel("timeseries", "{}", custom(""""drawStyle":"bars","fillOpacity":80,"lineWidth":0,"barWidthFactor":0.8,"stacking":{"mode":"normal"}"""), "Stacked bars"), lines(*Array(3) { "s$it" to walk(it, 30, step = 15.0) }), 150.dp),
        Triple(panel("timeseries", "{}", custom(""""fillOpacity":60,"lineWidth":1,"stacking":{"mode":"percent"}"""), "Stacked 100%"), lines(*Array(3) { "s$it" to walk(it, 60, step = 15.0) }), 150.dp),
        Triple(
            panel(
                "timeseries", "{}",
                """{"defaults":{"unit":"bps","custom":{"fillOpacity":25,"axisLabel":"out (-) / in (+)"}}}""", "Network",
            ),
            lines("receive" to walk(21, step = 6.0).map { it * 1e6 }, "transmit" to walk(22, step = 5.0).map { it * -7e5 }), 170.dp,
        ),
    )

    @Test fun values() = rule.drawPanels(
        "timeseries-values", Look.DARK,
        Triple(panel("timeseries", "{}", custom(""""scaleDistribution":{"type":"log","log":10}"""), "Log"), lines("a" to List(100) { exp(it / 9.0) }), 130.dp),
        Triple(panel("timeseries", "{}", custom(""""scaleDistribution":{"type":"symlog","log":2}"""), "Symlog"), lines("a" to listOf(1.0, 20.0, 90.0, 30.0, 5.0, 0.0, -9.0)), 130.dp),
        Triple(panel("timeseries", "{}", custom(""""showValues":true"""), "Values"), lines("a" to walk(4, 12, step = 20.0)), 130.dp),
        Triple(panel("timeseries", "{}", custom(""""axisCenteredZero":true""", """"unit":"celsius""""), "Centered"), lines("a" to wave(100, 4.0, 2.0, 3.0)), 130.dp),
    )

    private val steps = """"thresholds":{"mode":"absolute","steps":[{"color":"green","value":null},{"color":"#EAB839","value":60},{"color":"red","value":80}]}"""

    @Test fun colors() = rule.drawPanels(
        "timeseries-colors", Look.DARK,
        Triple(panel("timeseries", "{}", custom(""""thresholdsStyle":{"mode":"line+area"},"lineWidth":2""", """$steps,"unit":"celsius""""), "Threshold lines and areas"), lines("a" to walk(41, step = 6.0)), 130.dp),
        Triple(panel("timeseries", "{}", custom(""""gradientMode":"scheme","fillOpacity":30,"lineWidth":3""", """$steps,"color":{"mode":"thresholds"}"""), "By threshold"), lines("a" to walk(41, step = 6.0)), 130.dp),
        Triple(panel("timeseries", "{}", custom(""""gradientMode":"scheme","fillOpacity":40,"lineWidth":3""", """"color":{"mode":"continuous-BlYlRd"}"""), "By value"), lines("a" to wave(200, 40.0, 50.0, 2.5)), 130.dp),
        Triple(panel("timeseries", "{}", custom(""""gradientMode":"hue","fillOpacity":40,"lineWidth":2""", """"color":{"mode":"fixed","fixedColor":"blue"}"""), "Hue"), lines("a" to walk(43, step = 6.0)), 130.dp),
    )

    @Test fun axes() = rule.drawPanels(
        "timeseries-axes", Look.LIGHT,
        Triple(
            panel(
                "timeseries", """{"legend":{"calcs":["mean","max"]}}""",
                """{"defaults":{"custom":{"showPoints":"never"}},"overrides":[{"matcher":{"id":"byName","options":"speed"},"properties":[{"id":"unit","value":"velocitykmh"},{"id":"custom.axisLabel","value":"Speed"},{"id":"custom.axisColorMode","value":"series"},{"id":"custom.lineWidth","value":2}]},
                {"matcher":{"id":"byName","options":"power"},"properties":[{"id":"unit","value":"kwatt"},{"id":"custom.axisLabel","value":"Power"},{"id":"custom.axisColorMode","value":"series"}]}]}""", "Two axes",
            ),
            lines("speed" to walk(51, step = 5.0), "power" to walk(52, start = 300.0, step = 25.0)), 210.dp,
        ),
        Triple(
            panel(
                "timeseries", """{"legend":{"showLegend":false}}""",
                """{"defaults":{"custom":{"showPoints":"never","lineWidth":0},"color":{"mode":"fixed","fixedColor":"blue"}},"overrides":[{"matcher":{"id":"byName","options":"max"},"properties":[{"id":"custom.fillBelowTo","value":"min"},{"id":"custom.fillOpacity","value":25}]},
                {"matcher":{"id":"byName","options":"mean"},"properties":[{"id":"custom.lineWidth","value":2}]}]}""", "Band between lowest and highest",
            ),
            walk(53, step = 4.0).let { m -> lines("min" to m.mapIndexed { i, v -> v - 10 - i % 7 }, "max" to m.mapIndexed { i, v -> v + 12 + i % 5 }, "mean" to m) }, 150.dp,
        ),
        Triple(
            panel("timeseries", "{}", """{"defaults":{"custom":{"fillOpacity":30}}}""", "States"),
            listOf(Frame("x", "A", listOf(times(12), Field("up", FieldType.BOOLEAN, listOf(true, true, false, false, true, true, true, false, true, true, true, true))))), 110.dp,
        ),
        Triple(
            panel("timeseries", "{}", "{}", "Texts"),
            listOf(Frame("x", "A", listOf(times(7), texts("phase", "Running", "Running", "Pending", "Failed", "Running", null, "Running")))), 120.dp,
        ),
    )

    private fun prices(count: Int): List<Frame> {
        val close = walk(77, count, start = 120.0, step = 4.0)
        val open = close.indices.map { if (it == 0) 118.0 else close[it - 1] + (it % 3 - 1) * 0.6 }
        return listOf(
            Frame(
                fields = listOf(
                    times(count), Field("open", FieldType.NUMBER, open), Field("high", FieldType.NUMBER, close.indices.map { maxOf(open[it], close[it]) + 1 + it % 4 * 0.5 }),
                    Field("low", FieldType.NUMBER, close.indices.map { minOf(open[it], close[it]) - 1 - it % 3 * 0.7 }), Field("close", FieldType.NUMBER, close),
                    Field("volume", FieldType.NUMBER, walk(78, count, start = 4000.0, step = 900.0)), Field("average", FieldType.NUMBER, close.windowed(8, partialWindows = true) { it.average() }),
                ),
            ),
        )
    }

    @Test fun candles() = rule.drawPanels(
        "candles", Look.DARK,
        Triple(panel("candlestick", """{"includeAllFields":true}""", """{"defaults":{"unit":"currencyUSD","custom":{"showPoints":"never"}},"overrides":[{"matcher":{"id":"byName","options":"volume"},"properties":[{"id":"unit","value":"short"}]}]}""", "Candles and volume"), prices(48), 260.dp),
        Triple(panel("candlestick", """{"mode":"candles","candleStyle":"ohlcbars"}""", "{}", "Bars"), prices(60), 150.dp),
        Triple(panel("candlestick", """{"mode":"candles","colorStrategy":"close-close","colors":{"up":"blue","down":"orange"}}""", "{}", "Close to close"), prices(30), 150.dp),
        Triple(panel("candlestick", """{"mode":"volume"}""", "{}", "Volume"), prices(60), 110.dp),
    )

    @Test fun trend() = rule.drawPanels(
        "trend", Look.LIGHT,
        Triple(
            panel("trend", """{"xField":"speed"}""", """{"defaults":{"custom":{"lineInterpolation":"smooth","lineWidth":2}},"overrides":[{"matcher":{"id":"byName","options":"speed"},"properties":[{"id":"unit","value":"rotrpm"}]},{"matcher":{"id":"byName","options":"power"},"properties":[{"id":"unit","value":"kwatt"}]}]}""", "Power by speed"),
            listOf(Frame(fields = listOf(Field("speed", FieldType.NUMBER, List(13) { 1000.0 + it * 500 }), Field("power", FieldType.NUMBER, List(13) { 20.0 + it * 12 - it * it * 0.4 }), Field("torque", FieldType.NUMBER, List(13) { 150.0 + 90 * sin(it / 4.0) })))), 230.dp,
        ),
        Triple(panel("trend", "{}", "{}", "Not ascending"), listOf(Frame(fields = listOf(numbers("x", 1, 5, 3), numbers("y", 1, 2, 3)))), 110.dp),
        Triple(panel("timeseries", "{}", "{}", "Outside"), listOf(Frame(fields = listOf(times(20, NOW - 40 * HOUR, NOW - 20 * HOUR), Field("a", FieldType.NUMBER, walk(1, 20))))), 130.dp),
        Triple(panel("timeseries", "{}", "{}", "No time"), listOf(Frame(fields = listOf(numbers("a", 1, 2)))), 90.dp),
    )

    @Test fun extremes() = rule.drawPanels(
        "timeseries-extremes", Look.LIGHT,
        Triple(panel("timeseries", "{}", custom(""""drawStyle":"bars","fillOpacity":100"""), "3000 bars"), lines("a" to walk(4, 3000, step = 8.0)), 110.dp),
        Triple(panel("timeseries", "{}", "{}", "Flat"), lines("a" to List(50) { 42.0 }), 100.dp),
        Triple(panel("timeseries", "{}", "{}", "Tiny"), lines("a" to walk(4, 50).map { it * 1e-9 + 1 }), 100.dp),
        Triple(panel("timeseries", "{}", """{"defaults":{"unit":"percent","decimals":0}}""", "Too few decimals"), lines("a" to walk(4, 50).map { it * 1e-5 }), 100.dp),
        Triple(panel("timeseries", "{}", "{}", "Infinite"), lines("a" to listOf(1.0, Double.POSITIVE_INFINITY, 1e300, Double.NaN, -1e300, 5.0)), 100.dp),
        Triple(panel("timeseries", "{}", "{}", "All null"), lines("a" to List(50) { null }), 100.dp),
    )

    @Test fun details() {
        val events = listOf("Deploys" to "blue", "Alerts" to "red", "Work" to "orange").flatMapIndexed { lane, (source, color) ->
            List(3) { i -> (NOW - (5 - i * 2) * HOUR + lane * 900_000).let { Annotation(it, if (lane == 2) it + HOUR else it, source, "", emptyList(), color, source) } }
        }
        val both = lines("requests" to Metrics.walk(1, 100)).map { it.copy(refId = "A") }
        val panels = listOf(
            panel("timeseries", """{"legend":{"calcs":["mean"]},"annotations":{"multiLane":true}}""", custom(""""fillOpacity":20,"axisBorderShow":true"""), "Lanes and a day before") to
                both + both.map { f -> f.copy(fields = listOf(times(100, NOW - 30 * HOUR, NOW - 24 * HOUR), f.fields[1].copy(values = Metrics.walk(2, 100)))).earlier(24 * HOUR) },
            panel("timeseries", """{"timezone":["utc","America/New_York","Asia/Tokyo"]}""", custom(""""lineStyle":{"fill":"dash","dash":[10,10]}"""), "Three time zones") to lines("a" to Metrics.walk(3, 50)),
        )
        rule.setContent {
            Themed(Look.DARK) {
                Column(Modifier.padding(8.dp)) {
                    panels.forEach { (panel, frames) ->
                        val own = Panel("p", 1, panel.type, panel.title, options = panel.options, fieldConfig = panel.fieldConfig, queryOptions = QueryOptions(timeCompare = "1d"))
                        Box(Modifier.height(260.dp).padding(12.dp)) { TimeSeriesPanel(props(own, frames, true, annotations = events.takeIf { "Lanes" in panel.title }.orEmpty()), Modifier.fillMaxSize()) }
                    }
                }
            }
        }
        rule.save("timeseries-details")
    }

    /** So much that it's prepared in the background. */
    @Test fun many() {
        val name = "timeseries-many"
        rule.drawPanels(name, Look.DARK, Triple(panel("timeseries", """{"legend":{"calcs":["max"]}}""", "{}", "200 series"), lines(*Array(200) { "pod-${it * 7919 % 1000}" to walk(it, 2000, start = it * 2.0, step = 0.6) }), 240.dp))
        repeat(12) { Thread.sleep(250); rule.waitForIdle() }
        rule.save(name)
    }

    @Test @Config(sdk = [35], qualifiers = "w1100dp-h760dp-land-mdpi")
    fun tablet() = rule.drawPanels(
        "timeseries-tablet", Look.BLUE_LIGHT,
        Triple(
            panel("timeseries", """{"legend":{"displayMode":"table","placement":"right","calcs":["lastNotNull","mean","max"],"sortBy":"Max"}}""", custom(""""showPoints":"never"""", """"unit":"bytes""""), "Memory by node"),
            lines(*Array(9) { "node-$it.example.org:9100" to walk(it + 30, start = 3e9 + it * 6e8, step = 9e7) }), 330.dp,
        ),
        Triple(panel("timeseries", """{"legend":{"placement":"right"}}""", custom(""""fillOpacity":15"""), "Requests"), lines(*Array(4) { "GET /api/v$it" to walk(it + 10, start = 200.0 + it * 60, step = 12.0) }), 200.dp),
        isExpanded = true,
    )

    @Test @Config(sdk = [35], qualifiers = "w200dp-h700dp-xhdpi")
    fun narrow() = rule.drawPanels("timeseries-narrow", Look.DARK, *everyday)
}
