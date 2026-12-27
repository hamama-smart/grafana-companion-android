package io.github.yogevm15.grafana.assistant

import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.math.sin

/** One scripted answer of the model. */
class Reply(val make: () -> MockResponse) {
    companion object {
        private fun chunk(delta: JSONObject, finish: String? = null) = JSONObject()
            .put("choices", JSONArray().put(JSONObject().put("index", 0).put("delta", delta).put("finish_reason", finish ?: JSONObject.NULL)))

        private fun sse(chunks: List<JSONObject>, done: Boolean = true) =
            chunks.joinToString("") { "data: $it\n\n" } + if (done) "data: [DONE]\n\n" else ""

        private fun usage(prompt: Int, completion: Int) = JSONObject().put("choices", JSONArray())
            .put("usage", JSONObject().put("prompt_tokens", prompt).put("completion_tokens", completion).put("cost", 0.0123))

        private fun stream(body: String) = MockResponse().setHeader("Content-Type", "text/event-stream").setBody(body)

        fun chunks(text: String, reasoning: String? = null): List<JSONObject> =
            listOfNotNull(reasoning?.let { chunk(JSONObject().put("reasoning", it)) }) +
                text.chunked(12).map { chunk(JSONObject().put("content", it)) }

        fun text(text: String, reasoning: String? = null, finish: String = "stop", prompt: Int = 12400) = Reply {
            stream(sse(chunks(text, reasoning) + chunk(JSONObject(), finish) + usage(prompt, 480)))
        }

        fun calls(vararg calls: Pair<String, String>, text: String = "", reasoning: String? = null, finish: String = "tool_calls", prompt: Int = 11000) = Reply {
            val fragments = calls.flatMapIndexed { i, (name, args) ->
                val half = args.length / 2
                listOf(
                    JSONObject().put("index", i).put("id", "call_${System.nanoTime()}_$i").put("function", JSONObject().put("name", name).put("arguments", "")),
                    JSONObject().put("index", i).put("function", JSONObject().put("arguments", args.take(half))),
                    JSONObject().put("index", i).put("function", JSONObject().put("arguments", args.drop(half))),
                ).map { chunk(JSONObject().put("tool_calls", JSONArray().put(it))) }
            }
            stream(sse(chunks(text, reasoning) + fragments + chunk(JSONObject(), finish) + usage(prompt, 60)))
        }

        /** [reply], but not before [ms] have passed. */
        fun late(ms: Long, reply: Reply) = Reply { reply.make().setHeadersDelay(ms, TimeUnit.MILLISECONDS) }

        /** Sends [text] and then nothing more, with the connection open. */
        fun hanging(text: String, reasoning: String? = null) = Reply {
            // The body is announced longer than what comes at once; the rest is throttled away.
            val body = sse(chunks(text, reasoning), done = false)
            stream(body + ": wait\n".repeat(20)).throttleBody(body.encodeToByteArray().size.toLong(), 300, TimeUnit.SECONDS)
        }

        /** Breaks off after [text]. */
        fun broken(text: String) = Reply {
            stream(sse(chunks(text), done = false) + " ".repeat(20_000)).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
        }

        fun midstreamError(text: String, message: String) = Reply {
            stream(sse(chunks(text) + JSONObject().put("error", JSONObject().put("message", message).put("code", 502))))
        }

        fun error(code: Int, error: String, status: Int? = null, retryAfter: Double? = null) = Reply {
            MockResponse().setResponseCode(code).setBody(JSONObject().put("error", error).putOpt("status", status).putOpt("retryAfter", retryAfter).toString())
        }

        /** A decision of the backend itself. */
        fun refusal(code: Int, reason: String, error: String) = Reply {
            MockResponse().setResponseCode(code).setBody(JSONObject().put("error", error).put("code", reason).put("status", code).toString())
        }
    }
}

/** A Grafana with the assistant's plugin, answering from a script. */
class FakeGrafana(subPath: String = "") : AutoCloseable {
    val server = MockWebServer()
    val requests = CopyOnWriteArrayList<RecordedRequest>()
    val completions = CopyOnWriteArrayList<JSONObject>()

    /** The model's next answers; the last one repeats. */
    val replies = CopyOnWriteArrayList<Reply>()
    var config: () -> MockResponse = { json(CONFIG) }
    /** Null like in plugin versions without them: 404. */
    var models: (() -> MockResponse)? = null
    var usage: (() -> MockResponse)? = null
    var llmSettings: () -> MockResponse = { json("""{"enabled":true,"jsonData":{}}""") }
    var tools = TOOLS
    var toolResult: (name: String, args: JSONObject) -> MockResponse? = { _, _ -> null }
    val toolCalls = CopyOnWriteArrayList<String>()
    val storage = java.util.concurrent.ConcurrentHashMap<String, String>()
    var storageExists = true

    /** Answers requests for the user storage in its place, unless it returns null. */
    var storageAnswer: (RecordedRequest) -> MockResponse? = { null }
    var bootTimezone: String? = null
    var timezone = "utc"
    var mcpAsEvents = false
    var signedOut = false
    var dashboard = DASHBOARD
    var query: (JSONObject) -> String = { TIME_SERIES() }

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                return answer(request.path!!.removePrefix(subPath).substringBefore('?'), request)
            }
        }
        server.start()
    }

    val url = server.url("$subPath/")
    fun session() = TestSession(url)
    override fun close() = server.shutdown()

    fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)

    fun usage(limit: Double?, used: Double) = json(
        """{"month":"2026-12","limit":$limit,"used":$used,"usage":{"cost":$used,"tokens":1250000,"requests":42},"resetsAt":"2027-01-01T00:00:00Z"}""",
    )

    fun count(path: String) = requests.count { it.path!!.substringBefore('?').endsWith(path) }

    private fun answer(path: String, request: RecordedRequest): MockResponse {
        if (signedOut) return MockResponse().setResponseCode(401).setBody("{}")
        val body = request.body.clone().readUtf8()
        return when {
            path.endsWith("/resources/config") -> config()
            path.endsWith("/resources/models") && models != null -> models!!()
            path.endsWith("/resources/usage") && usage != null -> usage!!()
            path.endsWith("/chat/completions") -> {
                completions += JSONObject(body)
                val next = if (replies.size > 1) replies.removeAt(0) else replies.firstOrNull()
                (next ?: Reply.text("Hello")).make()
            }
            path == "/api/plugins/grafana-llm-app/settings" -> llmSettings()
            path.endsWith("/mcp/grafana") -> mcp(JSONObject(body))
            path == "/api/frontend/settings" -> json(SETTINGS)
            path == "/api/user" -> json("""{"id":1,"uid":"u1","orgId":1,"login":"demo"}""")
            path == "/api/user/preferences" -> json("""{"timezone":"$timezone"}""")
            path == "/bootdata" && bootTimezone != null -> json("""{"user":{"timezone":"$bootTimezone"},"settings":{}}""")
            path == "/api/ds/query" -> json(query(JSONObject(body)))
            path.startsWith("/api/dashboards/uid/") -> json(dashboard)
            path.startsWith("/apis/userstorage.grafana.app/") -> storageAnswer(request) ?: storage(request, body)
            else -> MockResponse().setResponseCode(404).setBody("""{"message":"Not found"}""")
        }
    }

    private fun storage(request: RecordedRequest, body: String): MockResponse {
        if (!storageExists && request.method != "POST") return MockResponse().setResponseCode(404).setBody("""{"message":"not found"}""")
        if (request.method != "GET") {
            storageExists = true
            JSONObject(body).getJSONObject("spec").getJSONObject("data").let { d -> d.keys().forEach { storage[it] = d.getString(it) } }
        }
        return json(JSONObject().put("spec", JSONObject().put("data", JSONObject(storage.toMap()))).toString())
    }

    private fun mcp(message: JSONObject): MockResponse {
        if (!message.has("id")) return MockResponse().setResponseCode(202)
        val params = message.optJSONObject("params") ?: JSONObject()
        val result = when (message.getString("method")) {
            "initialize" -> JSONObject().put("protocolVersion", "2025-06-18")
            "tools/list" -> if (tools == "hang") return MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE) else JSONObject().put("tools", JSONArray(tools))
            else -> {
                val name = params.getString("name")
                toolCalls += name
                toolResult(name, params.getJSONObject("arguments"))?.let { return it }
                JSONObject().put("content", JSONArray().put(JSONObject().put("type", "text").put("text", "Result of $name")))
            }
        }
        val reply = JSONObject().put("jsonrpc", "2.0").put("id", message.getLong("id")).put("result", result)
        return if (mcpAsEvents) {
            MockResponse().setHeader("Content-Type", "text/event-stream")
                .setBody("event: message\ndata: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/progress\"}\n\ndata: $reply\n\n")
        } else json(reply.toString())
    }

    companion object {
        const val CONFIG = """{"configured":true,"models":[
            {"id":"example/large","label":"Example Large","reasoning":true,"vision":true,"contextLength":200000,"defaultContext":128000,"promptPrice":3,"completionPrice":15},
            {"id":"example/small","label":"Example Small","reasoning":false,"vision":false,"contextLength":32000,"defaultContext":32000,"promptPrice":0.15,"completionPrice":0.6}],
            "defaultModel":"example/large","efforts":["none","low","medium","high"],"defaultEffort":"medium",
            "orgRules":[{"id":"o1","text":"Times are in UTC.","enabled":true}],"isAdmin":true}"""
        /** The two recommended models and many others. */
        val MODELS = """{"models":[
            {"id":"example/large","label":"Example Large","reasoning":true,"vision":true,"contextLength":200000,"defaultContext":128000,"promptPrice":3,"completionPrice":15,"recommended":true},
            {"id":"example/small","label":"Example Small","reasoning":false,"vision":false,"contextLength":32000,"defaultContext":32000,"promptPrice":0.15,"completionPrice":0.6,"recommended":true},
            {"id":"acme/open-mini:free","label":"Open Mini (free)","reasoning":false,"vision":false,"contextLength":131072,"defaultContext":128000,"promptPrice":0,"completionPrice":0,"recommended":false},
            {"id":"acme/writer","label":"Acme Writer","reasoning":true,"vision":true,"contextLength":1048576,"defaultContext":200000,"promptPrice":1.25,"completionPrice":10,"recommended":false},
            {"id":"acme/unpriced","label":"Acme Unpriced","reasoning":false,"vision":false,"contextLength":64000,"defaultContext":64000,"recommended":false},
            ${(1..150).joinToString(",") { """{"id":"vendor/model-$it","label":"Vendor Model $it","reasoning":false,"vision":${it % 3 == 0},"contextLength":128000,"defaultContext":128000,"promptPrice":0.2,"completionPrice":0.8,"recommended":false}""" }}]}"""
        const val SETTINGS = """{"namespace":"default","rendererAvailable":false,"apps":{},"datasources":{
            "Prometheus":{"uid":"prom","type":"prometheus","name":"Prometheus","isDefault":true,"meta":{}},
            "-- Grafana --":{"uid":"grafana","type":"datasource","name":"-- Grafana --","meta":{"builtIn":true}}}}"""
        const val DASHBOARD = """{"meta":{"folderTitle":"Servers"},"dashboard":{"uid":"abc","title":"Server health",
            "panels":[{"id":2,"title":"Memory","type":"timeseries"}]}}"""
        const val TOOLS = """[
            {"name":"list_datasources","description":"List data sources","inputSchema":{"type":"object","properties":{}},"annotations":{"readOnlyHint":true}},
            {"name":"search_dashboards","description":"Search","inputSchema":{"type":"object","properties":{"query":{"type":"string"}}},"annotations":{"readOnlyHint":true}},
            {"name":"query_prometheus","description":"Query","inputSchema":{"type":"object","properties":{"expr":{"type":"string"}},"required":["expr"]},"annotations":{"readOnlyHint":true}},
            {"name":"query_loki_logs","description":"Logs","inputSchema":{"type":"object"},"annotations":{"readOnlyHint":true}},
            {"name":"get_panel_image","description":"Render","inputSchema":{"type":"object"},"annotations":{"readOnlyHint":true}},
            {"name":"update_dashboard","description":"Write","inputSchema":{"type":"object"},"annotations":{"readOnlyHint":false}}]"""

        /** Three servers' memory over six hours, ending now. */
        fun TIME_SERIES(names: List<String> = listOf("api-1", "api-2", "worker-1"), base: Double = 2.1e9): String {
            val end = System.currentTimeMillis() / 60_000 * 60_000
            val times = (0..180).map { end - (180 - it) * 120_000L }
            val frames = names.mapIndexed { n, name ->
                val values = times.indices.map { i ->
                    if (n == 1 && i in 80..92) JSONObject.NULL
                    else base * (1 + n * 0.45) + base * 0.16 * sin(i / (11.0 + 4 * n)) + (if (n == 0 && i in 120..135) base * 0.9 else 0.0)
                }
                """{"schema":{"refId":"A","fields":[{"name":"Time","type":"time"},{"name":"Value","type":"number","labels":{"instance":"$name"}}]},
                    "data":{"values":[${JSONArray(times)},${JSONArray(values)}]}}"""
            }
            return """{"results":{"A":{"status":200,"frames":[${frames.joinToString(",")}]}}}"""
        }
    }
}
