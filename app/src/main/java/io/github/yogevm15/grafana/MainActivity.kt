package io.github.yogevm15.grafana

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.yogevm15.grafana.ui.AppScreen
import io.github.yogevm15.grafana.ui.AppViewModel
import io.github.yogevm15.grafana.ui.MainTab
import io.github.yogevm15.grafana.ui.screens.AssistantScreen
import io.github.yogevm15.grafana.ui.screens.BrowseScreen
import io.github.yogevm15.grafana.ui.screens.ConnectScreen
import io.github.yogevm15.grafana.ui.screens.DashboardScreen
import io.github.yogevm15.grafana.ui.screens.HomeScreen
import io.github.yogevm15.grafana.ui.screens.LoginScreen
import io.github.yogevm15.grafana.ui.screens.SettingsScreen
import io.github.yogevm15.grafana.ui.theme.GrafanaCompanionTheme
import io.github.yogevm15.grafana.ui.theme.shouldUseDarkTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            GrafanaCompanionApp()
        }
    }
}

@Composable
private fun GrafanaCompanionApp(vm: AppViewModel = viewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val darkTheme = shouldUseDarkTheme(state.themeMode)

    GrafanaCompanionTheme(darkTheme = darkTheme) {
        when (val screen = state.screen) {
            AppScreen.Booting -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }

            AppScreen.Connect -> {
                ConnectScreen(
                    initialUrl = state.serverUrl,
                    isConnecting = state.isConnecting,
                    errorMessage = state.errorMessage,
                    onConnect = vm::connectToServer,
                )
            }

            AppScreen.Login -> {
                LoginScreen(
                    serverUrl = state.serverUrl,
                    darkTheme = darkTheme,
                    errorMessage = state.errorMessage ?: state.statusBanner,
                    onChangeServer = vm::openServerConnect,
                    onLoginCandidate = vm::checkLoginComplete,
                )
            }

            is AppScreen.Dashboard -> {
                DashboardScreen(
                    serverUrl = state.serverUrl,
                    orgId = state.user?.orgId,
                    dashboard = screen.summary,
                    darkTheme = darkTheme,
                    assistantStatus = state.assistantStatus,
                    openAssistantOnLoad = screen.openAssistantOnLoad,
                    onBack = vm::closeDashboard,
                    onToggleStar = { vm.toggleStar(screen.summary) },
                    onOpenAssistantTab = { vm.selectTab(MainTab.ASSISTANT) },
                    onSessionExpired = vm::onSessionExpired,
                )
            }

            AppScreen.Main -> {
                Scaffold(
                    contentWindowInsets = WindowInsets(0),
                    bottomBar = {
                        NavigationBar {
                            MainTab.entries.forEach { tab ->
                                val icon = when (tab) {
                                    MainTab.HOME -> Icons.Outlined.Home
                                    MainTab.BROWSE -> Icons.Outlined.Dashboard
                                    MainTab.ASSISTANT -> Icons.Outlined.AutoAwesome
                                    MainTab.SETTINGS -> Icons.Outlined.Settings
                                }
                                NavigationBarItem(
                                    selected = state.selectedTab == tab,
                                    onClick = { vm.selectTab(tab) },
                                    icon = { Icon(icon, contentDescription = tab.label) },
                                    label = { Text(tab.label) },
                                )
                            }
                        }
                    },
                ) { innerPadding ->
                    val modifier = Modifier.padding(innerPadding)
                    when (state.selectedTab) {
                        MainTab.HOME -> HomeScreen(
                            state = state,
                            onRefresh = vm::refreshContent,
                            onOpenDashboard = { vm.openDashboard(it) },
                            onToggleStar = vm::toggleStar,
                            onOpenAssistant = { vm.selectTab(MainTab.ASSISTANT) },
                            onOpenBrowse = { vm.selectTab(MainTab.BROWSE) },
                            modifier = modifier,
                        )

                        MainTab.BROWSE -> BrowseScreen(
                            state = state,
                            onSearchChange = vm::setSearchQuery,
                            onSelectFolder = vm::selectFolder,
                            onRefresh = vm::refreshContent,
                            onOpenDashboard = { vm.openDashboard(it) },
                            onToggleStar = vm::toggleStar,
                            modifier = modifier,
                        )

                        MainTab.ASSISTANT -> AssistantScreen(
                            serverUrl = state.serverUrl,
                            orgId = state.user?.orgId,
                            darkTheme = darkTheme,
                            assistantStatus = state.assistantStatus,
                            onRetryProbe = vm::refreshContent,
                            onSessionExpired = vm::onSessionExpired,
                            modifier = modifier,
                        )

                        MainTab.SETTINGS -> SettingsScreen(
                            state = state,
                            onSelectTheme = vm::setThemeMode,
                            onChangeServer = vm::openServerConnect,
                            onSignOut = vm::signOut,
                            modifier = modifier,
                        )
                    }
                }
            }
        }
    }
}
