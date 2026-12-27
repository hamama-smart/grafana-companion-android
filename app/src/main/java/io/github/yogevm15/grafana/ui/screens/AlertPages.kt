package io.github.yogevm15.grafana.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.scene.Scene
import androidx.navigation3.scene.SceneStrategy
import androidx.navigation3.scene.SceneStrategyScope
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.alerts.AlertActions
import io.github.yogevm15.grafana.alerts.AlertRuleScreen
import io.github.yogevm15.grafana.alerts.AlertRulesScreen
import io.github.yogevm15.grafana.alerts.Rule
import io.github.yogevm15.grafana.alerts.RuleId
import io.github.yogevm15.grafana.alerts.RuleState
import io.github.yogevm15.grafana.alerts.data.toPath
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import io.github.yogevm15.grafana.data.GrafanaSession
import io.github.yogevm15.grafana.ui.AppViewModel
import io.github.yogevm15.grafana.ui.components.StateMessage
import io.github.yogevm15.grafana.ui.components.rememberLinkActions
import io.github.yogevm15.grafana.ui.nav.Destination
import io.github.yogevm15.grafana.util.GrafanaUrls

/** The list of alert rules, connected with the rest of the app. [openRule] is shown next to it when it [hasPanes]. */
@Composable
fun AlertRulesPage(
    vm: AppViewModel, search: String, urls: GrafanaUrls, session: GrafanaSession, offersAssistant: Boolean, hasPanes: Boolean, openRule: RuleId?,
) {
    val controller = remember(vm, session) { vm.alerts() } ?: return
    AlertRulesScreen(controller, rememberAlertActions(vm, urls, session, offersAssistant, hasPanes), search, selected = openRule.takeIf { hasPanes })
}

@Composable
fun AlertRulePage(vm: AppViewModel, id: RuleId, urls: GrafanaUrls, session: GrafanaSession, dark: Boolean, offersAssistant: Boolean) {
    val controller = remember(vm, session) { vm.alerts() } ?: return
    AlertRuleScreen(controller, id, rememberAlertActions(vm, urls, session, offersAssistant, false), dark, remember(session) { GrafanaRest(session) })
}

@Composable
private fun rememberAlertActions(vm: AppViewModel, urls: GrafanaUrls, session: GrafanaSession, offersAssistant: Boolean, isBesideRule: Boolean): AlertActions {
    val links = rememberLinkActions(vm::notify)
    val resources by rememberUpdatedState(LocalResources.current)
    return remember(vm, urls, session, links, offersAssistant, isBesideRule) {
        fun linkTo(rule: Rule) = urls.pageLink(rule.toPath(), session.user.orgId)
        AlertActions(
            onClose = vm::back,
            onOpenRule = { vm.openAlertRule(it, replacesOpenRule = isBesideRule) },
            onOpenDashboard = { uid, panel -> vm.openPage(GrafanaUrls.dashboardPath(uid) + (panel?.let { "?viewPanel=$it" }.orEmpty())) },
            onOpenUrl = { if (!vm.openLinkFrom(NO_PAGE, it)) links.open(it) },
            onOpenWebPage = vm::openAlertWebPage,
            onShare = { links.share(it.name, linkTo(it)) },
            onCopyLink = { links.copy(it.name, linkTo(it)) },
            onAskAssistant = if (!offersAssistant) null else { rule ->
                val isFiring = rule.state == RuleState.FIRING
                val prompt = resources.getString(if (isFiring) R.string.home_ask_why_prompt else R.string.alerts_list_about_prompt, rule.name)
                vm.askAssistant(prompt = prompt, autoSend = true, newConversation = true)
            },
        )
    }
}

/** Alert rules aren't pages of the back stack that links could be relative to. */
private const val NO_PAGE = -1L

internal fun NavEntry<Destination>.isRuleList() = contentKey.toString().startsWith(Destination.AlertRules.KEY)

/** On a wide screen the list of alert rules stays next to the rule that is open. */
class AlertPanes : SceneStrategy<Destination> {
    override fun SceneStrategyScope<Destination>.calculateScene(entries: List<NavEntry<Destination>>): Scene<Destination>? {
        val last = entries.last()
        val list = if (last.isRuleList()) last else entries.getOrNull(entries.size - 2)?.takeIf { it.isRuleList() } ?: return null
        val rule = last.takeIf { it !== list }?.also { if (!it.contentKey.toString().startsWith(Destination.AlertRule.KEY)) return null }
        return Panes(list, rule, entries.dropLast(1))
    }

    /** Keeps its key while other rules are opened, so that only their side changes. */
    private data class Panes(
        private val list: NavEntry<Destination>, private val rule: NavEntry<Destination>?, override val previousEntries: List<NavEntry<Destination>>,
    ) : Scene<Destination> {
        override val key get() = list.contentKey
        override val entries = listOfNotNull(list, rule)
        override val content: @Composable () -> Unit = {
            Row(Modifier.fillMaxSize()) {
                Box(Modifier.width(420.dp).fillMaxHeight().consumeWindowInsets(WindowInsets.safeDrawing.only(WindowInsetsSides.End))) { list.Content() }
                VerticalDivider()
                Box(
                    Modifier.weight(1f).fillMaxHeight().consumeWindowInsets(WindowInsets.safeDrawing.only(WindowInsetsSides.Start)), Alignment.Center,
                ) {
                    if (rule != null) {
                        rule.Content()
                    } else {
                        StateMessage(
                            Icons.Outlined.NotificationsNone, stringResource(R.string.alerts_list_pick_title), text = stringResource(R.string.alerts_list_pick_text),
                        )
                    }
                }
            }
        }
    }
}
