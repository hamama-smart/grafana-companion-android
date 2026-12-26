package io.github.yogevm15.grafana.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.ui.components.StateAction
import io.github.yogevm15.grafana.ui.components.WebContent
import io.github.yogevm15.grafana.util.ExternalLinks
import io.github.yogevm15.grafana.util.GrafanaUrls
import io.github.yogevm15.grafana.web.LocalWebPanes
import io.github.yogevm15.grafana.web.WebPane

const val WEB_ASSISTANT_PANE = "web-assistant"

/**
 * The assistant plugin's own page, which can also build and edit dashboards.
 * It keeps running in the background until the user signs out.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WebAssistantScreen(
    urls: GrafanaUrls,
    orgId: Long?,
    dark: Boolean,
    title: String,
    /** Null when the screen is a tab. */
    onClose: (() -> Unit)?,
    onSessionExpired: () -> Unit,
    modifier: Modifier = Modifier,
    /** What the app's and the system's bars cover. */
    contentPadding: PaddingValues = WindowInsets.systemBars.union(WindowInsets.displayCutout).asPaddingValues(),
) {
    val panes = LocalWebPanes.current
    val context = LocalContext.current
    val pane = remember(panes, urls) {
        panes?.get(WEB_ASSISTANT_PANE, urls, WebPane.Kind.PAGE, dark) { urls.assistantChat(dark, orgId) }
    }
    DisposableEffect(pane, onSessionExpired) {
        pane?.onLoginRequired = onSessionExpired
        onDispose {}
    }
    BackHandler(enabled = pane?.canGoBack == true && pane.failure == null) { pane?.goBack() }
    fun openInBrowser() {
        ExternalLinks.open(context, urls.shareUrl(pane?.url ?: urls.assistantChat(dark, orgId)))
    }
    Scaffold(
        modifier = modifier.fillMaxSize().padding(contentPadding).consumeWindowInsets(contentPadding),
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = {
                    if (onClose != null) {
                        IconButton(onClick = onClose) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.action_back))
                        }
                    }
                },
                actions = {
                    IconButton(onClick = { pane?.reload() }) {
                        Icon(Icons.Rounded.Refresh, contentDescription = stringResource(R.string.action_reload))
                    }
                    IconButton(onClick = { openInBrowser() }) {
                        Icon(Icons.Rounded.OpenInBrowser, contentDescription = stringResource(R.string.action_open_in_browser))
                    }
                },
            )
        },
    ) { inner ->
        Box(Modifier.fillMaxSize().padding(inner).imePadding()) {
            if (pane != null) {
                WebContent(pane, Modifier.fillMaxSize(), StateAction(stringResource(R.string.action_open_in_browser)) { openInBrowser() })
            }
        }
    }
}
