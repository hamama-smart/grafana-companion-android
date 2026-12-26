package io.github.yogevm15.grafana.assistant.engine

import org.json.JSONException
import org.json.JSONObject

/** One streamed completion so far. */
data class AssistantTurn(
    val content: String = "",
    /** The model's reasoning, if it streams it. */
    val reasoning: String = "",
    /** It came as `reasoning_content`: such servers want it back with the conversation. */
    val returnReasoning: Boolean = false,
    val toolCalls: List<ToolCall> = emptyList(),
    val usage: Usage? = null,
    /** Why the model stopped ("stop", "tool_calls", "length"); null while streaming. */
    val finishReason: String? = null,
)

/**
 * Puts a streamed chat completion (OpenAI-style chunks) back together. Tool
 * calls arrive in fragments keyed by index: the first carries the id and name,
 * later ones append to the JSON arguments.
 */
class TurnBuilder {
    private class Call(var id: String = "", var name: String = "", val arguments: StringBuilder = StringBuilder())

    private val content = StringBuilder()
    private val reasoning = StringBuilder()
    private var returnReasoning = false
    private val calls = sortedMapOf<Int, Call>()
    private var usage: Usage? = null
    var finishReason: String? = null
        private set
    val hasOutput: Boolean get() = content.isNotEmpty() || reasoning.isNotEmpty() || calls.isNotEmpty()

    fun apply(chunk: JSONObject) {
        chunk.obj("usage")?.let { u ->
            usage = Usage(
                promptTokens = u.long("prompt_tokens") ?: 0,
                completionTokens = u.long("completion_tokens") ?: 0,
                reasoningTokens = u.obj("completion_tokens_details")?.long("reasoning_tokens") ?: 0,
                cost = u.double("cost"),
            )
        }
        val choice = chunk.arr("choices")?.optJSONObject(0) ?: return
        choice.str("finish_reason")?.takeIf { it.isNotEmpty() }?.let { finishReason = it }
        val delta = choice.obj("delta") ?: return
        delta.str("content")?.let(content::append)
        // OpenRouter calls it reasoning; DeepSeek, vLLM and others reasoning_content.
        val thought = delta.str("reasoning")
        if (thought != null) reasoning.append(thought)
        else delta.str("reasoning_content")?.let {
            reasoning.append(it)
            returnReasoning = true
        }
        for (d in delta.arr("tool_calls")?.objects().orEmpty()) {
            val call = calls.getOrPut(d.int("index") ?: indexFor(d.str("id"))) { Call() }
            d.str("id")?.let { call.id = it }
            val f = d.obj("function") ?: continue
            if (call.name.isEmpty()) call.name = f.str("name").orEmpty()
            f.str("arguments")?.let(call.arguments::append)
        }
    }

    /** Where a fragment without an index belongs: its call's id, else the call being streamed. */
    private fun indexFor(id: String?): Int {
        val last = if (calls.isEmpty()) -1 else calls.lastKey()
        if (id.isNullOrEmpty()) return maxOf(0, last)
        return calls.entries.firstOrNull { it.value.id == id }?.key ?: (last + 1)
    }

    fun build(): AssistantTurn = AssistantTurn(
        content.toString(),
        reasoning.toString(),
        returnReasoning,
        calls.map { (i, c) -> ToolCall(c.id.ifEmpty { "call_$i" }, c.name, c.arguments.toString()) },
        usage,
        finishReason,
    )
}

/** Splits server-sent events into their data; feed it line by line, null at the end. */
class SseParser {
    private val data = StringBuilder()
    private var any = false

    /** Returns an event's data when [line] completes one. The last event may lack its blank line. */
    fun line(line: String?): String? {
        if (line.isNullOrEmpty()) {
            if (!any) return null
            return data.toString().also { data.setLength(0); any = false }.takeIf { it.isNotEmpty() }
        }
        if (line.startsWith("data:")) {
            if (any) data.append('\n')
            data.append(line.substring(5).trimStart())
            any = true
        }
        return null
    }
}

fun parseObject(raw: String): JSONObject? = try {
    JSONObject(raw)
} catch (_: JSONException) {
    null
}

/** Whether a call's arguments can be run: empty, or a complete JSON object (a cut-off call isn't). */
fun argumentsComplete(raw: String): Boolean = raw.isBlank() || (raw.trimEnd().endsWith('}') && parseObject(raw) != null)

fun parseArguments(raw: String): JSONObject = if (raw.isBlank()) JSONObject() else parseObject(raw) ?: JSONObject()
