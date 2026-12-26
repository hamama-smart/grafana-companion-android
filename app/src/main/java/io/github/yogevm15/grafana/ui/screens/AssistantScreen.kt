package io.github.yogevm15.grafana.ui.screens

import android.content.Intent
import android.net.Uri
import android.webkit.WebView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.OpenInBrowser
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.data.AssistantStatus
import io.github.yogevm15.grafana.ui.components.GrafanaWebView
import io.github.yogevm15.grafana.util.UrlUtils

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AssistantScreen(
    serverUrl: String,
    orgId: Long?,
    darkTheme: Boolean,
    assistantStatus: AssistantStatus,
    onRetryProbe: () -> Unit,
    onSessionExpired: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var webView by remember { mutableStateOf<WebView?>(null) }
    val chatUrl = remember(serverUrl, orgId, darkTheme) {
        UrlUtils.assistantChatUrl(serverUrl, orgId, darkTheme)
    }

    Column(modifier = modifier.fillMaxSize()) {
        TopAppBar(
            title = {
                Text(
                    text = "Assistant",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                )
            },
            actions = {
                if (assistantStatus !is AssistantStatus.NotInstalled) {
                    IconButton(onClick = { webView?.reload() }) {
                        Icon(Icons.Outlined.Refresh, contentDescription = "Reload assistant")
                    }
                    IconButton(
                        onClick = {
                            if (UrlUtils.isSafeExternalUrl(chatUrl)) {
                                runCatching {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(chatUrl)))
                                }
                            }
                        },
                    ) {
                        Icon(Icons.Outlined.OpenInBrowser, contentDescription = "Open assistant in browser")
                    }
                }
            },
        )

        if (assistantStatus is AssistantStatus.NotInstalled) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(
                    imageVector = Icons.Outlined.AutoAwesome,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(48.dp),
                )
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = "Assistant not detected",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "This server does not expose the grafana-assistant-app plugin. Connect to a Grafana server with grafana-assistant-byok installed to chat with your dashboards and data.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(20.dp))
                Button(onClick = onRetryProbe) {
                    Text("Check again")
                }
            }
        } else {
            // Loads the plugin's full chat page directly so MCP tools over Grafana Live,
            // rules, compaction, model picker, and history stay in sync with the plugin.
            GrafanaWebView(
                url = chatUrl,
                serverUrl = serverUrl,
                darkTheme = darkTheme,
                onWebViewCreated = { webView = it },
                onPageChanged = { url ->
                    if (UrlUtils.isLoginPath(serverUrl, url)) {
                        onSessionExpired()
                    }
                },
                modifier = Modifier.weight(1f),
            )
        }
    }
}
