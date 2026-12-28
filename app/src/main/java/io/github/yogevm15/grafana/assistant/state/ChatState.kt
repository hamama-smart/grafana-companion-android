package io.github.yogevm15.grafana.assistant.state

import io.github.yogevm15.grafana.assistant.AssistantPageContext
import io.github.yogevm15.grafana.assistant.data.Conversation
import io.github.yogevm15.grafana.assistant.data.ConversationSummary
import io.github.yogevm15.grafana.assistant.data.Exchange
import io.github.yogevm15.grafana.assistant.engine.AssistantMode
import io.github.yogevm15.grafana.assistant.engine.Rule
import io.github.yogevm15.grafana.assistant.engine.Step
import io.github.yogevm15.grafana.assistant.net.AssistantConfig
import io.github.yogevm15.grafana.assistant.net.Datasource
import io.github.yogevm15.grafana.assistant.net.MonthlyUsage

/** Whether the assistant can be used on this server. */
sealed interface Health {
    data object Loading : Health
    data object Ready : Health
    /** No provider key is set; an admin has to do that first. */
    data class NotConfigured(val isAdmin: Boolean) : Health
    data object PluginMissing : Health
    data object SessionEnded : Health
    data object Offline : Health
    data class Failed(val message: String) : Health
}

/** Whether Grafana's own tools (dashboards, data, alerts) can be used. */
sealed interface GrafanaTools {
    data object Loading : GrafanaTools
    data object Ready : GrafanaTools
    data object NotInstalled : GrafanaTools
    data object Off : GrafanaTools
    data class Failed(val message: String) : GrafanaTools
}

/** The answer being written, which may belong to a conversation that isn't on screen. */
data class LiveAnswer(val conversationId: String, val steps: List<Step>)

/** The request is sent again at [until] (System.currentTimeMillis). */
data class RetryNotice(
    val status: Int,
    val until: Long,
    /** It waits for other answers of the same user, not for the provider. */
    val ownAnswers: Boolean = false,
)

data class ChatState(
    val conversations: List<ConversationSummary> = emptyList(),
    val current: Conversation = Conversation.new(),
    val live: LiveAnswer? = null,
    val retry: RetryNotice? = null,
    /** The older messages are being summarized because the user asked for it. */
    val compacting: Boolean = false,
    /** The last message of the conversation on screen is being edited. */
    val editing: Boolean = false,
    /** What goes with the next message. */
    val context: AssistantPageContext? = null,
    val panelTitle: String? = null,
    val health: Health = Health.Loading,
    val tools: GrafanaTools = GrafanaTools.Loading,
    val config: AssistantConfig? = null,
    val model: String? = null,
    val effort: String? = null,
    /** The context size chosen for this model; null for its default. */
    val contextSize: Int? = null,
    val mode: AssistantMode = AssistantMode.Assistant,
    val userRules: List<Rule> = emptyList(),
    /** Reading the models beyond the recommended ones. */
    val modelsLoading: Boolean = false,
    /** Why some models are missing from the list; empty when there's no reason given. */
    val modelsError: String? = null,
    /** This month's usage; null when unknown or not counted. */
    val usage: MonthlyUsage? = null,
    /** Size of the tool definitions sent with every request, for the context meter. */
    val toolChars: Int = 0,
    val datasources: List<Datasource> = emptyList(),
) {
    val busy: Boolean get() = live != null || compacting

    /** A new question can be sent. */
    val canAsk: Boolean get() = health == Health.Ready && !blocked

    /** Something is running, or the monthly limit is reached. */
    val blocked: Boolean get() = busy || usage?.reached == true

    /** The steps being written in the conversation on screen. */
    val liveSteps: List<Step>? get() = live?.takeIf { it.conversationId == current.id }?.steps
    val lastExchange: Exchange? get() = current.exchanges.lastOrNull()
}

/** Things that happen once. */
sealed interface AssistantEvent {
    /** The assistant opens a Grafana page, a path below the base URL. */
    data class OpenPage(val path: String) : AssistantEvent
    data class Finished(val conversationId: String, val title: String, val exchange: Exchange) : AssistantEvent
    data object ConversationSent : AssistantEvent
    data object Compacted : AssistantEvent
    data object CompactFailed : AssistantEvent
    /** The chosen model is no longer offered; [label] is used instead. */
    data class ModelReplaced(val label: String) : AssistantEvent
    data object SettingsNotSaved : AssistantEvent
    data object StorageFailed : AssistantEvent
    /** The file of a chat can't be read any more. */
    data object Damaged : AssistantEvent
}
