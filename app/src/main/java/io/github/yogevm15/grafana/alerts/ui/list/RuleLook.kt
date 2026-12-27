package io.github.yogevm15.grafana.alerts.ui.list

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.alerts.RuleState
import io.github.yogevm15.grafana.alerts.ui.StateLook
import io.github.yogevm15.grafana.alerts.ui.lookOf

/** The state that looks like it. Nothing is loud about a silenced one. */
internal val RuleStatus.state: RuleState
    get() = if (this == RuleStatus.SILENCED) RuleState.NORMAL else RuleState.valueOf(name)

@Composable
internal fun statusLook(status: RuleStatus): StateLook {
    if (status != RuleStatus.SILENCED) return lookOf(status.state)
    val colors = MaterialTheme.colorScheme
    return StateLook(
        Icons.Rounded.NotificationsOff, colors.surfaceContainerHighest, colors.onSurfaceVariant, colors.onSurfaceVariant, R.string.alerts_list_state_silenced,
    )
}
