package io.github.yogevm15.grafana.ui

import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.core.view.children
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import io.github.yogevm15.grafana.alerts.FakeAlerts
import io.github.yogevm15.grafana.assistant.AssistantSessions
import io.github.yogevm15.grafana.dashboard.FakeDashboards
import io.github.yogevm15.grafana.dashboard.model.Dashboard
import io.github.yogevm15.grafana.data.AppPreferences
import io.github.yogevm15.grafana.data.GrafanaApiClient
import io.github.yogevm15.grafana.data.MemoryCookieStore
import io.github.yogevm15.grafana.data.SessionHttp
import io.github.yogevm15.grafana.ui.nav.Destination
import io.github.yogevm15.grafana.ui.nav.Tab
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** The whole app against a small fake server. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class AppTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val grafana = FakeGrafana()
    private val server = MockWebServer().apply { dispatcher = grafana }
    private lateinit var vm: AppViewModel
    private val alerts = FakeAlerts()
    private val dashboards = FakeDashboards { Dashboard(it, if (it == "a") "Web servers" else "Orders") }

    @Before
    fun setUp() {
        server.start()
        val application = ApplicationProvider.getApplicationContext<Application>()
        AppPreferences(application).serverUrl = server.url("/").toString().trimEnd('/')
        val api = GrafanaApiClient(SessionHttp(MemoryCookieStore("grafana_session=ok"), OkHttpClient()))
        vm = AppViewModel(application, SavedStateHandle(), api, { dashboards }, { _, _, _, _, _ -> alerts })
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

    private fun tab(name: String) = rule.onNode(isSelectable() and hasText(name))

    private fun pressBack() {
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    @Test
    fun `back returns from a dashboard to the folder and then up to home`() {
        tab("Browse").performClick()
        waitFor { vm.browse.value.result != null }
        rule.onNodeWithText("Ops").performClick()
        waitFor { rule.onAllNodes(hasText("Web servers")).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Web servers").performClick()
        rule.waitForIdle()
        assertTrue(vm.backStack.value.current is Destination.Page)
        waitFor { vm.backStack.value.pages.values.single().path.startsWith("d/a/web-servers?from=") }
        assertEquals("the app draws it itself", emptyList<WebView>(), webViews())

        pressBack()
        tab("Browse").assertIsSelected()
        rule.onNodeWithText("Web servers").assertIsDisplayed()
        pressBack()
        waitFor { rule.onNodeWithText("Orders").isDisplayed() }
        pressBack()
        tab("Home").assertIsSelected()
    }

    @Test
    fun `a search survives a visit to another tab`() {
        tab("Browse").performClick()
        rule.onNode(hasSetTextAction()).performTextInput("ord")
        waitFor { vm.browse.value.result?.dashboards?.size == 1 }
        tab("Settings").performClick()
        tab("Browse").performClick()
        rule.onNode(hasSetTextAction() and hasText("ord")).assertIsDisplayed()
        rule.onNodeWithText("Orders").assertIsDisplayed()
    }

    @Test
    fun `asking at home opens the assistant`() {
        waitFor { rule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        rule.onNode(hasSetTextAction()).performTextInput("Why is it slow?")
        rule.onNode(hasSetTextAction()).performImeAction()
        rule.waitForIdle()
        assertEquals(Tab.ASSISTANT, vm.backStack.value.currentTab)
        pressBack()
        tab("Home").assertIsSelected()
    }

    @Test
    fun `home leads to the alert rules and back`() {
        waitFor { rule.onAllNodesWithText("Disk full").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("See all rules").performClick()
        waitFor { rule.onAllNodesWithText("Needs attention").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("KubePodCrashLooping").performClick()
        rule.waitForIdle()
        assertEquals("KubePodCrashLooping", (vm.backStack.value.current as Destination.AlertRule).id.name)
        pressBack()
        rule.onNodeWithText("Needs attention").assertIsDisplayed()
        // First out of a search, then out of the list.
        rule.onNode(hasSetTextAction()).performTextInput("nodata")
        rule.waitForIdle()
        pressBack()
        assertEquals(Destination.AlertRules(), vm.backStack.value.current)
        pressBack()
        tab("Home").assertIsSelected()
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    fun `on a tablet the list stays next to the rule`() {
        rule.runOnUiThread { vm.openAlertRules() }
        waitFor { rule.onAllNodesWithText("Pick a rule").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("KubePodCrashLooping").performClick()
        waitFor { rule.onAllNodesWithText("Pick a rule").fetchSemanticsNodes().isEmpty() }
        rule.onNodeWithText("Checkout latency above 500 ms").assertIsDisplayed().performClick()
        rule.waitForIdle()
        assertEquals(3, vm.backStack.value.entries.size)
        assertEquals("latency", (vm.backStack.value.current as Destination.AlertRule).id.uid)
        rule.onNodeWithText("KubePodCrashLooping").assertIsDisplayed()
        pressBack()
        rule.onNodeWithText("Pick a rule").assertIsDisplayed()
    }

    @Test
    fun `an open screen follows what changes`() {
        tab("Settings").performClick()
        rule.onNodeWithText("Dark").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Dark").assertIsOn()

        tab("Browse").performClick()
        rule.runOnUiThread { vm.openPage("d/b", asWebPage = true) }
        waitFor { webViews().isNotEmpty() }
        val star = rule.onNodeWithContentDescription("Star Orders")
        star.assertIsOff().performClick()
        waitFor { vm.state.value.library!!.dashboards.any { it.uid == "b" && it.isStarred } }
        star.assertIsOn()

        val page = vm.backStack.value.current as Destination.Page
        rule.runOnUiThread { vm.onPageMoved(page.id, server.url("/d/a/web").toString(), null) }
        rule.waitForIdle()
        rule.onNodeWithText("Web servers").assertIsDisplayed()
    }

    private fun webViews(view: View = rule.activity.window.decorView): List<WebView> = when (view) {
        is WebView -> listOf(view)
        is ViewGroup -> view.children.flatMap { webViews(it) }.toList()
        else -> emptyList()
    }

    @Test
    fun `the first page of the sign-in lets back leave the app`() {
        vm.onSessionExpired()
        waitFor { rule.onAllNodesWithText("Sign in").fetchSemanticsNodes().isNotEmpty() }
        assertFalse(rule.activity.onBackPressedDispatcher.hasEnabledCallbacks())
        rule.onNodeWithContentDescription("Back").performClick()
        waitFor { vm.state.value.phase == Phase.CONNECT }
        rule.waitForIdle()
        pressBack()
        assertEquals(Phase.LOGIN, vm.state.value.phase)
    }

    @Test
    fun `a sign-in service opens in a frame that leads back to the form`() {
        grafana.loginSettings = """{"oauth":{"github":{"name":"GitHub"}}}"""
        vm.onSessionExpired()
        waitFor { rule.onAllNodesWithText("Continue with GitHub").fetchSemanticsNodes().isNotEmpty() }
        assertEquals("the app has its own form", emptyList<WebView>(), webViews())
        rule.onNode(hasSetTextAction() and hasText("sam")).assertExists()
        rule.onNodeWithText("Continue with GitHub").performClick()
        waitFor { webViews().isNotEmpty() }
        val page = webViews().single()
        assertEquals(server.url("/login/github").toString(), shadowOf(page).lastLoadedUrl)
        pressBack()
        rule.mainClock.advanceTimeBy(1_000)
        waitFor { shadowOf(page).wasDestroyCalled() }
        rule.onNodeWithText("Continue with GitHub").performClick()
        waitFor { webViews().any { it !== page } }
        rule.onNodeWithContentDescription("Back to sign-in").performClick()
        waitFor { rule.onNodeWithText("Continue with GitHub").isDisplayed() }

        rule.onNode(hasSetTextAction() and hasText("Password")).performTextInput("right")
        rule.onNode(hasSetTextAction() and hasText("Password")).performImeAction()
        waitFor { vm.state.value.phase == Phase.READY }
    }

    @Test
    fun `signing out ends the assistant and its web page before the chats are deleted`() {
        tab("Assistant").performClick()
        waitFor { AssistantSessions.controller != null }
        rule.runOnUiThread { vm.openWebAssistant() }
        waitFor { webViews().isNotEmpty() }
        val page = webViews().single()
        pressBack()
        tab("Settings").performClick()
        rule.onNodeWithText("Sign out").performClick()
        rule.onNodeWithText("Also delete", substring = true).performClick()
        rule.onNode(hasText("Sign out") and hasAnyAncestor(isDialog())).performClick()
        var ended: Boolean? = null
        repeat(500) {
            if (ended == null && vm.state.value.phase == Phase.LOGIN) ended = shadowOf(page).wasDestroyCalled()
            if (ended == null) {
                ShadowLooper.runMainLooperOneTask()
                Thread.sleep(2)
            }
        }
        assertEquals(true, ended)
        assertNull(AssistantSessions.controller)
    }
}
