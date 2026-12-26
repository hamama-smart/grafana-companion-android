package io.github.yogevm15.grafana.ui.screens

import android.view.autofill.AutofillManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.ui.LoginState
import io.github.yogevm15.grafana.ui.components.Loading
import io.github.yogevm15.grafana.ui.components.StateAction
import io.github.yogevm15.grafana.ui.components.WebContent
import io.github.yogevm15.grafana.util.GrafanaUrls
import io.github.yogevm15.grafana.web.LocalWebPanes
import io.github.yogevm15.grafana.web.WebPane
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

const val LOGIN_PANE = "login"

/** Grafana's own sign-in page, so that passwords, two-factor codes and single sign-on all work. */
@Composable
fun LoginScreen(
    urls: GrafanaUrls,
    state: LoginState,
    dark: Boolean,
    onChangeServer: () -> Unit,
    onCheckLogin: (byUser: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val panes = LocalWebPanes.current
    val pane = remember(panes, urls.login) { panes?.get(LOGIN_PANE, urls, WebPane.Kind.LOGIN, dark) { urls.login } }
    val context = LocalContext.current
    DisposableEffect(pane) {
        pane?.onMoved = {
            // Grafana leaves its sign-in page once the user is signed in.
            if (urls.pathOf(pane.url) != null && !urls.isLoginPage(pane.url)) onCheckLogin(false)
        }
        onDispose {
            pane?.onMoved = {}
            // Lets password managers offer to save what was typed.
            context.getSystemService(AutofillManager::class.java)?.commit()
        }
    }
    val canGoBack = pane != null && pane.canGoBack && pane.failure == null
    // On the first page the system's Back leaves the app. The arrow leads to the other servers.
    BackHandler(enabled = canGoBack) { pane?.goBack() }
    LoginFrame(
        currentUrl = pane?.url ?: urls.login,
        state = state,
        onBack = { if (canGoBack) pane.goBack() else onChangeServer() },
        onReload = { pane?.reload() },
        onStartOver = { pane?.load(urls.login) },
        onChangeServer = onChangeServer,
        onSignedIn = { onCheckLogin(true) },
        modifier = modifier,
    ) {
        if (pane != null) {
            WebContent(pane, Modifier.fillMaxSize(), StateAction(stringResource(R.string.action_change_server), onChangeServer))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LoginFrame(
    currentUrl: String,
    state: LoginState,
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
                title = { Text(stringResource(R.string.login_title), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                subtitle = { HostLine(host, address?.isHttps == true) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                },
                actions = {
                    IconButton(onClick = onReload) {
                        Icon(Icons.Rounded.Refresh, contentDescription = stringResource(R.string.action_reload))
                    }
                    LoginMenu(onSignedIn, onStartOver, onChangeServer)
                },
            )
        },
    ) { inner ->
        Column(Modifier.fillMaxSize().padding(inner).consumeWindowInsets(inner).imePadding()) {
            val message = when (state.reason) {
                LoginState.Reason.SESSION_EXPIRED -> R.string.login_expired
                LoginState.Reason.NOT_SIGNED_IN_YET -> R.string.login_not_yet
                LoginState.Reason.UNREACHABLE -> R.string.login_unreachable
                LoginState.Reason.SIGN_OUT_INCOMPLETE -> R.string.login_sign_out_incomplete
                null -> if (host == "accounts.google.com") R.string.login_google else null
            }
            if (message != null) {
                LoginMessage(
                    stringResource(message),
                    StateAction(stringResource(R.string.action_retry), onSignedIn).takeIf { state.reason == LoginState.Reason.UNREACHABLE },
                )
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                page()
                if (state.isChecking && state.byUser) {
                    Surface(Modifier.fillMaxSize()) { Loading(Modifier.fillMaxSize(), stringResource(R.string.login_checking)) }
                }
            }
        }
    }
}

/** Where a password would go: the site that is open now, not the server that was asked for. */
@Composable
private fun HostLine(host: String, isEncrypted: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            if (isEncrypted) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
            contentDescription = stringResource(if (isEncrypted) R.string.login_encrypted else R.string.login_unencrypted),
            modifier = Modifier.size(14.dp),
        )
        Spacer(Modifier.width(4.dp))
        Text(host, maxLines = 1, overflow = TextOverflow.StartEllipsis)
    }
}

@Composable
private fun LoginMenu(onSignedIn: () -> Unit, onStartOver: () -> Unit, onChangeServer: () -> Unit) {
    var isOpen by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { isOpen = true }) {
            Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.action_more))
        }
        DropdownMenu(expanded = isOpen, onDismissRequest = { isOpen = false }) {
            listOf(
                R.string.login_done to onSignedIn,
                R.string.login_start_over to onStartOver,
                R.string.action_change_server to onChangeServer,
            ).forEach { (label, action) ->
                DropdownMenuItem(text = { Text(stringResource(label)) }, onClick = {
                    isOpen = false
                    action()
                })
            }
        }
    }
}

@Composable
private fun LoginMessage(text: String, action: StateAction?) {
    Surface(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Info, contentDescription = null, modifier = Modifier.size(20.dp))
            Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).padding(12.dp))
            if (action != null) TextButton(onClick = action.run) { Text(action.label) }
        }
    }
}
