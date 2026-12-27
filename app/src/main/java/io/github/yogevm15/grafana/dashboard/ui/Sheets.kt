package io.github.yogevm15.grafana.dashboard.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.HourglassTop
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SpaceDashboard
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.ui.markdown.Markdown
import io.github.yogevm15.grafana.dashboard.field.ResolvedLink
import io.github.yogevm15.grafana.dashboard.field.namedColor
import io.github.yogevm15.grafana.dashboard.load.PlacedPanel
import io.github.yogevm15.grafana.dashboard.load.dashboardsByTag
import io.github.yogevm15.grafana.dashboard.load.resolve
import io.github.yogevm15.grafana.dashboard.load.toDashboard
import io.github.yogevm15.grafana.dashboard.model.DashboardLink
import io.github.yogevm15.grafana.dashboard.model.DataLink
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import io.github.yogevm15.grafana.dashboard.query.QueryProblem
import io.github.yogevm15.grafana.dashboard.state.DashboardState
import io.github.yogevm15.grafana.dashboard.state.PanelState
import io.github.yogevm15.grafana.ui.components.rowColors
import io.github.yogevm15.grafana.ui.components.rowShapes
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.launch

/** What can slide in from the bottom of a dashboard. */
internal sealed interface Sheet {
    data object Time : Sheet
    data class VariableValue(val name: String) : Sheet
    /** One filter of an ad hoc variable; a new one without [index]. */
    data class Filter(val name: String, val index: Int?) : Sheet
    data class PanelMenu(val placed: PlacedPanel) : Sheet
    data class PanelInfo(val placed: PlacedPanel) : Sheet
    data class Inspect(val placed: PlacedPanel) : Sheet
    data class Links(val title: String, val links: List<ResolvedLink>) : Sheet
    data class LinkedDashboards(val link: DashboardLink) : Sheet
    data object Annotations : Sheet
    data object About : Sheet
}

/** Slides the sheet out, then runs what was chosen. */
internal fun interface Closer {
    operator fun invoke(then: () -> Unit)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Sheets(shown: Sheet, state: DashboardState, env: PanelEnv, rest: GrafanaRest?, onDismiss: () -> Unit) {
    val sheet = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
    val scope = rememberCoroutineScope()
    val close = Closer { then ->
        scope.launch { sheet.hide() }.invokeOnCompletion {
            onDismiss()
            then()
        }
    }
    // What is picked in there counts when the sheet is gone, however it was closed.
    val onLeave = remember(shown) { OnLeave() }
    ModalBottomSheet(
        onDismissRequest = {
            onLeave.run()
            onDismiss()
        },
        sheetState = sheet,
    ) {
        when (shown) {
            Sheet.Time -> Unit
            is Sheet.VariableValue -> state.variables.firstOrNull { it.name == shown.name }?.let { VariableSheet(it, env.controller, onLeave, close) }
            is Sheet.Filter -> state.variables.firstOrNull { it.name == shown.name }?.let { FilterSheet(it, shown.index, env.controller, close) }
            is Sheet.PanelMenu -> PanelMenu(shown.placed, env, close)
            is Sheet.PanelInfo -> PanelInfo(shown.placed, env, close)
            is Sheet.Inspect -> Inspect(shown.placed, env)
            is Sheet.Links -> Links(shown.title, shown.links, close) { env.actions.onOpenUrl(it) }
            is Sheet.LinkedDashboards -> LinkedDashboards(shown.link, state, env, rest, close)
            Sheet.Annotations -> Annotations(state, env)
            Sheet.About -> About(state)
        }
    }
}

internal class OnLeave {
    var run: () -> Unit = {}
}

@Composable
internal fun SheetTitle(
    text: String, modifier: Modifier = Modifier, supporting: String? = null, below: Dp = 12.dp,
) = Column(modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = below)) {
    Text(
        text, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLargeEmphasized, maxLines = 3,
        overflow = TextOverflow.Ellipsis,
    )
    if (supporting != null) Text(
        supporting, Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun SheetBody(content: @Composable ColumnScope.() -> Unit) = Column(
    Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp), content = content,
)

/** A choice that does something. */
internal class Action(
    val icon: ImageVector, val label: String, val supporting: String? = null, val opensOutside: Boolean = false, val run: () -> Unit,
)

/** Actions as one group of rows. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ActionGroup(actions: List<Action>, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp), Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
        actions.forEachIndexed { i, action ->
            SegmentedListItem(
                onClick = action.run,
                shapes = rowShapes(i, actions.size),
                colors = rowColors(),
                verticalAlignment = Alignment.CenterVertically,
                leadingContent = { Icon(action.icon, null, tint = MaterialTheme.colorScheme.primary) },
                supportingContent = action.supporting?.let { { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
                trailingContent = if (action.opensOutside) { { Icon(
                    Icons.AutoMirrored.Rounded.OpenInNew, stringResource(R.string.dash_shell_opens_outside), Modifier.size(18.dp),
                ) } } else null,
            ) { Text(action.label, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        }
    }
}

@Composable
private fun PanelMenu(placed: PlacedPanel, env: PanelEnv, close: Closer) = SheetBody {
    val actions = env.actions
    SheetTitle(env.title(placed).ifEmpty { stringResource(R.string.dash_shell_panel_untitled) })
    // As it was when the menu opened, or its entries would change while it closes.
    val isOpen = remember(placed) { env.controller.state.value.openPanel != null }
    ActionGroup(
        listOfNotNull(
            Action(
                Icons.Rounded.OpenInFull, stringResource(R.string.dash_shell_view),
            ) { close { env.controller.openPanel(placed.id) } }.takeIf { !isOpen },
            Action(Icons.Rounded.Refresh, stringResource(R.string.action_refresh)) { close { env.controller.refreshPanel(placed.id) } },
            actions.onAskAssistant?.let { ask -> Action(Icons.Outlined.AutoAwesome, stringResource(R.string.page_ask)) { close { ask(placed) } } },
            Action(Icons.Rounded.TableChart, stringResource(R.string.dash_shell_inspect)) { close { env.show(Sheet.Inspect(placed)) } },
            Action(
                Icons.Rounded.Explore, stringResource(R.string.dash_shell_explore),
            ) { close { actions.onExplore(placed) } }.takeIf { placed.panel.queries.isNotEmpty() },
        ),
    )
    PanelLinks(placed, env, close)
    Spacer(Modifier.height(12.dp))
    ActionGroup(
        listOf(
            Action(Icons.Rounded.Share, stringResource(R.string.page_share)) { close { actions.onShare(placed) } },
            Action(Icons.Rounded.ContentCopy, stringResource(R.string.page_copy_link)) { close { actions.onCopyLink(placed) } },
            Action(Icons.Rounded.Language, stringResource(R.string.dash_shell_open_web)) { close { actions.onOpenWebPage(placed) } },
        ),
    )
}

@Composable
private fun PanelLinks(placed: PlacedPanel, env: PanelEnv, close: Closer) {
    val actions = placed.panel.links.mapNotNull { link -> linkAction(link, placed, env, close) }
    if (actions.isEmpty()) return
    Label(stringResource(R.string.dash_shell_links))
    ActionGroup(actions)
}

private fun linkAction(link: DataLink, placed: PlacedPanel, env: PanelEnv, close: Closer): Action? {
    val resolved = link.resolve(env.scoped(placed), env.parameters(), env.controller.state.value.range) ?: return null
    return Action(Icons.Rounded.Link, resolved.title, opensOutside = resolved.opensOutside) { close { env.actions.onOpenUrl(resolved.url) } }
}

@Composable
private fun Label(text: String) = Text(
    text, Modifier.padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 8.dp).semantics { heading() },
    style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
)

/** Everything there is to say about a panel: what's wrong with it, its alert, what its author wrote. */
@Composable
private fun PanelInfo(placed: PlacedPanel, env: PanelEnv, close: Closer) = SheetBody {
    val state by remember(placed.id) { env.controller.panel(placed.id) }.collectAsStateWithLifecycle()
    val colors = MaterialTheme.colorScheme
    SheetTitle(env.title(placed).ifEmpty { stringResource(R.string.dash_shell_panel_untitled) })
    Column(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp)) {
        state.problem?.let { problem ->
            Notice(Icons.Rounded.ErrorOutline, colors.error, problemTitle(problem), problemDetails(problem)) {
                FilledTonalButton(onClick = { close { env.controller.refreshPanel(placed.id) } }) { Text(stringResource(R.string.action_retry)) }
            }
        }
        when (state.alertState) {
            "alerting" -> Notice(Icons.Rounded.NotificationsActive, colors.error, stringResource(R.string.dash_shell_alert_firing))
            "pending" -> Notice(Icons.Rounded.HourglassTop, warningColor(), stringResource(R.string.dash_shell_alert_pending))
            "ok" -> Notice(Icons.Rounded.CheckCircle, okColor(), stringResource(R.string.dash_shell_alert_ok))
        }
        if (state.missingTransformations.isNotEmpty()) {
            Notice(
                Icons.Rounded.WarningAmber, warningColor(), stringResource(R.string.dash_shell_missing_transformations),
                stringResource(R.string.dash_shell_missing_transformations_text, state.missingTransformations.joinToString(", ")),
            ) { FilledTonalButton(onClick = { close { env.actions.onOpenWebPage(placed) } }) { Text(stringResource(R.string.dash_shell_open_in_grafana)) } }
        }
        state.notices.distinctBy { it.severity to it.text }.forEach { notice ->
            when (notice.severity) {
                "error" -> Notice(Icons.Rounded.ErrorOutline, colors.error, notice.text)
                "warning" -> Notice(Icons.Rounded.WarningAmber, warningColor(), notice.text)
                else -> Notice(Icons.Rounded.Info, colors.onSurfaceVariant, notice.text)
            }
        }
    }
    placed.panel.description?.let { Markdown(
        env.scoped(placed).replace(it), Modifier.padding(horizontal = 24.dp).padding(top = if (hasNotices(state)) 16.dp else 0.dp),
    ) }
    PanelLinks(placed, env, close)
}

private fun hasNotices(state: PanelState) = state.problem != null || state.alertState != null || state.missingTransformations.isNotEmpty() || state.notices.isNotEmpty()

@Composable
private fun problemDetails(problem: QueryProblem): String? = when (problem) {
    is QueryProblem.Failed -> problem.message
    is QueryProblem.NotAllowed -> problem.message.ifBlank { null }
    else -> null
}

@Composable
private fun Notice(icon: ImageVector, tint: Color, title: String, text: String? = null, action: (@Composable () -> Unit)? = null) {
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.padding(16.dp), Arrangement.spacedBy(16.dp)) {
            Icon(icon, null, tint = tint)
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                // The words of servers and data sources, in whatever language they are.
                if (text != null) Text(
                    text, Modifier.padding(top = 2.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content),
                )
                if (action != null) Box(Modifier.padding(top = 8.dp)) { action() }
            }
        }
    }
}

@Composable
private fun Links(title: String, links: List<ResolvedLink>, close: Closer, onOpen: (String) -> Unit) = SheetBody {
    SheetTitle(title.ifBlank { stringResource(R.string.dash_shell_links) })
    ActionGroup(
        links.map { link -> Action(
            Icons.Rounded.Link, link.title.ifBlank { link.url }, opensOutside = link.opensOutside,
        ) { close { onOpen(link.url) } } },
    )
}

/** The dashboards with the tags of a link. */
@Composable
private fun LinkedDashboards(link: DashboardLink, state: DashboardState, env: PanelEnv, rest: GrafanaRest?, close: Closer) = SheetBody {
    val found by produceState<Result<List<Action>>?>(null, link) {
        value = try {
            Result.success(rest?.let { dashboardsByTag(it, link) }.orEmpty().filter { (uid) -> uid != env.dashboard.uid }.map { (uid, title) ->
                val target = link.toDashboard(uid, title, env.parameters(), state.range)
                Action(Icons.Rounded.SpaceDashboard, title, opensOutside = target.opensOutside) { close { env.actions.onOpenUrl(target.url) } }
            })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Without an answer there's nothing to choose from, whatever the reason.
            Result.failure(e)
        }
    }
    SheetTitle(link.title.ifBlank { link.tags.joinToString(", ") })
    val list = found?.getOrNull()
    when {
        found == null -> Box(Modifier.fillMaxWidth().height(120.dp), Alignment.Center) { CircularProgressIndicator() }
        list.isNullOrEmpty() -> Text(
            stringResource(if (list == null) R.string.dash_shell_dashboards_failed else R.string.browse_no_match_title),
            Modifier.padding(horizontal = 24.dp, vertical = 24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        else -> ActionGroup(list)
    }
}

/** Which marks are drawn on the charts. */
@Composable
private fun Annotations(state: DashboardState, env: PanelEnv) = SheetBody {
    val haptics = LocalHapticFeedback.current
    SheetTitle(stringResource(R.string.dash_shell_annotations), supporting = stringResource(R.string.dash_shell_annotations_text))
    env.dashboard.annotations.filter { !it.isHidden }.forEach { query ->
        val isOn = state.annotationSwitches[query.name] ?: query.isEnabled
        Row(
            Modifier.fillMaxWidth().toggleable(isOn, role = Role.Switch) {
                haptics.performHapticFeedback(if (it) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
                env.controller.setAnnotations(query.name, it)
            }.heightIn(min = 56.dp).padding(horizontal = 24.dp, vertical = 4.dp),
            Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
        ) {
            val color = namedColor(query.color, env.isDark)
            Box(Modifier.size(12.dp).background(if (color.isSpecified) color else MaterialTheme.colorScheme.primary, CircleShape))
            Text(query.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Switch(isOn, null)
        }
    }
}

@Composable
private fun About(state: DashboardState) = SheetBody {
    val dashboard = state.dashboard ?: return@SheetBody
    SheetTitle(dashboard.title)
    dashboard.description?.let { Markdown(state.interpolator.replace(it), Modifier.padding(horizontal = 24.dp)) }
    if (dashboard.tags.isNotEmpty()) {
        Label(stringResource(R.string.browse_tags))
        FlowRow(Modifier.padding(horizontal = 24.dp), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
            dashboard.tags.forEach {
                Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.secondaryContainer) {
                    Text(it, Modifier.padding(horizontal = 12.dp, vertical = 6.dp), style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}
