package io.github.yogevm15.grafana.assistant.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Troubleshoot
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.state.ChatState
import io.github.yogevm15.grafana.assistant.state.GrafanaTools
import io.github.yogevm15.grafana.assistant.state.Health

class NoticeActions(
    val retry: () -> Unit = {},
    val signIn: () -> Unit = {},
    val openConfiguration: () -> Unit = {},
    val openLlmConfiguration: () -> Unit = {},
    val checkUsage: () -> Unit = {},
)

private class NoticeText(val icon: ImageVector, val title: String, val body: String, val button: String?, val onClick: () -> Unit)

@Composable
private fun healthNotice(health: Health, actions: NoticeActions): NoticeText? {
    val again = stringResource(R.string.assistant_try_again)
    return when (health) {
        Health.Loading, Health.Ready -> null
        is Health.NotConfigured -> NoticeText(
            Icons.Outlined.Key,
            stringResource(R.string.assistant_not_configured_title),
            stringResource(if (health.isAdmin) R.string.assistant_not_configured_admin else R.string.assistant_not_configured_user),
            if (health.isAdmin) stringResource(R.string.assistant_open_configuration) else again,
            if (health.isAdmin) actions.openConfiguration else actions.retry,
        )
        Health.PluginMissing -> NoticeText(
            Icons.Outlined.Extension, stringResource(R.string.assistant_missing_title), stringResource(R.string.assistant_missing_body), again, actions.retry,
        )
        Health.SessionEnded -> NoticeText(
            Icons.Outlined.Lock, stringResource(R.string.assistant_session_title), stringResource(R.string.assistant_session_body),
            stringResource(R.string.assistant_sign_in), actions.signIn,
        )
        Health.Offline -> NoticeText(
            Icons.Outlined.CloudOff, stringResource(R.string.assistant_offline_title), stringResource(R.string.assistant_offline_body), again, actions.retry,
        )
        is Health.Failed -> NoticeText(
            Icons.Outlined.ErrorOutline, stringResource(R.string.assistant_failed_title),
            health.message.ifEmpty { stringResource(R.string.assistant_error_unknown) }, again, actions.retry,
        )
    }
}

/** Fills the empty chat when the assistant can't be used. */
@Composable
fun HealthPage(health: Health, actions: NoticeActions, modifier: Modifier = Modifier) {
    val n = healthNotice(health, actions) ?: return
    Column(modifier.fillMaxWidth().padding(24.dp), Arrangement.spacedBy(16.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.secondaryContainer) {
            Icon(n.icon, null, Modifier.padding(20.dp).size(32.dp))
        }
        Text(n.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Text(
            n.body, Modifier.widthIn(max = 420.dp), style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
        )
        if (n.button != null) Button(n.onClick) { Text(n.button) }
    }
}

/** The same above the composer, when there is a conversation to read. */
@Composable
fun HealthBanner(health: Health, actions: NoticeActions) {
    val n = healthNotice(health, actions) ?: return
    Banner(n.icon, n.title, n.button, n.onClick)
}

@Composable
fun ToolsBanner(state: ChatState, actions: NoticeActions, onDismiss: () -> Unit) {
    val admin = state.config?.isAdmin == true
    val body = when (state.tools) {
        GrafanaTools.Loading, GrafanaTools.Ready -> return
        GrafanaTools.NotInstalled -> R.string.assistant_tools_not_installed
        GrafanaTools.Off -> R.string.assistant_tools_off
        is GrafanaTools.Failed -> R.string.assistant_tools_failed
    }
    val setUp = admin && state.tools !is GrafanaTools.Failed
    Banner(
        Icons.Outlined.Extension, stringResource(body),
        stringResource(if (setUp) R.string.assistant_set_up else R.string.assistant_try_again),
        if (setUp) actions.openLlmConfiguration else actions.retry, onDismiss,
    )
}

/** Asked only while an answer takes long, when the point of it is plain. */
@Composable
fun NotifyBanner(onAllow: () -> Unit, onDismiss: () -> Unit) =
    Banner(Icons.Outlined.NotificationsActive, stringResource(R.string.assistant_notify_ask), stringResource(R.string.assistant_notify_allow), onAllow, onDismiss)

@Composable
internal fun Banner(icon: ImageVector, text: String, button: String?, onClick: () -> Unit, onDismiss: (() -> Unit)? = null, error: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val on = if (error) colors.onErrorContainer else colors.onSecondaryContainer
    // Beside a long or large text the button would leave it a narrow column.
    val below = button != null && (text.length > 90 || LocalDensity.current.fontScale > 1.2f)
    val action = @Composable { if (button != null) TextButton(onClick, colors = ButtonDefaults.textButtonColors(contentColor = on)) { Text(button) } }
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = if (error) colors.errorContainer else colors.secondaryContainer, contentColor = on) {
        Column(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)) {
            Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, null, Modifier.padding(end = 12.dp).size(20.dp))
                Text(text, Modifier.weight(1f).padding(top = 8.dp, bottom = if (below) 0.dp else 8.dp, end = if (onDismiss == null && (below || button == null)) 12.dp else 0.dp), style = MaterialTheme.typography.bodyMedium)
                if (!below) action()
                if (onDismiss != null) IconButton(onDismiss) { Icon(Icons.Outlined.Close, stringResource(R.string.assistant_dismiss), Modifier.size(20.dp)) }
            }
            // Its words line up with the text above.
            if (below) Box(Modifier.padding(start = 20.dp)) { action() }
        }
    }
}

private class Suggestion(val icon: ImageVector, val text: Int)

/** The start of a conversation: what can be asked about what the user is looking at. */
@Composable
fun Welcome(state: ChatState, onPick: (String) -> Unit, modifier: Modifier = Modifier) {
    val suggestions = when {
        state.context?.panelId != null -> listOf(
            Suggestion(Icons.Outlined.Insights, R.string.assistant_suggest_panel_explain),
            Suggestion(Icons.Outlined.Troubleshoot, R.string.assistant_suggest_panel_unusual),
            Suggestion(Icons.Outlined.Search, R.string.assistant_suggest_panel_compare),
        )
        state.context != null -> listOf(
            Suggestion(Icons.Outlined.Insights, R.string.assistant_suggest_dashboard_summary),
            Suggestion(Icons.Outlined.Troubleshoot, R.string.assistant_suggest_dashboard_unusual),
            Suggestion(Icons.Outlined.Search, R.string.assistant_suggest_dashboard_silent),
        )
        else -> listOf(
            Suggestion(Icons.Outlined.NotificationsActive, R.string.assistant_suggest_alerts),
            Suggestion(Icons.Outlined.Storage, R.string.assistant_suggest_data),
            Suggestion(Icons.Outlined.Search, R.string.assistant_suggest_dashboards),
        )
    }
    Column(modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp, Alignment.CenterVertically)) {
        Box(
            Modifier.padding(bottom = 4.dp).size(56.dp).background(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.shapes.large),
            Alignment.Center,
        ) { Icon(Icons.Outlined.AutoAwesome, null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer) }
        Text(
            stringResource(
                when {
                    state.context?.panelId != null -> R.string.assistant_welcome_panel
                    state.context != null -> R.string.assistant_welcome_context
                    else -> R.string.assistant_welcome
                },
            ),
            Modifier.padding(bottom = 8.dp).semantics { heading() },
            style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.SemiBold),
        )
        val enabled = state.canAsk
        suggestions.forEach { s ->
            val text = stringResource(s.text)
            Card(
                { onPick(text) }, Modifier.fillMaxWidth(), enabled, MaterialTheme.shapes.large,
                CardDefaults.cardColors(MaterialTheme.colorScheme.surfaceContainerHigh, disabledContainerColor = MaterialTheme.colorScheme.surfaceContainer),
            ) {
                Row(Modifier.heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 12.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
                    Icon(s.icon, null, tint = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(text, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}
