package io.github.yogevm15.grafana.ui

import android.webkit.WebStorage
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.rounded.Key
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.AssistantLaunch
import io.github.yogevm15.grafana.data.AssistantStatus
import io.github.yogevm15.grafana.ui.components.Loading
import io.github.yogevm15.grafana.ui.components.StateAction
import io.github.yogevm15.grafana.ui.components.StateMessage
import io.github.yogevm15.grafana.ui.screens.WebAssistantScreen
import io.github.yogevm15.grafana.util.GrafanaUrls
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class AssistantActions(
    val onLaunchHandled: () -> Unit = {},
    val onOpenInGrafana: (path: String) -> Unit = {},
    val onOpenWebAssistant: () -> Unit = {},
    val onSessionEnded: () -> Unit = {},
    val onCheckAgain: () -> Unit = {},
)

/**
 * The assistant tab: the assistant itself, or why there is none.
 *
 * @param contentPadding what the app's and the system's bars cover
 */
@Composable
fun AssistantHost(
    state: AppState,
    launch: AssistantLaunch?,
    dark: Boolean,
    actions: AssistantActions,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val session = state.session ?: return
    val urls = state.urls ?: return
    var openAnyway by rememberSaveable { mutableStateOf(false) }
    val assistant = state.assistant
    when {
        openAnyway || (assistant is AssistantStatus.Available && assistant.configured) -> {
            // The native assistant plugs in here:
            // AssistantScreen(session, launch, actions.onLaunchHandled, actions.onOpenInGrafana,
            //     actions.onOpenWebAssistant, actions.onSessionEnded, contentPadding, modifier)
            LaunchedEffect(launch) { if (launch != null) actions.onLaunchHandled() }
            WebAssistantScreen(
                urls = urls, orgId = session.user.orgId, dark = dark, title = stringResource(R.string.tab_assistant),
                onClose = null, onSessionExpired = actions.onSessionEnded, contentPadding = contentPadding, modifier = modifier,
            )
        }
        assistant is AssistantStatus.Available -> Message(
            contentPadding, modifier,
        ) {
            val isAdmin = session.user.isGrafanaAdmin || session.user.role.equals("Admin", ignoreCase = true)
            StateMessage(
                Icons.Rounded.Key, stringResource(R.string.no_assistant_setup_title),
                text = stringResource(if (isAdmin) R.string.no_assistant_setup_admin else R.string.no_assistant_setup_user),
                action = if (isAdmin) {
                    StateAction(stringResource(R.string.no_assistant_setup_action)) {
                        actions.onOpenInGrafana("plugins/${GrafanaUrls.ASSISTANT_PLUGIN_ID}")
                    }
                } else {
                    null
                },
                secondAction = checkAgain(state, actions),
            )
        }
        assistant == AssistantStatus.NotInstalled -> Message(contentPadding, modifier) {
            StateMessage(
                Icons.Outlined.AutoAwesome, stringResource(R.string.no_assistant_missing_title),
                text = stringResource(R.string.no_assistant_missing_text), secondAction = checkAgain(state, actions),
            )
        }
        state.isCheckingAssistant -> Loading(modifier.fillMaxSize())
        // A failed check says nothing about the assistant, so it doesn't stand in the way.
        else -> Message(contentPadding, modifier) {
            StateMessage(
                Icons.Outlined.AutoAwesome, stringResource(R.string.no_assistant_unknown_title), isError = true,
                action = StateAction(stringResource(R.string.action_retry), actions.onCheckAgain),
                secondAction = StateAction(stringResource(R.string.no_assistant_open_anyway)) { openAnyway = true },
            )
        }
    }
}

/** Called on sign-out. Grafana's own assistant page keeps its chats in the WebView's storage. */
suspend fun endAssistant(deleteChats: Boolean) {
    // The native assistant ends here too: AssistantSessions.clear(), and its saved conversations if deleteChats.
    if (deleteChats) withContext(Dispatchers.Main) { WebStorage.getInstance().deleteAllData() }
}

@Composable
private fun checkAgain(state: AppState, actions: AssistantActions) = StateAction(
    stringResource(if (state.isCheckingAssistant) R.string.settings_assistant_checking else R.string.action_retry),
) { if (!state.isCheckingAssistant) actions.onCheckAgain() }

@Composable
private fun Message(contentPadding: PaddingValues, modifier: Modifier, content: @Composable () -> Unit) {
    Box(
        modifier.fillMaxSize().padding(contentPadding),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.verticalScroll(rememberScrollState())) { content() }
    }
}
