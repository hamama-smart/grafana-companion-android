package io.github.yogevm15.grafana.ui

import android.text.BidiFormatter
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.WindowInsets
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import io.github.yogevm15.grafana.data.BrowseFilter
import io.github.yogevm15.grafana.data.BrowseIndex
import io.github.yogevm15.grafana.data.ConnectProblem
import io.github.yogevm15.grafana.data.FiringAlert
import io.github.yogevm15.grafana.data.OutsideFiring
import io.github.yogevm15.grafana.ui.components.timeAgo
import io.github.yogevm15.grafana.ui.nav.Tab
import io.github.yogevm15.grafana.ui.screens.BrowseActions
import io.github.yogevm15.grafana.ui.screens.BrowseScreen
import io.github.yogevm15.grafana.ui.screens.ConnectScreen
import io.github.yogevm15.grafana.ui.screens.HomeActions
import io.github.yogevm15.grafana.ui.screens.HomeScreen
import io.github.yogevm15.grafana.ui.screens.LoginFrame
import io.github.yogevm15.grafana.ui.screens.firstLetter
import io.github.yogevm15.grafana.ui.theme.GrafanaCompanionTheme
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** How single screens react to what changes while they are open. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class ScreensTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val timedOut = RefreshProblem.Offline(ConnectProblem.TimedOut("grafana.example.com"))
    private val saved = Fakes.ready.copy(alerts = null)
    private var state by mutableStateOf(saved)

    private fun show(content: @Composable () -> Unit) = rule.setContent { GrafanaCompanionTheme(darkTheme = false, wallpaperColors = false, content = content) }

    private fun assertOnScreen(text: String, substring: Boolean = false) {
        rule.waitForIdle()
        rule.onNodeWithText(text, substring = substring).assertIsDisplayed()
        val top = rule.onNodeWithText(text, substring = substring).getUnclippedBoundsInRoot().top
        assertTrue("$text at $top", top > 100.dp)
    }

    @Test
    fun `alerts and the notice about old data show up at the top of home`() {
        show { HomeScreen(state, HomeActions(), PaddingValues()) }
        rule.waitForIdle()
        state = saved.copy(alerts = Fakes.alerts)
        assertOnScreen("Alerts")
        assertOnScreen("Disk almost full")
        state = state.copy(refreshProblem = timedOut)
        assertOnScreen("Can't reach Grafana.", substring = true)
        assertOnScreen("didn't answer", substring = true)
    }

    @Test
    @Config(qualifiers = "w411dp-h600dp-xhdpi")
    fun `the notice about old data shows up at the top of browse`() {
        val index = BrowseIndex(Fakes.library)
        val browse = BrowseState(BrowseFilter(), index, index.browse(BrowseFilter(), emptyList()))
        show { BrowseScreen(state, browse, remember { TextFieldState() }, BrowseActions(), PaddingValues()) }
        rule.waitForIdle()
        state = saved.copy(refreshProblem = timedOut)
        assertOnScreen("Can't reach Grafana.", substring = true)
    }

    @Test
    fun `the open folder may move to another depth`() {
        val filter = BrowseFilter(folderUid = "db")
        fun browse(state: AppState) = BrowseIndex(state.library!!).let { BrowseState(filter, it, it.browse(filter, emptyList())) }
        show { BrowseScreen(state, browse(state), remember { TextFieldState() }, BrowseActions(), PaddingValues()) }
        rule.onNodeWithText("Redis").assertIsDisplayed()
        state = saved.copy(library = Fakes.library.copy(folders = Fakes.library.folders.map { if (it.uid == "db") it.copy(parentUid = null) else it }))
        rule.waitForIdle()
        rule.onNodeWithText("Redis").assertIsDisplayed()
    }

    @Test
    fun `an age goes on counting`() {
        val opened = 1_800_000_000_000
        var now by mutableLongStateOf(opened)
        rule.setContent { Text(timeAgo(opened) { now }) }
        rule.onNodeWithText("Just now").assertIsDisplayed()
        now += 12 * 60_000
        rule.mainClock.advanceTimeBy(61_000)
        rule.onNodeWithText("12 min. ago").assertIsDisplayed()
    }

    @Test
    fun `an error on the connect screen goes with the address it is about`() {
        val connected = mutableListOf<HttpUrl>()
        var connect by mutableStateOf(ConnectState())
        val guarded = ConnectProblem.GuardedBy("sso.example.com", "https://grafana.example.com/".toHttpUrl())
        show { ConnectScreen("", connect, { connect = ConnectState(problem = guarded) }, { connected += it }, {}) }
        rule.onNode(hasSetTextAction()).performTextInput("grafana.example.com")
        rule.onNodeWithText("Connect").performClick()
        rule.onNodeWithText("Sign in there").performClick()
        assertEquals(1, connected.size)
        rule.onNode(hasSetTextAction()).performTextReplacement("http://nas.local")
        rule.onNodeWithText("Sign in there").assertDoesNotExist()
        rule.onNodeWithText("Not encrypted", substring = true).assertExists()
    }

    @Test
    fun `an unencrypted server that nobody asked for has to be confirmed`() {
        val asked = mutableListOf<String>()
        var connect by mutableStateOf(ConnectState())
        val found = ConnectProblem.Unencrypted("http://nas.local:3000/".toHttpUrl(), ConnectProblem.UntrustedCertificate("nas.local"))
        show { ConnectScreen("", connect, { asked += it; connect = ConnectState(problem = found) }, {}, {}) }
        rule.onNode(hasSetTextAction()).performTextInput("nas.local")
        rule.onNodeWithText("Connect").performClick()
        rule.onNodeWithText("doesn't trust the certificate", substring = true).assertExists()
        rule.onNodeWithText("isn't encrypted. Others", substring = true).assertExists()
        rule.onNodeWithText("Connect without encryption").performClick()
        assertEquals(listOf("nas.local", "http://nas.local:3000"), asked)
    }

    @Test
    fun `only a check the user asked for covers the sign-in page`() {
        var login by mutableStateOf(LoginState(isChecking = true))
        show { LoginFrame("Sign in", "https://grafana.example.com/login", login, false, {}, {}, {}, {}, {}) { Box(Modifier.fillMaxSize()) } }
        rule.onNodeWithContentDescription("Checking").assertDoesNotExist()
        login = login.copy(byUser = true)
        rule.onNodeWithContentDescription("Checking").assertExists()
    }

    @Test
    fun `messages stay above the keyboard`() {
        val keyboard = 300
        val density = rule.activity.resources.displayMetrics.density
        var insets by mutableStateOf(WindowInsetsCompat.Builder().build())
        show {
            DeviceConfigurationOverride(DeviceConfigurationOverride.WindowInsets(insets)) {
                val snackbars = remember { SnackbarHostState() }
                LaunchedEffect(Unit) { snackbars.showSnackbar("Couldn't star it", "Try again", duration = androidx.compose.material3.SnackbarDuration.Indefinite) }
                TabFrame(Tab.BROWSE, 0, {}, showBar = true, showRail = false, snackbars) {}
            }
        }
        val screen = 891.dp
        val before = rule.onNodeWithText("Couldn't star it").getUnclippedBoundsInRoot().bottom
        val bar = rule.onNodeWithText("Settings").getUnclippedBoundsInRoot().top
        assertTrue("right above the bar: $before, $bar", before < bar && bar - before < 60.dp)
        insets = WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, (keyboard * density).toInt())).build()
        rule.waitForIdle()
        val after = rule.onNodeWithText("Couldn't star it").getUnclippedBoundsInRoot().bottom
        assertTrue("right above the keyboard: $after", after < screen - keyboard.dp && after > screen - keyboard.dp - 60.dp)
    }

    @Test
    fun `the keyboard leaves room for the button that connects`() {
        val keyboard = (300 * rule.activity.resources.displayMetrics.density).toInt()
        val insets = WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, keyboard)).build()
        show {
            DeviceConfigurationOverride(DeviceConfigurationOverride.WindowInsets(insets)) {
                ConnectScreen("http://192.168.1.20", ConnectState(), {}, {}, {})
            }
        }
        rule.onNodeWithText("Connect").assertIsDisplayed()
    }

    @Test
    fun `a recent dashboard is in the folder it was moved to`() {
        val moved = Fakes.library.copy(dashboards = Fakes.library.dashboards.map { if (it.uid == "node") it.copy(folderUid = null, folderTitle = null, isStarred = false) else it })
        rule.setContent {
            GrafanaCompanionTheme(darkTheme = false, wallpaperColors = false) {
                HomeScreen(Fakes.ready.copy(library = moved, alerts = emptyList(), recents = Fakes.recents.filter { it.uid == "node" }), HomeActions(), PaddingValues())
            }
        }
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Node exporter full"))
        rule.onNode(hasText("Node exporter full") and hasText("Infrastructure", substring = true)).assertDoesNotExist()
    }

    @Test
    fun `nothing is said to be quiet while Grafana can't be reached`() {
        var state by mutableStateOf(Fakes.ready.copy(alerts = emptyList()))
        rule.setContent { GrafanaCompanionTheme(darkTheme = false, wallpaperColors = false) { HomeScreen(state, HomeActions(), PaddingValues()) } }
        rule.onNodeWithText("No alerts are firing").assertIsDisplayed()
        state = state.copy(refreshProblem = timedOut)
        rule.waitForIdle()
        rule.onNodeWithText("No alerts are firing").assertDoesNotExist()
        state = state.copy(alerts = Fakes.alerts)
        rule.waitForIdle()
        rule.onNodeWithText("Disk almost full").assertExists()
    }

    @Test
    fun `names keep their own writing direction and stay in their place`() {
        val name = "דשבורד CPU של שרתים - 100%"
        val tag = "a-tag-without-an-end-".repeat(8)
        val board = Fakes.library.dashboards.first().copy(title = name, isStarred = true, tags = listOf(tag))
        val state = Fakes.ready.copy(library = Fakes.library.copy(dashboards = listOf(board)), recents = emptyList(), alerts = listOf(Fakes.alerts[0].copy(name = name)))
        val filter = BrowseFilter(tags = setOf(tag))
        var isHome by mutableStateOf(true)
        rule.setContent {
            GrafanaCompanionTheme(darkTheme = false, wallpaperColors = false) {
                if (isHome) HomeScreen(state, HomeActions(), PaddingValues())
                else BrowseIndex(state.library!!).let { BrowseScreen(state, BrowseState(filter, it, it.browse(filter)), TextFieldState(), BrowseActions(), PaddingValues()) }
            }
        }
        // Hebrew in an English app needs marks around it, or its end moves to its beginning.
        val wrapped = BidiFormatter.getInstance(false).unicodeWrap(name)!!
        assertEquals("of an alert and of a dashboard", 2, rule.onAllNodes(hasText(wrapped)).fetchSemanticsNodes().size)
        isHome = false
        rule.waitForIdle()
        rule.onNode(hasText(wrapped)).assertExists()
        val chip = rule.onNode(hasText(tag) and hasClickAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected)).getUnclippedBoundsInRoot()
        assertTrue("$chip", chip.bottom - chip.top <= 48.dp && chip.right - chip.left < 400.dp)
    }

    @Test
    fun `starred dashboards are in the order that Browse has`() {
        val boards = listOf("zebra", "Ärger").mapIndexed { i, name -> Fakes.library.dashboards.first().copy(uid = "$i", title = name, isStarred = true) }
        rule.setContent {
            GrafanaCompanionTheme(darkTheme = false, wallpaperColors = false) {
                HomeScreen(Fakes.ready.copy(library = Fakes.library.copy(dashboards = boards), alerts = emptyList(), recents = emptyList()), HomeActions(), PaddingValues())
            }
        }
        assertTrue(rule.onNodeWithText("Ärger").getUnclippedBoundsInRoot().left < rule.onNodeWithText("zebra").getUnclippedBoundsInRoot().left)
    }

    @Test
    fun `a name that starts with an emoji keeps it whole`() {
        assertEquals("\uD83E\uDD8A", "\uD83E\uDD8A Fox".firstLetter())
        assertEquals("m", "maya".firstLetter())
        assertEquals("", "".firstLetter())
    }

    @Test
    fun `Home shows what fires in data sources, and doesn't claim what it can't know`() {
        val outside = FiringAlert("KubePodCrashLooping", "Pod is crash looping.", "critical", "kubernetes", 1, System.currentTimeMillis() - 60 * 60_000L, "alerting/Mimir/KubePodCrashLooping/find", "Mimir EU")
        var state by mutableStateOf(Fakes.ready.copy(alerts = emptyList(), outside = OutsideFiring(listOf(outside))))
        val opened = mutableListOf<String>()
        rule.setContent { GrafanaCompanionTheme(darkTheme = false, wallpaperColors = false) { HomeScreen(state, HomeActions(onOpenPage = { opened += it }), PaddingValues()) } }
        rule.onNodeWithText("Mimir EU", substring = true).assertIsDisplayed()
        rule.onNodeWithText("KubePodCrashLooping").performClick()
        assertEquals(listOf(outside.path), opened)
        state = state.copy(alerts = Fakes.alerts)
        rule.waitForIdle()
        assertTrue("sorted among the others", rule.onNodeWithText("KubePodCrashLooping").getUnclippedBoundsInRoot().top < rule.onNodeWithText("High checkout latency").getUnclippedBoundsInRoot().top)

        state = state.copy(alerts = emptyList(), outside = OutsideFiring(isComplete = false))
        rule.waitForIdle()
        rule.onNodeWithText("No alerts are firing").assertDoesNotExist()
        state = state.copy(outside = OutsideFiring(isMissing = true))
        rule.waitForIdle()
        rule.onNodeWithText("No alerts are firing").assertDoesNotExist()
        rule.onNodeWithText("Some alert rules couldn't be read").assertIsDisplayed()
        rule.onNodeWithText("See all rules").assertIsDisplayed()
        state = state.copy(outside = OutsideFiring())
        rule.waitForIdle()
        rule.onNodeWithText("No alerts are firing").assertIsDisplayed()
    }
}
