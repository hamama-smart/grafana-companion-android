package io.github.yogevm15.grafana.login

import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.text.TextLayoutResult
import androidx.core.view.children
import androidx.lifecycle.Lifecycle
import io.github.yogevm15.grafana.data.ConnectProblem
import io.github.yogevm15.grafana.ui.LoginState
import io.github.yogevm15.grafana.util.GrafanaUrls
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class SignInScreenTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val done = mutableListOf<String>()
    private val user = TextFieldState()
    private var state by mutableStateOf(SignInState(Offer.Known(SignInOptions())))
    private var login by mutableStateOf(LoginState())
    private var isShown by mutableStateOf(true)

    private val userField get() = rule.onNodeWithText("Email or username")
    private val passwordField get() = rule.onNodeWithText("Password")
    private val button get() = rule.onNode(hasText("Sign in") and hasClickAction())

    private fun show(server: String = "https://grafana.example.com") = rule.setContent {
        val actions = SignInActions(
            onSignIn = { user, password -> done += "$user/$password" }, onCancel = { done += "cancel" }, onRetry = { done += "retry" },
            onCheckAgain = { done += "check" }, onProvider = { done += it.id }, onSignUp = { done += "sign up" }, onWebPage = { done += "web" },
            onForgotPassword = { done += "forgot" }, onSendResetMail = { done += "reset $it" }, onNewPassword = { done += "new $it" },
            onBack = { done += "back" }, onChangeServer = { done += "server" },
        )
        if (isShown) SignInScreen(GrafanaUrls.of(server)!!, state, login, user, actions)
    }

    private fun pressBack() {
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    @Test
    fun `signs in with the keyboard alone`() {
        show()
        userField.performTextInput(" sam ")
        userField.performImeAction()
        passwordField.assertIsFocused().performTextInput(" se cret ")
        passwordField.performImeAction()
        assertEquals("a password may have spaces", listOf("sam/ se cret "), done)
    }

    @Test
    fun `a hardware keyboard moves on and submits`() {
        show()
        userField.performTextInput("sam")
        userField.performKeyInput { pressKey(Key.Tab) }
        passwordField.assertIsFocused().performTextInput("secret")
        passwordField.performKeyInput { pressKey(Key.Enter) }
        assertEquals(listOf("sam/secret"), done)
    }

    @Test
    fun `says which field is missing`() {
        show()
        button.performClick()
        rule.onNodeWithText("Enter your email or username", useUnmergedTree = true).assertIsDisplayed()
        userField.assertIsFocused().performTextInput("sam")
        button.performClick()
        rule.onNodeWithText("Enter your email or username", useUnmergedTree = true).assertDoesNotExist()
        rule.onNodeWithText("Enter your password", useUnmergedTree = true).assertIsDisplayed()
        assertTrue(done.isEmpty())
    }

    @Test
    fun `password managers know the fields`() {
        fun typeOf(label: String) = rule.onNodeWithText(label).fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentType)
        show()
        assertNotNull(typeOf("Email or username"))
        assertEquals(ContentType.Password, typeOf("Password"))
        assertTrue(passwordField.fetchSemanticsNode().config.contains(SemanticsProperties.Password))
        assertFalse(userField.fetchSemanticsNode().config.contains(SemanticsProperties.Password))
        state = state.copy(step = SignInState.Step.NEW_PASSWORD)
        assertEquals(ContentType.NewPassword, typeOf("New password"))
    }

    /** What accessibility services see, and with them the device test. */
    @Test
    fun `other apps see two text fields, one of them a password`() {
        show()
        passwordField.performTextInput("secret")
        rule.waitForIdle()
        val view = rule.activity.window.decorView.findComposeView()!!
        val fields = listOf(userField, passwordField).map { view.accessibilityNodeProvider.createAccessibilityNodeInfo(it.fetchSemanticsNode().id)!! }
        assertEquals(listOf("android.widget.EditText", "android.widget.EditText"), fields.map { it.className })
        assertEquals(listOf(false, true), fields.map { it.isPassword })
        assertFalse(fields.last().toString().contains("secret"))
        assertEquals("password managers see it", "secret", passwordField.fetchSemanticsNode().config[SemanticsProperties.InputText].text)
    }

    private fun View.findComposeView(): View? = when {
        accessibilityNodeProvider != null -> this
        this is ViewGroup -> children.firstNotNullOfOrNull { it.findComposeView() }
        else -> null
    }

    @Test
    fun `an error goes with what was sent`() {
        user.edit { append("sam") }
        show()
        passwordField.performTextInput("wrong")
        state = state.copy(problem = SignInProblem.WrongPassword(1, false))
        rule.onNodeWithText("Wrong username or password", useUnmergedTree = true).assertIsDisplayed()
        rule.onNode(SemanticsMatcher.expectValue(SemanticsProperties.Error, "Wrong username or password")).assertExists()
        passwordField.assertIsFocused().performTextInput("r")
        rule.onNodeWithText("Wrong username or password", useUnmergedTree = true).assertDoesNotExist()
        state = state.copy(problem = SignInProblem.WrongPassword(5, true))
        rule.onNodeWithText("for 5 minutes", substring = true, useUnmergedTree = true).assertIsDisplayed()
        button.performClick()
        assertEquals("the first letter replaces the wrong one", listOf("sam/r"), done)
    }

    @Test
    fun `without a connection the same can be sent again`() {
        user.edit { append("sam") }
        show()
        passwordField.performTextInput("secret")
        state = state.copy(problem = SignInProblem.Unreachable(ConnectProblem.TimedOut("grafana.example.com")))
        rule.onNodeWithText("Try again").performClick()
        assertEquals(listOf("sam/secret"), done)
    }

    @Test
    fun `waits, and lets the user give up`() {
        show()
        state = state.copy(isBusy = true)
        userField.assertIsNotEnabled()
        rule.onNodeWithContentDescription("Signing in").assertIsDisplayed()
        rule.onNodeWithText("Cancel").performClick()
        pressBack()
        assertEquals(listOf("cancel", "cancel"), done)
        state = state.copy(isBusy = false)
        userField.assertIsEnabled()
        assertFalse("Back leaves the app", rule.activity.onBackPressedDispatcher.hasEnabledCallbacks())
        login = LoginState(isChecking = true, byUser = true)
        rule.onNodeWithContentDescription("Signing in").assertIsDisplayed()
    }

    @Test
    fun `offers the services, alone or next to the form`() {
        state = SignInState(Offer.Known(SignInOptions(providers = listOf(SignInProvider("github", "GitHub"), SignInProvider("saml", "Example")), canSignUp = true)))
        show()
        rule.onNodeWithText("Continue with GitHub").performScrollTo().performClick()
        rule.onNodeWithText("Create an account").performScrollTo().performClick()
        state = SignInState(Offer.Known(SignInOptions(hasForm = false, providers = listOf(SignInProvider("saml", "Example")))))
        rule.onNode(hasSetTextAction()).assertDoesNotExist()
        rule.onNodeWithText("Continue with Example").performClick()
        state = SignInState(Offer.Known(SignInOptions(hasForm = false, hasEmailCode = true)))
        rule.onNodeWithText("Get a code by email").performClick()
        assertEquals(listOf("github", "sign up", "saml", "web"), done)
    }

    @Test
    fun `the way out for what the app doesn't know`() {
        state = SignInState(Offer.Unknown)
        show()
        userField.assertIsDisplayed()
        rule.onNodeWithText("Use the web page instead").performClick()
        state = SignInState(Offer.Known(SignInOptions(hasForm = false)))
        rule.onNode(hasSetTextAction()).assertDoesNotExist()
        rule.onNodeWithText("Use the web page instead").performClick()
        rule.onNodeWithContentDescription("More options").performClick()
        rule.onNodeWithText("Change server").performClick()
        state = SignInState(Offer.Unreachable(ConnectProblem.Refused("grafana.example.com")))
        rule.onNodeWithText("Try again").performClick()
        assertEquals(listOf("web", "web", "server", "retry"), done)
    }

    @Test
    fun `says whose server it is and whether others can listen`() {
        show("http://192.168.1.20:3000/graf")
        rule.onNodeWithText("192.168.1.20:3000/graf").assertIsDisplayed()
        rule.onNodeWithContentDescription("Connection is not encrypted").assertIsDisplayed()
        rule.onNodeWithText("Others on this network", substring = true).assertIsDisplayed()
    }

    @Test
    fun `messages about the session`() {
        login = LoginState(reason = LoginState.Reason.SESSION_EXPIRED)
        show()
        rule.onNodeWithText("Your session ended. Sign in to continue.").assertIsDisplayed()
        login = LoginState(reason = LoginState.Reason.UNREACHABLE)
        rule.onNodeWithText("Try again").performClick()
        assertEquals(listOf("check"), done)
        login = LoginState(reason = LoginState.Reason.SESSION_NOT_KEPT)
        rule.onNodeWithText("https://", substring = true).assertIsDisplayed()
    }

    @Test
    fun `a forgotten password`() {
        user.edit { append("sam") }
        show()
        rule.onNodeWithText("Forgot password?").performClick()
        state = state.copy(step = SignInState.Step.RESET)
        rule.onNodeWithText("Send link").performClick()
        state = state.copy(problem = SignInProblem.NoMail)
        rule.onNodeWithText("can't send mail", substring = true).assertIsDisplayed()
        state = state.copy(problem = null, step = SignInState.Step.RESET_SENT)
        rule.onNodeWithText("“sam”", substring = true).assertIsDisplayed()
        pressBack()
        assertEquals(listOf("forgot", "reset sam", "back"), done)
    }

    @Test
    fun `a new password is typed twice`() {
        state = state.copy(step = SignInState.Step.NEW_PASSWORD)
        show()
        rule.onNodeWithText("New password").performTextInput("longer")
        rule.onNodeWithText("New password again").performTextInput("longre")
        rule.onNodeWithText("Save").performClick()
        rule.onNodeWithText("The two passwords are different", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("New password again").performTextReplacement("longer")
        rule.onNodeWithText("Save").performClick()
        rule.onNodeWithText("Not now").performClick()
        assertEquals(listOf("new longer", "back"), done)
    }

    @Test
    fun `a password is gone when the screen is, and once it did its job`() {
        user.edit { append("sam") }
        show()
        passwordField.performTextInput("secret")
        isShown = false
        rule.waitForIdle()
        isShown = true
        button.performClick()
        rule.onNodeWithText("Enter your password", useUnmergedTree = true).assertIsDisplayed()
        passwordField.performTextInput("secret")
        state = state.copy(isAccepted = true)
        rule.waitForIdle()
        state = state.copy(isAccepted = false)
        button.performClick()
        assertTrue(done.isEmpty())
    }

    @Test
    fun `a long path doesn't hide whose server it is`() {
        show("https://evil.example.net/${"a".repeat(80)}/grafana.example.com")
        val texts = mutableListOf<TextLayoutResult>()
        rule.onNodeWithText("evil.example.net", useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(texts) }
        assertFalse("the start is cut off", texts.single().isLineEllipsized(0))
    }

    @Test
    fun `a password that can be read stays out of screenshots and the recent apps`() {
        fun isSecret() = rule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
        show()
        passwordField.performTextInput("secret")
        assertFalse(isSecret())
        rule.onNodeWithContentDescription("Show password").performClick()
        rule.waitForIdle()
        assertTrue(isSecret())
        rule.onNodeWithContentDescription("Hide password").performClick()
        rule.waitForIdle()
        assertFalse(isSecret())
        rule.onNodeWithContentDescription("Show password").performClick()
        isShown = false
        rule.waitForIdle()
        assertFalse(isSecret())
    }

    @Test
    fun `a readable password hides again when the app leaves the screen`() {
        show()
        passwordField.performTextInput("secret")
        rule.onNodeWithContentDescription("Show password").performClick()
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        rule.onNodeWithContentDescription("Show password").assertIsDisplayed()
    }
}
