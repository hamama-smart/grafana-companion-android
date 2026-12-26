package io.github.yogevm15.grafana.ui

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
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
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** The whole app against a small fake server. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class AppTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val server = MockWebServer().apply { dispatcher = FakeGrafana() }
    private lateinit var vm: AppViewModel

    @Before
    fun setUp() {
        server.start()
        val application = ApplicationProvider.getApplicationContext<Application>()
        AppPreferences(application).serverUrl = server.url("/").toString().trimEnd('/')
        val api = GrafanaApiClient(SessionHttp(MemoryCookieStore("grafana_session=ok"), OkHttpClient()))
        vm = AppViewModel(application, SavedStateHandle(), api)
        rule.setContent {
            val state = vm.state.collectAsStateWithLifecycle().value
            GrafanaCompanionApp(vm, state, dark = false)
        }
        waitFor { vm.state.value.run { library != null && offersAssistant } }
    }

    @After
    fun tearDown() = server.shutdown()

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
        rule.onNodeWithText("Web servers").performClick()
        rule.waitForIdle()
        assertTrue(vm.backStack.value.current is Destination.Page)
        rule.onNodeWithContentDescription("More options").assertIsDisplayed()

        pressBack()
        tab("Browse").assertIsSelected()
        rule.onNodeWithText("Web servers").assertIsDisplayed()
        pressBack()
        rule.onNodeWithText("Orders").assertIsDisplayed()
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
    fun `an open screen follows what changes`() {
        tab("Settings").performClick()
        rule.onNodeWithText("Dark").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Dark").assertIsOn()

        tab("Browse").performClick()
        rule.onNodeWithText("Orders").performClick()
        rule.waitForIdle()
        val star = rule.onNodeWithContentDescription("Star Orders")
        star.assertIsOff().performClick()
        waitFor { vm.state.value.library!!.dashboards.any { it.uid == "b" && it.isStarred } }
        star.assertIsOn()

        val page = vm.backStack.value.current as Destination.Page
        rule.runOnUiThread { vm.onPageMoved(page.id, server.url("/d/a/web").toString(), null) }
        rule.waitForIdle()
        rule.onNodeWithText("Web servers").assertIsDisplayed()
    }
}
