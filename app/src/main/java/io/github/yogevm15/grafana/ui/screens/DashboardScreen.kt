package io.github.yogevm15.grafana.ui.screens

import android.content.Intent
import android.net.Uri
import android.webkit.WebView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.data.AssistantStatus
import io.github.yogevm15.grafana.data.DashboardSummary
import io.github.yogevm15.grafana.ui.components.GrafanaWebView
import io.github.yogevm15.grafana.util.UrlUtils

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(
    serverUrl: String,
    orgId: Long?,
    dashboard: DashboardSummary,
    darkTheme: Boolean,
    assistantStatus: AssistantStatus,
    openAssistantOnLoad: Boolean,
    onBack: () -> Unit,
    onToggleStar: () -> Unit,
    onOpenAssistantTab: () -> Unit,
    onSessionExpired: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var webView by remember { mutableStateOf<WebView?>(null) }
    var canGoBack by remember { mutableStateOf(false) }
    var kioskMode by remember { mutableStateOf(!openAssistantOnLoad) }
    var pendingAssistantOpen by remember { mutableStateOf(openAssistantOnLoad) }
    var menuExpanded by remember { mutableStateOf(false) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var currentUrl by remember {
        mutableStateOf(
            UrlUtils.dashboardUrl(
                serverUrl = serverUrl,
                uid = dashboard.uid,
                orgId = orgId,
                darkTheme = darkTheme,
                kiosk = !openAssistantOnLoad,
            )
        )
    }

    val targetUrl = remember(serverUrl, dashboard.uid, orgId, darkTheme, kioskMode) {
        UrlUtils.dashboardUrl(
            serverUrl = serverUrl,
            uid = dashboard.uid,
            orgId = orgId,
            darkTheme = darkTheme,
            kiosk = kioskMode,
        )
    }

    val handleBack = {
        val view = webView
        if (view != null && view.canGoBack()) {
            view.goBack()
        } else {
            onBack()
        }
    }

    BackHandler(onBack = handleBack)

    fun triggerAssistantOverlay(view: WebView?) {
        if (view == null) return
        // Click Grafana's own top-bar assistant button when available so the
        // Assistant opens with live dashboard context and tools.
        val js = """
            (function() {
              const direct = document.querySelector(
                '[aria-label*="Assistant" i], [data-testid*="assistant" i], button[aria-label*="Open Grafana Assistant" i]'
              );
              if (direct) { direct.click(); return 'clicked'; }
              const byText = Array.from(document.querySelectorAll('button')).find(
                (b) => /Grafana Assistant/i.test((b.getAttribute('aria-label') || '') + ' ' + (b.textContent || ''))
              );
              if (byText) { byText.click(); return 'clicked'; }
              return 'missing';
            })();
        """.trimIndent()
        view.evaluateJavascript(js) { result ->
            if (result != "\"clicked\"") {
                onOpenAssistantTab()
            }
        }
    }

    val assistantAvailable = assistantStatus is AssistantStatus.Available && assistantStatus.configured

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = dashboard.title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = handleBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = if (canGoBack) "Previous view" else "Back",
                        )
                    }
                },
                actions = {
                    if (assistantAvailable) {
                        IconButton(
                            onClick = {
                                if (kioskMode) {
                                    pendingAssistantOpen = true
                                    kioskMode = false
                                } else {
                                    triggerAssistantOverlay(webView)
                                }
                            },
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.AutoAwesome,
                                contentDescription = "Ask Assistant",
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                    IconButton(onClick = onToggleStar) {
                        Icon(
                            imageVector = if (dashboard.isStarred) Icons.Outlined.Star else Icons.Outlined.StarOutline,
                            contentDescription = if (dashboard.isStarred) "Unstar dashboard" else "Star dashboard",
                            tint = if (dashboard.isStarred) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                    IconButton(onClick = { menuExpanded = true }) {
                        Icon(Icons.Outlined.MoreVert, contentDescription = "More options")
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text(if (kioskMode) "Show Grafana toolbar" else "Hide Grafana toolbar") },
                            onClick = {
                                menuExpanded = false
                                kioskMode = !kioskMode
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Refresh") },
                            onClick = {
                                menuExpanded = false
                                loadError = null
                                webView?.reload()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Open in browser") },
                            onClick = {
                                menuExpanded = false
                                if (UrlUtils.isSafeExternalUrl(currentUrl)) {
                                    runCatching {
                                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(currentUrl)))
                                    }
                                }
                            },
                        )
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
            if (!loadError.isNullOrBlank()) {
                Text(
                    text = loadError!!,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }
            GrafanaWebView(
                url = targetUrl,
                serverUrl = serverUrl,
                darkTheme = darkTheme,
                onWebViewCreated = { webView = it },
                onPageChanged = { url ->
                    currentUrl = url
                    if (UrlUtils.isLoginPath(serverUrl, url)) {
                        onSessionExpired()
                    }
                },
                onPageFinished = { url ->
                    loadError = null
                    currentUrl = url
                    if (pendingAssistantOpen && !kioskMode) {
                        pendingAssistantOpen = false
                        // Give Grafana's React header a moment to attach extension buttons.
                        webView?.postDelayed({ triggerAssistantOverlay(webView) }, 900L)
                    }
                },
                onError = { loadError = it },
                onCanGoBackChanged = { canGoBack = it },
                modifier = Modifier.weight(1f),
            )
        }
    }
}
