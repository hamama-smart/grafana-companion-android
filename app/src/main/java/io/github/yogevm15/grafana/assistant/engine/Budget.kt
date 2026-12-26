package io.github.yogevm15.grafana.assistant.engine

import org.json.JSONArray
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToInt

// What fills the model's context, and how a conversation is made to fit it.

/** Separates what the user typed from the context sent with it. */
const val CONTEXT_MARKER = "\n\n[Context]\n"

const val SUMMARY_INTRO = "[Summary of the earlier part of this conversation, written to save context]"
const val LIMIT_NOTE =
    "(The tool call limit for this answer is reached; tools are not available now. Tell the user briefly what you did, " +
        "what is done and what is left. They can reply \"continue\" for you to go on.)"
private const val DROPPED_NOTE = "(Earlier parts of this conversation were left out to fit the context window.)"
private const val TRIM_NOTE = "\n…[shortened to fit the context window]"
private const val SHORT_KEEP = 400
private const val IMAGE_TOKENS = 1000

private val SYNTHETIC = listOf("[Summary of the earlier part", "(The tool call limit for this answer", "(Earlier parts of this")

/** A message the user wrote, not a note added for the model. */
fun ChatMessage.isUserText(): Boolean =
    this is ChatMessage.User && parts == null && SYNTHETIC.none { content.startsWith(it) }

data class FitResult(val messages: List<ChatMessage>, val shortened: Int, val dropped: Int)

/**
 * Estimates tokens as about four characters each, scaled by what the provider
 * reported for earlier requests.
 */
class TokenEstimator {
    @Volatile
    var ratio: Double = 1.0
        private set

    fun calibrate(estimated: Int, actual: Long) {
        if (estimated > 500 && actual > 0) {
            val target = ratio * (actual.toDouble() / estimated)
            ratio = (ratio * 0.5 + target * 0.5).coerceIn(0.5, 3.0)
        }
    }

    fun ofLength(chars: Int): Int = (ceil(chars / 4.0) * ratio).roundToInt()
    fun of(text: String): Int = ofLength(text.length)

    fun parts(m: ChatMessage): MessageTokens = when (m) {
        is ChatMessage.Tool -> MessageTokens(toolResult = of(m.content))
        is ChatMessage.System -> MessageTokens(text = of(m.content))
        is ChatMessage.Assistant -> MessageTokens(
            // A call costs its name, arguments and about 60 characters of JSON around them.
            text = of(m.content) + of(m.reasoning.orEmpty()) + m.toolCalls.sumOf { ofLength(it.name.length + it.arguments.length + 60) },
        )
        is ChatMessage.User -> m.parts?.fold(MessageTokens()) { sum, p ->
            when (p) {
                is ContentPart.Text -> sum.copy(text = sum.text + of(p.text))
                is ContentPart.Image -> sum.copy(images = sum.images + IMAGE_TOKENS)
            }
        } ?: m.content.indexOf(CONTEXT_MARKER).let { i ->
            if (i < 0) MessageTokens(text = of(m.content))
            else MessageTokens(text = ofLength(i), context = ofLength(m.content.length - i))
        }
    }

    fun of(m: ChatMessage): Int = parts(m).total + 4
    fun of(messages: List<ChatMessage>): Int = messages.sumOf(::of)

    /**
     * Fits a conversation into [budget] tokens. The user's latest question and
     * the summary of older messages always stay. In order: old tool results and
     * page context are shortened, the oldest exchanges are left out, the current
     * answer's tool results are shortened, then its oldest rounds are left out.
     */
    fun fit(messages: List<ChatMessage>, budget: Int): FitResult {
        var total = of(messages)
        if (total <= budget) return FitResult(messages, 0, 0)
        val out = messages.toMutableList()
        var shortened = 0
        var dropped = 0
        val head = if ((out.firstOrNull() as? ChatMessage.User)?.content?.startsWith(SUMMARY_INTRO) == true) 1 else 0
        fun question() = out.indexOfLast { it.isUserText() }.coerceAtLeast(0)
        fun replace(i: Int, m: ChatMessage) {
            total += of(m) - of(out[i])
            out[i] = m
            shortened++
        }
        fun shortenResult(i: Int) {
            val m = out[i]
            if (m is ChatMessage.Tool && m.content.length > SHORT_KEEP + TRIM_NOTE.length + 100) {
                replace(i, m.copy(content = m.content.take(SHORT_KEEP) + TRIM_NOTE))
            }
        }
        for (i in 0 until question()) {
            if (total <= budget) break
            shortenResult(i)
            val m = out[i]
            if (m is ChatMessage.User && m.isUserText()) {
                val at = m.content.indexOf(CONTEXT_MARKER)
                if (at >= 0 && m.content.length - at > SHORT_KEEP + CONTEXT_MARKER.length + 100) {
                    replace(i, ChatMessage.User(m.content.take(at + CONTEXT_MARKER.length + SHORT_KEEP) + TRIM_NOTE))
                }
            }
        }
        fun remove(from: Int, to: Int) {
            total -= of(out.subList(from, to))
            dropped += to - from
            out.subList(from, to).clear()
        }
        var noted = false
        while (total > budget && question() > head) {
            val tail = question()
            val next = (head + 1 until tail).firstOrNull { out[it].isUserText() } ?: tail
            remove(head, next)
            noted = true
        }
        if (noted) {
            out.add(head, ChatMessage.User(DROPPED_NOTE))
            total += of(out[head])
        }
        val lastResult = out.indexOfLast { it is ChatMessage.Tool }
        for (i in question() until out.size) {
            if (total <= budget) break
            if (i != lastResult) shortenResult(i)
        }
        // This answer alone is too long: leave out its oldest rounds, calls and results together.
        while (total > budget) {
            val start = question() + 1
            val end = (start + 1 until out.size).firstOrNull { out[it] is ChatMessage.Assistant } ?: break
            remove(start, end)
        }
        return FitResult(out, shortened, dropped)
    }
}

data class MessageTokens(val text: Int = 0, val context: Int = 0, val toolResult: Int = 0, val images: Int = 0) {
    val total: Int get() = text + context + toolResult + images
}

enum class ContextKey { Instructions, OrgRules, UserRules, Tools, PageContext, Conversation, ToolResults }

data class ContextPart(val key: ContextKey, val tokens: Int)

/** What the context of the next request holds (for the context meter). */
data class ContextInfo(
    val parts: List<ContextPart>,
    val size: Int,
    val contextLength: Int,
    val options: List<Int>,
    /** Prompt tokens the provider reported for the last request. */
    val lastActual: Long?,
    val lastTrimmed: Boolean,
    /** Tokens of the older messages that are summarized for the model. */
    val compactedTokens: Int?,
    val canCompact: Boolean,
) {
    val total: Int get() = parts.sumOf { it.tokens }
    /** Room kept free for the answer. */
    val reserve: Int get() = outputReserve(size)
    val budget: Int get() = (size - reserve).coerceAtLeast(1)
    val percent: Int get() = (total * 100L / budget).toInt().coerceIn(0, 100)

    /** Instructions and tools alone need this much; smaller sizes can't hold them. */
    val minSize: Int get() = parts.filter { it.key != ContextKey.Conversation && it.key != ContextKey.ToolResults }.sumOf { it.tokens } + 6000
}

fun breakdown(
    est: TokenEstimator,
    instructions: String,
    orgRules: String,
    userRules: String,
    toolChars: Int,
    messages: List<ChatMessage>,
    pageContext: String,
    draft: String,
): List<ContextPart> {
    var sum = MessageTokens(text = est.of(draft), context = est.of(pageContext))
    for (m in messages) {
        val p = est.parts(m)
        sum = MessageTokens(sum.text + p.text + 4, sum.context + p.context, sum.toolResult + p.toolResult)
    }
    return listOf(
        ContextPart(ContextKey.Instructions, est.of(instructions)),
        ContextPart(ContextKey.OrgRules, est.of(orgRules)),
        ContextPart(ContextKey.UserRules, est.of(userRules)),
        ContextPart(ContextKey.Tools, est.ofLength(toolChars)),
        ContextPart(ContextKey.PageContext, sum.context),
        ContextPart(ContextKey.Conversation, sum.text),
        ContextPart(ContextKey.ToolResults, sum.toolResult),
    ).filter { it.tokens > 0 || it.key == ContextKey.Conversation }
}

fun outputReserve(contextSize: Int): Int = (contextSize * 0.15).coerceIn(2000.0, 16000.0).roundToInt()

private val SIZES = listOf(8000, 16000, 32000, 64000, 128000, 256000, 512000, 1_000_000, 2_000_000)

/** Context sizes a user can pick for a model with this window; the one in use is always among them. */
fun contextOptions(contextLength: Int, current: Int? = null): List<Int> =
    (SIZES.filter { it < contextLength * 0.9 } + listOfNotNull(current?.takeIf { it < contextLength }) + contextLength)
        .distinct().sorted()

fun formatTokens(n: Int): String {
    fun short(v: Double, decimals: Int) =
        String.format(Locale.US, "%.${decimals}f", v).let { if ('.' in it) it.trimEnd('0').trimEnd('.') else it }
    return when {
        n >= 1_000_000 -> short(n / 1_000_000.0, 1) + "M"
        n >= 1000 -> short(n / 1000.0, if (n >= 10000) 0 else 1) + "k"
        else -> n.toString()
    }
}

/** Tool definitions with the size they take, which the meter needs on every keystroke. */
class ToolSet(val definitions: JSONArray, val names: Set<String>) {
    val chars: Int = if (definitions.length() == 0) 0 else definitions.toString().length

    companion object {
        val Empty = ToolSet(JSONArray(), emptySet())
    }
}
