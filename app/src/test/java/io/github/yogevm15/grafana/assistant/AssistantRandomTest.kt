package io.github.yogevm15.grafana.assistant

import androidx.compose.ui.text.input.TextFieldValue
import io.github.yogevm15.grafana.assistant.data.Conversation
import io.github.yogevm15.grafana.assistant.data.ConversationStore
import io.github.yogevm15.grafana.assistant.data.FailureKind
import io.github.yogevm15.grafana.assistant.data.bare
import io.github.yogevm15.grafana.assistant.engine.ChatMessage
import io.github.yogevm15.grafana.assistant.net.AssistantBackend
import io.github.yogevm15.grafana.assistant.net.CompletionRequest
import io.github.yogevm15.grafana.assistant.net.LostConnectionException
import io.github.yogevm15.grafana.assistant.state.AssistantController
import io.github.yogevm15.grafana.assistant.state.ChatState
import io.github.yogevm15.grafana.assistant.state.Health
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.random.Random

/** Streams cut anywhere, and a user in a hurry. */
class AssistantRandomTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `an answer may break off at any byte`() = runBlocking {
        FakeGrafana().use { grafana ->
            val text = "שלום — a, 😀 b"
            val whole = Reply.text(text).make().getBody()!!.readByteArray()
            val done = String(whole, Charsets.ISO_8859_1).indexOf("\"finish_reason\":\"stop\"")
            val backend = AssistantBackend({ session }, 0.0).also { session = grafana.session() }
            for (cut in 0..whole.size) {
                grafana.replies.clear()
                grafana.replies += Reply { MockResponse().setHeader("Content-Type", "text/event-stream").setBody(Buffer().write(whole, 0, cut)) }
                var shown = ""
                val result = runCatching { backend.complete(CompletionRequest("m", null, listOf(ChatMessage.User("Hi"))), { shown = it.content }) }
                assertTrue("cut at $cut: $shown", text.startsWith(shown))
                result.onSuccess { assertEquals("cut at $cut", text, it.content) }
                    .onFailure { assertTrue("cut at $cut of ${whole.size}: $it", it is LostConnectionException && cut < whole.size) }
                if (cut < done) assertTrue("cut at $cut", result.isFailure)
            }
        }
    }

    private lateinit var session: TestSession

    /** Every call has its answer, right after it, as providers demand. */
    private fun check(c: Conversation, what: String) {
        val open = mutableListOf<String>()
        for (m in c.messages) {
            if (m is ChatMessage.Tool) assertTrue("$what: answer to no call", open.remove(m.toolCallId))
            else assertEquals("$what: calls without an answer", emptyList<String>(), open)
            if (m is ChatMessage.Assistant) open += m.toolCalls.map { it.id }
        }
        assertEquals(what, emptyList<String>(), open)
        assertEquals("$what: one message of the user for each question", c.exchanges.size, c.messages.count { it is ChatMessage.User })
        c.exchanges.forEachIndexed { i, e -> assertTrue("$what: exchange $i", c.messages[e.messagesBefore] is ChatMessage.User) }
    }

    @Test
    fun `a user in a hurry`() = runBlocking {
        for (seed in 1..25) {
            val random = Random(seed)
            val log = mutableListOf<String>()
            val dir = tmp.newFolder()
            FakeGrafana().use { grafana ->
                fun reply(): Reply = when (random.nextInt(9)) {
                    0, 1 -> Reply.text("Answer ${random.nextInt(100)}")
                    2 -> Reply.calls("list_datasources" to "{}", "search_dashboards" to """{"query":"a"}""", text = "Looking")
                    3 -> Reply.calls("show_chart" to """{"title":"M","datasourceUid":"prom","queries":[{"expr":"up"}]}""", "nothing" to "{")
                    4 -> Reply.late(30, Reply.text("Late"))
                    5 -> Reply.hanging("Hanging")
                    6 -> Reply.broken("Broken")
                    7 -> Reply.midstreamError("Half", "Overloaded")
                    else -> Reply.error(502, "Busy (429)", 429)
                }
                repeat(60) { grafana.replies += reply() }
                grafana.replies += Reply.text("The last")
                session = grafana.session()
                var c = AssistantController(session, ConversationStore(dir), backoff = 0.0)
                suspend fun until(what: ChatState.() -> Boolean) = try {
                    withTimeout(20_000) { c.state.first { it.what() } }
                } catch (e: Exception) {
                    throw AssertionError("seed $seed is stuck after $log: ${c.state.value.copy(config = null)}", e)
                }
                until { health == Health.Ready }
                repeat(40) { n ->
                    val some = c.state.value.conversations.randomOrNull(random)?.id
                    when (random.nextInt(14)) {
                        0, 1, 2 -> { log += "send"; c.input = TextFieldValue("Question $n"); c.sendInput() }
                        3, 4 -> { log += "stop"; c.stop() }
                        5 -> { log += "retry"; c.retry() }
                        6 -> { log += "edit"; c.startEdit() }
                        7 -> { log += "new"; c.newChat() }
                        8 -> { log += "select"; some?.let(c::select) }
                        9 -> { log += "delete"; some?.let { id -> c.delete(id) { if (random.nextBoolean()) c.restore(it) } } }
                        10 -> { log += "compact"; c.compactNow() }
                        11 -> { log += "version"; c.showVersion(random.nextInt(3)) }
                        12 -> { log += "rename"; some?.let { c.rename(it, "Name $n") } }
                        else -> { log += "restart"; c.close().join(); c = AssistantController(session, ConversationStore(dir), backoff = 0.0); until { health == Health.Ready } }
                    }
                    if (random.nextInt(3) > 0) delay(random.nextLong(60))
                    check(c.state.value.current, "seed $seed after $log")
                }
                c.stop().join()
                // What was asked just before may only start now.
                delay(100)
                c.stop().join()
                until { !busy }
                val state = c.state.value
                state.conversations.forEach { check(ConversationStore(dir).load(it.id)!!, "seed $seed, saved, after $log") }
                assertEquals(ConversationStore(dir).list(), state.conversations)
                if (state.current.exchanges.isNotEmpty()) {
                    val saved = ConversationStore(dir).load(state.current.id)!!
                    assertEquals("seed $seed after $log", state.current.messages, saved.messages)
                    assertEquals("seed $seed after $log", state.current.exchanges.map { it.bare() }, saved.exchanges.map { it.bare() })
                }
                assertTrue(state.current.exchanges.none { it.failure?.kind == FailureKind.Offline })
                c.close().join()
            }
        }
    }
}
