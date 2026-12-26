package io.github.yogevm15.grafana.assistant.engine

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import org.json.JSONObject

// The tool loop: ask the model, run the tools it calls, feed the results back,
// until it answers in text or the round limit is reached.

class AgentDeps(
    /** Streams one completion, reporting the turn so far. */
    val complete: suspend (messages: List<ChatMessage>, noTools: Boolean, onUpdate: (AssistantTurn) -> Unit) -> AssistantTurn,
    val callTool: suspend (name: String, args: JSONObject) -> ToolResult,
    /** Calls that only read may run at the same time; anything the user sees runs in order. */
    val canRunTogether: (String) -> Boolean = { false },
)

/** The model returned neither text nor tool calls. */
class EmptyAnswerException : Exception("The model returned an empty answer.")

/**
 * How an answer ended. [added] is always what the conversation keeps, also
 * after a failure or a stop, so the next message can build on the work done.
 */
data class AgentOutcome(
    val added: List<ChatMessage>,
    val usage: Usage,
    /** Stopped at the round limit; the user can continue. */
    val limitReached: Boolean = false,
    /** Stopped at the model's output limit; the user can continue. */
    val cutOff: Boolean = false,
    val stopped: Boolean = false,
    val failure: Throwable? = null,
)

const val STOPPED_NOTE = "[The user stopped this answer here.]"
const val INTERRUPTED_NOTE = "[This answer was interrupted here, before it was finished.]"
const val MAX_TOOL_ROUNDS = 50
const val MAX_TOOL_RESULT_CHARS = 20000
private const val MAX_PARALLEL = 5

/** After this many identical calls in one answer, the model is told to stop repeating. */
const val REPEAT_LIMIT = 3

fun truncate(text: String, max: Int = MAX_TOOL_RESULT_CHARS): String =
    if (text.length <= max) text else "${text.take(max)}\n…[truncated ${text.length - max} characters]"

/** Closes an unfinished answer so the conversation stays valid: every tool call gets a result. */
fun closeAnswer(added: List<ChatMessage>, partial: String, note: String, notRun: String): List<ChatMessage> {
    val out = mutableListOf<ChatMessage>()
    val open = mutableListOf<ToolCall>()
    fun settle() {
        open.forEach { out += ChatMessage.Tool(it.id, notRun) }
        open.clear()
    }
    for (m in added) {
        if (m !is ChatMessage.Tool) settle()
        out += m
        if (m is ChatMessage.Assistant) open += m.toolCalls
        // By position: ids may repeat from one round to the next.
        if (m is ChatMessage.Tool) open.indexOfFirst { it.id == m.toolCallId }.let { if (it >= 0) open.removeAt(it) }
    }
    settle()
    out += ChatMessage.Assistant(if (partial.isEmpty()) note else "$partial\n\n$note")
    return out
}

/**
 * Servers that send `reasoning_content` want it on every assistant message, so
 * the ones without it (notes of this app, or answers of another model) get an
 * empty one. Nothing changes for other servers.
 */
fun withReasoning(messages: List<ChatMessage>): List<ChatMessage> =
    if (messages.none { it is ChatMessage.Assistant && it.reasoning != null }) messages
    else messages.map { if (it is ChatMessage.Assistant && it.reasoning == null) it.copy(reasoning = "") else it }

/**
 * Answers the conversation in [messages], which ends with the user's message.
 * [onSteps] gets what the user sees as it changes; [onRound] the messages so
 * far after each finished round, to save them. Never throws: failures and
 * stops (cancelling the coroutine) are part of the outcome.
 */
suspend fun runAgent(
    messages: List<ChatMessage>,
    deps: AgentDeps,
    onSteps: (List<Step>) -> Unit,
    onRound: (List<ChatMessage>) -> Unit = {},
    now: () -> Long = System::currentTimeMillis,
): AgentOutcome = AgentRun(messages, deps, onSteps, onRound, now).run()

private class AgentRun(
    private val messages: List<ChatMessage>,
    private val deps: AgentDeps,
    private val onSteps: (List<Step>) -> Unit,
    private val onRound: (List<ChatMessage>) -> Unit,
    private val now: () -> Long,
) {
    /** What the conversation keeps. */
    private val added = mutableListOf<ChatMessage>()

    /** What the model gets in this run: the same plus images, which are too large to keep. */
    private val wire = mutableListOf<ChatMessage>()
    private val steps = mutableListOf<Step>()
    private val seenCalls = HashMap<String, Int>()
    private val ids = messages.filterIsInstance<ChatMessage.Assistant>().flatMapTo(HashSet()) { m -> m.toolCalls.map { it.id } }
    private var usage = Usage()
    private var partial = ""

    /** Some servers number the calls anew in every answer, or not at all. */
    private fun unique(call: ToolCall): ToolCall {
        var id = call.id
        var n = 1
        while (!ids.add(id)) id = "${call.id}_${n++}"
        return call.copy(id = id)
    }

    private fun emit() = onSteps(steps.toList())

    suspend fun run(): AgentOutcome = try {
        loop()
    } catch (e: Throwable) {
        if (!currentCoroutineContext().isActive) {
            AgentOutcome(closeAnswer(added, partial, STOPPED_NOTE, "Not run: the user stopped the answer."), usage, stopped = true)
        } else {
            val note = "[This answer failed here: ${e.message ?: "unknown error"}]"
            AgentOutcome(closeAnswer(added, partial, note, "Not run: the answer failed."), usage, failure = e)
        }
    }

    private suspend fun loop(): AgentOutcome {
        var round = 0
        while (true) {
            // At the limit, one last turn without tools: the model says where it got to.
            val final = round++ >= MAX_TOOL_ROUNDS
            if (final) wire += ChatMessage.User(LIMIT_NOTE)
            val turn = completeRound(final)
            val calls = if (final) emptyList() else turn.toolCalls.filter { it.name.isNotEmpty() }.map(::unique)
            // A call that was cut off is stored without its broken arguments: providers reject invalid JSON in the history.
            val stored = calls.map { if (it.arguments.isNotBlank() && argumentsComplete(it.arguments)) it else it.copy(arguments = "{}") }
            if (calls.isEmpty()) {
                if (turn.content.isBlank() && turn.finishReason != "length") throw EmptyAnswerException()
                added += ChatMessage.Assistant(turn.content, reasoning = turn.reasoning.takeIf { turn.returnReasoning })
                return AgentOutcome(added, usage, limitReached = final, cutOff = turn.finishReason == "length")
            }
            ChatMessage.Assistant(turn.content, stored, turn.reasoning.takeIf { turn.returnReasoning }).let { added += it; wire += it }
            runCalls(calls)
            onRound(added.toList())
        }
    }

    private suspend fun completeRound(final: Boolean): AssistantTurn {
        val start = now()
        val base = steps.size
        var thinkingEnd: Long? = null
        fun show(turn: AssistantTurn) {
            while (steps.size > base) steps.removeAt(steps.lastIndex)
            if (turn.reasoning.isNotEmpty()) {
                if ((turn.content.isNotEmpty() || turn.toolCalls.isNotEmpty()) && thinkingEnd == null) thinkingEnd = now()
                steps += Step.Thinking(turn.reasoning, (thinkingEnd ?: now()) - start)
            }
            if (turn.content.isNotEmpty()) steps += Step.Text(turn.content)
            partial = turn.content
            emit()
        }
        val turn = deps.complete(withReasoning(messages + wire), final, ::show)
        show(turn)
        partial = ""
        usage += turn.usage
        return turn
    }

    private suspend fun runCalls(calls: List<ToolCall>) {
        val images = mutableListOf<ContentPart>()
        var i = 0
        while (i < calls.size) {
            // Neighbouring calls that only read run together.
            var end = i + 1
            if (deps.canRunTogether(calls[i].name)) {
                while (end < calls.size && end - i < MAX_PARALLEL && deps.canRunTogether(calls[end].name)) end++
            }
            val batch = calls.subList(i, end)
            val first = steps.size
            batch.forEach { steps += Step.Tool(it.id, it.name, it.arguments, ToolStatus.Running) }
            emit()
            val results = arrayOfNulls<ToolResult>(batch.size)
            try {
                coroutineScope { batch.mapIndexed { n, call -> async { results[n] = runCall(call, first + n) } }.awaitAll() }
            } finally {
                // What finished counts, also when the others were stopped.
                batch.forEachIndexed { n, call -> results[n]?.let { record(call, it, images) } }
            }
            i = end
        }
        // Tool messages can't carry images, so they follow as a user message (this run only).
        if (images.isNotEmpty()) wire += ChatMessage.User("", images)
    }

    private suspend fun runCall(call: ToolCall, step: Int): ToolResult {
        val result = if (!argumentsComplete(call.arguments)) {
            ToolResult(
                "Not run: the arguments were not complete JSON (the call was probably cut off). " +
                    "Send the whole call again, shorter if it was long.",
                isError = true,
            )
        } else {
            try {
                deps.callTool(call.name, parseArguments(call.arguments))
            } catch (e: Throwable) {
                if (!currentCoroutineContext().isActive || e is Error || e.endsAnswer()) throw e
                ToolResult("Tool call failed: ${e.message ?: e.javaClass.simpleName}", isError = true)
            }
        }
        steps[step] = (steps[step] as Step.Tool).copy(
            status = if (result.isError) ToolStatus.Error else ToolStatus.Done,
            result = result.text,
            image = result.image,
            chart = result.chart,
            link = result.link,
        )
        emit()
        return result
    }

    private fun record(call: ToolCall, result: ToolResult, images: MutableList<ContentPart>) {
        val repeats = seenCalls.merge("${call.name} ${call.arguments}", 1, Int::plus)!!
        val note = if (repeats < REPEAT_LIMIT) "" else
            "\n\nNote: you made this exact call $repeats times in this answer. Don't repeat it: change your approach, or answer with what you have."
        val content = truncate(if (result.isError) "ERROR: ${result.text}" else result.text) + note
        added += ChatMessage.Tool(call.id, if (result.image != null && result.historyText != null) result.historyText else content)
        wire += ChatMessage.Tool(call.id, content)
        if (result.image != null && !result.isError) {
            images += ContentPart.Text("Image from ${call.name} (call ${call.id}):")
            images += ContentPart.Image(result.image)
        }
    }
}

/** Marks failures no tool result can fix, such as an ended session: the whole answer ends. */
interface EndsAnswer

private fun Throwable.endsAnswer(): Boolean =
    this is EndsAnswer || this is io.github.yogevm15.grafana.data.UnauthorizedException
