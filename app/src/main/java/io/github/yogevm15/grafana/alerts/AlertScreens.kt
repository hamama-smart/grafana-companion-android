package io.github.yogevm15.grafana.alerts

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.ui.Modifier
import io.github.yogevm15.grafana.alerts.ui.list.RuleListScreen
import io.github.yogevm15.grafana.alerts.ui.rule.RulePage
import io.github.yogevm15.grafana.alerts.ui.rule.SilenceModal
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest

/** What the app around the alert screens does. */
@Stable
class AlertActions(
    val onClose: () -> Unit = {},
    val onOpenRule: (RuleId) -> Unit = {},
    val onOpenDashboard: (uid: String, panelId: Int?) -> Unit = { _, _ -> },
    /** Any link: a runbook, a page of this server. */
    val onOpenUrl: (String) -> Unit = {},
    /** Grafana's own page of the list (null) or of a rule, for editing. */
    val onOpenWebPage: (RuleId?) -> Unit = {},
    val onShare: (Rule) -> Unit = {},
    /** Null when there's nothing to copy with. */
    val onCopyLink: ((Rule) -> Unit)? = null,
    /** Null when there's no assistant. */
    val onAskAssistant: ((Rule) -> Unit)? = null,
)

/** All alert rules, to search and filter. */
@Composable
fun AlertRulesScreen(
    controller: AlertsController, actions: AlertActions, /** Such as "state:firing" from a link. */ initialSearch: String = "", modifier: Modifier = Modifier,
    /** The rule that is open next to the list, on a wide screen. */
    selected: RuleId? = null,
) = RuleListScreen(controller, actions, initialSearch, selected, modifier)

/** One rule: its state, chart, instances, history and silences. */
@Composable
fun AlertRuleScreen(controller: AlertsController, id: RuleId, actions: AlertActions, isDark: Boolean, rest: GrafanaRest?, modifier: Modifier = Modifier) =
    RulePage(controller, id, actions, isDark, rest, modifier)

/** What a screen can tell in a snackbar when the sheet is gone. */
class SilenceDone(val message: String, /** Takes it back. Null when that can't be done. */ val undo: (suspend () -> AlertsProblem?)? = null)

/**
 * Makes a silence for [rule], for some of its instances, or changes [existing]. Shared by both screens. Without [onDone] the
 * sheet itself says that it worked.
 */
@Composable
fun SilenceSheet(
    controller: AlertsController, rule: Rule, instance: RuleInstance?, existing: Silence?, onDismiss: () -> Unit, onDone: ((SilenceDone) -> Unit)? = null,
) = SilenceModal(controller, rule, instance, existing, onDismiss, onDone)
