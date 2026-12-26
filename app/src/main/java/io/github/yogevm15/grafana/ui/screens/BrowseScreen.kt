package io.github.yogevm15.grafana.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.data.DashboardSummary
import io.github.yogevm15.grafana.ui.AppUiState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowseScreen(
    state: AppUiState,
    onSearchChange: (String) -> Unit,
    onSelectFolder: (String?) -> Unit,
    onRefresh: () -> Unit,
    onOpenDashboard: (DashboardSummary) -> Unit,
    onToggleStar: (DashboardSummary) -> Unit,
    modifier: Modifier = Modifier,
) {
    val dashboards = state.filteredDashboards

    Column(modifier = modifier.fillMaxSize()) {
        TopAppBar(
            title = {
                Text(
                    text = "Dashboards",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                )
            },
            actions = {
                IconButton(onClick = onRefresh, enabled = !state.isRefreshing) {
                    Icon(Icons.Outlined.Refresh, contentDescription = "Refresh dashboards")
                }
            },
        )

        if (state.isRefreshing) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        OutlinedTextField(
            value = state.searchQuery,
            onValueChange = onSearchChange,
            placeholder = { Text("Search dashboards, folders, tags") },
            leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
            trailingIcon = if (state.searchQuery.isNotEmpty()) {
                {
                    IconButton(onClick = { onSearchChange("") }) {
                        Icon(Icons.Outlined.Clear, contentDescription = "Clear search")
                    }
                }
            } else {
                null
            },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        )

        if (state.folders.isNotEmpty()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item {
                    FilterChip(
                        selected = state.selectedFolderUid == null,
                        onClick = { onSelectFolder(null) },
                        label = { Text("All") },
                    )
                }
                items(state.folders, key = { it.uid }) { folder ->
                    FilterChip(
                        selected = state.selectedFolderUid == folder.uid,
                        onClick = {
                            onSelectFolder(if (state.selectedFolderUid == folder.uid) null else folder.uid)
                        },
                        label = { Text(folder.title) },
                    )
                }
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (dashboards.isEmpty()) {
                item {
                    Text(
                        text = if (state.isRefreshing) {
                            "Loading dashboards…"
                        } else if (state.searchQuery.isNotBlank() || state.selectedFolderUid != null) {
                            "No dashboards match your filter."
                        } else {
                            "No dashboards found on this Grafana server."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 24.dp),
                    )
                }
            } else {
                items(dashboards, key = { it.uid }) { dash ->
                    DashboardRowCard(
                        dashboard = dash,
                        onOpen = { onOpenDashboard(dash) },
                        onToggleStar = { onToggleStar(dash) },
                    )
                }
            }
        }
    }
}
