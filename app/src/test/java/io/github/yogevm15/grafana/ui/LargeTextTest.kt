package io.github.yogevm15.grafana.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import io.github.yogevm15.grafana.LeaveNothingBehind
import io.github.yogevm15.grafana.alerts.ui.rule.RuleButton
import io.github.yogevm15.grafana.alerts.ui.rule.RuleButtons
import io.github.yogevm15.grafana.data.ConnectProblem
import io.github.yogevm15.grafana.login.Offer
import io.github.yogevm15.grafana.login.SignInActions
import io.github.yogevm15.grafana.login.SignInOptions
import io.github.yogevm15.grafana.login.SignInProvider
import io.github.yogevm15.grafana.login.SignInScreen
import io.github.yogevm15.grafana.login.SignInState
import io.github.yogevm15.grafana.ui.components.StaleBanner
import io.github.yogevm15.grafana.ui.nav.Tab
import io.github.yogevm15.grafana.ui.screens.SettingsActions
import io.github.yogevm15.grafana.ui.screens.SettingsScreen
import io.github.yogevm15.grafana.ui.theme.GrafanaCompanionTheme
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The largest letters of Android on the smallest phone: what a button says must not be lost. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w320dp-h640dp-xhdpi")
class LargeTextTest {
    @get:Rule(order = 0) val leaveNothingBehind = LeaveNothingBehind()
    @get:Rule(order = 1) val large = object : ExternalResource() { override fun before() = RuntimeEnvironment.setFontScale(2f) }
    @get:Rule(order = 2) val rule = createAndroidComposeRule<ComponentActivity>()

    private fun show(content: @Composable () -> Unit) = rule.setContent { GrafanaCompanionTheme(false, wallpaperColors = false, content = content) }

    private fun assertWhole(vararg words: String) = words.forEach { word ->
        val node = rule.onNode(hasText(word), useUnmergedTree = true).fetchSemanticsNode()
        val layout = mutableListOf<TextLayoutResult>().also { node.config[SemanticsActions.GetTextLayoutResult].action!!(it) }.single()
        assertFalse("$word is cut", layout.didOverflowHeight || layout.isLineEllipsized(layout.lineCount - 1))
        val text = layout.layoutInput.text.text
        val breaks = (0 until layout.lineCount - 1).map { layout.getLineEnd(it) }
        assertFalse("$word is broken", breaks.any { text[it - 1].isLetter() && text[it].isLetter() })
    }

    @Test fun `the names of the tabs`() {
        show { TabFrame(Tab.HOME, 2, {}, true, false, SnackbarHostState()) { Box(Modifier) } }
        assertWhole("Home", "Browse", "Assistant", "Settings")
    }

    @Test fun `the choices of a theme`() {
        show { SettingsScreen(Fakes.ready, SettingsActions(), PaddingValues()) }
        assertWhole("System", "Light", "Dark")
    }

    @Test fun `what can be done with a rule`() {
        show { RuleButtons(List(4) { RuleButton(Icons.Rounded.Share, if (it == 0) "Silence" else "Other $it") {} }) }
        assertWhole("Silence")
    }

    @Test fun `why the lists are old`() {
        show { StaleBanner(RefreshProblem.Offline(ConnectProblem.TimedOut("nas.local")), {}) }
        assertWhole("Can't reach Grafana. Showing what was saved.", "Try again")
    }

    @Test fun `the services to sign in with`() {
        val options = SignInOptions(hasForm = false, providers = listOf(SignInProvider("azuread", "Microsoft Entra ID"), SignInProvider("google", "Google")))
        show { SignInScreen(Fakes.urls, SignInState(Offer.Known(options)), LoginState(), TextFieldState(), SignInActions()) }
        assertWhole("Continue with Google", "Continue with Microsoft Entra ID")
    }
}
