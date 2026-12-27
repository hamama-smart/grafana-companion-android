package io.github.yogevm15.grafana.assistant.net

import io.github.yogevm15.grafana.assistant.engine.McpTool
import io.github.yogevm15.grafana.assistant.engine.SseParser
import io.github.yogevm15.grafana.assistant.engine.ToolResult
import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.assistant.engine.parseObject
import io.github.yogevm15.grafana.assistant.engine.str
import io.github.yogevm15.grafana.data.GrafanaSession
import io.github.yogevm15.grafana.data.text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

private const val LLM_APP = "grafana-llm-app"
private const val ENDPOINT = "api/plugins/$LLM_APP/resources/mcp/grafana"
private const val PROTOCOL = "2025-06-18"
private const val CALL_TIMEOUT_MS = 180_000L

class McpException(message: String, val sessionGone: Boolean = false) : Exception(message)

enum class McpAvailability { Ready, NotInstalled, Off }

/**
 * Grafana's tools: the LLM app's MCP server, over streamable HTTP. Every tool
 * offered only reads, so a request that failed because the server restarted is
 * repeated once on a new session.
 */
class McpClient(private val session: () -> GrafanaSession) {
    private val ids = AtomicLong()
    private val connecting = Mutex()
    private var connected = false
    private var sessionId: String? = null
    private var protocol = PROTOCOL

    /** Whether the LLM app is there and its MCP server is on. */
    suspend fun availability(): McpAvailability {
        val res = session().get("api/plugins/$LLM_APP/settings")
        if (res.code == 404) return McpAvailability.NotInstalled
        val settings = parseObject(res.body)
        if (!res.ok || settings == null) throw McpException(res.message ?: "Grafana answered ${res.code}.")
        if (!settings.optBoolean("enabled")) return McpAvailability.Off
        val mcp = settings.obj("jsonData")?.obj("mcp")
        val on = if (mcp?.has("enabled") == true) mcp.optBoolean("enabled") else !(mcp?.optBoolean("disabled") ?: false)
        return if (on) McpAvailability.Ready else McpAvailability.Off
    }

    suspend fun listTools(): List<McpTool> {
        val tools = mutableListOf<McpTool>()
        var cursor: String? = null
        do {
            val result = request("tools/list", JSONObject().putOpt("cursor", cursor))
            result.arr("tools")?.objects()?.mapNotNullTo(tools) { t ->
                McpTool(
                    name = t.str("name") ?: return@mapNotNullTo null,
                    description = t.str("description").orEmpty(),
                    inputSchema = t.obj("inputSchema") ?: JSONObject(),
                    readOnlyHint = t.obj("annotations")?.opt("readOnlyHint") as? Boolean,
                )
            }
            cursor = result.str("nextCursor")?.ifEmpty { null }
        } while (cursor != null)
        return tools
    }

    suspend fun callTool(name: String, args: JSONObject): ToolResult = withTimeout(CALL_TIMEOUT_MS) {
        val result = request("tools/call", JSONObject().put("name", name).put("arguments", args))
        toolResult(result.arr("content")?.objects().orEmpty(), result.optBoolean("isError"))
    }

    private suspend fun request(method: String, params: JSONObject): JSONObject {
        connect()
        return try {
            exchange(method, params)
        } catch (e: Exception) {
            val gone = (e as? McpException)?.sessionGone ?: (e is IOException)
            if (!gone) throw e
            connecting.withLock { connected = false }
            connect()
            exchange(method, params)
        }
    }

    private suspend fun connect() = connecting.withLock {
        if (connected) return@withLock
        sessionId = null
        protocol = PROTOCOL
        val result = exchange(
            "initialize",
            JSONObject()
                .put("protocolVersion", PROTOCOL)
                .put("capabilities", JSONObject())
                .put("clientInfo", JSONObject().put("name", "grafana-companion-android").put("version", "1")),
        )
        result.str("protocolVersion")?.let { protocol = it }
        send(JSONObject().put("jsonrpc", "2.0").put("method", "notifications/initialized"), id = null)
        connected = true
    }

    private suspend fun exchange(method: String, params: JSONObject): JSONObject {
        val id = ids.incrementAndGet()
        val message = JSONObject().put("jsonrpc", "2.0").put("id", id).put("method", method).put("params", params)
        val reply = send(message, id) ?: throw McpException("Grafana's tools gave no answer.", sessionGone = true)
        reply.obj("error")?.let { e ->
            throw McpException(e.str("message") ?: "Grafana's tools returned an error.", e.optInt("code") == -32000)
        }
        return reply.obj("result") ?: JSONObject()
    }

    /** Posts one message; the reply with [id] comes as JSON or as server-sent events. */
    private suspend fun send(message: JSONObject, id: Long?): JSONObject? = withContext(Dispatchers.IO) {
        val s = session()
        val request = s.request(ENDPOINT)
            .header("Accept", "application/json, text/event-stream")
            .header("MCP-Protocol-Version", protocol)
            .apply { sessionId?.let { header("Mcp-Session-Id", it) } }
            .post(message.toBody())
            .build()
        s.open(request).use { res ->
            if (!res.isSuccessful) {
                val text = res.body.text()
                val reason = parseObject(text)?.let { it.str("message") ?: it.obj("error")?.str("message") }
                throw McpException(reason ?: "Grafana's tools answered ${res.code}.", res.code == 404 || res.code == 502 || res.code == 503)
            }
            res.header("Mcp-Session-Id")?.let { sessionId = it }
            if (id == null) return@use null
            fun JSONObject.isReply() = optLong("id", -1) == id && (has("result") || has("error"))
            if (res.header("Content-Type")?.startsWith("text/event-stream") == true) {
                val parser = SseParser()
                val source = res.body.source()
                while (true) {
                    val line = source.readUtf8Line()
                    parser.line(line)?.let(::parseObject)?.takeIf { it.isReply() }?.let { return@use it }
                    if (line == null) return@use null
                }
                @Suppress("UNREACHABLE_CODE")
                null
            } else {
                parseObject(res.body.text())
            }
        }
    }

    companion object {
        /** Text stays text; an image goes to the model as an image. */
        fun toolResult(content: List<JSONObject>, isError: Boolean): ToolResult {
            val image = content.firstOrNull { it.str("type") == "image" && it.str("data") != null }
            val text = content.filter { it !== image }
                .joinToString("\n") { c -> c.str("text")?.takeIf { c.str("type") == "text" } ?: c.toString() }
            if (image == null) return ToolResult(text.ifEmpty { "(no output)" }, isError)
            return ToolResult(
                text = text.ifEmpty { "The image follows." },
                isError = isError,
                image = "data:${image.str("mimeType") ?: "image/png"};base64,${image.str("data")}",
                historyText = (if (text.isEmpty()) "" else "$text\n") +
                    "An image was shown at the time (images aren't kept in the conversation history).",
            )
        }
    }
}
