package io.github.yogevm15.grafana.ui

import androidx.annotation.StringRes
import io.github.yogevm15.grafana.data.AssistantStatus
import io.github.yogevm15.grafana.data.ConnectProblem
import io.github.yogevm15.grafana.data.FiringAlert
import io.github.yogevm15.grafana.data.GrafanaSession
import io.github.yogevm15.grafana.data.GrafanaUser
import io.github.yogevm15.grafana.data.Library
import io.github.yogevm15.grafana.data.OutsideFiring
import io.github.yogevm15.grafana.data.RecentDashboard
import io.github.yogevm15.grafana.data.ThemeMode
import io.github.yogevm15.grafana.util.GrafanaUrls

enum class Phase { STARTING, CONNECT, LOGIN, UNREACHABLE, READY }

data class ConnectState(
    val isConnecting: Boolean = false,
    val problem: ConnectProblem? = null,
    /** Where Back goes, or null when there is nothing to go back to. */
    val returnTo: Phase? = null,
)

data class LoginState(
    val isChecking: Boolean = false,
    /** The user asked for the check and is waiting for it. */
    val byUser: Boolean = false,
    val reason: Reason? = null,
) {
    enum class Reason {
        SESSION_EXPIRED, NOT_SIGNED_IN_YET, UNREACHABLE, SIGN_OUT_INCOMPLETE,

        /** Grafana took the password, but the session it gave isn't there: a cookie only for https, for one. */
        SESSION_NOT_KEPT,
    }
}

data class AppState(
    val phase: Phase = Phase.STARTING,
    val urls: GrafanaUrls? = null,
    val version: String = "",
    val session: GrafanaSession? = null,
    /** Null until the list was loaded once, now or in an earlier run. */
    val library: Library? = null,
    val recents: List<RecentDashboard> = emptyList(),
    /** Those of Grafana's own rules. Null while unknown or when the user may not see alerts. */
    val alerts: List<FiringAlert>? = null,
    val outside: OutsideFiring = OutsideFiring(),
    val assistant: AssistantStatus = AssistantStatus.Unknown,
    val isCheckingAssistant: Boolean = false,
    /** The user asked for a refresh and is waiting for it. */
    val isRefreshing: Boolean = false,
    /** Why the last refresh failed. The lists then show what was saved earlier. */
    val refreshProblem: RefreshProblem? = null,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val wallpaperColors: Boolean = true,
    val connect: ConnectState = ConnectState(),
    val login: LoginState = LoginState(),
) {
    val user: GrafanaUser? get() = session?.user

    /** All that fires, worst first. Null when nothing is known. */
    val firing: List<FiringAlert>?
        get() = if (outside.alerts.isEmpty()) alerts else (alerts.orEmpty() + outside.alerts).sortedWith(FiringAlert.WORST_FIRST)

    /** Nothing fires, and everyone who would know has just said so. */
    val isQuiet: Boolean get() = firing?.isEmpty() == true && outside.isComplete && !outside.isMissing && refreshProblem == null

    /** Nothing is known to fire, but not all rules could be read. */
    val areAlertsMissing: Boolean get() = firing?.isEmpty() == true && outside.isMissing && refreshProblem == null

    /** Whether to offer the assistant outside its own tab. */
    val offersAssistant: Boolean get() = (assistant as? AssistantStatus.Available)?.configured == true
}

sealed interface RefreshProblem {
    data class Offline(val cause: ConnectProblem) : RefreshProblem
    data class Refused(val message: String) : RefreshProblem
}

/** A short message with an optional action, shown once. */
data class Notice(
    @param:StringRes val text: Int,
    val args: List<Any> = emptyList(),
    val action: Action? = null,
) {
    data class Action(@param:StringRes val label: Int, val run: () -> Unit)
}
