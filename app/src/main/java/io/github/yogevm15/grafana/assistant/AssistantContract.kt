package io.github.yogevm15.grafana.assistant

/** What the user was looking at when they opened the assistant. */
data class AssistantPageContext(
    val dashboardUid: String,
    val dashboardTitle: String,
    /** The dashboard's current path and query (time range, variables), below the server's base URL. */
    val path: String,
    val panelId: String? = null,
    /** The panel's name as it was on the screen: one with variables, or a copy for one value, has another in the dashboard's JSON. */
    val panelTitle: String? = null,
)

/** A request to open the assistant from elsewhere in the app; [id] makes repeated requests distinct. */
data class AssistantLaunch(
    val id: Long,
    val context: AssistantPageContext? = null,
    /** Put in the composer; sent right away only with [autoSend]. */
    val prompt: String? = null,
    val autoSend: Boolean = false,
    val newConversation: Boolean = false,
    /** Opens this conversation, and does nothing else. */
    val conversationId: String? = null,
)
