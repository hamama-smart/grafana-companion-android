package io.github.yogevm15.grafana.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

class AppPreferences(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("grafana_companion_prefs", Context.MODE_PRIVATE)

    /** Without a trailing slash. */
    var serverUrl: String?
        get() = prefs.getString("server_url", null)
        set(value) = prefs.edit { putString("server_url", value) }

    var themeMode: ThemeMode
        get() = ThemeMode.entries.firstOrNull { it.name == prefs.getString("theme_mode", null) } ?: ThemeMode.SYSTEM
        set(value) = prefs.edit { putString("theme_mode", value.name) }

    var wallpaperColors: Boolean
        get() = prefs.getBoolean("wallpaper_colors", true)
        set(value) = prefs.edit { putBoolean("wallpaper_colors", value) }

    var browseSort: BrowseSort
        get() = BrowseSort.entries.firstOrNull { it.name == prefs.getString("browse_sort", null) } ?: BrowseSort.NAME
        set(value) = prefs.edit { putString("browse_sort", value.name) }
}
