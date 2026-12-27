package io.github.yogevm15.grafana.dashboard.query

import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.assistant.net.HttpStatusException
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import io.github.yogevm15.grafana.dashboard.vars.percentEncode
import io.github.yogevm15.grafana.data.GrafanaApiException
import io.github.yogevm15.grafana.data.UnauthorizedException
import java.io.IOException

private val WORST_FIRST = listOf("alerting", "pending", "nodata", "ok")

/**
 * The worst state of the alert rules that watch a panel, by the panel's id: "alerting", "pending", "nodata" or "ok".
 * Empty when the user may not see alerts, or they can't be loaded: a dashboard is fine without them.
 */
suspend fun alertStates(rest: GrafanaRest, dashboardUid: String): Map<Int, String> {
    val answer = try {
        rest.getObject("api/prometheus/grafana/api/v1/rules?dashboard_uid=${percentEncode(dashboardUid)}")
    } catch (e: UnauthorizedException) {
        throw e
    } catch (_: HttpStatusException) {
        return emptyMap()
    } catch (_: IOException) {
        return emptyMap()
    } catch (_: GrafanaApiException) {
        return emptyMap()
    }
    val states = HashMap<Int, String>()
    for (rule in answer.obj("data")?.arr("groups")?.objects().orEmpty().flatMap { it.arr("rules")?.objects().orEmpty() }) {
        val notes = rule.obj("annotations") ?: continue
        if (notes.text("__dashboardUid__") != dashboardUid) continue
        val panel = notes.text("__panelId__")?.toIntOrNull() ?: continue
        val state = when (rule.text("state")) {
            "firing", "recovering" -> "alerting"
            "pending" -> "pending"
            else -> if (rule.text("health") == "nodata") "nodata" else "ok"
        }
        states[panel] = listOfNotNull(states[panel], state).minBy { WORST_FIRST.indexOf(it) }
    }
    return states
}
