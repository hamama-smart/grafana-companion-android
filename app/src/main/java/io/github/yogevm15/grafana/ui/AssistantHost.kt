package io.github.yogevm15.grafana.ui

import android.content.Context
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.AssistantLaunch
import io.github.yogevm15.grafana.assistant.AssistantScreen
import io.github.yogevm15.grafana.assistant.AssistantSessions
import io.github.yogevm15.grafana.data.AssistantStatus
import io.github.yogevm15.grafana.ui.components.Loading
import io.github.yogevm15.grafana.ui.components.StateAction
import io.github.yogevm15.grafana.ui.components.StateMessage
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
    actions: AssistantActions,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val session = state.session ?: return
    var openAnyway by rememberSaveable { mutableStateOf(false) }
    val assistant = state.assistant
    when {
        openAnyway || (assistant is AssistantStatus.Available && assistant.configured) -> {
            AssistantScreen(
                session, launch, actions.onLaunchHandled, actions.onOpenInGrafana,
                actions.onOpenWebAssistant, actions.onSessionEnded, contentPadding, modifier,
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
suspend fun endAssistant(context: Context, deleteChats: Boolean) {
    withContext(Dispatchers.Main) { if (deleteChats) AssistantSessions.deleteAll(context) else AssistantSessions.clear(context) }
    if (deleteChats) withContext(Dispatchers.Main) {
        try {
            WebStorage.getInstance().deleteAllData()
        } catch (_: RuntimeException) {
            // Without a WebView there is nothing of a page either.
        }
    }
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
