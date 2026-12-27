package io.github.yogevm15.grafana.dashboard

import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Magnifier
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.LeaveNothingBehind
import io.github.yogevm15.grafana.dashboard.load.Placed
import io.github.yogevm15.grafana.dashboard.load.allPanels
import io.github.yogevm15.grafana.dashboard.model.Choice
import io.github.yogevm15.grafana.dashboard.query.QueryProblem
import io.github.yogevm15.grafana.dashboard.state.PanelState
import io.github.yogevm15.grafana.dashboard.ui.DashboardActions
import io.github.yogevm15.grafana.dashboard.ui.DashboardScreen
import io.github.yogevm15.grafana.dashboard.ui.LocalFieldWork
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.update
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper

/**
 * Does what no one would write down: long random sequences of touches, back gestures, new data and changes from outside, one in the
 * middle of the animations of the other. Whatever happened, the screen has to be whole and usable when everything has come to rest.
 *
 * More of them: `FUZZ=<first seed>-<last seed>` in the environment. What fails is made as short as possible, and printed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-mdpi", shadows = [NoMagnifier::class])
class DashboardFuzzTest {
    @get:Rule(order = 0) val leaveNothingBehind = LeaveNothingBehind()
    @get:Rule(order = 1) val rule = createAndroidComposeRule<ComponentActivity>()

    private enum class Kind {
        TAP, DOUBLE_TAP, HOLD, HOLD_AND_DRAG, SIDEWAYS, DOWN, UP, FLING, PINCH, BACK, BACK_START, BACK_MOVE, BACK_DONE, BACK_CANCEL,
        OPEN, CLOSE, BUTTON, DATA, LOADING, FAILED, ZOOM, ZOOM_BACK, COLLAPSE, PICK, RESIZE, REST, SHEET_BUTTON,
    }

    /** [x] and [y] are parts of the screen, [n] is anything, and [frames] pass afterwards. */
    private data class Step(val kind: Kind, val x: Float, val y: Float, val n: Int, val frames: Int)

    private val clock get() = rule.mainClock
    private var round by mutableIntStateOf(0)
    private var controller by mutableStateOf(FakeDashboard.controller())
    private var height by mutableIntStateOf(891)
    private var isGoingBack = false
    private val back get() = rule.activity.onBackPressedDispatcher

    private fun steps(seed: Int): List<Step> {
        val random = Random(seed)
        // Some kinds more often in this sequence than in others.
        val kinds = Kind.entries.flatMap { kind -> List(random.nextInt(0, 5)) { kind } } + Kind.TAP + Kind.OPEN
        return List(random.nextInt(4, 40)) {
            Step(
                kinds.random(random), random.nextFloat(), random.nextFloat(), random.nextInt(1000),
                if (random.nextInt(3) == 0) 60 else random.nextInt(0, 14),
            )
        }
    }

    private fun roots(): List<SemanticsNode> = rule.onAllNodes(isRoot()).fetchSemanticsNodes(false)
    private val SemanticsNode.view: View get() = (root as ViewRootForTest).view
    private fun View.isOnTopOf(at: Offset): Boolean {
        val place = IntArray(2).also(::getLocationOnScreen)
        return at.x >= place[0] && at.y >= place[1] && at.x < place[0] + width && at.y < place[1] + height
    }

    /** Windows above the page, as the system would find them: the ones that take every touch, and those that only hear of others. */
    private fun touch(x: Float, y: Float, what: TouchInjectionScope.(Offset) -> Unit) {
        val all = roots()
        val at = Offset(x * 410, y * height)
        for (i in all.indices.reversed()) {
            val view = all[i].view
            if (i == 0 || view.isOnTopOf(at)) return node(i, all.size)?.performTouchInput {
                val place = IntArray(2).also(view::getLocationOnScreen)
                what(at - Offset(place[0].toFloat(), place[1].toFloat()))
            }.let {}
            val now = SystemClock.uptimeMillis()
            rule.runOnUiThread { view.rootView.dispatchTouchEvent(MotionEvent.obtain(now, now, MotionEvent.ACTION_OUTSIDE, -10f, -10f, 0)) }
            rule.waitForIdle()
            if (isModal(view)) return
        }
    }

    private fun isModal(view: View) = (view.rootView.layoutParams as? WindowManager.LayoutParams)?.let { it.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE == 0 } == true

    private fun windows() = roots().drop(1).joinToString { root ->
        fun texts(node: SemanticsNode): List<String> = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + node.children.flatMap(::texts)
        (if (isModal(root.view)) "modal " else "") + texts(root).take(4)
    }

    private fun node(i: Int, of: Int): SemanticsNodeInteraction? = rule.onAllNodes(isRoot()).let { all -> if (all.fetchSemanticsNodes(false).size == of) all[i] else null }

    private fun TouchInjectionScope.drag(from: Offset, to: Offset, ms: Long) {
        down(from)
        val count = (ms / 16).toInt().coerceAtLeast(2)
        for (i in 1..count) moveTo(from + (to - from) * (i / count.toFloat()), 16)
        up()
    }

    private fun run(step: Step) {
        val panels = controller.state.value.layout!!.allPanels()
        val panel = panels[step.n % panels.size]
        val event = { p: Float -> BackEventCompat(p * 100, 400f, p, if (step.n % 2 == 0) BackEventCompat.EDGE_LEFT else BackEventCompat.EDGE_RIGHT) }
        val sign = if (step.n % 2 == 0) 1 else -1
        val far = 40f + step.n % 260
        when (step.kind) {
            Kind.TAP -> touch(step.x, step.y) { down(it); advanceEventTime(30); up() }
            Kind.DOUBLE_TAP -> touch(step.x, step.y) { down(it); advanceEventTime(30); up(); advanceEventTime(80); down(it); advanceEventTime(30); up() }
            Kind.HOLD -> touch(step.x, step.y) { down(it); advanceEventTime(700); move(); up() }
            Kind.HOLD_AND_DRAG -> touch(step.x, step.y) { down(it); advanceEventTime(700); move(); for (i in 1..10) moveBy(Offset(sign * far / 10, (step.y - 0.5f) * far / 5), 16); up() }
            Kind.SIDEWAYS -> touch(step.x, step.y) { drag(it, it + Offset(sign * far, 6f), 160) }
            Kind.DOWN -> touch(step.x, step.y) { drag(it, it + Offset(5f, far * 1.5f), 300) }
            Kind.UP -> touch(step.x, step.y) { drag(it, it - Offset(5f, far * 1.5f), 300) }
            Kind.FLING -> touch(step.x, step.y) { drag(it, it + Offset(0f, sign * far), 48) }
            Kind.PINCH -> touch(step.x, step.y) {
                down(0, it - Offset(20f, 0f)); down(1, it + Offset(20f, 0f))
                for (i in 1..8) { updatePointerBy(0, Offset(-sign * 2f, 0f)); updatePointerBy(1, Offset(sign * 2f, 2f)); move(16) }
                up(0); if (step.n % 3 == 0) moveBy(1, Offset(20f, 20f), 16); up(1)
            }
            Kind.BACK -> if (!isGoingBack) rule.runOnUiThread { if (back.hasEnabledCallbacks()) back.onBackPressed() }
            Kind.BACK_START -> if (!isGoingBack && back.hasEnabledCallbacks()) { isGoingBack = true; rule.runOnUiThread { back.dispatchOnBackStarted(event(0f)) } }
            Kind.BACK_MOVE -> if (isGoingBack) rule.runOnUiThread { back.dispatchOnBackProgressed(event(step.x)) }
            Kind.BACK_DONE -> if (isGoingBack) { isGoingBack = false; rule.runOnUiThread { back.onBackPressed() } }
            Kind.BACK_CANCEL -> if (isGoingBack) { isGoingBack = false; rule.runOnUiThread { back.dispatchOnBackCancelled() } }
            // Whatever can be tapped, in the window on top.
            Kind.BUTTON -> rule.onAllNodes(hasClickAction()).fetchSemanticsNodes(false).map { it.boundsInRoot to it.positionOnScreen }.filter { (box) -> box.width > 0 && box.height > 0 }.let { all ->
                if (all.isNotEmpty()) all[step.n * 7 % all.size].let { (box, at) -> touch((at.x + box.width / 2) / 410, (at.y + box.height / 2) / height) { down(it); advanceEventTime(30); up() } }
            }
            Kind.OPEN -> rule.runOnUiThread { controller.openPanel(panel.id) }
            Kind.CLOSE -> rule.runOnUiThread { controller.openPanel(null) }
            Kind.DATA -> rule.runOnUiThread { panels.forEach { if (it.id in controller.asked) controller.panel(it.id).value = FakeDashboard.data(it).copy(loadedAt = NOW + step.n) } }
            Kind.LOADING -> rule.runOnUiThread {
                controller.state.update { it.copy(isLoading = sign > 0) }
                controller.asked.toList().forEach { id -> controller.panel(id).update { it.copy(isLoading = sign > 0) } }
            }
            Kind.FAILED -> rule.runOnUiThread { controller.panel(panel.id).value = PanelState(problem = QueryProblem.Offline) }
            Kind.ZOOM -> rule.runOnUiThread { controller.zoom(NOW - HOUR * (1 + step.n % 5), NOW) }
            Kind.ZOOM_BACK -> rule.runOnUiThread { controller.zoomBack() }
            Kind.COLLAPSE -> rule.runOnUiThread { (controller.state.value.layout as Placed.Rows).rows.let { rows -> controller.setCollapsed(rows[step.n % rows.size].id, step.x > 0.5f) } }
            Kind.PICK -> rule.runOnUiThread {
                controller.pick("job", Choice.of("job ${step.n % 3}"))
                // Panels come and go with a variable.
                controller.state.update { it.copy(layout = if (sign > 0) FakeDashboard.rows else Placed.Rows(FakeDashboard.rows.rows.filterIndexed { i, _ -> i != 1 + step.n % 3 })) }
            }
            Kind.RESIZE -> height = if (sign > 0) 891 else 420
            Kind.REST -> Unit
            Kind.SHEET_BUTTON -> controller.state.value.let { touch(0.5f, 0.9f) { down(it); advanceEventTime(20); up() } }
        }
        repeat(step.frames) { clock.advanceTimeByFrame() }
        if (step.kind == Kind.REST) clock.advanceTimeBy(1500)
        rule.waitForIdle()
    }

    private fun rest() {
        repeat(3) {
            clock.advanceTimeBy(1200)
            ShadowLooper.idleMainLooper()
            rule.waitForIdle()
        }
    }

    private fun count(matcher: SemanticsMatcher) = rule.onAllNodes(matcher).fetchSemanticsNodes(false).size
    private fun place(): Float? = rule.onAllNodes(hasScrollToIndexAction()).fetchSemanticsNodes(false).firstOrNull()?.config?.getOrNull(SemanticsProperties.VerticalScrollAxisRange)?.value?.invoke()

    /** What is wrong with the screen, or null. */
    private fun check(): String? {
        if (isGoingBack) { isGoingBack = false; rule.runOnUiThread { back.dispatchOnBackCancelled() } }
        rule.runOnUiThread { controller.state.update { it.copy(isLoading = false) } }
        rest()
        // Whatever is open can be closed, one after the other, with a back or a touch next to it. Only a dialog may be above a sheet.
        if (roots().size > 3) return "too many windows: " + windows()
        for (i in 1..3) {
            val top = roots().drop(1).lastOrNull() ?: break
            val view = top.view.rootView
            if (isModal(top.view)) rule.runOnUiThread {
                val dialog = ShadowDialog.getLatestDialog()
                if (dialog is ComponentDialog && dialog.isShowing) dialog.onBackPressedDispatcher.onBackPressed()
                else for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) view.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_BACK))
            } else touch(0.02f, 0.003f) { down(it); up() }
            rest()
        }
        if (roots().size > 1) return "can't be closed: " + windows()
        val open = controller.state.value.openPanel?.takeIf { id -> controller.state.value.layout!!.allPanels().any { it.id == id } }
        val viewers = count(hasContentDescription("Next panel"))
        val lists = place()?.let { 1 } ?: 0
        if (open != null) {
            if (viewers != 1) return "$viewers viewers for an open panel"
            if (count(hasContentDescription("Shop overview")) > 0) return "the list is over the panel"
            val before = controller.calls.size
            tap("Refresh") ?: return "no refresh button in the viewer"
            if (controller.calls.size == before) return "the viewer's refresh button isn't reached"
            tap("Back") ?: return "no back button"
            rest()
            if (controller.state.value.openPanel != null) return "back doesn't close the panel"
        } else if (viewers != 0) return "a viewer of nothing"
        rest()
        if (count(hasContentDescription("Next panel")) > 0) return "the viewer stays"
        if (place() == null) return "no list"
        // Down first: the bar comes back.
        rule.onAllNodes(isRoot())[0].performTouchInput { drag(Offset(4f, height * 0.45f), Offset(4f, height * 0.9f), 400) }
        rest()
        // That can have been a pull at the top, or not.
        val calls = controller.calls.size
        if (count(hasContentDescription("Refresh", substring = true)) > 0) {
            tap("Refresh")
            if (controller.calls.size == calls) return "the refresh button isn't reached"
        }
        val from = place()
        rule.onAllNodes(isRoot())[0].performTouchInput { drag(Offset(4f, height * 0.8f), Offset(4f, height * 0.3f), 400) }
        rest()
        val to = place()
        if (from == to && (controller.state.value.layout as Placed.Rows).rows.any { it.id == "traffic" } && controller.state.value.collapsed["traffic"] != true) {
            rule.onAllNodes(isRoot())[0].performTouchInput { drag(Offset(4f, height * 0.3f), Offset(4f, height * 0.8f), 400) }
            rest()
            if (place() == to) return "the list doesn't scroll"
        }
        return null
    }

    private fun tap(description: String): Unit? {
        val nodes = rule.onAllNodes(hasContentDescription(description, substring = true))
        if (nodes.fetchSemanticsNodes(false).isEmpty()) return null
        val at = nodes.fetchSemanticsNodes(false).first().boundsInRoot.center
        rule.onAllNodes(isRoot())[0].performTouchInput { down(at); advanceEventTime(30); up() }
        rule.waitForIdle()
        return Unit
    }

    private fun play(steps: List<Step>): String? = try {
        rule.runOnUiThread {
            controller = FakeDashboard.controller()
            height = 891
            isGoingBack = false
            round++
        }
        rest()
        // Robolectric keeps every dialog there was, and with it the whole screen below.
        ShadowDialog.reset()
        steps.forEach(::run)
        check()
    } catch (e: Throwable) {
        if (e is OutOfMemoryError) throw e
        e.printStackTrace()
        "$e\n" + e.stackTrace.filter { "yogevm15" in it.className || "compose" in it.className }.take(12).joinToString("\n")
    }

    private fun shortest(steps: List<Step>, problem: String): List<Step> {
        var now = steps
        var size = maxOf(1, now.size / 2)
        while (size >= 1) {
            var i = 0
            while (i < now.size) {
                val less = now.subList(0, i) + now.subList(minOf(i + size, now.size), now.size)
                if (play(less)?.substringBefore('\n')?.take(30) == problem.substringBefore('\n').take(30)) now = less else i += size
            }
            size /= 2
        }
        return now
    }

    @Test fun `nothing gets stuck, whatever is done`() {
        clock.autoAdvance = false
        rule.setContent {
            Themed(Look.LIGHT) {
                CompositionLocalProvider(LocalFieldWork provides Dispatchers.Main.immediate) {
                    Box(Modifier.fillMaxWidth().requiredHeight(height.dp)) {
                        key(round) { DashboardScreen(controller, "Shop overview", "Production", true, false, DashboardActions(onAskAssistant = {}, onPin = {}), null) }
                    }
                }
            }
        }
        val range = System.getenv("FUZZ")?.split('-')?.map { it.toInt() }
        val problems = ArrayList<String>()
        val began = System.currentTimeMillis()
        for (seed in range?.let { it[0]..it[1] } ?: 1..12) {
            val steps = steps(seed)
            val problem = play(steps) ?: continue
            val short = shortest(steps, problem)
            problems += "seed $seed: $problem\n  after " + short.joinToString("\n        ")
            println("FUZZ " + problems.last())
            if (problems.size >= 8) break
        }
        println("FUZZ took ${System.currentTimeMillis() - began} ms")
        if (problems.isNotEmpty()) fail(problems.joinToString("\n\n"))
    }
}

/** The lens over a text field needs a real screen. */
@Implements(Magnifier::class)
class NoMagnifier {
    @Implementation fun show(x: Float, y: Float) = Unit
    @Implementation fun show(x: Float, y: Float, toX: Float, toY: Float) = Unit
    @Implementation fun update() = Unit
    @Implementation fun dismiss() = Unit
}
