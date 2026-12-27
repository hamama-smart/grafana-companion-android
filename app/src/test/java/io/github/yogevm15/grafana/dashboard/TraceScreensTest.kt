package io.github.yogevm15.grafana.dashboard

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.frame.FrameMeta
import io.github.yogevm15.grafana.dashboard.model.Panel
import io.github.yogevm15.grafana.dashboard.panels.PANEL_TYPES
import io.github.yogevm15.grafana.dashboard.panels.PanelHost
import io.github.yogevm15.grafana.dashboard.panels.trace.RowStyle
import io.github.yogevm15.grafana.dashboard.panels.trace.SpanDetails
import io.github.yogevm15.grafana.dashboard.panels.trace.Trace
import io.github.yogevm15.grafana.dashboard.panels.trace.Zoom
import io.github.yogevm15.grafana.dashboard.panels.trace.criticalPath
import io.github.yogevm15.grafana.dashboard.panels.trace.serviceColors
import io.github.yogevm15.grafana.dashboard.query.madeUpProfile
import io.github.yogevm15.grafana.dashboard.query.madeUpTrace
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val PHONE = "w411dp-h891dp-xhdpi"

/** Pictures of flame graphs and traces in build/dashboard-screens, and that they can be touched. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = PHONE)
class TraceScreensTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val profile = listOf(madeUpProfile("A", isDiff = false))
    private val diff = listOf(madeUpProfile("A", isDiff = true))
    private val trace = listOf(madeUpTrace("A", 46, NOW))
    private fun flame(options: String = "{}") = panel("flamegraph", options, title = "CPU profile")
    private fun traces(options: String = "{}") = panel("traces", options, title = "Checkout")

    private fun full(panel: Panel, frames: List<Frame>, look: Look = Look.LIGHT) = rule.setContent {
        Themed(look) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                PANEL_TYPES.getValue(panel.type).view(props(panel, frames, look.isDark, isExpanded = true), Modifier.fillMaxSize())
            }
        }
    }

    private fun tapFlame(x: Float, row: Float, isExpanded: Boolean = false) = rule.onNode(hasContentDescription("Flame graph of", substring = true))
        .performTouchInput { down(Offset(width * x, (if (isExpanded) 28 else 25) * density * (row + 0.5f))); up() }

    private fun saveWithPopup(name: String) {
        val image = rule.onAllNodes(isRoot())[0].captureToImage().asAndroidBitmap().copy(Bitmap.Config.ARGB_8888, true)
        val popup = rule.onNode(isPopup())
        val at = popup.fetchSemanticsNode().positionOnScreen
        Canvas(image).drawBitmap(popup.captureToImage().asAndroidBitmap(), at.x, at.y, Paint())
        File("build/dashboard-screens/$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun cards() = rule.drawPanels("trace-cards", Look.LIGHT, Triple(flame(), profile, 340.dp), Triple(traces(), trace, 420.dp))
    @Test fun cardsDark() = rule.drawPanels("trace-cards-dark", Look.BLUE_DARK, Triple(flame(), diff, 340.dp), Triple(traces("""{"hideHeaderDetails":true}"""), trace, 420.dp))

    @Test fun fullFlame() {
        full(flame(), profile)
        rule.save("trace-flame-full")
        tapFlame(0.3f, 4f, true)
        rule.waitForIdle()
        rule.onNodeWithText("Focus").assertIsDisplayed()
        saveWithPopup("trace-flame-tip")
        rule.onNodeWithText("Focus").performClick()
        rule.save("trace-flame-focus")
        tapFlame(0.5f, 3f, true)
        rule.onNodeWithContentDescription("Show callers and callees").performClick()
        rule.save("trace-flame-around")
    }

    @Test fun fullFlameSearch() {
        full(flame(), profile, Look.DARK)
        rule.onNode(hasSetTextAction()).performTextInput("syscall")
        rule.save("trace-flame-search")
        rule.onNodeWithText("Table").performClick()
        rule.save("trace-table-found")
    }

    @Test fun table() {
        full(flame(), profile, Look.BLUE_LIGHT)
        rule.onNodeWithText("Table").performClick()
        rule.save("trace-table")
    }

    @Test fun diffTable() {
        full(flame(), diff)
        rule.onNodeWithText("Table").performClick()
        rule.save("trace-table-diff")
    }

    @Test @Config(sdk = [35], qualifiers = "w1100dp-h700dp-land-mdpi") fun wideFlame() { full(flame(), diff, Look.DARK); rule.save("trace-flame-wide") }
    @Test @Config(sdk = [35], qualifiers = "w1100dp-h700dp-land-mdpi") fun wideTrace() { full(traces(), trace); rule.save("trace-wide") }

    @Test fun fullTrace() {
        full(traces(), trace)
        rule.save("trace-full")
        rule.onNodeWithContentDescription("Collapse all").performClick()
        rule.save("trace-collapsed")
        rule.onAllNodesWithText("GET /checkout").onFirst().assertIsDisplayed()
        rule.onNodeWithText("Errors").performClick()
        rule.save("trace-errors")
    }

    @Test fun zoomIntoTime() {
        full(traces(), trace)
        val top = rule.onNodeWithText("Critical path").fetchSemanticsNode().boundsInRoot.bottom + 40
        rule.onRoot().performTouchInput {
            down(Offset(width * 0.3f, top))
            repeat(10) { moveBy(Offset(width * 0.03f, 0f)) }
            up()
        }
        rule.waitForIdle()
        rule.save("trace-zoomed")
        rule.onNodeWithContentDescription("Show the whole time").performClick()
        rule.waitForIdle()
        rule.onAllNodesWithContentDescription("Show the whole time").assertCountEquals(0)
        rule.onAllNodesWithContentDescription("Collapse")[1].performClick()
        rule.onAllNodesWithContentDescription("Expand").assertCountEquals(1)
    }

    @Test fun pinchFlame() {
        full(flame(), profile)
        rule.onNode(hasContentDescription("Flame graph of", substring = true)).performTouchInput {
            pinch(Offset(300f, 100f), Offset(100f, 100f), Offset(400f, 100f), Offset(700f, 100f))
        }
        rule.save("trace-flame-pinched")
    }

    @Test fun nextErrorAndDetails() {
        full(traces("""{"focusedSpanId":"5b8efff798000009"}"""), trace, Look.DARK)
        rule.onNode(hasContentDescription("errors, go to the next", substring = true)).performClick()
        rule.save("trace-next-error")
    }

    @Test @Config(sdk = [35], qualifiers = "w411dp-h1500dp-xhdpi") fun details() {
        rule.setContent {
            Themed(Look.LIGHT) {
                val background = MaterialTheme.colorScheme.surfaceContainerLow
                val read = Trace.of(props(traces(), trace).frames[0])!!
                val style = RowStyle(read, serviceColors(false, background), criticalPath(read), Zoom(read.duration), false)
                Box(Modifier.background(background)) { SpanDetails(style, read.errors[0], PanelHost.None, null, {}, {}, null) }
            }
        }
        rule.save("trace-details")
    }

    @Test @Config(sdk = [35], qualifiers = "iw-ldrtl-$PHONE") fun hebrew() =
        rule.drawPanels("trace-hebrew", Look.LIGHT, Triple(flame(), profile, 340.dp), Triple(traces(), trace, 420.dp))

    @Test fun largeFont() {
        RuntimeEnvironment.setFontScale(1.6f)
        rule.drawPanels("trace-large", Look.LIGHT, Triple(flame(), profile, 340.dp), Triple(traces(), trace, 460.dp))
    }

    @Test fun nothingAndOdd() {
        val empty = Frame("t", "A", listOf(texts("spanID"), texts("traceID")))
        rule.drawPanels(
            "trace-odd", Look.LIGHT, Triple(flame(), emptyList(), 160.dp), Triple(traces(), listOf(empty), 160.dp),
            Triple(traces(), listOf(madeUpTrace("A", 1, NOW)), 200.dp),
            Triple(traces(), listOf(Frame("Traces", "A", listOf(texts("traceID", "abc"), texts("traceName", "GET /")), FrameMeta())), 200.dp),
        )
    }
}
