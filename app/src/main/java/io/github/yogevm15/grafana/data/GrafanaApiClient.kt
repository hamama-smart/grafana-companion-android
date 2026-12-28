package io.github.yogevm15.grafana.data

import io.github.yogevm15.grafana.util.GrafanaUrls
import java.io.IOException
import java.time.OffsetDateTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * The Grafana API calls of the native screens. Every call throws
 * [UnauthorizedException] when the session has ended, [GrafanaApiException] when
 * Grafana refuses, and [IOException] when it can't be reached.
 */
class GrafanaApiClient(val http: SessionHttp) {

    fun session(baseUrl: HttpUrl, user: GrafanaUser): GrafanaSession = CookieGrafanaSession(baseUrl, user, http)

    suspend fun health(baseUrl: HttpUrl): GrafanaHealth {
        val (_, body) = call(baseUrl, "GET", "api/health")
        return parseHealth(body) ?: throw GrafanaApiException("Unexpected answer from Grafana")
    }

    suspend fun currentUser(baseUrl: HttpUrl): GrafanaUser = parsing {
        val json = JSONObject(get(baseUrl, "api/user"))
        val orgId = json.optLong("orgId", 0L)
        val org = try {
            JSONArray(get(baseUrl, "api/user/orgs")).objects().firstOrNull { it.optLong("orgId") == orgId }
        } catch (e: UnauthorizedException) {
            throw e
        } catch (_: GrafanaApiException) {
            null
        }
        parseUser(json, org?.word("role").orEmpty(), org?.word("name").orEmpty())
    }

    /** Everything there is, page by page. */
    suspend fun library(baseUrl: HttpUrl): Library = parsing {
        Library(
            dashboards = searchAll(baseUrl, "dash-db", ::parseDashboard).distinctBy { it.uid },
            folders = searchAll(baseUrl, "dash-folder", ::parseFolder).distinctBy { it.uid },
        )
    }

    private suspend fun <T : Any> searchAll(baseUrl: HttpUrl, type: String, parse: (JSONObject) -> T?): List<T> {
        val result = mutableListOf<T>()
        for (page in 1..MAX_PAGES) {
            val items = JSONArray(get(baseUrl, "api/search?type=$type&limit=$PAGE_SIZE&page=$page")).objects()
            items.mapNotNullTo(result, parse)
            if (items.size < PAGE_SIZE) break
        }
        return result
    }

    suspend fun setStarred(baseUrl: HttpUrl, dashboardUid: String, starred: Boolean) {
        val method = if (starred) "POST" else "DELETE"
        try {
            call(baseUrl, method, baseUrl.newBuilder().addPathSegments("api/user/stars/dashboard/uid").addPathSegment(dashboardUid).build())
        } catch (e: GrafanaApiException) {
            if (e.statusCode != 404) throw e
            // Grafana 8 only knows them by number.
            val (_, body) = call(baseUrl, "GET", baseUrl.newBuilder().addPathSegments("api/dashboards/uid").addPathSegment(dashboardUid).build())
            val id = parsing { JSONObject(body).getJSONObject("dashboard").getLong("id") }
            call(baseUrl, method, "api/user/stars/dashboard/$id")
        }
    }

    /** The alerts firing now, or null when the user may not see them. */
    suspend fun firingAlerts(baseUrl: HttpUrl): List<FiringAlert>? = try {
        parsing {
            parseAlerts(
                get(baseUrl, "api/alertmanager/grafana/api/v2/alerts?active=true&silenced=false&inhibited=false"),
                GrafanaUrls(baseUrl),
            )
        }
    } catch (e: UnauthorizedException) {
        throw e
    } catch (e: GrafanaApiException) {
        if (e.statusCode in 400..499) null else throw e
    }

    suspend fun probeAssistant(baseUrl: HttpUrl): AssistantStatus = try {
        parsing { parseAssistantConfig(get(baseUrl, "api/plugins/${GrafanaUrls.ASSISTANT_PLUGIN_ID}/resources/config")) }
    } catch (e: UnauthorizedException) {
        throw e
    } catch (e: GrafanaApiException) {
        if (e.statusCode == 404 || e.statusCode == 501) AssistantStatus.NotInstalled else AssistantStatus.Unreachable
    }

    /**
     * Ends the session on the server. The first request renews a token that is due,
     * because Grafana's logout quietly keeps the session when it is.
     */
    suspend fun logout(baseUrl: HttpUrl) {
        try {
            get(baseUrl, "api/user")
        } catch (_: UnauthorizedException) {
            return
        }
        val code = http.send(Request.Builder().url(baseUrl.resolve("logout")!!).build()).useOnIo { it.code }
        if (code !in 200..399) throw GrafanaApiException("Sign out failed", code)
    }

    /** Off the main thread, as there may be thousands of dashboards. An answer that isn't Grafana's is an error like any other. */
    private suspend fun <T> parsing(block: suspend () -> T): T = withContext(Dispatchers.Default) {
        try {
            block()
        } catch (_: JSONException) {
            throw GrafanaApiException("Unexpected answer from Grafana")
        } catch (_: StackOverflowError) {
            // Android's parser goes as deep as the text does.
            throw GrafanaApiException("Unexpected answer from Grafana")
        }
    }

    private suspend fun get(baseUrl: HttpUrl, path: String): String = call(baseUrl, "GET", path).second

    private suspend fun call(baseUrl: HttpUrl, method: String, path: String) = call(baseUrl, method, baseUrl.resolve(path)!!)

    private suspend fun call(baseUrl: HttpUrl, method: String, url: HttpUrl): Pair<Int, String> {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .method(method, if (method == "POST") "".toRequestBody() else null)
            .build()
        return http.open(baseUrl, request).useOnIo { response ->
            // Grafana's API never redirects: a sign-in page in front of it does, once its own session is over.
            if (response.code in 300..399) throw UnauthorizedException()
            val body = response.body.text()
            if (!response.isSuccessful) {
                val message = runCatching { JSONObject(body).word("message") }.getOrNull()
                throw GrafanaApiException(message?.takeIf { it.isNotBlank() } ?: "HTTP ${response.code}", response.code)
            }
            if (body.trimStart().startsWith("<")) throw GrafanaApiException("Unexpected answer from Grafana")
            response.code to body
        }
    }

    companion object {
        private const val PAGE_SIZE = 1000
        private const val MAX_PAGES = 50

        internal fun parseHealth(body: String): GrafanaHealth? {
            val json = try {
                JSONObject(body)
            } catch (_: JSONException) {
                return null
            } catch (_: StackOverflowError) {
                return null
            }
            if (!json.has("database")) return null
            return GrafanaHealth(json.word("database"), json.word("version"))
        }

        internal fun parseUser(json: JSONObject, role: String, orgName: String = ""): GrafanaUser = GrafanaUser(
            id = json.optLong("id", 0L),
            orgId = json.optLong("orgId", 0L),
            login = json.word("login"),
            name = json.word("name"),
            email = json.word("email"),
            role = role,
            isGrafanaAdmin = json.optBoolean("isGrafanaAdmin", false),
            orgName = orgName,
        )

        internal fun parseFolder(json: JSONObject): GrafanaFolder? {
            val uid = json.word("uid")
            val title = json.word("title")
            if (uid.isBlank() || title.isBlank()) return null
            return GrafanaFolder(uid, title, json.word("folderUid").ifBlank { null })
        }

        internal fun parseDashboard(json: JSONObject): DashboardSummary? {
            val uid = json.word("uid")
            val title = json.word("title")
            if (uid.isBlank() || title.isBlank()) return null
            return DashboardSummary(
                uid = uid,
                title = title,
                url = json.word("url").ifEmpty { "/d/$uid" },
                folderUid = json.word("folderUid").ifBlank { null },
                folderTitle = json.word("folderTitle").ifBlank { null },
                tags = json.optJSONArray("tags").strings(),
                isStarred = json.optBoolean("isStarred", false),
            )
        }

        internal fun parseAlerts(body: String, urls: GrafanaUrls): List<FiringAlert> =
            JSONArray(body).objects()
                .filter { it.optJSONObject("status")?.optString("state", "active") != "suppressed" }
                .groupBy { alert ->
                    val labels = alert.optJSONObject("labels") ?: JSONObject()
                    labels.word("__alert_rule_uid__").ifBlank { labels.word("alertname") + labels.word("grafana_folder") }
                }
                .values
                .map { group -> parseAlertGroup(group, urls) }
                .sortedWith(FiringAlert.WORST_FIRST)

        private fun parseAlertGroup(group: List<JSONObject>, urls: GrafanaUrls): FiringAlert {
            val first = group.first()
            val labels = first.optJSONObject("labels") ?: JSONObject()
            val annotations = first.optJSONObject("annotations") ?: JSONObject()
            val dashboard = annotations.word("__dashboardUid__").ifBlank { null }
            val panel = annotations.word("__panelId__").ifBlank { null }
            val rule = labels.word("__alert_rule_uid__").ifBlank { null }
            val path = when {
                rule != null -> "alerting/grafana/$rule/view"
                dashboard != null -> GrafanaUrls.dashboardPath(dashboard) + (panel?.let { "?viewPanel=$it" }.orEmpty())
                else -> first.word("generatorURL").toHttpUrlOrNull()?.let { urls.pathOf(it.toString()) }
            }
            return FiringAlert(
                name = labels.word("rulename").ifBlank { labels.word("alertname") },
                summary = annotations.word("summary").ifBlank { annotations.word("description") }.ifBlank { null },
                severity = labels.word("severity").ifBlank { null },
                folder = labels.word("grafana_folder").ifBlank { null },
                count = group.size,
                since = group.mapNotNull { parseTime(it.word("startsAt")) }.minOrNull(),
                path = path,
            )
        }

        /** Worst first. */
        internal fun severityRank(severity: String?) = when (severity?.lowercase()) {
            "critical", "page", "emergency", "p1" -> 0
            "error", "high", "major", "p2" -> 1
            "warning", "medium", "p3" -> 2
            null -> 3
            else -> 4
        }

        private fun parseTime(text: String): Long? =
            runCatching { OffsetDateTime.parse(text).toInstant().toEpochMilli() }.getOrNull()

        internal fun parseAssistantConfig(body: String): AssistantStatus.Available {
            val json = JSONObject(body)
            return AssistantStatus.Available(
                configured = json.optBoolean("configured", false),
                defaultModel = json.word("defaultModel"),
                modelCount = json.optJSONArray("models")?.length() ?: 0,
            )
        }
    }
}

internal fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull(::optJSONObject)

internal fun JSONArray?.strings(): List<String> =
    if (this == null) emptyList() else (0 until length()).filterNot(::isNull).map { optString(it) }.filter { it.isNotBlank() }

/** Empty when there is nothing. Android's `optString` makes the word "null" of a null. */
internal fun JSONObject.word(key: String): String = if (isNull(key)) "" else optString(key)
