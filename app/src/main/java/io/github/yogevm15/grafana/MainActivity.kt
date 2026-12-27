package io.github.yogevm15.grafana

import android.app.UiModeManager
import android.content.Intent
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.core.graphics.drawable.toDrawable
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.yogevm15.grafana.assistant.background.AnswerNotifications
import io.github.yogevm15.grafana.data.ThemeMode
import io.github.yogevm15.grafana.ui.AppViewModel
import io.github.yogevm15.grafana.ui.GrafanaCompanionApp
import io.github.yogevm15.grafana.ui.Phase
import io.github.yogevm15.grafana.ui.theme.isDarkTheme
import io.github.yogevm15.grafana.util.GrafanaUrls

class MainActivity : ComponentActivity() {
    private val viewModel: AppViewModel by viewModels { AppViewModel.Factory }

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        val started = SystemClock.uptimeMillis()
        splash.setKeepOnScreenCondition {
            viewModel.state.value.phase == Phase.STARTING && SystemClock.uptimeMillis() - started < MAX_SPLASH_MS
        }
        val isDark = when (viewModel.state.value.themeMode) {
            ThemeMode.SYSTEM -> resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
            ThemeMode.DARK -> true
            ThemeMode.LIGHT -> false
        }
        setUpSystemBars(isDark, viewModel.state.value.wallpaperColors)
        // Reopened from the recent apps, the app gets the intent of back then once more.
        val isOld = savedInstanceState != null || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        if (!isOld) handle(intent)
        setContent {
            val state by viewModel.state.collectAsStateWithLifecycle()
            val dark = isDarkTheme(state.themeMode)
            LaunchedEffect(dark, state.wallpaperColors) { setUpSystemBars(dark, state.wallpaperColors) }
            LaunchedEffect(state.themeMode) { applyNightMode(state.themeMode) }
            GrafanaCompanionApp(viewModel, state, dark)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent) {
        when (intent.action) {
            Shortcuts.ACTION_ASSISTANT -> viewModel.askAssistant(conversationId = intent.getStringExtra(AnswerNotifications.EXTRA_CONVERSATION))
            Shortcuts.ACTION_DASHBOARD -> intent.getStringExtra(Shortcuts.EXTRA_UID)?.let {
                viewModel.openLink(GrafanaUrls.dashboardPath(it))
            }
            Shortcuts.ACTION_ALERTS -> viewModel.openLink("alerting/list")
            Intent.ACTION_SEND -> viewModel.openSharedText(intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty())
        }
    }

    /** The icons in the system's bars follow the app's theme, which may differ from the phone's. */
    private fun setUpSystemBars(dark: Boolean, wallpaperColors: Boolean) {
        val style = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark }
        enableEdgeToEdge(style, style)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) window.isNavigationBarContrastEnforced = false
        val background = when {
            wallpaperColors -> if (dark) R.color.window_dark else R.color.window_light
            else -> if (dark) R.color.brand_dark else R.color.brand_light
        }
        window.setBackgroundDrawable(getColor(background).toDrawable())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // For the next start.
            splashScreen.setSplashScreenTheme(if (wallpaperColors) Resources.ID_NULL else R.style.Theme_GrafanaCompanion_Starting_Brand)
        }
    }

    /** So that the splash screen and the pop-ups of web pages use the chosen theme too. */
    private fun applyNightMode(mode: ThemeMode) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        getSystemService(UiModeManager::class.java).setApplicationNightMode(
            when (mode) {
                ThemeMode.SYSTEM -> UiModeManager.MODE_NIGHT_AUTO
                ThemeMode.LIGHT -> UiModeManager.MODE_NIGHT_NO
                ThemeMode.DARK -> UiModeManager.MODE_NIGHT_YES
            },
        )
    }

    private companion object {
        const val MAX_SPLASH_MS = 1_000L
    }
}
