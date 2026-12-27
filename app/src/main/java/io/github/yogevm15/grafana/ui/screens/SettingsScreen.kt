package io.github.yogevm15.grafana.ui.screens

import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Wallpaper
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.ToggleButtonShapes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.BuildConfig
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.dashboard.ui.isolated
import io.github.yogevm15.grafana.data.AssistantStatus
import io.github.yogevm15.grafana.data.GrafanaUser
import io.github.yogevm15.grafana.data.ThemeMode
import io.github.yogevm15.grafana.ui.AppState
import io.github.yogevm15.grafana.ui.components.RowIcon
import io.github.yogevm15.grafana.ui.components.ScreenBar
import io.github.yogevm15.grafana.ui.components.SectionHeader
import io.github.yogevm15.grafana.ui.components.hasLittleRoom
import io.github.yogevm15.grafana.ui.components.joinDetails
import io.github.yogevm15.grafana.ui.components.rowColors
import io.github.yogevm15.grafana.ui.components.rowShapes
import io.github.yogevm15.grafana.ui.components.screenBarBehavior
import io.github.yogevm15.grafana.ui.theme.hasWallpaperColors
import io.github.yogevm15.grafana.util.ExternalLinks

private const val SOURCE_URL = "https://github.com/hamama-smart/grafana-companion-android"

class SettingsActions(
    val onSetTheme: (ThemeMode) -> Unit = {},
    val onSetWallpaperColors: (Boolean) -> Unit = {},
    val onChangeServer: () -> Unit = {},
    val onSignOut: (deleteChats: Boolean) -> Unit = {},
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(state: AppState, actions: SettingsActions, contentPadding: PaddingValues, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scrollBehavior = screenBarBehavior()
    var isSigningOut by rememberSaveable { mutableStateOf(false) }
    Scaffold(
        modifier = modifier.fillMaxSize().consumeWindowInsets(contentPadding).nestedScroll(scrollBehavior.nestedScrollConnection),
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = { ScreenBar(stringResource(R.string.tab_settings), scrollBehavior) },
    ) { inner ->
        Box(Modifier.fillMaxSize().padding(inner)) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).widthIn(max = 640.dp).fillMaxWidth()
                    .padding(horizontal = 16.dp).padding(bottom = 24.dp + contentPadding.calculateBottomPadding()),
                verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
            ) {
                state.user?.let { user ->
                    AccountRow(user)
                    SettingsRow(Icons.AutoMirrored.Rounded.Logout, stringResource(R.string.action_sign_out), 1, 2, onClick = { isSigningOut = true })
                }

                SectionHeader(stringResource(R.string.settings_appearance))
                val rows = 1 + (if (hasWallpaperColors) 1 else 0) + (if (canPickLanguage) 1 else 0)
                ThemeRow(state.themeMode, actions.onSetTheme, rows)
                if (hasWallpaperColors) WallpaperRow(state.wallpaperColors, actions.onSetWallpaperColors, 1, rows)
                if (canPickLanguage) {
                    SettingsRow(Icons.Rounded.Language, stringResource(R.string.settings_language), rows - 1, rows, onClick = {
                        ExternalLinks.start(context, languageSettings(context.packageName))
                    })
                }

                SectionHeader(stringResource(R.string.settings_server))
                SettingsRow(Icons.Rounded.Dns, state.urls?.label.orEmpty(), 0, 3, details = state.version.takeIf { it.isNotEmpty() }?.let {
                    "${stringResource(R.string.settings_version)} $it"
                })
                SettingsRow(Icons.Outlined.AutoAwesome, stringResource(R.string.settings_assistant), 1, 3, details = assistantText(state))
                SettingsRow(Icons.Rounded.SwapHoriz, stringResource(R.string.action_change_server), 2, 3, onClick = actions.onChangeServer)

                SectionHeader(stringResource(R.string.settings_about))
                SettingsRow(Icons.Outlined.Info, stringResource(R.string.settings_app_version), 0, 2, details = BuildConfig.VERSION_NAME)
                SettingsRow(Icons.Rounded.Code, stringResource(R.string.settings_source), 1, 2, opensOutside = true, onClick = {
                    ExternalLinks.open(context, SOURCE_URL)
                })
                Text(
                    stringResource(R.string.settings_unofficial), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                )
            }
        }
    }
    if (isSigningOut) {
        SignOutDialog(state.urls?.label.orEmpty(), onDismiss = { isSigningOut = false }) { deleteChats ->
            isSigningOut = false
            actions.onSignOut(deleteChats)
        }
    }
}

@get:ChecksSdkIntAtLeast(api = Build.VERSION_CODES.TIRAMISU)
private val canPickLanguage get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun languageSettings(packageName: String) =
    Intent(Settings.ACTION_APP_LOCALE_SETTINGS, Uri.fromParts("package", packageName, null))

@Composable
private fun assistantText(state: AppState): String = when (val assistant = state.assistant) {
    is AssistantStatus.Available -> when {
        !assistant.configured -> stringResource(R.string.settings_assistant_setup)
        assistant.defaultModel.isNotEmpty() -> stringResource(R.string.settings_assistant_ready_model, assistant.defaultModel)
        else -> stringResource(R.string.settings_assistant_ready)
    }
    AssistantStatus.NotInstalled -> stringResource(R.string.settings_assistant_missing)
    else -> stringResource(if (state.isCheckingAssistant) R.string.settings_assistant_checking else R.string.settings_assistant_unknown)
}

@Composable
private fun AccountRow(user: GrafanaUser) {
    val role = when (user.role.lowercase()) {
        "admin" -> stringResource(R.string.role_admin)
        "editor" -> stringResource(R.string.role_editor)
        "viewer" -> stringResource(R.string.role_viewer)
        else -> null
    }
    SegmentedListItem(
        shapes = rowShapes(0, 2),
        colors = rowColors(),
        verticalAlignment = Alignment.CenterVertically,
        leadingContent = {
            Box(
                Modifier.size(56.dp).clip(MaterialTheme.shapes.extraLarge).background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    user.displayName.trim().firstLetter().uppercase(), style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
        },
        supportingContent = {
            Column {
                val account = user.email.ifEmpty { user.login }
                if (account != user.displayName) Text(account, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val place = joinDetails(user.orgName.ifEmpty { null }, role)
                if (place.isNotEmpty()) Text(place, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        },
    ) {
        Text(user.displayName.isolated(), style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun SettingsRow(
    icon: ImageVector,
    title: String,
    index: Int,
    count: Int,
    details: String? = null,
    opensOutside: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val leading = @Composable { RowIcon(icon) }
    val supporting: @Composable (() -> Unit)? = details?.let { { Text(it) } }
    val content = @Composable { Text(title) }
    if (onClick == null) {
        SegmentedListItem(
            shapes = rowShapes(index, count), colors = rowColors(), verticalAlignment = Alignment.CenterVertically,
            leadingContent = leading, supportingContent = supporting, content = content,
        )
    } else {
        SegmentedListItem(
            onClick = onClick, shapes = rowShapes(index, count), colors = rowColors(), verticalAlignment = Alignment.CenterVertically,
            leadingContent = leading, supportingContent = supporting, content = content,
            trailingContent = if (opensOutside) {
                { Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(20.dp)) }
            } else {
                null
            },
        )
    }
}

@Composable
private fun ThemeRow(mode: ThemeMode, onSelect: (ThemeMode) -> Unit, count: Int) {
    val haptics = LocalHapticFeedback.current
    SegmentedListItem(
        shapes = rowShapes(0, count),
        colors = rowColors(),
        leadingContent = { RowIcon(Icons.Rounded.Palette) },
        supportingContent = {
            val space = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)
            val group = Modifier.padding(top = 8.dp).fillMaxWidth().selectableGroup()
            val choice = @Composable { entry: ThemeMode, shapes: ToggleButtonShapes, modifier: Modifier ->
                ToggleButton(
                    checked = entry == mode,
                    onCheckedChange = {
                        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                        onSelect(entry)
                    },
                    shapes = shapes,
                    colors = ToggleButtonDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                    modifier = modifier.semantics { role = Role.RadioButton },
                ) {
                    Text(
                        stringResource(
                            when (entry) {
                                ThemeMode.SYSTEM -> R.string.settings_theme_system
                                ThemeMode.LIGHT -> R.string.settings_theme_light
                                ThemeMode.DARK -> R.string.settings_theme_dark
                            },
                        ),
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (hasLittleRoom()) Column(group, space) {
                ThemeMode.entries.forEach { choice(it, ToggleButtonDefaults.shapesFor(ButtonDefaults.MinHeight), Modifier.fillMaxWidth()) }
            } else Row(group, space) {
                ThemeMode.entries.forEachIndexed { index, entry ->
                    val shapes = when (index) {
                        0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                        ThemeMode.entries.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                        else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                    }
                    choice(entry, shapes, Modifier.weight(1f))
                }
            }
        },
    ) { Text(stringResource(R.string.settings_theme)) }
}

@Composable
private fun WallpaperRow(isOn: Boolean, onChange: (Boolean) -> Unit, index: Int, count: Int) {
    val haptics = LocalHapticFeedback.current
    val change = { value: Boolean ->
        haptics.performHapticFeedback(if (value) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
        onChange(value)
    }
    SegmentedListItem(
        checked = isOn,
        onCheckedChange = change,
        shapes = rowShapes(index, count).let { it.copy(selectedShape = it.shape) },
        colors = rowColors().let {
            it.copy(
                selectedContainerColor = it.containerColor,
                selectedContentColor = it.contentColor,
                selectedLeadingContentColor = it.leadingContentColor,
                selectedTrailingContentColor = it.trailingContentColor,
            )
        },
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.semantics { role = Role.Switch },
        leadingContent = { RowIcon(Icons.Rounded.Wallpaper) },
        trailingContent = { Switch(checked = isOn, onCheckedChange = null) },
    ) { Text(stringResource(R.string.settings_wallpaper)) }
}

@Composable
internal fun SignOutDialog(server: String, onDismiss: () -> Unit, onConfirm: (deleteChats: Boolean) -> Unit) {
    var deleteChats by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.sign_out_title)) },
        text = {
            Column {
                Text(stringResource(R.string.sign_out_text, server))
                Spacer(Modifier.height(16.dp))
                Row(
                    Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small)
                        .toggleable(deleteChats, role = Role.Checkbox) { deleteChats = it }.padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Checkbox(checked = deleteChats, onCheckedChange = null)
                    Text(stringResource(R.string.sign_out_chats))
                }
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(deleteChats) }) { Text(stringResource(R.string.action_sign_out)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** An emoji takes two characters, and half of one is a broken letter. */
internal fun String.firstLetter(): String = if (isEmpty()) "" else take(Character.charCount(codePointAt(0)))
