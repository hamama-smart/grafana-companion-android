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
import androidx.compose.foundation.text.input.rememberTextFieldState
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
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.data.AssistantStatus
import io.github.yogevm15.grafana.data.BrowseFilter
import io.github.yogevm15.grafana.data.BrowseIndex
import io.github.yogevm15.grafana.data.ConnectProblem
import io.github.yogevm15.grafana.login.Offer
import io.github.yogevm15.grafana.login.SignInActions
import io.github.yogevm15.grafana.login.SignInOptions
import io.github.yogevm15.grafana.login.SignInProblem
import io.github.yogevm15.grafana.login.SignInProvider
import io.github.yogevm15.grafana.login.SignInScreen
import io.github.yogevm15.grafana.login.SignInState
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
import io.github.yogevm15.grafana.util.GrafanaUrls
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
    private fun loginPage(name: String, look: Look, title: String, url: String, state: LoginState = LoginState(), isClosing: Boolean = true) {
        show(look) { LoginFrame(title, url, state, isClosing, {}, {}, {}, {}, {}) { FakePage() } }
        save(name)
    }

    @Test fun loginWebPage() = loginPage(
        "login-web", Look.BLUE_LIGHT, "Sign in", "https://grafana.example.com/login", LoginState(reason = LoginState.Reason.NOT_SIGNED_IN_YET), isClosing = false,
    )
    @Test fun loginProvider() = loginPage("login-provider", Look.DARK, "Google", "https://accounts.google.com/v3/signin")
    @Test @Config(qualifiers = "+iw-ldrtl") fun loginProviderHebrew() =
        loginPage("login-provider-hebrew", Look.LIGHT, "Keycloak", "https://id.example.com/realms/main/protocol/openid-connect/auth")

    private val twoWays = Offer.Known(SignInOptions(providers = listOf(SignInProvider("github", "GitHub"), SignInProvider("generic_oauth", "Keycloak"))))

    private fun signIn(
        name: String, look: Look, state: SignInState, login: LoginState = LoginState(), user: String = "", password: String = "",
        server: String = "https://grafana.example.com", interact: () -> Unit = {},
    ) {
        show(look) { SignInScreen(GrafanaUrls.of(server)!!, state, login, rememberTextFieldState(user), SignInActions()) }
        if (password.isNotEmpty()) rule.onNodeWithText("Password").performTextInput(password)
        interact()
        save("sign-in-$name")
    }

    @Test fun signInLight() = signIn("light", Look.LIGHT, SignInState(Offer.Known(SignInOptions())))
    @Test fun signInDark() = signIn("dark", Look.DARK, SignInState(twoWays))
    @Test fun signInBlue() = signIn("blue-light", Look.BLUE_LIGHT, SignInState(twoWays), LoginState(reason = LoginState.Reason.SESSION_EXPIRED), user = "sam")
    @Test fun signInTyping() = signIn("typing", Look.BLUE_DARK, SignInState(twoWays), user = "sam@example.com", password = "something")
    @Test fun signInVisible() = signIn("visible", Look.LIGHT, SignInState(twoWays), user = "sam", password = "something long") {
        rule.onNodeWithContentDescription("Show password").performClick()
    }
    @Test fun signInHint() = signIn(
        "hint", Look.LIGHT, SignInState(Offer.Known(SignInOptions(userHint = "your staff number", canSignUp = true))), server = "http://nas.local:3000",
    ) { rule.onNodeWithText("Email or username").performClick() }
    @Test fun signInUnencrypted() = signIn("http", Look.BLUE_DARK, SignInState(Offer.Known(SignInOptions())), server = "http://192.168.1.20:3000/grafana")
    @Test fun signInWrong() = signIn(
        "wrong", Look.LIGHT, SignInState(twoWays, problem = SignInProblem.WrongPassword(1, false)), user = "sam", password = "x",
    )
    @Test fun signInWrongOften() = signIn(
        "wrong-often", Look.DARK, SignInState(twoWays, problem = SignInProblem.WrongPassword(5, true)), user = "sam",
    )
    @Test fun signInDisabled() = signIn("disabled", Look.BLUE_LIGHT, SignInState(twoWays, problem = SignInProblem.Disabled), user = "sam")
    @Test fun signInOffline() = signIn(
        "offline", Look.LIGHT, SignInState(twoWays, problem = SignInProblem.Unreachable(ConnectProblem.TimedOut("grafana.example.com"))), user = "sam",
    )
    @Test fun signInUnreachable() = signIn("unreachable", Look.DARK, SignInState(Offer.Unreachable(ConnectProblem.Refused("grafana.example.com"))))
    @Test fun signInBusy() = signIn("busy", Look.BLUE_LIGHT, SignInState(twoWays, isBusy = true), user = "sam")
    @Test fun signInMissing() = signIn("missing", Look.LIGHT, SignInState(twoWays)) { 
        rule.onAllNodesWithText("Sign in").onLast().performClick()
    }
    @Test fun signInOneService() = signIn(
        "one-service", Look.BLUE_LIGHT, SignInState(Offer.Known(SignInOptions(hasForm = false, providers = listOf(SignInProvider("generic_oauth", "Keycloak"))))),
    )
    private val everyService = listOf(
        "saml" to "Example Inc. single sign-on", "google" to "Google", "azuread" to "Microsoft Entra ID", "github" to "GitHub", "gitlab" to "GitLab",
        "grafana_com" to "Grafana.com", "okta" to "Okta", "generic_oauth" to "The company's own identity service for people and partners",
    ).map { (id, name) -> SignInProvider(id, name) }
    @Test fun signInServices() = signIn("services", Look.DARK, SignInState(Offer.Known(SignInOptions(hasForm = false, providers = everyService))))
    @Test fun signInProviderProblem() = signIn(
        "service-problem", Look.LIGHT,
        SignInState(
            Offer.Known(SignInOptions(hasForm = false, providers = everyService.take(3))),
            problem = SignInProblem.Provider("Google", "User not a member of one of the required organizations"),
        ),
    )
    @Test fun signInUnknown() = signIn("unknown", Look.BLUE_DARK, SignInState(Offer.Unknown))
    @Test @Config(qualifiers = "+iw-ldrtl") fun signInHebrew() = signIn(
        "hebrew", Look.LIGHT, SignInState(twoWays, problem = SignInProblem.WrongPassword(1, false)), user = "sam@example.com", server = "http://nas.local:3000",
    )
    @Test @Config(qualifiers = PHONE_SIDEWAYS) fun signInSideways() = signIn("sideways", Look.BLUE_LIGHT, SignInState(twoWays), user = "sam")
    @Test @Config(qualifiers = "w891dp-h200dp-land-xhdpi") fun signInSidewaysTyping() =
        signIn("sideways-keyboard", Look.DARK, SignInState(twoWays), user = "sam", password = "something")
    @Test @Config(qualifiers = TABLET) fun signInTablet() = signIn("tablet", Look.LIGHT, SignInState(twoWays))
    @Test fun signInLargeText() {
        RuntimeEnvironment.setFontScale(1.8f)
        signIn("large-text", Look.LIGHT, SignInState(twoWays), LoginState(reason = LoginState.Reason.SESSION_EXPIRED), user = "sam@example.com")
    }
    @Test fun signInReset() = signIn("reset", Look.LIGHT, SignInState(twoWays, SignInState.Step.RESET), user = "sam")
    @Test fun signInResetNoMail() = signIn("reset-no-mail", Look.BLUE_DARK, SignInState(twoWays, SignInState.Step.RESET, problem = SignInProblem.NoMail), user = "sam")
    @Test fun signInResetSent() = signIn("reset-sent", Look.BLUE_LIGHT, SignInState(twoWays, SignInState.Step.RESET_SENT), user = "sam@example.com")
    @Test fun signInNewPassword() = signIn("new-password", Look.DARK, SignInState(twoWays, SignInState.Step.NEW_PASSWORD), user = "admin")
    @Test @Config(qualifiers = "+iw-ldrtl") fun signInNewPasswordHebrew() =
        signIn("new-password-hebrew", Look.BLUE_LIGHT, SignInState(twoWays, SignInState.Step.NEW_PASSWORD, problem = SignInProblem.PasswordTooWeak), user = "admin")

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
