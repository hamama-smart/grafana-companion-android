package io.github.yogevm15.grafana.dashboard

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import io.github.yogevm15.grafana.LeaveNothingBehind
import io.github.yogevm15.grafana.assistant.engine.Series
import io.github.yogevm15.grafana.assistant.ui.chart.TimeSeriesChart
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.model.Panel
import io.github.yogevm15.grafana.dashboard.panels.PANEL_TYPES
import io.github.yogevm15.grafana.dashboard.panels.geomap.TileStore
import java.time.ZoneId
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * A back gesture is seen by the panel below it as well, until the system is sure of it and takes the finger away. Nothing of a panel may
 * have moved, been picked or been felt by then.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-mdpi")
class ScreenEdgeTest {
    @get:Rule(order = 0) val leaveNothingBehind = LeaveNothingBehind()
    @get:Rule(order = 1) val rule = createAndroidComposeRule<ComponentActivity>()

    private val ticks = ArrayList<HapticFeedbackType>()
    private val haptics = object : HapticFeedback {
        override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) { ticks += hapticFeedbackType }
    }

    @Before fun noTiles() = TileStore.use(TileStore(null) { ByteArray(0) })
    @After fun realTiles() = TileStore.use(null)

    private fun shot() = rule.onAllNodes(isRoot())[0].captureToImage().asAndroidBitmap().copy(Bitmap.Config.ARGB_8888, false)

    private fun settle() = repeat(4) {
        Thread.sleep(50)
        ShadowLooper.idleMainLooper()
        rule.waitForIdle()
    }

    /** Sideways across the panel, as long as the system lets it, and then taken away. */
    private fun swipe(from: Float, y: Float) {
        rule.onNodeWithTag("panel").performTouchInput {
            down(Offset(from, y))
            repeat(8) { moveBy(Offset(if (from < 200) 12f else -12f, 0.5f), 12) }
        }
        rule.waitForIdle()
    }

    private fun check(panel: Panel, frames: List<Frame>, isExpanded: Boolean = false, y: Float = 150f, before: () -> Unit = {}) = check(y, before) {
        PANEL_TYPES.getValue(panel.type).view(props(panel, frames, isExpanded = isExpanded), Modifier.fillMaxSize())
    }

    private fun check(y: Float = 150f, before: () -> Unit = {}, content: @Composable () -> Unit) {
        rule.setContent {
            Themed(Look.LIGHT) {
                CompositionLocalProvider(LocalHapticFeedback provides haptics) {
                    Box {
                        Box(Modifier.height(320.dp).testTag("panel")) { content() }
                    }
                }
            }
        }
        settle()
        shot()
        before()
        // Only now, when all of the panel is there to hear of them.
        rule.runOnUiThread {
            ViewCompat.dispatchApplyWindowInsets(
                rule.activity.window.decorView, WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.systemGestures(), Insets.of(32, 0, 32, 0)).build(),
            )
        }
        settle()
        val still = shot()
        for (from in listOf(384f, 24f)) {
            swipe(from, y)
            rule.onNodeWithTag("panel").performTouchInput { cancel() }
            settle()
            assertTrue("moved by a swipe from $from", still.sameAs(shot()))
            assertTrue("$ticks", ticks.isEmpty())
            assertTrue("a pop-up", rule.onAllNodes(isPopup()).fetchSemanticsNodes().isEmpty())
        }
        // Further inside, it's meant.
        swipe(260f, y)
        assertFalse("nothing moves at all", still.sameAs(shot()) && rule.onAllNodes(isPopup()).fetchSemanticsNodes().isEmpty())
        rule.onNodeWithTag("panel").performTouchInput { up() }
        settle()
    }

    private val cities = listOf(Frame("t", "A", listOf(texts("city", "Oslo", "Rome", "Lima", "Bonn"), numbers("visits", 11, 22, 33, 44))))
    private val noLegend = """"legend":{"showLegend":false}"""

    @Test fun `bar chart`() = check(panel("barchart", """{"showValue":"never",$noLegend}"""), cities)
    @Test fun histogram() = check(panel("histogram", """{"bucketSize":10,$noLegend}"""), listOf(Frame("t", "A", listOf(numbers("v", 1, 12, 13, 25, 31, 44)))))
    @Test fun `pie chart`() = check(panel("piechart", """{"reduceOptions":{"values":true},$noLegend}"""), cities)
    @Test fun `time series`() = check(panel("timeseries"), series("a" to List(60) { it.toDouble() }))
    @Test fun heatmap() = check(panel("heatmap"), listOf(Frame(fields = listOf(times(20)) + listOf(1, 2, 5).map { b -> Field("$b", FieldType.NUMBER, List(20) { (it * b % 7).toDouble() }) })))
    @Test fun `state timeline`() = check(panel("state-timeline"), listOf(Frame(fields = listOf(times(6), texts("api", "up", "up", "down", "up", "up", "down")))))
    @Test fun treemap() = check(panel("marcusolsson-treemap-panel"), listOf(Frame(fields = listOf(texts("n", "one", "two", "three"), numbers("v", 5, 4, 3)))))

    @Test fun `the assistant's chart`() {
        val start = 1_798_000_000_000
        val times = LongArray(60) { start + it * 60_000L }
        var picked by mutableStateOf<Long?>(null)
        check {
            TimeSeriesChart(
                listOf(Series("a", times, DoubleArray(60) { it.toDouble() })), listOf(Color.Blue), emptySet(), times.first(), times.last(), null, null,
                stacked = false, bars = false, ZoneId.of("UTC"), { picked }, { picked = it }, Modifier.fillMaxSize(),
            )
        }
        // A tap there is still one.
        picked = null
        rule.onNodeWithTag("panel").performTouchInput { click(Offset(390f, 150f)) }
        settle()
        assertTrue("$picked", picked in times.takeLast(6))
    }

    private val places = listOf(Frame(fields = listOf(numbers("lat", 41.9, 59.9, 50.7), numbers("lon", 12.5, 10.7, 7.1), numbers("value", 1, 2, 3))))
    private val map = panel("geomap", """{"view":{"id":"fit"},"basemap":{"type":"default"},"layers":[{"type":"markers","name":"Places","location":{"mode":"auto"},"config":{}}]}""")
    @Test fun map() = check(map, places)
    @Test fun `large map`() = check(map, places, isExpanded = true)

    @Test fun `large node graph`() = check(panel("nodeGraph"), Graphs.shop(), isExpanded = true) {
        rule.waitUntil(20_000) {
            ShadowLooper.idleMainLooper()
            rule.onAllNodes(hasContentDescription("Node graph", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private val drawing = """{"root":{"type":"frame","elements":[
        {"type":"rectangle","name":"a","placement":{"left":10,"top":20,"width":200,"height":150},"config":{"text":{"fixed":"One"},"size":28},"background":{"color":{"fixed":"red"}}},
        {"type":"rectangle","name":"b","placement":{"left":250,"top":120,"width":300,"height":200},"config":{"text":{"fixed":"Two"},"size":28},"background":{"color":{"fixed":"blue"}}}]}}"""
    @Test fun `large canvas`() = check(panel("canvas", drawing), emptyList(), isExpanded = true) {
        rule.onNodeWithTag("panel").performTouchInput { doubleClick(Offset(200f, 160f)) }
    }

    @Test fun `large diagram`() = check(
        panel("jdbranham-diagram-panel", """{"content":"graph LR\nA[one] --> B[two]\nB --> C[three]"}"""), listOf(Frame(fields = listOf(times(1), numbers("one", 5)))), isExpanded = true,
    )
}
