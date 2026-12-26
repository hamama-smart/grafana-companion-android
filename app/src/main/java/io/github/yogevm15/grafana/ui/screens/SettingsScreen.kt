package io.github.yogevm15.grafana.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.BuildConfig
import io.github.yogevm15.grafana.data.AssistantStatus
import io.github.yogevm15.grafana.data.ThemeMode
import io.github.yogevm15.grafana.ui.AppUiState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    state: AppUiState,
    onSelectTheme: (ThemeMode) -> Unit,
    onChangeServer: () -> Unit,
    onSignOut: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxSize()) {
        TopAppBar(
            title = {
                Text(
                    text = "Settings",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                )
            },
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                SectionCard(title = "Account") {
                    val user = state.user
                    if (user != null) {
                        KeyValueRow("User", "${user.displayName} (${user.login})")
                        if (user.email.isNotBlank()) KeyValueRow("Email", user.email)
                        KeyValueRow("Org ID", user.orgId.toString())
                        KeyValueRow("Role", user.role.ifBlank { if (user.isGrafanaAdmin) "Grafana Admin" else "Member" })
                    } else {
                        Text(
                            text = "Not signed in",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedButton(
                        onClick = onSignOut,
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.error,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Sign out")
                    }
                }
            }

            item {
                SectionCard(title = "Server") {
                    KeyValueRow("URL", state.serverUrl)
                    state.health?.let {
                        KeyValueRow("Grafana version", it.version)
                        KeyValueRow("Database", it.database)
                    }
                    val assistantText = when (val s = state.assistantStatus) {
                        is AssistantStatus.Available -> if (s.configured) {
                            "Available (${s.defaultModel.ifBlank { "${s.modelCount} model(s)" }})"
                        } else {
                            "Installed (not configured)"
                        }
                        AssistantStatus.Checking -> "Checking…"
                        AssistantStatus.NotInstalled -> "Not installed"
                        is AssistantStatus.Error -> "Error: ${s.message}"
                        AssistantStatus.Unknown -> "Unknown"
                    }
                    KeyValueRow("Assistant", assistantText)
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedButton(
                        onClick = onChangeServer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Change server")
                    }
                }
            }

            item {
                SectionCard(title = "Appearance") {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ThemeMode.entries.forEach { mode ->
                            FilterChip(
                                selected = state.themeMode == mode,
                                onClick = { onSelectTheme(mode) },
                                label = { Text(mode.label) },
                            )
                        }
                    }
                }
            }

            item {
                Text(
                    text = "Grafana Companion v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun SectionCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(modifier = Modifier.height(10.dp))
            content()
        }
    }
}

@Composable
private fun KeyValueRow(label: String, value: String) {
    Column(modifier = Modifier.padding(vertical = 3.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}
