package io.github.yogevm15.grafana.data

import android.content.Context

class AppPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("grafana_companion_prefs", Context.MODE_PRIVATE)

    var serverUrl: String?
        get() = prefs.getString(KEY_SERVER_URL, null)
        set(value) {
            prefs.edit().apply {
                if (value == null) remove(KEY_SERVER_URL) else putString(KEY_SERVER_URL, value)
            }.apply()
        }

    var themeMode: ThemeMode
        get() = runCatching {
            ThemeMode.valueOf(prefs.getString(KEY_THEME_MODE, ThemeMode.DARK.name) ?: ThemeMode.DARK.name)
        }.getOrDefault(ThemeMode.DARK)
        set(value) {
            prefs.edit().putString(KEY_THEME_MODE, value.name).apply()
        }

    var recentDashboardUids: List<String>
        get() = (prefs.getString(KEY_RECENT_DASHBOARDS, "") ?: "")
            .split(',')
            .filter { it.isNotBlank() }
        private set(value) {
            prefs.edit().putString(KEY_RECENT_DASHBOARDS, value.joinToString(",")).apply()
        }

    fun recordRecentDashboard(uid: String) {
        if (uid.isBlank()) return
        val updated = listOf(uid) + recentDashboardUids.filterNot { it == uid }
        recentDashboardUids = updated.take(10)
    }

    fun clearSessionState() {
        prefs.edit().remove(KEY_RECENT_DASHBOARDS).apply()
    }

    private companion object {
        const val KEY_SERVER_URL = "server_url"
        const val KEY_THEME_MODE = "theme_mode"
        const val KEY_RECENT_DASHBOARDS = "recent_dashboards"
    }
}
