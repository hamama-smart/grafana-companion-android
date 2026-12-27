package io.github.yogevm15.grafana.dashboard.query

import io.github.yogevm15.grafana.assistant.net.HttpStatusException
import io.github.yogevm15.grafana.dashboard.frame.QueryAnswers
import io.github.yogevm15.grafana.dashboard.frame.parseAnswers
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import io.github.yogevm15.grafana.dashboard.vars.percentEncode
import io.github.yogevm15.grafana.data.GrafanaApiException
import io.github.yogevm15.grafana.data.UnauthorizedException
import java.io.IOException
import java.net.SocketTimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Grafana refused a whole request. */
internal class RefusedException(val status: Int, val reason: String?) : Exception(reason)

/** Sends queries: not too many at once, so that a slow data source doesn't hold up the others, and the same ones only once while they're on their way. */
internal class Requests(private val rest: GrafanaRest) {
    private class Shared(val answer: Deferred<QueryAnswers>, var waiting: Int = 0)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val gate = Semaphore(MAX_AT_ONCE)
    private val gates = HashMap<String, Semaphore>()
    private val running = HashMap<String, Shared>()

    suspend fun query(source: String, queries: List<JSONObject>, window: TimeWindow, headers: Map<String, String>): QueryAnswers {
        val body = JSONObject().put("queries", JSONArray(queries)).put("from", window.from.toString()).put("to", window.to.toString())
        val key = body.toString()
        val shared = synchronized(running) {
            val send = running.getOrPut(key) {
                val own = gates.getOrPut(headers["X-Datasource-Uid"] ?: source) { Semaphore(MAX_OF_ONE) }
                Shared(scope.async(start = CoroutineStart.LAZY) { own.withPermit { gate.withPermit { send(source, body, headers) } } })
            }
            send.also { it.waiting++ }
        }
        try {
            return shared.answer.await()
        } finally {
            // Whoever leaves last stops it, so that nothing is loaded for a screen that's gone.
            synchronized(running) {
                if (--shared.waiting == 0) {
                    if (running[key] === shared) running.remove(key)
                    shared.answer.cancel()
                }
            }
        }
    }

    private suspend fun send(source: String, body: JSONObject, headers: Map<String, String>): QueryAnswers {
        val answer = rest.postText("api/ds/query?ds_type=${percentEncode(source)}", body, headers)
        val parsed = runCatching { parseAnswers(answer.body) }.getOrNull()
        if (parsed != null && parsed.byRefId.isNotEmpty()) return parsed
        if (!answer.ok) throw RefusedException(answer.code, parsed?.message)
        return parsed ?: throw GrafanaApiException("Unexpected answer from Grafana")
    }

    private companion object {
        const val MAX_AT_ONCE = 18

        /** Of one data source. */
        const val MAX_OF_ONE = 6
    }
}

/** What to tell the user about a failure. Throws when it isn't the query's: the session has ended, or nobody waits any more. */
internal fun problemOf(e: Exception, dataSource: String): QueryProblem = when (e) {
    is CancellationException, is UnauthorizedException -> throw e
    is RefusedException -> refusal(e.status, e.reason, dataSource)
    is HttpStatusException -> refusal(e.code, e.message, dataSource)
    is SocketTimeoutException -> QueryProblem.Failed("Timeout")
    is IOException -> QueryProblem.Offline
    is GrafanaApiException, is JSONException -> QueryProblem.Failed(e.message ?: "Unexpected answer from Grafana")
    else -> QueryProblem.Failed(e.message ?: e.javaClass.simpleName)
}

private fun refusal(status: Int, message: String?, dataSource: String): QueryProblem = when (status) {
    403 -> QueryProblem.NotAllowed(message.orEmpty())
    404 -> QueryProblem.DataSourceMissing(dataSource)
    else -> QueryProblem.Failed(if (message.isNullOrBlank()) "HTTP $status" else message)
}
