package io.github.yogevm15.grafana.assistant.ui

import io.github.yogevm15.grafana.assistant.data.Conversation
import io.github.yogevm15.grafana.assistant.data.Exchange
import io.github.yogevm15.grafana.assistant.engine.ChartSpec
import io.github.yogevm15.grafana.assistant.engine.Step
import io.github.yogevm15.grafana.assistant.engine.StepLink
import io.github.yogevm15.grafana.assistant.engine.ToolStatus
import io.github.yogevm15.grafana.assistant.ui.markdown.Block
import io.github.yogevm15.grafana.assistant.ui.markdown.isRtl
import io.github.yogevm15.grafana.assistant.ui.markdown.parseMarkdown
import java.util.IdentityHashMap

/** The rows of the chat list. An answer is many rows, so only what changes is drawn while it streams. */
sealed interface ChatItem {
    val key: String

    data class User(override val key: String, val exchange: Exchange, val showContext: Boolean, val last: Boolean) : ChatItem

    /** The thinking and tool calls between two pieces of the answer. */
    data class Activity(override val key: String, val steps: List<Step>, val live: Boolean) : ChatItem
    data class Text(override val key: String, val block: Block, val rtl: Boolean?, val open: Boolean) : ChatItem
    data class Chart(override val key: String, val spec: ChartSpec) : ChatItem
    data class Link(override val key: String, val link: StepLink) : ChatItem
    data class Image(override val key: String, val dataUrl: String) : ChatItem

    /** Nothing to show yet, or the model is deciding what to do next. */
    data class Waiting(override val key: String) : ChatItem

    /** How the answer ended when it isn't simply finished, and what to do about it. */
    data class Outcome(override val key: String, val exchange: Exchange, val last: Boolean) : ChatItem
    data class Footer(override val key: String, val exchange: Exchange, val last: Boolean) : ChatItem

    /** The model gets a summary of everything above this line. */
    data class Summary(override val key: String, val summary: String) : ChatItem
}

/** Builds the rows of one conversation; finished exchanges are only worked out once. */
class ChatItemBuilder {
    private val finished = IdentityHashMap<Exchange, Pair<Boolean, List<ChatItem>>>()
    private val parsed = HashMap<String, List<Block>>()

    fun build(c: Conversation, live: List<Step>?): List<ChatItem> {
        val out = mutableListOf<ChatItem>()
        val summaryAt = c.compaction?.let { s -> c.exchanges.indexOfFirst { it.messagesBefore >= s.upTo } } ?: -1
        c.exchanges.forEachIndexed { i, e ->
            if (i == summaryAt && i > 0) out += ChatItem.Summary("summary", c.compaction!!.summary)
            val last = i == c.exchanges.lastIndex
            val showContext = e.context != null && e.context != c.exchanges.getOrNull(i - 1)?.context
            out += ChatItem.User("$i-user", e, showContext, last && live == null)
            if (last && live != null) {
                answer(out, i, live, streaming = true)
            } else {
                val known = finished[e]?.takeIf { it.first == last }?.second
                out += known ?: buildList {
                    answer(this, i, e.steps, streaming = false, unfinished = e.failure != null || e.pending || e.cutOff)
                    if (e.failure != null || e.pending || e.cutOff || e.limitReached) add(ChatItem.Outcome("$i-outcome", e, last))
                    if (e.answer.isNotEmpty() || (last && (e.versions.size > 1 || e.usage != null))) add(ChatItem.Footer("$i-footer", e, last))
                }.also { finished[e] = last to it }
            }
        }
        return out
    }

    private fun answer(out: MutableList<ChatItem>, i: Int, steps: List<Step>, streaming: Boolean, unfinished: Boolean = streaming) {
        var n = 0
        val activity = mutableListOf<Step>()
        val extras = mutableListOf<(String) -> ChatItem>()
        fun flush(live: Boolean) {
            if (activity.isNotEmpty()) out += ChatItem.Activity("$i-a${n++}", activity.toList(), live)
            activity.clear()
            extras.forEach { out += it("$i-x${n++}") }
            extras.clear()
        }
        val rtl = isRtl(steps.filterIsInstance<Step.Text>().joinToString(" ") { it.text })
        steps.forEachIndexed { at, step ->
            when (step) {
                is Step.Thinking -> if (step.text.isNotBlank()) {
                    // A chart or card comes right after the calls that made it.
                    if (extras.isNotEmpty()) flush(false)
                    activity += step
                }
                is Step.Tool -> {
                    activity += step
                    step.chart?.let { spec -> extras += { ChatItem.Chart(it, spec) } }
                    step.link?.let { link -> extras += { ChatItem.Link(it, link) } }
                    step.image?.let { url -> extras += { ChatItem.Image(it, url) } }
                }
                is Step.Text -> if (step.text.isNotBlank()) {
                    flush(false)
                    // Markdown that breaks off is shown as if it were closed.
                    val open = unfinished && at == steps.lastIndex
                    val blocks = if (streaming && open) parseMarkdown(step.text) else parsed.getOrPut(step.text) { parseMarkdown(step.text) }
                    blocks.forEachIndexed { b, block -> out += ChatItem.Text("$i-t$n-$b", block, rtl, open && b == blocks.lastIndex) }
                    n++
                }
            }
        }
        flush(streaming)
        if (streaming) {
            val lastItem = steps.lastOrNull()
            val shows = when (lastItem) {
                null -> false
                is Step.Text -> lastItem.text.isNotBlank()
                is Step.Thinking -> true
                // Between two calls the activity line says "Working".
                is Step.Tool -> out.lastOrNull() is ChatItem.Activity || lastItem.status == ToolStatus.Running
            }
            if (!shows) out += ChatItem.Waiting("$i-waiting")
        }
    }
}
