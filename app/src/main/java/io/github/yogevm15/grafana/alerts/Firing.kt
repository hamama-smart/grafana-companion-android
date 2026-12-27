package io.github.yogevm15.grafana.alerts

import io.github.yogevm15.grafana.alerts.data.toPath
import io.github.yogevm15.grafana.alerts.ui.rule.annotationOf
import io.github.yogevm15.grafana.data.FiringAlert
import io.github.yogevm15.grafana.data.OutsideFiring

/** For Home, where they stand among Grafana's own alerts. */
internal fun OutsideAlerts.forHome() = OutsideFiring(firing.map { it.toFiringAlert() }, isComplete, isMissing)

private fun Rule.toFiringAlert(): FiringAlert {
    val loud = instances.filter { it.state == RuleState.FIRING && !it.isSilenced }
    return FiringAlert(
        name = name, summary = annotationOf(this, "summary") ?: annotationOf(this, "description"), severity = severity?.ifBlank { null },
        folder = folder.ifBlank { null }, count = loud.size.coerceAtLeast(1), since = loud.mapNotNull { it.since }.minOrNull() ?: since, path = toPath(), source = source.name,
    )
}
