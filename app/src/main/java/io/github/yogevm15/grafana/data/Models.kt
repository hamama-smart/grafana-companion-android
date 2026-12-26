package io.github.yogevm15.grafana.data

data class GrafanaHealth(
    val database: String,
    val version: String,
)

data class GrafanaUser(
    val id: Long,
    val orgId: Long,
    val login: String,
    val name: String,
    val email: String,
    val role: String,
    val isGrafanaAdmin: Boolean,
) {
    val displayName: String get() = name.ifBlank { login }
}

data class GrafanaFolder(
    val uid: String,
    val title: String,
)

data class DashboardSummary(
    val uid: String,
    val title: String,
    val url: String,
    val folderUid: String?,
    val folderTitle: String?,
    val tags: List<String>,
    val isStarred: Boolean,
)

sealed interface AssistantStatus {
    data object Unknown : AssistantStatus
    data object Checking : AssistantStatus
    data class Available(
        val configured: Boolean,
        val defaultModel: String,
        val modelCount: Int,
    ) : AssistantStatus
    data object NotInstalled : AssistantStatus
    data class Error(val message: String) : AssistantStatus
}

enum class ThemeMode(val label: String) {
    SYSTEM("System"),
    DARK("Dark"),
    LIGHT("Light"),
}

open class GrafanaApiException(message: String, val statusCode: Int = 0) : Exception(message)
class UnauthorizedException(message: String = "Session expired. Please sign in again.") :
    GrafanaApiException(message, 401)
