package io.github.yogevm15.grafana.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.yogevm15.grafana.data.AppPreferences
import io.github.yogevm15.grafana.data.AssistantStatus
import io.github.yogevm15.grafana.data.DashboardSummary
import io.github.yogevm15.grafana.data.GrafanaApiClient
import io.github.yogevm15.grafana.data.GrafanaApiException
import io.github.yogevm15.grafana.data.GrafanaFolder
import io.github.yogevm15.grafana.data.GrafanaHealth
import io.github.yogevm15.grafana.data.GrafanaUser
import io.github.yogevm15.grafana.data.ThemeMode
import io.github.yogevm15.grafana.data.UnauthorizedException
import io.github.yogevm15.grafana.data.WebViewCookieStore
import io.github.yogevm15.grafana.util.UrlUtils
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class MainTab(val label: String) {
    HOME("Home"),
    BROWSE("Browse"),
    ASSISTANT("Assistant"),
    SETTINGS("Settings"),
}

sealed interface AppScreen {
    data object Booting : AppScreen
    data object Connect : AppScreen
    data object Login : AppScreen
    data object Main : AppScreen
    data class Dashboard(
        val summary: DashboardSummary,
        val openAssistantOnLoad: Boolean = false,
    ) : AppScreen
}

data class AppUiState(
    val screen: AppScreen = AppScreen.Booting,
    val selectedTab: MainTab = MainTab.HOME,
    val serverUrl: String = "",
    val health: GrafanaHealth? = null,
    val user: GrafanaUser? = null,
    val assistantStatus: AssistantStatus = AssistantStatus.Unknown,
    val dashboards: List<DashboardSummary> = emptyList(),
    val folders: List<GrafanaFolder> = emptyList(),
    val recentUids: List<String> = emptyList(),
    val selectedFolderUid: String? = null,
    val searchQuery: String = "",
    val themeMode: ThemeMode = ThemeMode.DARK,
    val isConnecting: Boolean = false,
    val isRefreshing: Boolean = false,
    val errorMessage: String? = null,
    val statusBanner: String? = null,
) {
    val starredDashboards: List<DashboardSummary>
        get() = dashboards.filter { it.isStarred }

    val recentDashboards: List<DashboardSummary>
        get() {
            val byUid = dashboards.associateBy { it.uid }
            return recentUids.mapNotNull { byUid[it] }
        }

    val filteredDashboards: List<DashboardSummary>
        get() {
            val q = searchQuery.trim().lowercase()
            return dashboards.filter { d ->
                val matchesFolder = selectedFolderUid == null || d.folderUid == selectedFolderUid
                val matchesQuery = q.isEmpty() ||
                    d.title.lowercase().contains(q) ||
                    (d.folderTitle?.lowercase()?.contains(q) == true) ||
                    d.tags.any { it.lowercase().contains(q) }
                matchesFolder && matchesQuery
            }
        }
}

class AppViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs = AppPreferences(application)
    private val cookieStore = WebViewCookieStore()
    private val api = GrafanaApiClient(cookieStore)

    private val _state = MutableStateFlow(
        AppUiState(
            serverUrl = prefs.serverUrl.orEmpty(),
            themeMode = prefs.themeMode,
            recentUids = prefs.recentDashboardUids,
        )
    )
    val state: StateFlow<AppUiState> = _state.asStateFlow()

    init {
        bootstrap()
    }

    private fun bootstrap() {
        val saved = prefs.serverUrl
        if (saved.isNullOrBlank()) {
            _state.update { it.copy(screen = AppScreen.Connect) }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(serverUrl = saved, isConnecting = true, errorMessage = null) }
            try {
                val health = api.health(saved)
                val user = api.currentUser(saved)
                _state.update {
                    it.copy(
                        health = health,
                        user = user,
                        screen = AppScreen.Main,
                        isConnecting = false,
                    )
                }
                refreshContent()
            } catch (_: UnauthorizedException) {
                _state.update { it.copy(screen = AppScreen.Login, isConnecting = false) }
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        screen = AppScreen.Connect,
                        isConnecting = false,
                        errorMessage = e.message ?: "Could not reach Grafana server.",
                    )
                }
            }
        }
    }

    fun connectToServer(rawUrl: String) {
        val normalized = UrlUtils.normalizeServerUrl(rawUrl).getOrElse { err ->
            _state.update { it.copy(errorMessage = err.message) }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(isConnecting = true, errorMessage = null) }
            try {
                val health = api.health(normalized)
                if (health.database.lowercase() != "ok") {
                    _state.update {
                        it.copy(
                            isConnecting = false,
                            errorMessage = "Grafana database reported '${health.database}'.",
                        )
                    }
                    return@launch
                }
                val previous = prefs.serverUrl
                if (previous != null && previous != normalized) {
                    cookieStore.clearAll()
                    prefs.clearSessionState()
                }
                prefs.serverUrl = normalized
                _state.update {
                    it.copy(
                        serverUrl = normalized,
                        health = health,
                        user = null,
                        dashboards = emptyList(),
                        folders = emptyList(),
                        recentUids = prefs.recentDashboardUids,
                        assistantStatus = AssistantStatus.Unknown,
                        isConnecting = false,
                    )
                }
                val existingUser = runCatching { api.currentUser(normalized) }.getOrNull()
                if (existingUser != null) {
                    _state.update { it.copy(user = existingUser, screen = AppScreen.Main) }
                    refreshContent()
                } else {
                    _state.update { it.copy(screen = AppScreen.Login) }
                }
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        isConnecting = false,
                        errorMessage = e.message ?: "Could not reach Grafana server.",
                    )
                }
            }
        }
    }

    fun onSessionExpired() {
        _state.update {
            it.copy(
                user = null,
                screen = AppScreen.Login,
                statusBanner = "Session expired. Please sign in again.",
            )
        }
    }

    fun checkLoginComplete() {
        val server = _state.value.serverUrl
        if (server.isBlank() || _state.value.isConnecting) return
        viewModelScope.launch {
            _state.update { it.copy(isConnecting = true, errorMessage = null) }
            try {
                val user = api.currentUser(server)
                _state.update {
                    it.copy(
                        user = user,
                        screen = AppScreen.Main,
                        selectedTab = MainTab.HOME,
                        isConnecting = false,
                        statusBanner = null,
                    )
                }
                refreshContent()
            } catch (_: UnauthorizedException) {
                _state.update { it.copy(isConnecting = false) }
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        isConnecting = false,
                        errorMessage = e.message ?: "Unable to verify session.",
                    )
                }
            }
        }
    }

    fun refreshContent() {
        val server = _state.value.serverUrl
        if (server.isBlank()) return
        viewModelScope.launch {
            _state.update { it.copy(isRefreshing = true, statusBanner = null, assistantStatus = AssistantStatus.Checking) }
            try {
                val dashboards = api.dashboards(server)
                val folders = runCatching { api.folders(server) }.getOrDefault(emptyList())
                val assistant = api.probeAssistant(server)
                _state.update { state ->
                    val currentScreen = state.screen
                    val updatedScreen = if (currentScreen is AppScreen.Dashboard) {
                        val match = dashboards.find { it.uid == currentScreen.summary.uid }
                        if (match != null) currentScreen.copy(summary = match) else currentScreen
                    } else {
                        currentScreen
                    }
                    state.copy(
                        dashboards = dashboards,
                        folders = folders,
                        assistantStatus = assistant,
                        screen = updatedScreen,
                        isRefreshing = false,
                    )
                }
            } catch (_: UnauthorizedException) {
                _state.update {
                    it.copy(
                        isRefreshing = false,
                        user = null,
                        screen = AppScreen.Login,
                        statusBanner = "Session expired. Please sign in again.",
                    )
                }
            } catch (e: GrafanaApiException) {
                _state.update {
                    it.copy(
                        isRefreshing = false,
                        statusBanner = e.message ?: "Failed to refresh dashboards.",
                    )
                }
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        isRefreshing = false,
                        statusBanner = e.message ?: "Failed to refresh dashboards.",
                    )
                }
            }
        }
    }

    fun toggleStar(dashboard: DashboardSummary) {
        val server = _state.value.serverUrl
        if (server.isBlank()) return
        val next = !dashboard.isStarred
        updateStarLocally(dashboard.uid, next)
        viewModelScope.launch {
            try {
                api.setStarred(server, dashboard.uid, next)
            } catch (_: UnauthorizedException) {
                updateStarLocally(dashboard.uid, dashboard.isStarred)
                _state.update { it.copy(screen = AppScreen.Login, statusBanner = "Session expired.") }
            } catch (e: Exception) {
                updateStarLocally(dashboard.uid, dashboard.isStarred)
                _state.update { it.copy(statusBanner = e.message ?: "Failed to update star.") }
            }
        }
    }

    private fun updateStarLocally(uid: String, starred: Boolean) {
        _state.update { state ->
            val updatedList = state.dashboards.map {
                if (it.uid == uid) it.copy(isStarred = starred) else it
            }
            val updatedScreen = if (state.screen is AppScreen.Dashboard && state.screen.summary.uid == uid) {
                state.screen.copy(summary = state.screen.summary.copy(isStarred = starred))
            } else {
                state.screen
            }
            state.copy(dashboards = updatedList, screen = updatedScreen)
        }
    }

    fun openDashboard(summary: DashboardSummary, openAssistant: Boolean = false) {
        prefs.recordRecentDashboard(summary.uid)
        _state.update {
            it.copy(
                recentUids = prefs.recentDashboardUids,
                screen = AppScreen.Dashboard(summary = summary, openAssistantOnLoad = openAssistant),
            )
        }
    }

    fun closeDashboard() {
        _state.update { it.copy(screen = AppScreen.Main) }
    }

    fun selectTab(tab: MainTab) {
        _state.update { it.copy(selectedTab = tab, screen = AppScreen.Main) }
    }

    fun setSearchQuery(query: String) {
        _state.update { it.copy(searchQuery = query) }
    }

    fun selectFolder(folderUid: String?) {
        _state.update { it.copy(selectedFolderUid = folderUid) }
    }

    fun setThemeMode(mode: ThemeMode) {
        prefs.themeMode = mode
        _state.update { it.copy(themeMode = mode) }
    }

    fun openServerConnect() {
        _state.update { it.copy(screen = AppScreen.Connect, errorMessage = null) }
    }

    fun clearBanner() {
        _state.update { it.copy(statusBanner = null, errorMessage = null) }
    }

    fun signOut() {
        val server = _state.value.serverUrl
        viewModelScope.launch {
            if (server.isNotBlank()) {
                api.logout(server)
            } else {
                cookieStore.clearAll()
            }
            prefs.clearSessionState()
            _state.update {
                it.copy(
                    user = null,
                    dashboards = emptyList(),
                    folders = emptyList(),
                    recentUids = emptyList(),
                    selectedFolderUid = null,
                    searchQuery = "",
                    assistantStatus = AssistantStatus.Unknown,
                    screen = if (server.isNotBlank()) AppScreen.Login else AppScreen.Connect,
                    selectedTab = MainTab.HOME,
                    statusBanner = null,
                )
            }
        }
    }
}
