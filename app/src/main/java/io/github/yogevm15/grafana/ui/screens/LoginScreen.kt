package io.github.yogevm15.grafana.ui.screens

import android.view.autofill.AutofillManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.login.LoginNote
import io.github.yogevm15.grafana.login.OverflowMenu
import io.github.yogevm15.grafana.login.ServerLine
import io.github.yogevm15.grafana.login.SignIn
import io.github.yogevm15.grafana.login.SignInActions
import io.github.yogevm15.grafana.login.SignInScreen
import io.github.yogevm15.grafana.login.SignInState
import io.github.yogevm15.grafana.login.WebSignIn
import io.github.yogevm15.grafana.login.reasonText
import io.github.yogevm15.grafana.ui.LoginState
import io.github.yogevm15.grafana.ui.components.Loading
import io.github.yogevm15.grafana.ui.components.StateAction
import io.github.yogevm15.grafana.ui.components.WebContent
import io.github.yogevm15.grafana.ui.nav.Motion
import io.github.yogevm15.grafana.util.GrafanaUrls
import io.github.yogevm15.grafana.web.LocalWebPanes
import io.github.yogevm15.grafana.web.WebPane
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

class LoginActions(
    val signIn: SignIn,
    val onChangeServer: () -> Unit,
    val onCheckLogin: (byUser: Boolean) -> Unit,
    val onCancel: () -> Unit,
)

/**
 * Signing in, with the app's own form where a password will do. What belongs to
 * someone else, such as a sign-in service, stays on its own page.
 *
 * @param knownUser who was signed in until now
 */
@Composable
fun LoginScreen(
    urls: GrafanaUrls,
    login: LoginState,
    state: SignInState,
    knownUser: String?,
    dark: Boolean,
    actions: LoginActions,
    modifier: Modifier = Modifier,
) {
    val user = rememberTextFieldState(knownUser.orEmpty())
    val direction = LocalLayoutDirection.current
    val formActions = remember(actions) {
        val signIn = actions.signIn
        SignInActions(
            onSignIn = signIn::signIn, onCancel = actions.onCancel, onRetry = signIn::retry, onCheckAgain = { actions.onCheckLogin(true) },
            onProvider = signIn::openProvider, onSignUp = signIn::openSignUp, onWebPage = signIn::openWebPage,
            onForgotPassword = signIn::askForReset, onSendResetMail = signIn::sendResetMail, onNewPassword = signIn::changePassword,
            onBack = signIn::back, onChangeServer = actions.onChangeServer,
        )
    }
    AnimatedContent(
        state.web,
        modifier,
        transitionSpec = { if (targetState != null) Motion.forward(direction) else Motion.backward(direction) },
        contentKey = { it?.key },
        label = "sign-in page",
    ) { web ->
        if (web == null) SignInScreen(urls, state, login, user, formActions) else WebLogin(web, urls, login, dark, actions)
    }
}

@Composable
private fun WebLogin(web: WebSignIn, urls: GrafanaUrls, login: LoginState, dark: Boolean, actions: LoginActions) {
    val panes = LocalWebPanes.current
    val pane = remember(panes, web.key) { panes?.get(web.key, urls, WebPane.Kind.LOGIN, dark) { web.url } }
    val autofill = LocalContext.current.getSystemService(AutofillManager::class.java)
    DisposableEffect(pane) {
        pane?.onMoved = {
            when {
                // Grafana leaves its sign-in page once the user is signed in.
                urls.pathOf(pane.url) != null && !urls.isLoginPage(pane.url) -> actions.onCheckLogin(false)
                web.isGuard && pane.url.substringBefore('?') == urls.login && !pane.isLoading -> actions.signIn.onGuardPassed()
            }
        }
        pane?.onLoginRequired = actions.signIn::onWebReturned
        onDispose {
            pane?.onMoved = {}
            pane?.onLoginRequired = {}
            // Lets password managers offer to save what was typed.
            autofill?.commit()
        }
    }
    val canGoBack = pane != null && pane.canGoBack && pane.failure == null
    // Behind a guard there is no form to return to: the system's Back leaves the app, and the arrow leads to the other servers.
    val onClose = {
        // What was typed before giving up may well be wrong.
        autofill?.cancel()
        if (web.isGuard) actions.onChangeServer() else actions.signIn.closeWeb()
    }
    BackHandler(enabled = canGoBack || !web.isGuard) { if (canGoBack) pane.goBack() else onClose() }
    LoginFrame(
        title = web.provider ?: stringResource(R.string.login_title),
        currentUrl = pane?.url ?: web.url,
        state = login,
        isClosing = web.provider != null,
        onBack = { if (canGoBack && web.provider == null) pane.goBack() else onClose() },
        onReload = { pane?.reload() },
        onStartOver = { pane?.load(web.url) },
        onChangeServer = actions.onChangeServer,
        onSignedIn = { actions.onCheckLogin(true) },
    ) {
        if (pane != null) {
            val label = stringResource(if (web.isGuard) R.string.action_change_server else R.string.login_back_to_form)
            WebContent(pane, Modifier.fillMaxSize(), StateAction(label, onClose))
        }
    }
}

/**
 * Around a page that signs in.
 *
 * @param isClosing the page is a side trip that a tap ends, however far it went
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LoginFrame(
    title: String,
    currentUrl: String,
    state: LoginState,
    isClosing: Boolean,
    onBack: () -> Unit,
    onReload: () -> Unit,
    onStartOver: () -> Unit,
    onChangeServer: () -> Unit,
    onSignedIn: () -> Unit,
    modifier: Modifier = Modifier,
    page: @Composable () -> Unit,
) {
    val address = currentUrl.toHttpUrlOrNull()
    val host = address?.host.orEmpty()
    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                // Where a password would go: the site that is open now, not the one that was asked for.
                subtitle = { ServerLine(host, address?.isHttps == true) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        if (isClosing) {
                            Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.login_back_to_form))
                        } else {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.action_back))
                        }
                    }
                },
                actions = {
                    IconButton(onClick = onReload) {
                        Icon(Icons.Rounded.Refresh, contentDescription = stringResource(R.string.action_reload))
                    }
                    OverflowMenu(
                        listOf(
                            StateAction(stringResource(R.string.login_done), onSignedIn),
                            StateAction(stringResource(R.string.login_start_over), onStartOver),
                            StateAction(stringResource(R.string.action_change_server), onChangeServer),
                        ),
                    )
                },
            )
        },
    ) { inner ->
        Column(Modifier.fillMaxSize().padding(inner).consumeWindowInsets(inner).imePadding()) {
            val reason = state.reason
            val message = when {
                reason != null -> reasonText(reason)
                host == "accounts.google.com" -> stringResource(R.string.login_google)
                else -> null
            }
            if (message != null) {
                LoginNote(
                    message, Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    action = StateAction(stringResource(R.string.action_retry), onSignedIn).takeIf { reason == LoginState.Reason.UNREACHABLE },
                )
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                page()
                // A side trip ends here. Grafana's own pages would only flash by.
                if (state.isChecking && (state.byUser || isClosing)) {
                    Surface(Modifier.fillMaxSize()) { Loading(Modifier.fillMaxSize(), stringResource(R.string.login_checking)) }
                }
            }
        }
    }
}
