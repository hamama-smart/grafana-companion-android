package io.github.yogevm15.grafana.alerts.data

import io.github.yogevm15.grafana.alerts.RuleDetails
import io.github.yogevm15.grafana.alerts.RuleId
import io.github.yogevm15.grafana.alerts.RuleSource
import io.github.yogevm15.grafana.alerts.Silence
import io.github.yogevm15.grafana.alerts.StateChange
import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.assistant.engine.strings
import io.github.yogevm15.grafana.assistant.net.HttpStatusException
import io.github.yogevm15.grafana.assistant.net.fetch
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import io.github.yogevm15.grafana.dashboard.query.DataSourceInfo
import io.github.yogevm15.grafana.dashboard.vars.percentEncode
import io.github.yogevm15.grafana.data.GrafanaApiException
import kotlin.math.abs
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** What the user may do with alerts. */
internal class AlertRights(
    val canSilence: Boolean, val canSilenceOutside: Boolean, /** In every folder. */ private val canPauseAll: Boolean, private val folders: Set<String>,
) {
    val canPause: Boolean get() = canPauseAll || folders.isNotEmpty()

    fun canPause(folder: String?) = canPauseAll || folder in folders

    companion object {
        val NONE = AlertRights(canSilence = false, canSilenceOutside = false, canPauseAll = false, emptySet())
    }
}

/** What Grafana's API has about alerts, whatever its version. Throws like [GrafanaRest]. */
internal class AlertsApi(private val rest: GrafanaRest, private val clock: () -> Long, private val work: CoroutineDispatcher) {
    // Rules

    /** Servers since 11.4 give thousands of rules in several answers. */
    suspend fun rules(source: RuleSource): List<LoadedRule> {
        val rules = ArrayList<LoadedRule>()
        var token: String? = null
        do {
            val page = if (!source.isGrafana) "" else "?group_limit=$PAGE" + token?.let { "&group_next_token=" + percentEncode(it) }.orEmpty()
            val answer = try {
                rest.getObject("api/prometheus/${percentEncode(source.uid)}/api/v1/rules$page")
            } catch (e: HttpStatusException) {
                // "Only integer is expected", says Grafana 8.
                if (e.code != 400 || source.number == null || "integer" !in e.message.orEmpty()) throw e
                rest.getObject("api/prometheus/${source.number}/api/v1/rules")
            }
            val more = withContext(work) { parseRuleGroups(answer, source) }
            rules += more
            token = answer.obj("data")?.text("groupNextToken")?.takeIf { it != token && more.isNotEmpty() }
        } while (token != null)
        return if (source.isGrafana) completed(rules) else rules
    }

    /** One rule, or all of them from servers that can't look for one. */
    suspend fun rule(uid: String): List<LoadedRule> {
        val answer = rest.getObject("api/prometheus/grafana/api/v1/rules?rule_uid=${percentEncode(uid)}")
        val some = withContext(work) { parseRuleGroups(answer, GRAFANA) }
        // An old server that also gives out its rules in parts would need another go.
        return completed(some)
    }

    /** Adds what older servers leave out: UIDs in Grafana 9, and up to 11 whether a rule is paused. */
    private suspend fun completed(rules: List<LoadedRule>): List<LoadedRule> {
        if (rules.none { it.rule.id.uid == null || !it.saysPaused && it.rule.instances.isEmpty() && !it.rule.isRecording }) return rules
        val listing = try {
            rest.getObject("api/ruler/grafana/api/v1/rules")
        } catch (_: HttpStatusException) {
            return rules
        }
        return withContext(work) {
            val written = Definition.ofListing(listing)
            val byUid = written.associateBy { it.uid }
            val byPlace = written.associateBy { Triple(it.folder, it.group, it.title) }
            rules.map { one ->
                val rule = one.rule
                val found = rule.id.uid?.let(byUid::get) ?: byPlace[Triple(rule.folder, rule.group, rule.name)] ?: return@map one
                val known = rule.copy(id = idOf(found.uid), folderUid = rule.folderUid ?: found.folderUid)
                one.copy(rule = if (found.isPaused) known.paused() else known, provenance = one.provenance ?: found.provenance)
            }
        }
    }

    /** The rule as it was written. Null when this user can't see it. */
    suspend fun definition(uid: String): Definition? {
        optional { rest.getObject("api/ruler/grafana/api/v1/rule/${percentEncode(uid)}") }?.let(Definition::ofRuler)?.let { return it }
        optional { rest.getObject("api/ruler/grafana/api/v1/rules") }
            ?.let { listing -> withContext(work) { Definition.ofListing(listing).firstOrNull { it.uid == uid } } }?.let { return it }
        return optional { rest.getObject("api/v1/provisioning/alert-rules/${percentEncode(uid)}") }?.let(Definition::ofProvisioning)
    }

    /**
     * Stops a rule or lets it go on, the way Grafana's own page does it: writes its whole group again with only this one changed.
     * Newer APIs for a single rule either say yes and do nothing, or lose the order of the group. Returns whether it is so now.
     */
    suspend fun setPaused(uid: String, isPaused: Boolean): Paused {
        val rule = definition(uid) ?: return Paused.REFUSED
        if (rule.provenance != null) return Paused.REFUSED
        if (rule.isPaused == isPaused) return Paused.DONE
        val (folder, group) = groupOf(rule) ?: return Paused.FAILED
        val own = group.arr("rules")?.objects().orEmpty().mapNotNull { it.obj("grafana_alert") }
            .singleOrNull { it.text("uid") == uid } ?: return Paused.FAILED
        own.put("is_paused", isPaused)
        val (status, answer) = rest.post("api/ruler/grafana/api/v1/rules/$folder", group)
        if (status !in 200..299) throw HttpStatusException(status, answer.text("message") ?: "HTTP $status")
        return if (definition(uid)?.isPaused == isPaused) Paused.DONE else Paused.FAILED
    }

    enum class Paused { DONE, REFUSED, FAILED }

    /** The group of a rule exactly as the server has it, and the folder as this version calls it: by UID, before Grafana 10 by title. */
    private suspend fun groupOf(rule: Definition): Pair<String, JSONObject>? {
        for (name in listOfNotNull(rule.folderUid, rule.folder).distinct()) {
            val folder = percentEncode(name)
            val listing = try {
                rest.getObject("api/ruler/grafana/api/v1/rules/$folder")
            } catch (e: HttpStatusException) {
                if (e.code == 404) continue else throw e
            }
            return listing.keys().asSequence().toList().flatMap { listing.arr(it)?.objects().orEmpty() }
                .firstOrNull { it.text("name") == rule.group }?.let { folder to it }
        }
        return null
    }

    // History

    /** Null when the server doesn't tell. */
    suspend fun history(uid: String, number: suspend () -> Long?): List<StateChange>? {
        val now = clock()
        val query = "ruleUID=${percentEncode(uid)}&from=${(now - HISTORY_MS) / 1000}&to=${now / 1000}&limit=$MAX_CHANGES"
        val states = optional { rest.getObject("api/v1/rules/history?$query") }?.let { withContext(work) { parseHistory(it, now) } }
        if (!states.isNullOrEmpty()) return states
        // Grafana 9 leaves out what it doesn't understand, which would be the history of all rules.
        val id = number()
        val annotations = optional { rest.getArray("api/annotations?type=alert&alertUID=${percentEncode(uid)}&limit=$MAX_CHANGES" + id?.let { "&alertId=$it" }.orEmpty()) }
        return annotations?.let { withContext(work) { parseAlertAnnotations(it, uid, id) } } ?: states
    }

    /** The dashboard a rule belongs to; null when it's gone, without a title when that can't be found out. */
    suspend fun dashboard(uid: String, panelId: Int?): RuleDetails.Link? {
        val id = percentEncode(uid)
        // The name of the parameter changed in Grafana 10.
        val found = optional { rest.getArray("api/search?type=dash-db&dashboardUIDs=$id&dashboardUID=$id&limit=100") } ?: return RuleDetails.Link(uid, panelId, null)
        return found.objects().firstOrNull { it.text("uid") == uid }?.let { RuleDetails.Link(uid, panelId, it.text("title")) }
    }

    // Silences

    /**
     * How far the server's clock is ahead of a phone whose clock is wrong. The server counts by its own: a silence for an hour
     * would be over before it began, or begin hours later. In the app all times are the phone's.
     */
    var ahead = 0L
        private set

    suspend fun silences(alertmanager: String): List<Silence> {
        val request = rest.session.request("api/alertmanager/${percentEncode(alertmanager)}/api/v2/silences")
        val answer = rest.session.fetch(request.header("Accept", "application/json").get().build())
        if (!answer.ok) throw HttpStatusException(answer.code, answer.message ?: "HTTP ${answer.code}")
        ahead = answer.sentAt?.let { it - clock() }?.takeIf { abs(it) > CLOCK_ERROR_MS } ?: 0
        val error = ahead
        return withContext(work) {
            val list = try {
                JSONArray(answer.body)
            } catch (_: JSONException) {
                throw GrafanaApiException("Unexpected answer from Grafana")
            } catch (_: StackOverflowError) {
                throw GrafanaApiException("Unexpected answer from Grafana")
            }
            parseSilences(list).map { if (error == 0L) it else it.copy(startsAt = it.startsAt - error, endsAt = it.endsAt - error) }
        }
    }

    /** The labels of the alerts that other alerts keep quiet. None when the server doesn't tell. */
    suspend fun inhibited(alertmanager: String): List<Map<String, String>> {
        val path = "api/alertmanager/${percentEncode(alertmanager)}/api/v2/alerts?active=false&silenced=false&inhibited=true"
        val answer = optional { rest.getArray(path) } ?: return emptyList()
        return answer.objects().filter { it.obj("status")?.arr("inhibitedBy")?.length() ?: 0 > 0 }.map { it.obj("labels").texts() }
    }

    /** Returns the id of the silence, which can be a new one also when [silence] had one. */
    suspend fun silence(alertmanager: String, silence: JSONObject): String {
        val (status, answer) = rest.post("api/alertmanager/${percentEncode(alertmanager)}/api/v2/silences", silence)
        if (status !in 200..299) throw HttpStatusException(status, answer.text("message") ?: "HTTP $status")
        return answer.text("silenceID") ?: answer.text("id") ?: throw GrafanaApiException("Unexpected answer from Grafana")
    }

    suspend fun endSilence(alertmanager: String, id: String) {
        val request = rest.session.request("api/alertmanager/${percentEncode(alertmanager)}/api/v2/silence/${percentEncode(id)}")
        val answer = rest.session.fetch(request.header("Accept", "application/json").delete().build())
        // One that's gone is as good as ended.
        if (!answer.ok && answer.code != 404) throw HttpStatusException(answer.code, answer.message ?: "HTTP ${answer.code}")
    }

    suspend fun rights(): AlertRights {
        val user = rest.session.user
        val all = optional { rest.getObject("api/access-control/user/permissions") }
        if (all == null || all.length() == 0) {
            val isEditor = user.isGrafanaAdmin || user.role == "Editor" || user.role == "Admin"
            return AlertRights(isEditor, isEditor, isEditor, emptySet())
        }
        val folders = all.arr("alert.rules:write")?.strings().orEmpty()
        return AlertRights(
            canSilence = all.has("alert.silences:create") || all.has("alert.instances:create"),
            canSilenceOutside = all.has("alert.instances.external:write"),
            canPauseAll = folders.any { it == "folders:*" || it == "*" || it == "folders:uid:*" },
            folders = folders.mapNotNullTo(HashSet()) { it.substringAfter("folders:uid:", "").ifEmpty { null } },
        )
    }

    /** Null when the server doesn't have it or doesn't want to say. */
    private suspend fun <T> optional(ask: suspend () -> T): T? = try {
        ask()
    } catch (_: HttpStatusException) {
        null
    } catch (_: GrafanaApiException) {
        null
    }

    companion object {
        val GRAFANA = RuleSource(RuleSource.GRAFANA, "Grafana", "grafana")
        const val PAGE = 200
        /** Less is no error, but the time an answer takes. */
        const val CLOCK_ERROR_MS = 60_000L
        const val MAX_CHANGES = 200
        const val HISTORY_MS = 30 * 86400_000L

        fun idOf(uid: String) = RuleId(RuleSource.GRAFANA, uid)

        private val WITH_RULES = setOf("prometheus", "loki", "grafana-amazonprometheus-datasource", "grafana-azureprometheus-datasource")

        /** Data sources that evaluate rules of their own, unless someone switched that off. */
        fun List<DataSourceInfo>.withRules() = filter { it.type in WITH_RULES && it.settings.optBoolean("manageAlerts", true) }

        /** The Alertmanager that a data source sends its alerts to; null when Grafana doesn't know one. */
        fun List<DataSourceInfo>.alertmanagerOf(source: String): String? {
            val named = firstOrNull { it.uid == source }?.settings?.text("alertmanagerUid")
            return firstOrNull { it.uid == named && it.type == ALERTMANAGER }?.uid ?: filter { it.type == ALERTMANAGER }.singleOrNull()?.uid
        }

        private const val ALERTMANAGER = "alertmanager"
    }
}
