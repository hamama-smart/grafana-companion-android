package io.github.yogevm15.grafana.data

import android.webkit.CookieManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

/**
 * Cookie store abstraction backed by WebView's CookieManager in production
 * and an in-memory implementation in JVM unit tests.
 */
interface SessionCookieStore {
    fun getCookieHeader(url: String): String?
    fun setCookie(url: String, setCookieHeader: String)
    fun flush()
    fun clearAll()
}

class WebViewCookieStore(private val cookieManager: CookieManager = CookieManager.getInstance()) : SessionCookieStore {
    override fun getCookieHeader(url: String): String? = cookieManager.getCookie(url)
    override fun setCookie(url: String, setCookieHeader: String) {
        cookieManager.setCookie(url, setCookieHeader)
    }
    override fun flush() {
        cookieManager.flush()
    }
    override fun clearAll() {
        cookieManager.removeAllCookies(null)
        cookieManager.flush()
    }
}

private class StoreCookieJar(private val store: SessionCookieStore) : CookieJar {
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        val urlString = url.toString()
        for (cookie in cookies) {
            store.setCookie(urlString, cookie.toString())
        }
        if (cookies.isNotEmpty()) {
            store.flush()
        }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val header = store.getCookieHeader(url.toString()) ?: return emptyList()
        return header.split(';')
            .mapNotNull { part -> Cookie.parse(url, part.trim()) }
    }
}

class GrafanaApiClient(
    private val cookieStore: SessionCookieStore,
    private val client: OkHttpClient = defaultClient(cookieStore),
) {
    private val rotateMutex = Mutex()

    suspend fun health(serverUrl: String): GrafanaHealth = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("$serverUrl/api/health")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw GrafanaApiException("Server returned HTTP ${resp.code}", resp.code)
            }
            val json = JSONObject(body)
            GrafanaHealth(
                database = json.optString("database", "unknown"),
                version = json.optString("version", "unknown"),
            )
        }
    }

    suspend fun currentUser(serverUrl: String): GrafanaUser {
        val body = executeWithRotation(serverUrl, "GET", "/api/user")
        val json = JSONObject(body)
        val orgId = json.optLong("orgId", 0L)
        var role = ""
        if (orgId > 0L) {
            runCatching {
                val orgsBody = executeWithRotation(serverUrl, "GET", "/api/user/orgs")
                val orgs = JSONArray(orgsBody)
                for (i in 0 until orgs.length()) {
                    val o = orgs.getJSONObject(i)
                    if (o.optLong("orgId") == orgId) {
                        role = o.optString("role", "")
                        break
                    }
                }
            }
        }
        return parseUser(json, role)
    }

    suspend fun folders(serverUrl: String): List<GrafanaFolder> {
        val body = executeWithRotation(serverUrl, "GET", "/api/folders?limit=200")
        return parseFolders(body)
    }

    suspend fun dashboards(
        serverUrl: String,
        query: String = "",
        starredOnly: Boolean = false,
        folderUid: String? = null,
    ): List<DashboardSummary> {
        val params = mutableListOf("type=dash-db", "limit=200")
        if (query.isNotBlank()) {
            params += "query=${URLEncoder.encode(query.trim(), StandardCharsets.UTF_8.name())}"
        }
        if (starredOnly) {
            params += "starred=true"
        }
        if (!folderUid.isNullOrBlank()) {
            val encoded = URLEncoder.encode(folderUid, StandardCharsets.UTF_8.name())
            params += "folderUIDs=$encoded"
        }
        val body = executeWithRotation(serverUrl, "GET", "/api/search?${params.joinToString("&")}")
        return parseDashboards(body)
    }

    suspend fun setStarred(serverUrl: String, dashboardUid: String, starred: Boolean) {
        val encoded = URLEncoder.encode(dashboardUid, StandardCharsets.UTF_8.name()).replace("+", "%20")
        val method = if (starred) "POST" else "DELETE"
        executeWithRotation(serverUrl, method, "/api/user/stars/dashboard/uid/$encoded")
    }

    suspend fun probeAssistant(serverUrl: String): AssistantStatus = withContext(Dispatchers.IO) {
        try {
            val body = executeWithRotation(
                serverUrl = serverUrl,
                method = "GET",
                pathAndQuery = "/api/plugins/grafana-assistant-app/resources/config",
            )
            parseAssistantConfig(body)
        } catch (e: UnauthorizedException) {
            AssistantStatus.Error(e.message ?: "Unauthorized")
        } catch (e: GrafanaApiException) {
            when (e.statusCode) {
                404, 501 -> AssistantStatus.NotInstalled
                else -> AssistantStatus.Error("HTTP ${e.statusCode}")
            }
        } catch (e: Exception) {
            AssistantStatus.Error(e.message ?: "Unable to check assistant")
        }
    }

    suspend fun logout(serverUrl: String) = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("$serverUrl/logout")
                .post("{}".toRequestBody(JSON_MEDIA_TYPE))
                .build()
            client.newCall(req).execute().close()
        }
        cookieStore.clearAll()
    }

    private suspend fun executeWithRotation(
        serverUrl: String,
        method: String,
        pathAndQuery: String,
        bodyJson: String? = null,
        retried: Boolean = false,
    ): String = withContext(Dispatchers.IO) {
        val reqBody = when (method) {
            "POST", "PUT", "PATCH" -> (bodyJson ?: "{}").toRequestBody(JSON_MEDIA_TYPE)
            else -> null
        }
        val failedCookie = cookieStore.getCookieHeader(serverUrl)
        val req = Request.Builder()
            .url("$serverUrl$pathAndQuery")
            .header("Accept", "application/json")
            .method(method, reqBody)
            .build()

        val (code, body) = try {
            client.newCall(req).execute().use { resp ->
                resp.code to resp.body?.string().orEmpty()
            }
        } catch (e: IOException) {
            throw GrafanaApiException("Cannot reach Grafana: ${e.message ?: "network error"}")
        }

        if (code == 401) {
            if (!retried && needsTokenRotation(body)) {
                val rotated = rotateSession(serverUrl, failedCookie)
                if (rotated) {
                    return@withContext executeWithRotation(serverUrl, method, pathAndQuery, bodyJson, retried = true)
                }
            }
            throw UnauthorizedException()
        }
        if (code !in 200..299) {
            val msg = runCatching { JSONObject(body).optString("message") }.getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?: "Grafana returned HTTP $code"
            throw GrafanaApiException(msg, code)
        }
        body
    }

    /**
     * Serializes cookie rotation across concurrent API calls, matching Grafana 13's
     * `session.token.rotate` 401 contract.
     */
    private suspend fun rotateSession(serverUrl: String, failedCookie: String?): Boolean = rotateMutex.withLock {
        val current = cookieStore.getCookieHeader(serverUrl)
        // Another concurrent request already rotated the cookie while we waited.
        if (current != null && current != failedCookie) {
            return@withLock true
        }
        val req = Request.Builder()
            .url("$serverUrl/api/user/auth-tokens/rotate")
            .post("{}".toRequestBody(JSON_MEDIA_TYPE))
            .build()
        try {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withLock false
                }
                val after = cookieStore.getCookieHeader(serverUrl)
                cookieStore.flush()
                return@withLock resp.headers("Set-Cookie").isNotEmpty() || after != current
            }
        } catch (_: IOException) {
            false
        }
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json".toMediaType()

        fun defaultClient(cookieStore: SessionCookieStore): OkHttpClient = OkHttpClient.Builder()
            .cookieJar(StoreCookieJar(cookieStore))
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .build()

        internal fun needsTokenRotation(body: String): Boolean = runCatching {
            JSONObject(body).optString("messageId") == "session.token.rotate"
        }.getOrDefault(false)

        internal fun parseUser(json: JSONObject, role: String): GrafanaUser = GrafanaUser(
            id = json.optLong("id", 0L),
            orgId = json.optLong("orgId", 0L),
            login = json.optString("login", ""),
            name = json.optString("name", ""),
            email = json.optString("email", ""),
            role = role,
            isGrafanaAdmin = json.optBoolean("isGrafanaAdmin", false),
        )

        internal fun parseFolders(body: String): List<GrafanaFolder> {
            val array = JSONArray(body)
            return buildList {
                for (i in 0 until array.length()) {
                    val obj = array.getJSONObject(i)
                    val uid = obj.optString("uid", "")
                    val title = obj.optString("title", "")
                    if (uid.isNotBlank() && title.isNotBlank()) {
                        add(GrafanaFolder(uid = uid, title = title))
                    }
                }
            }.sortedBy { it.title.lowercase() }
        }

        internal fun parseDashboards(body: String): List<DashboardSummary> {
            val array = JSONArray(body)
            return buildList {
                for (i in 0 until array.length()) {
                    val obj = array.getJSONObject(i)
                    val uid = obj.optString("uid", "")
                    val title = obj.optString("title", "")
                    if (uid.isBlank() || title.isBlank()) continue
                    val tagsArray = obj.optJSONArray("tags")
                    val tags = buildList {
                        if (tagsArray != null) {
                            for (j in 0 until tagsArray.length()) {
                                val t = tagsArray.optString(j, "")
                                if (t.isNotBlank()) add(t)
                            }
                        }
                    }
                    val folderUid = obj.optString("folderUid", "").ifBlank { null }
                    val folderTitle = obj.optString("folderTitle", "").ifBlank { null }
                    add(
                        DashboardSummary(
                            uid = uid,
                            title = title,
                            url = obj.optString("url", "/d/$uid"),
                            folderUid = folderUid,
                            folderTitle = folderTitle,
                            tags = tags,
                            isStarred = obj.optBoolean("isStarred", false),
                        )
                    )
                }
            }
        }

        internal fun parseAssistantConfig(body: String): AssistantStatus.Available {
            val json = JSONObject(body)
            val models = json.optJSONArray("models")
            return AssistantStatus.Available(
                configured = json.optBoolean("configured", false),
                defaultModel = json.optString("defaultModel", ""),
                modelCount = models?.length() ?: 0,
            )
        }
    }
}
