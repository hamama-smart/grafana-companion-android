package io.github.yogevm15.grafana.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.data.AssistantStatus
import io.github.yogevm15.grafana.data.BrowseFilter
import io.github.yogevm15.grafana.data.BrowseIndex
import io.github.yogevm15.grafana.data.ConnectProblem
import io.github.yogevm15.grafana.ui.nav.Tab
import io.github.yogevm15.grafana.ui.screens.BrowseActions
import io.github.yogevm15.grafana.ui.screens.BrowseScreen
import io.github.yogevm15.grafana.ui.screens.ConnectScreen
import io.github.yogevm15.grafana.ui.screens.HomeActions
import io.github.yogevm15.grafana.ui.screens.HomeScreen
import io.github.yogevm15.grafana.ui.screens.LoginFrame
import io.github.yogevm15.grafana.ui.screens.PageFrame
import io.github.yogevm15.grafana.ui.screens.PageMenu
import io.github.yogevm15.grafana.ui.screens.SettingsActions
import io.github.yogevm15.grafana.ui.screens.SettingsScreen
import io.github.yogevm15.grafana.ui.screens.SignOutDialog
import io.github.yogevm15.grafana.ui.screens.TimeRangeOptions
import io.github.yogevm15.grafana.ui.screens.UnreachableScreen
import io.github.yogevm15.grafana.ui.components.PageProblem
import io.github.yogevm15.grafana.ui.theme.GrafanaCompanionTheme
import io.github.yogevm15.grafana.util.TimeRange
import io.github.yogevm15.grafana.web.PageFailure
import java.io.File
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

private const val PHONE = "w411dp-h891dp-xhdpi"
private const val PHONE_SIDEWAYS = "w891dp-h411dp-land-xhdpi"
private const val TABLET = "w1280dp-h800dp-land-mdpi"

/** Renders every screen to build/screenshots, to look at without a device. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = PHONE)
class ScreenshotTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private enum class Look(val dark: Boolean, val wallpaper: Boolean) {
        LIGHT(false, false), DARK(true, false), BLUE_LIGHT(false, true), BLUE_DARK(true, true)
    }

    private fun show(look: Look, content: @Composable () -> Unit) = rule.setContent {
        val body = @Composable { Surface(Modifier.fillMaxSize(), content = content) }
        if (look.wallpaper) {
            MaterialExpressiveTheme(if (look.dark) WallpaperDark else WallpaperLight, content = body)
        } else {
            GrafanaCompanionTheme(look.dark, wallpaperColors = false, content = body)
        }
    }

    private fun save(name: String) {
        repeat(3) {
            ShadowLooper.idleMainLooper()
            rule.waitForIdle()
        }
        val file = File("build/screenshots/$name.png")
        file.parentFile!!.mkdirs()
        val windows = listOf(rule.onRoot()) + listOf(isPopup(), isDialog())
            .flatMap { matcher -> rule.onAllNodes(matcher).let { nodes -> nodes.fetchSemanticsNodes().indices.map { nodes[it] } } }
        val image = windows.last().captureToImage().asAndroidBitmap()
        file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Composable
    private fun Tabs(tab: Tab, state: AppState = Fakes.ready, content: @Composable (PaddingValues) -> Unit) {
        val window = LocalWindowInfo.current.containerDpSize
        val hasRail = window.width >= 600.dp
        TabFrame(tab, state.alerts?.size ?: 0, {}, !hasRail, hasRail, remember { SnackbarHostState() }, content)
    }

    private fun home(name: String, look: Look, state: AppState = Fakes.ready) {
        show(look) { Tabs(Tab.HOME, state) { HomeScreen(state, HomeActions(), it) } }
        save(name)
    }

    private fun browse(name: String, look: Look, filter: BrowseFilter = BrowseFilter(), state: AppState = Fakes.ready) {
        val index = state.library?.let(::BrowseIndex)
        val browse = BrowseState(filter, index, index?.browse(filter, state.recents))
        show(look) { Tabs(Tab.BROWSE, state) { BrowseScreen(state, browse, TextFieldState(filter.query), BrowseActions(), it) } }
        save(name)
    }

    private fun settings(name: String, look: Look) {
        show(look) { Tabs(Tab.SETTINGS) { SettingsScreen(Fakes.ready, SettingsActions(), it) } }
        save(name)
    }

    private val offline = Fakes.ready.copy(refreshProblem = RefreshProblem.Offline(ConnectProblem.TimedOut("grafana.example.com")), alerts = null)

    @Test fun homeLight() = home("home-light", Look.LIGHT)
    @Test fun homeDark() = home("home-dark", Look.DARK)
    @Test fun homeBlueLight() = home("home-blue-light", Look.BLUE_LIGHT)
    @Test fun homeBlueDark() = home("home-blue-dark", Look.BLUE_DARK)
    @Test fun homeOffline() = home("home-offline", Look.BLUE_LIGHT, offline)
    @Test fun homeLoading() = home("home-loading", Look.BLUE_LIGHT, Fakes.ready.copy(library = null, recents = emptyList(), alerts = null))
    @Test fun homeEmpty() = home(
        "home-empty", Look.DARK,
        Fakes.ready.copy(library = Fakes.library.copy(dashboards = emptyList()), recents = emptyList(), alerts = emptyList()),
    )
    @Test @Config(qualifiers = "+iw-ldrtl") fun homeHebrew() = home("home-hebrew", Look.BLUE_LIGHT)
    @Test @Config(qualifiers = TABLET) fun homeTablet() = home("home-tablet", Look.BLUE_DARK)
    @Test @Config(qualifiers = PHONE_SIDEWAYS) fun homeSideways() = home("home-sideways", Look.LIGHT)
    @Test fun homeLargeText() {
        RuntimeEnvironment.setFontScale(1.5f)
        home("home-large-text", Look.BLUE_LIGHT)
    }
    @Test fun homeAsk() {
        show(Look.LIGHT) { Tabs(Tab.HOME) { HomeScreen(Fakes.ready, HomeActions(), it) } }
        rule.onNode(hasSetTextAction()).performClick()
        save("home-ask")
    }

    @Test fun browseLight() = browse("browse-light", Look.LIGHT)
    @Test fun browseDark() = browse("browse-dark", Look.DARK)
    @Test fun browseSearch() = browse("browse-search", Look.BLUE_LIGHT, BrowseFilter("overview"))
    @Test fun browseTags() = browse("browse-tags", Look.BLUE_DARK, BrowseFilter(tags = setOf("linux"), folderUid = "infra"))
    @Test fun browseNothing() = browse("browse-nothing", Look.LIGHT, BrowseFilter("zebra"))
    @Test fun browseFolder() = browse("browse-folder", Look.BLUE_LIGHT, BrowseFilter(folderUid = "infra"))
    @Test fun browseOffline() = browse("browse-offline", Look.DARK, state = offline)
    @Test fun browseLoading() = browse("browse-loading", Look.LIGHT, state = Fakes.ready.copy(library = null))
    @Test @Config(qualifiers = "+iw-ldrtl") fun browseHebrew() = browse("browse-hebrew", Look.DARK)
    @Test @Config(qualifiers = TABLET) fun browseTablet() = browse("browse-tablet", Look.BLUE_LIGHT)
    @Test fun browseLargeText() {
        RuntimeEnvironment.setFontScale(1.5f)
        browse("browse-large-text", Look.LIGHT)
    }

    @Test fun settingsLight() = settings("settings-light", Look.LIGHT)
    @Test fun settingsDark() = settings("settings-blue-dark", Look.BLUE_DARK)
    @Test @Config(qualifiers = "+iw-ldrtl") fun settingsHebrew() = settings("settings-hebrew", Look.BLUE_LIGHT)
    @Test @Config(qualifiers = TABLET) fun settingsTablet() = settings("settings-tablet", Look.LIGHT)
    @Test fun settingsLargeText() {
        RuntimeEnvironment.setFontScale(1.5f)
        settings("settings-large-text", Look.DARK)
    }
    @Test fun signOut() {
        show(Look.BLUE_LIGHT) { SignOutDialog("grafana.example.com", {}, {}) }
        save("sign-out")
    }

    private fun connect(name: String, look: Look, state: ConnectState, address: String = "") {
        show(look) { ConnectScreen(address, state, {}, {}, {}) }
        save(name)
    }

    @Test fun connectLight() = connect("connect-light", Look.LIGHT, ConnectState())
    @Test fun connectProblem() = connect(
        "connect-problem", Look.BLUE_DARK, ConnectState(problem = ConnectProblem.UntrustedCertificate("grafana.example.com"), returnTo = Phase.READY),
        "grafana.example.com",
    )
    @Test fun connectUnencrypted() = connect(
        "connect-unencrypted", Look.LIGHT, ConnectState(problem = ConnectProblem.Unencrypted("http://nas.local:3000/".toHttpUrl())), "nas.local",
    )
    @Test @Config(qualifiers = "+iw-ldrtl") fun connectUnencryptedHebrew() = connect(
        "connect-unencrypted-hebrew", Look.DARK,
        ConnectState(problem = ConnectProblem.Unencrypted("http://nas.local:3000/".toHttpUrl(), ConnectProblem.UntrustedCertificate("nas.local"))), "nas.local",
    )
    @Test fun connecting() = connect("connect-busy", Look.DARK, ConnectState(isConnecting = true), "http://192.168.1.20:3000")
    @Test @Config(qualifiers = "+iw-ldrtl") fun connectHebrew() = connect(
        "connect-hebrew", Look.LIGHT, ConnectState(problem = ConnectProblem.TimedOut("nas.local"), returnTo = Phase.READY), "nas.local",
    )
    @Test @Config(qualifiers = PHONE_SIDEWAYS) fun connectSideways() = connect("connect-sideways", Look.LIGHT, ConnectState())
    @Test fun unreachable() {
        show(Look.BLUE_LIGHT) { UnreachableScreen("grafana.example.com didn't answer. Does it need a VPN?", {}, {}) }
        save("unreachable")
    }
    @Test fun login() {
        show(Look.BLUE_LIGHT) {
            LoginFrame("https://grafana.example.com/login", LoginState(reason = LoginState.Reason.SESSION_EXPIRED), {}, {}, {}, {}, {}) { FakePage() }
        }
        save("login")
    }

    /** Stands in for the web page. */
    @Composable
    private fun FakePage() = Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceDim).padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        listOf(120, 220, 220).forEach {
            Box(Modifier.fillMaxWidth().height(it.dp).background(MaterialTheme.colorScheme.surfaceBright, RoundedCornerShape(2.dp)))
        }
    }

    private fun dashboard(
        name: String, look: Look, fullScreen: Boolean = false, refresh: String? = null, title: String = "Web servers",
        openMenu: String? = null, page: @Composable () -> Unit = { FakePage() },
    ) {
        show(look) {
            PageFrame(
                title, "Infrastructure", TimeRange("now-6h", "now"), refresh, isDashboard = true, isStarred = true, isMenuHidden = true,
                isFullScreen = fullScreen, offersAssistant = true, {}, {}, {}, {}, {}, {}, PageMenu(onPin = {}), page = page,
            )
        }
        openMenu?.let { rule.onNodeWithContentDescription(it).performClick() }
        save(name)
    }

    @Test fun dashboardLight() = dashboard("dashboard-light", Look.LIGHT)
    @Test fun dashboardDark() = dashboard("dashboard-blue-dark", Look.BLUE_DARK, refresh = "30s", title = "Checkout latency by country and payment provider")
    @Test fun dashboardMenu() = dashboard("dashboard-menu", Look.BLUE_LIGHT, openMenu = "More options")
    @Test fun dashboardFullScreen() = dashboard("dashboard-full-screen", Look.DARK, fullScreen = true)
    @Test fun dashboardProblem() = dashboard("dashboard-problem", Look.LIGHT) {
        PageProblem(PageFailure.Unreachable(ConnectProblem.ServerError("grafana.example.com", 502)), {}, Modifier.fillMaxSize())
    }
    @Test @Config(qualifiers = "+iw-ldrtl") fun dashboardHebrew() = dashboard("dashboard-hebrew", Look.DARK, refresh = "5m")
    @Test @Config(qualifiers = PHONE_SIDEWAYS) fun dashboardSideways() = dashboard("dashboard-sideways", Look.BLUE_LIGHT)
    @Test @Config(qualifiers = TABLET) fun dashboardTablet() = dashboard("dashboard-tablet", Look.LIGHT)
    @Test fun dashboardLargeText() {
        RuntimeEnvironment.setFontScale(1.5f)
        dashboard("dashboard-large-text", Look.BLUE_LIGHT, refresh = "30s")
    }

    private fun timeRange(name: String, look: Look) {
        show(look) { TimeRangeOptions(TimeRange("now-6h", "now"), "30s", {}, {}, {}) }
        save(name)
    }

    @Test fun timeRangeLight() = timeRange("time-range-light", Look.BLUE_LIGHT)
    @Test @Config(qualifiers = "+iw-ldrtl") fun timeRangeHebrew() = timeRange("time-range-hebrew", Look.DARK)

    private fun assistant(name: String, status: AssistantStatus) {
        val state = Fakes.ready.copy(assistant = status)
        show(Look.BLUE_LIGHT) { Tabs(Tab.ASSISTANT, state) { AssistantHost(state, null, AssistantActions(), it) } }
        save(name)
    }

    @Test fun assistantMissing() = assistant("assistant-missing", AssistantStatus.NotInstalled)
    @Test fun assistantUnknown() = assistant("assistant-unknown", AssistantStatus.Unreachable)
}
