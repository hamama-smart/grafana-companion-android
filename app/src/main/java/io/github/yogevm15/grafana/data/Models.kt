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
    val orgName: String = "",
) {
    val displayName: String get() = name.ifBlank { login }
}

data class GrafanaFolder(
    val uid: String,
    val title: String,
    val parentUid: String? = null,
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

/** All dashboards and folders the user can see. */
data class Library(
    val dashboards: List<DashboardSummary>,
    val folders: List<GrafanaFolder>,
) {
    private val foldersByUid by lazy { folders.associateBy { it.uid } }

    fun folder(uid: String): GrafanaFolder? = foldersByUid[uid]

    fun withStar(uid: String, starred: Boolean) =
        copy(dashboards = dashboards.map { if (it.uid == uid) it.copy(isStarred = starred) else it })
}

/** Kept with its title so that it shows even when the dashboard isn't in the list. */
data class RecentDashboard(
    val uid: String,
    val title: String,
    val folderTitle: String?,
    val openedAt: Long,
)

/** One alert rule that is firing now, with all its instances. */
data class FiringAlert(
    val name: String,
    val summary: String?,
    val severity: String?,
    val folder: String?,
    val count: Int,
    val since: Long?,
    /** The page to open for it, below the server's base URL. */
    val path: String?,
)

sealed interface AssistantStatus {
    data object Unknown : AssistantStatus
    data class Available(
        val configured: Boolean,
        val defaultModel: String,
        val modelCount: Int,
    ) : AssistantStatus
    data object NotInstalled : AssistantStatus
    data object Unreachable : AssistantStatus
}

enum class ThemeMode { SYSTEM, LIGHT, DARK }

open class GrafanaApiException(message: String, val statusCode: Int = 0) : Exception(message)

/** An answer that would take up more of the phone's memory than one may. The app would end otherwise. */
class TooMuchDataException : GrafanaApiException(TOO_MUCH_DATA)

internal const val TOO_MUCH_DATA = "Too much data for this phone"

/** How many bytes one answer may take up. Several come in at once, next to those on the screen. */
internal val MOST_MEMORY: Long = Runtime.getRuntime().maxMemory() / 6

class UnauthorizedException(message: String = "Session expired. Please sign in again.") :
    GrafanaApiException(message, 401)
