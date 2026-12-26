package io.github.yogevm15.grafana.assistant.engine

import org.json.JSONArray
import org.json.JSONObject

// What a conversation is made of: the messages the model gets, and the steps
// the user sees. Both are plain immutable data.

data class ToolCall(val id: String, val name: String, val arguments: String)

sealed interface ContentPart {
    data class Text(val text: String) : ContentPart
    data class Image(val url: String) : ContentPart
}

sealed interface ChatMessage {
    data class System(val content: String) : ChatMessage

    /** [parts] carries images for one run only; such messages are never stored. */
    data class User(val content: String, val parts: List<ContentPart>? = null) : ChatMessage
    data class Assistant(
        val content: String,
        val toolCalls: List<ToolCall> = emptyList(),
        /** The model's reasoning, for servers that send `reasoning_content` and want it back; null for others. */
        val reasoning: String? = null,
    ) : ChatMessage
    data class Tool(val toolCallId: String, val content: String) : ChatMessage
}

data class Usage(
    val promptTokens: Long = 0,
    val completionTokens: Long = 0,
    val reasoningTokens: Long = 0,
    /** In USD, when the provider reports it. */
    val cost: Double? = null,
    /** First streamed token to the end, summed over the requests of an answer. */
    val generationMs: Long? = null,
    val firstTokenMs: Long? = null,
    /** Prompt tokens of the last request: how full the context was. */
    val contextTokens: Long? = null,
    val contextSize: Int? = null,
    val dropped: Int = 0,
    val shortened: Int = 0,
) {
    val isEmpty: Boolean get() = promptTokens == 0L && completionTokens == 0L

    operator fun plus(b: Usage?): Usage = if (b == null) this else Usage(
        promptTokens = promptTokens + b.promptTokens,
        completionTokens = completionTokens + b.completionTokens,
        reasoningTokens = reasoningTokens + b.reasoningTokens,
        cost = if (cost == null && b.cost == null) null else (cost ?: 0.0) + (b.cost ?: 0.0),
        generationMs = if (generationMs == null && b.generationMs == null) null else (generationMs ?: 0) + (b.generationMs ?: 0),
        firstTokenMs = firstTokenMs ?: b.firstTokenMs,
        contextTokens = b.contextTokens ?: contextTokens,
        contextSize = b.contextSize ?: contextSize,
        dropped = maxOf(dropped, b.dropped),
        shortened = maxOf(shortened, b.shortened),
    )
}

enum class ToolStatus { Running, Done, Error }

/** Something a tool offers the user to open, shown as a card in the answer. */
data class StepLink(val kind: Kind, val title: String, val path: String = "") {
    enum class Kind { Dashboard, Explore, WebAssistant }
}

sealed interface Step {
    data class Thinking(val text: String, val durationMs: Long = 0) : Step
    data class Text(val text: String) : Step
    data class Tool(
        val id: String,
        val name: String,
        val args: String,
        val status: ToolStatus,
        val result: String? = null,
        /** A data URL; shown while the app runs, never stored. */
        val image: String? = null,
        val chart: ChartSpec? = null,
        val link: StepLink? = null,
    ) : Step
}

data class ToolResult(
    val text: String,
    val isError: Boolean = false,
    /** An image for the model to look at (data URL). */
    val image: String? = null,
    /** Replaces [text] in the saved conversation when an image was sent. */
    val historyText: String? = null,
    val chart: ChartSpec? = null,
    val link: StepLink? = null,
)

enum class ChartType(val id: String) {
    TimeSeries("timeseries"), BarChart("barchart"), BarGauge("bargauge"), Gauge("gauge"),
    Stat("stat"), PieChart("piechart"), Table("table");

    companion object {
        fun of(id: String?): ChartType = entries.firstOrNull { it.id == id } ?: TimeSeries
    }
}

data class ChartSpec(
    val title: String,
    val type: ChartType,
    val datasourceUid: String,
    val datasourceType: String,
    /** The queries as JSON text (a JSON array of objects, each with a refId). */
    val queries: String,
    /** Fixed when the chart is made (ms), so an old conversation still shows what was discussed. */
    val from: Long,
    val to: Long,
    val unit: String? = null,
    val decimals: Int? = null,
    val stacked: Boolean = false,
)

// org.json helpers that treat JSON null and wrong types as absent.

internal fun JSONObject.str(key: String): String? = opt(key) as? String
internal fun JSONObject.obj(key: String): JSONObject? = opt(key) as? JSONObject
internal fun JSONObject.arr(key: String): JSONArray? = opt(key) as? JSONArray
internal fun JSONObject.long(key: String): Long? = (opt(key) as? Number)?.toLong()
internal fun JSONObject.int(key: String): Int? = (opt(key) as? Number)?.toInt()
internal fun JSONObject.double(key: String): Double? = (opt(key) as? Number)?.toDouble()
internal fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { opt(it) as? JSONObject }
internal fun JSONArray.strings(): List<String> = (0 until length()).mapNotNull { opt(it) as? String }
internal fun <T> Iterable<T>.toJsonArray(map: (T) -> Any): JSONArray = JSONArray().also { a -> forEach { a.put(map(it)) } }

fun ToolCall.toJson(): JSONObject = JSONObject()
    .put("id", id)
    .put("type", "function")
    .put("function", JSONObject().put("name", name).put("arguments", arguments))

/** The message as the provider wants it. */
fun ChatMessage.toJson(): JSONObject = when (this) {
    is ChatMessage.System -> JSONObject().put("role", "system").put("content", content)
    is ChatMessage.User -> JSONObject().put("role", "user").put(
        "content",
        parts?.toJsonArray {
            when (it) {
                is ContentPart.Text -> JSONObject().put("type", "text").put("text", it.text)
                is ContentPart.Image -> JSONObject().put("type", "image_url")
                    .put("image_url", JSONObject().put("url", it.url))
            }
        } ?: content,
    )
    is ChatMessage.Assistant -> JSONObject().put("role", "assistant").put("content", content).also {
        if (toolCalls.isNotEmpty()) it.put("tool_calls", toolCalls.toJsonArray(ToolCall::toJson))
        if (reasoning != null) it.put("reasoning_content", reasoning)
    }
    is ChatMessage.Tool -> JSONObject().put("role", "tool").put("tool_call_id", toolCallId).put("content", content)
}

fun chatMessageFrom(o: JSONObject): ChatMessage? = when (o.str("role")) {
    "system" -> ChatMessage.System(o.str("content").orEmpty())
    "user" -> o.str("content")?.let { ChatMessage.User(it) }
    "assistant" -> ChatMessage.Assistant(
        o.str("content").orEmpty(),
        o.arr("tool_calls")?.objects().orEmpty().map {
            val f = it.obj("function")
            ToolCall(it.str("id").orEmpty(), f?.str("name").orEmpty(), f?.str("arguments").orEmpty())
        },
        o.str("reasoning_content"),
    )
    "tool" -> ChatMessage.Tool(o.str("tool_call_id").orEmpty(), o.str("content").orEmpty())
    else -> null
}
