package io.github.yogevm15.grafana.ui.screens

import android.webkit.WebView
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.ui.components.GrafanaWebView
import io.github.yogevm15.grafana.util.UrlUtils

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LoginScreen(
    serverUrl: String,
    darkTheme: Boolean,
    errorMessage: String?,
    onChangeServer: () -> Unit,
    onLoginCandidate: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var webView by remember { mutableStateOf<WebView?>(null) }
    var webError by remember { mutableStateOf<String?>(null) }
    val loginUrl = remember(serverUrl) { UrlUtils.loginUrl(serverUrl) }
    val hostLabel = remember(serverUrl) { serverUrl.removePrefix("https://").removePrefix("http://") }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Sign in to Grafana", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = hostLabel,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onChangeServer) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Change server")
                    }
                },
                actions = {
                    IconButton(onClick = { webView?.reload() }) {
                        Icon(Icons.Outlined.Refresh, contentDescription = "Reload login page")
                    }
                    TextButton(onClick = onLoginCandidate) {
                        Text("Continue")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            val banner = webError ?: errorMessage
            if (!banner.isNullOrBlank()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = banner,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
            GrafanaWebView(
                url = loginUrl,
                serverUrl = serverUrl,
                darkTheme = darkTheme,
                allowExternalNavigation = true,
                onWebViewCreated = { webView = it },
                onPageChanged = { url ->
                    if (UrlUtils.isSameOrigin(serverUrl, url) && !UrlUtils.isLoginPath(serverUrl, url)) {
                        onLoginCandidate()
                    }
                },
                onPageFinished = { url ->
                    webError = null
                    if (UrlUtils.isSameOrigin(serverUrl, url) && !UrlUtils.isLoginPath(serverUrl, url)) {
                        onLoginCandidate()
                    }
                },
                onError = { webError = it },
                modifier = Modifier.weight(1f),
            )
        }
    }
}
