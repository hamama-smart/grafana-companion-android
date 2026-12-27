package io.github.yogevm15.grafana.assistant.net

import io.github.yogevm15.grafana.assistant.engine.SseParser
import io.github.yogevm15.grafana.assistant.engine.parseObject
import io.github.yogevm15.grafana.assistant.engine.str
import io.github.yogevm15.grafana.data.GrafanaSession
import io.github.yogevm15.grafana.data.text
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSource
import org.json.JSONObject

private val JSON_TYPE = "application/json".toMediaType()

fun JSONObject.toBody(type: String? = null): RequestBody =
    toString().encodeToByteArray().toRequestBody(type?.toMediaType() ?: JSON_TYPE)

class HttpResult(val code: Int, val body: String, /** By the clock of the server. */ val sentAt: Long? = null) {
    val ok: Boolean get() = code in 200..299
    val message: String? get() = parseObject(body)?.str("message")
}

/** Grafana answered with an error status. */
class HttpStatusException(val code: Int, message: String) : Exception(message)

/** Runs a request and reads the whole answer, off the caller's thread. */
suspend fun GrafanaSession.fetch(request: Request): HttpResult = withContext(Dispatchers.IO) {
    open(request).use { HttpResult(it.code, it.body.text(), it.headers.getInstant("Date")?.toEpochMilli()) }
}

suspend fun GrafanaSession.get(path: String): HttpResult = fetch(request(path).get().build())

/** Like [get], for an answer that must be a success. */
suspend fun GrafanaSession.getOrThrow(path: String): String = get(path).let {
    if (it.ok) it.body else throw HttpStatusException(it.code, it.message ?: "Grafana answered ${it.code}.")
}

/**
 * The events of a streamed answer, in the batches they arrive in. [onOpen]
 * checks the response before its body is read. The connection is opened and
 * read in one coroutine, so cancelling the collector ends the call.
 */
fun GrafanaSession.events(request: Request, onOpen: (Response) -> Unit): Flow<List<String>> = flow {
    // A failure thrown on the other thread would overtake what arrived just before it.
    var lost: IOException? = null
    emitAll(
        flow {
            try {
                open(request).use {
                    onOpen(it)
                    readBatches(it)
                }
            } catch (e: IOException) {
                lost = e
            }
        }.flowOn(Dispatchers.IO),
    )
    lost?.let { throw it }
}

private suspend fun FlowCollector<List<String>>.readBatches(response: Response) {
    val source = response.body.source()
    val parser = SseParser()
    var batch = mutableListOf<String>()
    while (true) {
        val line = source.readUtf8Line()
        parser.line(line)?.let(batch::add)
        if (batch.isNotEmpty() && (line == null || !source.hasBufferedLine())) {
            emit(batch)
            batch = mutableListOf()
        }
        if (line == null) break
    }
}

private fun BufferedSource.hasBufferedLine(): Boolean = buffer.indexOf('\n'.code.toByte()) >= 0
