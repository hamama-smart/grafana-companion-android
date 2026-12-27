package io.github.yogevm15.grafana.dashboard

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.dashboard.field.DisplayField
import io.github.yogevm15.grafana.dashboard.field.DisplayValue
import io.github.yogevm15.grafana.dashboard.field.ReducedValue
import io.github.yogevm15.grafana.dashboard.field.ResolvedLink
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.model.FieldConfig
import io.github.yogevm15.grafana.dashboard.panels.PANEL_TYPES
import io.github.yogevm15.grafana.dashboard.panels.stat.BarGaugeOptions
import io.github.yogevm15.grafana.dashboard.panels.stat.BarValues
import io.github.yogevm15.grafana.dashboard.panels.stat.GaugeOptions
import io.github.yogevm15.grafana.dashboard.panels.stat.GaugeValues
import io.github.yogevm15.grafana.dashboard.panels.stat.StatOptions
import io.github.yogevm15.grafana.dashboard.panels.stat.StatValues
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private val GREEN = Color(0xFF00C853)

private fun reduced(name: String, v: Double, links: List<ResolvedLink> = emptyList(), change: Double? = null): ReducedValue {
    val show = { x: Any? -> (x as Double).let { DisplayValue(it.toString(), it, suffix = "%", color = GREEN) } }
    val field = DisplayField(numbers(name, v), name, FieldConfig(min = 0.0, max = 100.0), GREEN, show)
    return ReducedValue(name, show(v), field, links = links, change = change)
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class StatPanelsTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun greenPixels(): Int = rule.onRoot().captureToImage().asAndroidBitmap().let { image ->
        val pixels = IntArray(image.width * image.height)
        image.getPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
        pixels.count { it == GREEN.toArgb() }
    }

    @Test fun oddDataAndSizesAreDrawn() {
        val data = listOf(
            emptyList(), listOf(Frame()), series("a" to emptyList()), series("a" to listOf(null)), series("a" to listOf(Double.NaN, Double.NEGATIVE_INFINITY)),
            series("a" to listOf(5.0, 5.0, 5.0)), series("x".repeat(3000) to listOf(-1e300, 1e300)), series(*Array(1000) { "s$it" to listOf(it.toDouble()) }),
        )
        val options = listOf(
            "{}", """{"orientation":"vertical","graphMode":"area","text":{"valueSize":900,"titleSize":400,"percentSize":300},"showPercentChange":true}""",
            """{"orientation":"horizontal","displayMode":"lcd","sizing":"manual","minVizHeight":5000,"minVizWidth":5000,"textMode":"name","segmentCount":100000,"shape":"circle"}""",
            """{"orientation":7,"colorMode":[],"textMode":{},"segmentCount":"x","barWidthFactor":-4,"neutral":1e9,"shape":"gauge","showThresholdLabels":true,"text":3,"legend":{"showLegend":true},"namePlacement":"hidden"}""",
        )
        var shown by mutableStateOf(Triple("stat", 0, 0))
        var size by mutableStateOf(200 to 100)
        rule.setContent {
            Themed(Look.DARK) {
                Box(Modifier.size(size.first.dp, size.second.dp)) {
                    val (type, o, d) = shown
                    PANEL_TYPES.getValue(type).view(props(panel(type, options[o], """{"defaults":{"min":5,"max":5}}"""), data[d]), Modifier.fillMaxSize())
                }
            }
        }
        for (type in listOf("stat", "gauge", "bargauge")) for (o in options.indices) for (d in data.indices) {
            for (s in listOf(200 to 100, 0 to 0, 3 to 400, 400 to 3)) {
                size = s
                shown = Triple(type, o, d)
                rule.waitForIdle()
            }
        }
    }

    @Test fun aTapOpensTheLinks() {
        val link = ResolvedLink("Logs", "/d/logs")
        val opened = mutableListOf<String>()
        rule.setContent { Themed(Look.LIGHT) { StatValues(listOf(reduced("a", 1.0, listOf(link)), reduced("b", 2.0)), StatOptions(), false, Modifier.size(300.dp, 100.dp)) { opened += it.title } } }
        rule.onNodeWithContentDescription("a: 1.0%").performClick()
        rule.onNodeWithContentDescription("b: 2.0%").performClick()
        assertEquals(listOf("a"), opened)
    }

    @Test fun valuesAreReadOut() {
        rule.setContent {
            Themed(Look.LIGHT) {
                Column {
                    StatValues(listOf(reduced("cpu", 12.0, change = -0.25)), StatOptions(showsChange = true), false, Modifier.size(200.dp, 100.dp))
                    GaugeValues(listOf(reduced("cpu", 30.0)), GaugeOptions(), false, Modifier.size(200.dp, 100.dp))
                    BarValues(listOf(reduced("cpu", 40.0)), BarGaugeOptions(), false, Modifier.size(200.dp, 100.dp))
                }
            }
        }
        rule.onNodeWithContentDescription("12.0%, down 25%").assertExists()
        rule.onNodeWithContentDescription("30.0%, on a scale from 0.0% to 100.0%").assertExists()
        rule.onNodeWithContentDescription("cpu: 40.0%, on a scale from 0.0% to 100.0%").assertExists()
    }

    @Test fun gaugesHaveTheDefaultsOfTheirTime() {
        fun options(json: String) = GaugeOptions.of(panel("gauge", json))
        options("{}").run { assertTrue(hasGraph && hasGradient && showsThresholdMarkers); assertEquals("none", endMark) }
        options("""{"effects":{"barGlow":true}}""").run { assertTrue(hasGradient && hasBarGlow) }
        options("""{"sparkline":false,"effects":{"gradient":false}}""").run { assertTrue(!hasGraph && !hasGradient) }
        assertEquals("point", options("""{"barShape":"rounded"}""").endMark)
        assertEquals("none", options("""{"barShape":"rounded","endpointMarker":"none"}""").endMark)
    }

    @Test fun percentagesFillTheWholeGauge() {
        rule.setContent {
            Themed(Look.LIGHT) { PANEL_TYPES.getValue("gauge").view(props(panel("gauge", fieldConfig = """{"defaults":{"unit":"percent"}}"""), series("a" to listOf(20.0, 30.0))), Modifier.size(200.dp)) }
        }
        val words = rule.onNodeWithContentDescription("scale", substring = true).fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single()
        assertTrue(words, Regex("30 ?%.* 0 ?% to 100 ?%").containsMatchIn(words))
    }

    @Test fun barsDoNotGrowAgainOnTheWayBack() {
        val restoration = StateRestorationTester(rule)
        restoration.setContent {
            Themed(Look.LIGHT) { BarValues(listOf(reduced("a", 50.0)), BarGaugeOptions(displayMode = "basic", valueMode = "hidden"), false, Modifier.size(400.dp, 60.dp)) }
        }
        rule.waitForIdle()
        val grown = greenPixels()
        rule.mainClock.autoAdvance = false
        restoration.emulateSavedInstanceStateRestore()
        assertEquals(grown, greenPixels())
        assertTrue(grown > 0)
    }

    @Test fun barsGrowAndMoveOn() {
        rule.mainClock.autoAdvance = false
        var value by mutableStateOf(reduced("a", 50.0))
        rule.setContent {
            Themed(Look.LIGHT) { BarValues(listOf(value), BarGaugeOptions(displayMode = "basic", orientation = "horizontal", valueMode = "hidden"), false, Modifier.size(400.dp, 60.dp)) }
        }
        val start = greenPixels()
        rule.mainClock.advanceTimeBy(100)
        val growing = greenPixels()
        rule.mainClock.advanceTimeBy(2000)
        val half = greenPixels()
        assertTrue("$start < $growing < $half", start < growing && growing < half)
        value = reduced("a", 100.0)
        rule.mainClock.advanceTimeBy(100)
        val moving = greenPixels()
        rule.mainClock.advanceTimeBy(2000)
        val full = greenPixels()
        assertTrue("$half < $moving < $full", half <= moving && moving < full)
    }
}
