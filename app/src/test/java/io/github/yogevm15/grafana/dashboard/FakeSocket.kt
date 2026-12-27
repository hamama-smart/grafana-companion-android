package io.github.yogevm15.grafana.dashboard

import java.io.IOException
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject

/** A connection to Grafana Live where a test plays the server. */
class FakeSocket(val listener: WebSocketListener) : WebSocket {
    val sent = mutableListOf<JSONObject>()
    var isClosed = false
    fun take(): List<JSONObject> = sent.toList().also { sent.clear() }
    fun open() = listener.onOpen(this, Response.Builder().request(request()).protocol(Protocol.HTTP_1_1).code(101).message("").build())
    fun say(vararg lines: String) = listener.onMessage(this, lines.joinToString("\n"))
    fun lose(status: Int? = null) = listener.onFailure(
        this, IOException("gone"), status?.let { Response.Builder().request(request()).protocol(Protocol.HTTP_1_1).code(it).message("").build() },
    )
    override fun request() = Request.Builder().url("http://localhost/api/live/ws").build()
    override fun queueSize() = 0L
    /** Answers at once, for tests that don't look at it closely. */
    var answer: ((JSONObject) -> Unit)? = null
    override fun send(text: String) = true.also { sent += JSONObject(text); answer?.invoke(JSONObject(text)) }
    override fun send(bytes: ByteString) = false
    override fun close(code: Int, reason: String?) = true.also { isClosed = true }
    override fun cancel() { isClosed = true }
}
