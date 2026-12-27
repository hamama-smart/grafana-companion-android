package io.github.yogevm15.grafana.dashboard

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import io.github.yogevm15.grafana.LeaveNothingBehind
import io.github.yogevm15.grafana.dashboard.load.Placed
import io.github.yogevm15.grafana.dashboard.load.PlacedPanel
import java.io.File
import kotlin.math.abs
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A panel on its way from its card to the whole screen and back, frame by frame. What isn't the panel looks from the first to the last
 * frame as it does at the end, so what differs from that is where the panel is.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-mdpi")
class MorphTest {
    @get:Rule(order = 0) val leaveNothingBehind = LeaveNothingBehind()
    @get:Rule(order = 1) val rule = createAndroidComposeRule<ComponentActivity>()

    private val controller = FakeDashboard.controller()
    private val back get() = rule.activity.onBackPressedDispatcher
    private fun table() = (FakeDashboard.rows.rows[1].content as Placed.Grid).panels.first { it.panel.type == "table" }

    private fun shot() = rule.onRoot().captureToImage().asAndroidBitmap().copy(Bitmap.Config.ARGB_8888, false)

    private fun frame(): Bitmap {
        rule.mainClock.advanceTimeByFrame()
        return shot()
    }

    private fun settle() {
        rule.mainClock.advanceTimeBy(2000)
        rule.waitForIdle()
    }

    private fun pixels(of: Bitmap) = IntArray(of.width * of.height).also { of.getPixels(it, 0, of.width, 0, 0, of.width, of.height) }

    private fun difference(a: IntArray, b: IntArray, width: Int): Rect {
        val all = Rect(width, a.size, 0, 0)
        for (i in a.indices) {
            val p = a[i]
            val q = b[i]
            if (p == q || maxOf(abs(Color.red(p) - Color.red(q)), abs(Color.green(p) - Color.green(q)), abs(Color.blue(p) - Color.blue(q))) <= 6) continue
            all.set(minOf(all.left, i % width), minOf(all.top, i / width), maxOf(all.right, i % width + 1), maxOf(all.bottom, i / width + 1))
        }
        return if (all.isEmpty) Rect() else all
    }

    /** All frames beside each other, to look at. */
    private fun save(name: String, frames: List<Bitmap>) {
        val sheet = Bitmap.createBitmap(206 * minOf(14, frames.size), 440 * ((frames.size + 13) / 14), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(sheet)
        canvas.drawColor(Color.MAGENTA)
        frames.forEachIndexed { i, f ->
            val x = i % 14 * 206
            val y = i / 14 * 440
            canvas.drawBitmap(f, null, Rect(x, y, x + 200, y + 434), Paint(Paint.FILTER_BITMAP_FLAG))
        }
        val file = File("build/dashboard-screens/morph-$name.png")
        file.parentFile!!.mkdirs()
        file.outputStream().use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Only gets smaller, evenly. For a panel that grows, [frames] are in reverse order. */
    private fun assertShrinks(name: String, frames: List<Bitmap>) {
        save(name, frames)
        val height = frames[0].height
        val end = pixels(frames.last())
        val places = frames.map { difference(pixels(it), end, it.width) }
        val told = "$name: " + places.joinToString(" ") { it.toShortString() }
        assertTrue(told, places[0].height() > height * 0.9f)
        // Parts of the bars can look like the page below them. When it has arrived, only what is inside goes on fading.
        var hasArrived = false
        for (i in 1..places.lastIndex) {
            val from = places[i - 1]
            val to = places[i]
            if (to.isEmpty) continue
            assertTrue("grows at $i, $told", to.left >= from.left - 2 && to.top >= from.top - 16 && to.right <= from.right + 2 && to.bottom <= from.bottom + 2)
            hasArrived = hasArrived || from.height() < height * 0.8f && abs(from.height() - places[i - 2].height()) < 8
            if (!hasArrived) assertTrue("jumps at $i, $told", from.bottom - to.bottom < height / 8 && to.top - from.top < height / 8)
        }
    }

    private fun gesture(vararg progress: Float) = buildList {
        fun event(p: Float) = BackEventCompat(p * 100, 400f, p, BackEventCompat.EDGE_LEFT)
        rule.runOnUiThread { back.dispatchOnBackStarted(event(0f)) }
        add(frame())
        for (p in progress) {
            rule.runOnUiThread { back.dispatchOnBackProgressed(event(p)) }
            add(frame())
        }
    }

    private fun check(name: String, panel: PlacedPanel, look: Look = Look.LIGHT, before: () -> Unit = {}, goBack: () -> List<Bitmap>) {
        rule.showDashboard(controller, look)
        before()
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        val list = shot()
        rule.runOnUiThread { controller.openPanel(panel.id) }
        assertShrinks("$name-opens", (listOf(list) + List(32) { frame() }).reversed())
        settle()
        assertShrinks("$name-closes", listOf(shot()) + goBack() + List(32) { frame() })
        assertTrue("the list is as it was", difference(pixels(list), pixels(shot()), list.width).isEmpty)
    }

    private fun button(): List<Bitmap> {
        rule.runOnUiThread { back.onBackPressed() }
        return emptyList()
    }

    private fun scrollTo(key: String) = rule.onAllNodes(hasScrollToIndexAction()).onFirst().performScrollToKey(key)

    @Test fun `a chart with the arrow`() = check("chart", FakeDashboard.requests, before = { scrollTo("row:traffic") }) {
        rule.onNodeWithContentDescription("Back").performClick()
        emptyList()
    }

    @Test fun `a chart with a gesture`() = check(
        "gesture", FakeDashboard.requests, Look.BLUE_DARK, { rule.onRoot().performTouchInput { swipeUp(startY = height * 0.8f, endY = height * 0.45f, durationMillis = 900) } },
    ) {
        gesture(0.2f, 0.4f, 0.6f, 0.8f, 1f).also {
            val end = difference(pixels(it.last()), pixels(it.first()), it[0].width)
            assertTrue("$end", !end.isEmpty)
            button()
        }
    }

    @Test fun `a small panel with a flick`() = check("flick", FakeDashboard.orders) { gesture(0.1f, 0.4f).also { button() } }

    @Test fun `a table with the button`() = check("table", table(), Look.DARK, { scrollTo("panels:${table().id}") }) { button() }

    @Test fun `a gesture only shrinks the panel a little until the finger lets go`() {
        rule.showDashboard(controller)
        rule.waitForIdle()
        val list = shot()
        rule.runOnUiThread { controller.openPanel(FakeDashboard.orders.id) }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        val open = shot()
        gesture(0.5f, 1f)
        settle()
        val place = difference(pixels(shot()), pixels(list), list.width)
        assertTrue("$place", place.height() in open.height * 3 / 4..open.height * 97 / 100)
        rule.runOnUiThread { back.dispatchOnBackCancelled() }
        settle()
        assertTrue("it's back", difference(pixels(shot()), pixels(open), open.width).isEmpty)
        button()
        assertShrinks("after-all", listOf(open) + List(32) { frame() })
    }

    @Test fun `a panel without a card fades in and out`() {
        rule.showDashboard(controller)
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        val hidden = (FakeDashboard.database.content as Placed.Grid).panels[2]
        for (id in listOf(hidden.id, null)) {
            val before = shot()
            rule.runOnUiThread { controller.openPanel(id) }
            val frames = listOf(before) + List(32) { frame() }
            save("alone-${if (id == null) "closes" else "opens"}", frames)
            val end = pixels(frames.last())
            fun distance(of: Bitmap) = pixels(of).let { p -> p.indices.step(7).sumOf { abs(Color.green(p[it]) - Color.green(end[it])).toLong() } }
            val all = frames.map(::distance)
            assertTrue("$all", all[0] > 0 && all.zipWithNext { a, b -> a - b }.all { it < all[0] * 0.5 })
            settle()
        }
    }
}
