package io.github.yogevm15.grafana.dashboard.net

import io.github.yogevm15.grafana.assistant.net.HttpResult
import io.github.yogevm15.grafana.assistant.net.HttpStatusException
import io.github.yogevm15.grafana.assistant.net.fetch
import io.github.yogevm15.grafana.assistant.net.toBody
import io.github.yogevm15.grafana.data.GrafanaApiException
import io.github.yogevm15.grafana.data.GrafanaSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Grafana's HTTP API. Paths are below the server's base URL, without a leading slash. Every call throws
 * [io.github.yogevm15.grafana.data.UnauthorizedException] when the session has ended, [HttpStatusException] when Grafana
 * refuses, and [java.io.IOException] when it can't be reached.
 */
class GrafanaRest(val session: GrafanaSession) {
    val orgId: Long get() = session.user.orgId

    /** The namespace of Grafana's newer APIs. */
    val namespace: String get() = if (orgId <= 1) "default" else "org-$orgId"

    suspend fun getObject(path: String): JSONObject = parsed(text(path)) { JSONObject(it) }

    suspend fun getArray(path: String): JSONArray = parsed(text(path)) { JSONArray(it) }

    suspend fun text(path: String): String = session.fetch(session.request(path).header("Accept", "application/json").get().build()).let {
        if (it.ok) it.body else throw HttpStatusException(it.code, it.message ?: "HTTP ${it.code}")
    }

    /** The answer's status and body, also for errors: a failed query says why in there. */
    suspend fun post(path: String, body: JSONObject): Pair<Int, JSONObject> {
        val answer = postText(path, body)
        val json = if (answer.ok) parsed(answer.body) { JSONObject(it) } else runCatching { JSONObject(answer.body) }.getOrDefault(JSONObject())
        return answer.code to json
    }

    /** Like [post], for answers too big to read twice. */
    suspend fun postText(path: String, body: JSONObject, headers: Map<String, String> = emptyMap()): HttpResult {
        val request = session.request(path).header("Accept", "application/json")
        headers.forEach { (name, value) -> request.header(name, value) }
        return session.fetch(request.post(body.toBody()).build())
    }

    private suspend fun <T> parsed(body: String, parse: (String) -> T): T = withContext(Dispatchers.Default) {
        try {
            parse(body)
        } catch (_: JSONException) {
            throw GrafanaApiException("Unexpected answer from Grafana")
        } catch (_: StackOverflowError) {
            // Nested without end, which Android's parser follows as far as it can.
            throw GrafanaApiException("Unexpected answer from Grafana")
        }
    }
}
