package io.github.yogevm15.grafana.ui

import android.app.Application
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import io.github.yogevm15.grafana.LeaveNothingBehind
import io.github.yogevm15.grafana.alerts.FakeAlerts
import io.github.yogevm15.grafana.assistant.AssistantSessions
import io.github.yogevm15.grafana.dashboard.FakeDashboards
import io.github.yogevm15.grafana.dashboard.model.Dashboard
import io.github.yogevm15.grafana.dashboard.model.GridItem
import io.github.yogevm15.grafana.dashboard.model.Layout
import io.github.yogevm15.grafana.dashboard.load.arrange as arrangeAsGrafana
import io.github.yogevm15.grafana.dashboard.queryPanel
import io.github.yogevm15.grafana.data.AppPreferences
import io.github.yogevm15.grafana.data.GrafanaApiClient
import io.github.yogevm15.grafana.data.MemoryCookieStore
import io.github.yogevm15.grafana.data.SessionHttp
import io.github.yogevm15.grafana.ui.nav.Destination
import io.github.yogevm15.grafana.ui.nav.Tab
import kotlin.random.Random
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper

/** Quick fingers and long ways through the whole app. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class AppScreensTest {
    @get:Rule(order = 0) val leaveNothingBehind = LeaveNothingBehind()
    @get:Rule(order = 1) val rule = createAndroidComposeRule<ComponentActivity>()

    private val grafana = FakeGrafana()
    private val server = MockWebServer().apply { dispatcher = grafana }
    private lateinit var vm: AppViewModel
    private val dashboards = FakeDashboards { uid ->
        val panels = (1..12).map { queryPanel(it, title = "Panel $it of $uid") }
        Dashboard(
            uid, if (uid == "a") "Web servers" else "Orders", panels = panels.associateBy { it.key },
            layout = Layout.Grid(panels.mapIndexed { i, p -> GridItem(p.key, 0, i * 8, 24, 8) }),
        )
    }.apply { arranging = { dashboard, variables, span -> arrangeAsGrafana(dashboard, variables, span) } }

    @Before
    fun setUp() {
        server.start()
        val application = ApplicationProvider.getApplicationContext<Application>()
        AppPreferences(application).serverUrl = server.url("/").toString().trimEnd('/')
        val api = GrafanaApiClient(SessionHttp(MemoryCookieStore("grafana_session=ok"), OkHttpClient()))
        vm = AppViewModel(application, SavedStateHandle(), api, { dashboards }, { _, _, _, _, _ -> FakeAlerts() })
        rule.setContent {
            val state = vm.state.collectAsStateWithLifecycle().value
            GrafanaCompanionApp(vm, state, dark = false)
        }
        waitFor { vm.state.value.run { library != null && offersAssistant } }
    }

    @After
    fun tearDown() {
        rule.runOnUiThread { AssistantSessions.clear(rule.activity) }
        server.shutdown()
    }

    private fun waitFor(condition: () -> Boolean) {
        repeat(500) {
            ShadowLooper.idleMainLooper()
            rule.waitForIdle()
            if (condition()) return rule.waitForIdle()
            Thread.sleep(10)
        }
        fail("Timed out")
    }

    private fun shows(text: String) = rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    /** Taps before the screen that the first tap leads to has fully arrived. */
    private fun tapQuickly(at: List<Offset>) {
        rule.mainClock.autoAdvance = false
        at.forEach {
            rule.onRoot().performTouchInput { click(it) }
            rule.mainClock.advanceTimeBy(100)
        }
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
    }

    private fun open(uid: String) {
        rule.runOnUiThread { vm.openDashboard(uid, null) }
        waitFor { shows("Panel 1 of $uid") }
    }

    @Test
    fun `two quick taps on the back arrow go back once`() {
        open("a")
        open("b")
        val back = rule.onNodeWithContentDescription("Back").fetchSemanticsNode().boundsInRoot.center
        tapQuickly(listOf(back, back))
        assertEquals("a", (vm.backStack.value.current as? Destination.Page)?.path?.substringAfter("d/"))
        // Later taps count as always.
        tapQuickly(listOf(back))
        assertEquals(Destination.TopLevel(Tab.HOME), vm.backStack.value.current)
    }

    @Test
    fun `a dashboard is where it was when coming back from another screen`() {
        open("a")
        repeat(3) { rule.onNode(hasScrollToIndexAction()).performTouchInput { swipeUp() } }
        rule.waitForIdle()
        val seen = (1..12).filter { shows("Panel $it of a") }
        assertEquals("scrolled", false, 1 in seen)
        rule.runOnUiThread { vm.openDashboard("b", null) }
        waitFor { shows("Panel 1 of b") }
        rule.runOnUiThread { vm.back() }
        waitFor { seen.any { shows("Panel $it of a") } || shows("Panel 1 of a") }
        assertEquals(seen, (1..12).filter { shows("Panel $it of a") })
    }

    /** What a tap can reach: only what is in the dialog, sheet or menu on top, if there is one. */
    private fun reachable(): List<SemanticsNodeInteraction> {
        fun all(matcher: SemanticsMatcher) = rule.onAllNodes(hasClickAction() and isEnabled() and matcher).let { found ->
            List(found.fetchSemanticsNodes().size) { found[it] }
        }
        return all(hasAnyAncestor(isPopup())).ifEmpty { all(hasAnyAncestor(isDialog())) }.ifEmpty { all(SemanticsMatcher("anywhere") { true }) }
    }

    /** An answer of the server can take a button away between looking for it and tapping it. */
    private fun unlessGone(log: MutableList<String>, tap: () -> Unit) = try {
        tap()
    } catch (e: AssertionError) {
        if ("Can't retrieve node at index" !in e.message.orEmpty()) throw e
        rule.mainClock.autoAdvance = true
        log += "gone"
        Unit
    }

    private fun describe(node: SemanticsNodeInteraction) = node.fetchSemanticsNode().config.let { config ->
        listOf(SemanticsProperties.Text, SemanticsProperties.ContentDescription).mapNotNull { config.getOrNull(it) }.joinToString()
    }

    private fun dialog() = (ShadowDialog.getLatestDialog() as? ComponentDialog)?.takeIf { it.isShowing }

    private fun backs() = dialog()?.onBackPressedDispatcher ?: rule.activity.onBackPressedDispatcher

    @Test
    fun `nothing stays in the way after any taps and back gestures`() = (1..SEEDS).forEach { seed ->
        val random = Random(seed)
        val log = mutableListOf<String>()
        try {
            repeat(40) {
                when (random.nextInt(8)) {
                    0 -> rule.runOnUiThread { log += "back"; backs().onBackPressed() }
                    1, 2 -> {
                        // The app is left when there is nothing to go back to.
                        val dispatcher = backs()
                        if (dispatcher.hasEnabledCallbacks()) {
                            val frames = random.nextInt(3) * random.nextLong(200)
                            val isTaken = random.nextBoolean()
                            log += "gesture $frames $isTaken"
                            rule.mainClock.autoAdvance = false
                            rule.runOnUiThread { dispatcher.dispatchOnBackStarted(BackEventCompat(0f, 500f, 0f, BackEventCompat.EDGE_LEFT)) }
                            if (frames > 0) rule.mainClock.advanceTimeBy(frames)
                            repeat(random.nextInt(3)) { i ->
                                rule.runOnUiThread { dispatcher.dispatchOnBackProgressed(BackEventCompat(50f * i, 500f, 0.3f * i, BackEventCompat.EDGE_LEFT)) }
                                rule.mainClock.advanceTimeBy(32)
                            }
                            rule.runOnUiThread { if (isTaken) dispatcher.onBackPressed() else dispatcher.dispatchOnBackCancelled() }
                            rule.mainClock.autoAdvance = true
                        }
                    }
                    else -> unlessGone(log) {
                        val nodes = reachable().filter { it.isDisplayed() }.filterNot { node ->
                            val text = node.fetchSemanticsNode().config.toString()
                            // They lead out of the app, end the session, or open a text field, whose cursor never rests in a test.
                            listOf("Sign out", "Change server", "Share", "browser", "Search", "Add rule").any { it in text }
                        }
                        val node = nodes.randomOrNull(random)
                        if (node != null) {
                            log += describe(node)
                            if (random.nextInt(4) == 0) {
                                // Taps in quick succession, somewhere in between the frames.
                                rule.mainClock.autoAdvance = false
                                val at = node.fetchSemanticsNode().boundsInRoot.center
                                node.performTouchInput { click() }
                                rule.mainClock.advanceTimeBy(random.nextLong(200))
                                rule.onAllNodes(isRoot()).run { get(fetchSemanticsNodes().size - 1) }.performTouchInput { click(at) }
                                rule.mainClock.autoAdvance = true
                            } else {
                                node.performTouchInput { click() }
                            }
                        }
                    }
                }
                ShadowLooper.idleMainLooper()
                rule.waitForIdle()
            }
            log += "and home"
            var left = 60
            while (left-- > 0 && (dialog() != null || vm.backStack.value.entries.size > 1 || rule.activity.onBackPressedDispatcher.hasEnabledCallbacks())) {
                rule.runOnUiThread { backs().onBackPressed() }
                rule.waitForIdle()
            }
            assertEquals(Destination.TopLevel(Tab.HOME), vm.backStack.value.entries.single())
            rule.onNode(isSelectable() and hasText("Settings")).performTouchInput { click() }
            rule.waitForIdle()
            assertEquals(Destination.TopLevel(Tab.SETTINGS), vm.backStack.value.current)
            rule.onNode(isSelectable() and hasText("Home")).performTouchInput { click() }
            rule.waitForIdle()
        } catch (e: Throwable) {
            throw AssertionError("Seed $seed: ${e.message}\n${log.joinToString("\n")}\n${vm.backStack.value.entries}", e)
        }
    }

    private companion object {
        val SEEDS = System.getenv("SEEDS")?.toInt() ?: 3
    }
}
