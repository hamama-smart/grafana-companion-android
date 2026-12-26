package io.github.yogevm15.grafana.assistant.engine

// When a conversation gets close to the context size, the model summarizes the
// older part and goes on from the summary and the recent messages. The whole
// history stays in the chat.

data class Compaction(
    val summary: String,
    /** The first [upTo] messages of the conversation are covered by the summary. */
    val upTo: Int,
    val at: Long,
    /** Estimated tokens of the summarized messages. */
    val tokensBefore: Int,
)

/** The step shown while summarizing. */
const val COMPACT_STEP = "compact_conversation"

/** Compact when the next request would take more than this share of the usable context. */
const val COMPACT_AT = 0.8

/** Recent messages kept as they are, as a share of the usable context. */
const val KEEP_RECENT = 0.3

fun modelHistory(messages: List<ChatMessage>, compaction: Compaction?): List<ChatMessage> =
    if (compaction == null || compaction.upTo <= 0) messages
    else listOf(ChatMessage.User("$SUMMARY_INTRO\n${compaction.summary}")) + messages.drop(compaction.upTo)

/**
 * Where to cut: the start of the oldest exchange that, with everything after
 * it, fits in [keepTokens]. The last exchange always stays. Returns [from] when
 * there is nothing new to summarize.
 */
fun compactionCut(est: TokenEstimator, messages: List<ChatMessage>, from: Int, keepTokens: Int): Int {
    val starts = (from until messages.size).filter { messages[it].isUserText() }
    if (starts.size < 2) return from
    return starts.drop(1).firstOrNull { est.of(messages.subList(it, messages.size)) <= keepTokens } ?: starts.last()
}

private const val MAX_TOOL_CHARS = 1500

/** The messages as plain text for the summarizer. */
fun transcript(messages: List<ChatMessage>): String = messages.mapNotNull { m ->
    when (m) {
        is ChatMessage.User -> "USER: " + (
            m.parts?.joinToString(" ") { if (it is ContentPart.Text) it.text else "[image]" } ?: m.content
            )
        is ChatMessage.Assistant -> "ASSISTANT: " + (
            listOf(m.content) + m.toolCalls.map { "[tool call ${it.name} ${it.arguments}]" }
            ).filter { it.isNotEmpty() }.joinToString("\n")
        is ChatMessage.Tool -> "TOOL RESULT: " + (
            if (m.content.length > MAX_TOOL_CHARS) m.content.take(MAX_TOOL_CHARS) + "…[shortened]" else m.content
            )
        is ChatMessage.System -> null
    }
}.joinToString("\n\n")

val SUMMARIZER_PROMPT = """
You compress a conversation between a Grafana user and an AI assistant so the assistant can continue it without the full history.
Write a concise summary in bullet points (English, but keep names and quotes as written). Keep everything needed to continue:
- what the user asked for and wants, their preferences and decisions;
- facts and numbers found, with units, time ranges and which series they belong to;
- names and UIDs of dashboards, panels, folders, data sources, alert rules; tables, columns, label values;
- queries that worked (include the SQL/PromQL), and ones that failed and why;
- what was opened or shown to the user;
- open questions and next steps.
Leave out chit-chat and raw data rows. If an earlier summary is included, merge it in.
""".trim()
