package io.github.yogevm15.grafana.assistant.data

import io.github.yogevm15.grafana.assistant.AssistantPageContext
import io.github.yogevm15.grafana.assistant.engine.ChartSpec
import io.github.yogevm15.grafana.assistant.engine.ChartType
import io.github.yogevm15.grafana.assistant.engine.ChatMessage
import io.github.yogevm15.grafana.assistant.engine.Compaction
import io.github.yogevm15.grafana.assistant.engine.Step
import io.github.yogevm15.grafana.assistant.engine.StepLink
import io.github.yogevm15.grafana.assistant.engine.ToolStatus
import io.github.yogevm15.grafana.assistant.engine.Usage
import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.chatMessageFrom
import io.github.yogevm15.grafana.assistant.engine.double
import io.github.yogevm15.grafana.assistant.engine.int
import io.github.yogevm15.grafana.assistant.engine.long
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.assistant.engine.str
import io.github.yogevm15.grafana.assistant.engine.toJson
import io.github.yogevm15.grafana.assistant.engine.toJsonArray
import org.json.JSONObject
import java.util.UUID

/** Why an answer ended early. The wording for the user is up to the UI. */
enum class FailureKind {
    Stopped, Offline, Lost, SessionEnded, Empty, RateLimited, Provider,

    /** The user's monthly limit is reached. */
    UsageLimit,

    /** The model has no known price, which a user with a limit needs. */
    UnknownCost,

    /** The user has a limit and too many other answers running. */
    OwnAnswers,
}

data class Failure(val kind: FailureKind, val message: String = "")

/** One message of the user with its answer. */
data class Exchange(
    val user: String,
    val steps: List<Step> = emptyList(),
    val failure: Failure? = null,
    val context: AssistantPageContext? = null,
    val panelTitle: String? = null,
    /** Number of model messages before this exchange (used to ask it again). */
    val messagesBefore: Int = 0,
    val model: String? = null,
    val usage: Usage? = null,
    /** Stopped at the tool call limit; the user can continue. */
    val limitReached: Boolean = false,
    /** Stopped at the model's output limit; the user can continue. */
    val cutOff: Boolean = false,
    /** Still being answered; when nothing is running it means the answer was interrupted. */
    val pending: Boolean = false,
    /** Every answer to this message after asking again or editing, this one included. */
    val versions: List<Version> = emptyList(),
    val version: Int = 0,
) {
    val answer: String get() = steps.filterIsInstance<Step.Text>().joinToString("\n\n") { it.text }.trim()
}

/** One attempt at an exchange: what was shown and what the model said. */
data class Version(val exchange: Exchange, val messages: List<ChatMessage>)

const val MAX_VERSIONS = 4

fun Exchange.bare(): Exchange = copy(versions = emptyList(), version = 0)

data class Conversation(
    val id: String,
    val title: String = "",
    val updatedAt: Long = 0,
    /** What the model gets, without the system prompt. */
    val messages: List<ChatMessage> = emptyList(),
    val exchanges: List<Exchange> = emptyList(),
    val compaction: Compaction? = null,
) {
    companion object {
        fun new(): Conversation = Conversation(UUID.randomUUID().toString())
    }
}

data class ConversationSummary(val id: String, val title: String, val updatedAt: Long)

fun titleFrom(text: String): String {
    val line = text.replace(Regex("\\s+"), " ").trim()
    return if (line.length > 60) line.take(57) + "…" else line
}

/** Tool results kept in saved conversations; the full ones only live while the app runs. */
private const val MAX_SAVED_RESULT = 4000
private const val SHORTENED = "\n…[shortened to save space]"

private fun String.short() = if (length > MAX_SAVED_RESULT) take(MAX_SAVED_RESULT) + SHORTENED else this

// --- JSON --------------------------------------------------------------------

fun Conversation.toJson(): JSONObject {
    // The model's copies of tool results are shortened in all but the latest exchanges.
    val recent = exchanges.getOrNull(exchanges.size - 2)?.messagesBefore ?: 0
    return JSONObject()
        .put("id", id)
        .put("title", title)
        .put("updatedAt", updatedAt)
        .put(
            "messages",
            messages.filterNot { it is ChatMessage.User && it.parts != null }.withIndex().toJsonArray { (i, m) ->
                (if (m is ChatMessage.Tool && i < recent) m.copy(content = m.content.short()) else m).toJson()
            },
        )
        // Only the last exchange can be switched to another version.
        .put("exchanges", exchanges.withIndex().toJsonArray { (i, e) -> (if (i == exchanges.lastIndex) e else e.bare()).toJson() })
        .putOpt(
            "compaction",
            compaction?.let {
                JSONObject().put("summary", it.summary).put("upTo", it.upTo).put("at", it.at).put("tokensBefore", it.tokensBefore)
            },
        )
}

fun conversationFrom(o: JSONObject): Conversation? = o.str("id")?.let { Conversation(
    id = it,
    title = o.str("title").orEmpty(),
    updatedAt = o.long("updatedAt") ?: 0,
    messages = o.arr("messages")?.objects().orEmpty().mapNotNull(::chatMessageFrom),
    exchanges = o.arr("exchanges")?.objects().orEmpty().map(::exchangeFrom),
    compaction = o.obj("compaction")?.let {
        Compaction(it.str("summary").orEmpty(), it.int("upTo") ?: 0, it.long("at") ?: 0, it.int("tokensBefore") ?: 0)
    },
).withInterruptedVersion() }

/** An answer that was interrupted while asking again never became one of the versions; the earlier ones stay in reach. */
private fun Conversation.withInterruptedVersion(): Conversation {
    val last = exchanges.lastOrNull() ?: return this
    if (last.versions.isEmpty() || last.version < last.versions.size) return this
    val all = (last.versions + Version(last.bare(), messages.drop(last.messagesBefore))).takeLast(MAX_VERSIONS)
    return copy(exchanges = exchanges.dropLast(1) + last.copy(versions = all, version = all.lastIndex))
}

private fun Exchange.toJson(): JSONObject = JSONObject()
    .put("user", user)
    .put("steps", steps.toJsonArray(Step::toJson))
    .putOpt("failure", failure?.let { JSONObject().put("kind", it.kind.name).put("message", it.message) })
    .putOpt(
        "context",
        context?.let {
            JSONObject().put("uid", it.dashboardUid).put("title", it.dashboardTitle).put("path", it.path)
                .putOpt("panelId", it.panelId).putOpt("panelTitle", panelTitle)
        },
    )
    .put("messagesBefore", messagesBefore)
    .putOpt("model", model)
    .putOpt("usage", usage?.toJson())
    .also {
        if (limitReached) it.put("limitReached", true)
        if (cutOff) it.put("cutOff", true)
        if (pending) it.put("pending", true)
        if (versions.isNotEmpty()) {
            it.put("version", version)
            it.put(
                "versions",
                versions.toJsonArray { v ->
                    JSONObject().put("exchange", v.exchange.bare().toJson()).put("messages", v.messages.toJsonArray { m -> m.toJson() })
                },
            )
        }
    }

private fun exchangeFrom(o: JSONObject): Exchange {
    val ctx = o.obj("context")
    return Exchange(
        user = o.str("user").orEmpty(),
        steps = o.arr("steps")?.objects().orEmpty().mapNotNull(::stepFrom),
        failure = o.obj("failure")?.let { f ->
            Failure(FailureKind.entries.firstOrNull { it.name == f.str("kind") } ?: FailureKind.Provider, f.str("message").orEmpty())
        },
        context = ctx?.let {
            AssistantPageContext(it.str("uid").orEmpty(), it.str("title").orEmpty(), it.str("path").orEmpty(), it.str("panelId"))
        },
        panelTitle = ctx?.str("panelTitle"),
        messagesBefore = o.int("messagesBefore") ?: 0,
        model = o.str("model"),
        usage = o.obj("usage")?.let(::usageFrom),
        limitReached = o.optBoolean("limitReached"),
        cutOff = o.optBoolean("cutOff"),
        pending = o.optBoolean("pending"),
        versions = o.arr("versions")?.objects().orEmpty().mapNotNull { v ->
            Version(exchangeFrom(v.obj("exchange") ?: return@mapNotNull null), v.arr("messages")?.objects().orEmpty().mapNotNull(::chatMessageFrom))
        },
        version = o.int("version") ?: 0,
    )
}

private fun Step.toJson(): JSONObject = when (this) {
    is Step.Text -> JSONObject().put("kind", "text").put("text", text)
    is Step.Thinking -> JSONObject().put("kind", "thinking").put("text", text).put("ms", durationMs)
    is Step.Tool -> JSONObject().put("kind", "tool").put("id", id).put("name", name).put("args", args)
        .put("status", status.name)
        .putOpt("result", result?.short())
        .putOpt("chart", chart?.toJson())
        .putOpt("link", link?.let { JSONObject().put("kind", it.kind.name).put("title", it.title).put("path", it.path) })
}

private fun stepFrom(o: JSONObject): Step? = when (o.str("kind")) {
    "text" -> Step.Text(o.str("text").orEmpty())
    "thinking" -> Step.Thinking(o.str("text").orEmpty(), o.long("ms") ?: 0)
    "tool" -> Step.Tool(
        o.str("id").orEmpty(), o.str("name").orEmpty(), o.str("args").orEmpty(),
        ToolStatus.entries.firstOrNull { it.name == o.str("status") } ?: ToolStatus.Done,
        o.str("result"),
        chart = o.obj("chart")?.let(::chartFrom),
        link = o.obj("link")?.let { l ->
            StepLink.Kind.entries.firstOrNull { it.name == l.str("kind") }?.let { StepLink(it, l.str("title").orEmpty(), l.str("path").orEmpty()) }
        },
    )
    else -> null
}

private fun ChartSpec.toJson(): JSONObject = JSONObject().put("title", title).put("type", type.id)
    .put("datasourceUid", datasourceUid).put("datasourceType", datasourceType).put("queries", queries)
    .put("from", from).put("to", to).putOpt("unit", unit).putOpt("decimals", decimals).put("stacked", stacked)

private fun chartFrom(o: JSONObject) = ChartSpec(
    o.str("title").orEmpty(), ChartType.of(o.str("type")), o.str("datasourceUid").orEmpty(), o.str("datasourceType").orEmpty(),
    o.str("queries") ?: "[]", o.long("from") ?: 0, o.long("to") ?: 0, o.str("unit"), o.int("decimals"), o.optBoolean("stacked"),
)

private fun Usage.toJson(): JSONObject = JSONObject()
    .put("prompt", promptTokens).put("completion", completionTokens).put("reasoning", reasoningTokens)
    .putOpt("cost", cost).putOpt("generationMs", generationMs).putOpt("firstTokenMs", firstTokenMs)
    .putOpt("context", contextTokens).putOpt("size", contextSize).put("dropped", dropped).put("shortened", shortened)

private fun usageFrom(o: JSONObject) = Usage(
    o.long("prompt") ?: 0, o.long("completion") ?: 0, o.long("reasoning") ?: 0, o.double("cost"), o.long("generationMs"),
    o.long("firstTokenMs"), o.long("context"), o.int("size"), o.int("dropped") ?: 0, o.int("shortened") ?: 0,
)
