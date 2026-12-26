package io.github.yogevm15.grafana.assistant

import io.github.yogevm15.grafana.assistant.data.ConversationStore
import io.github.yogevm15.grafana.assistant.data.FailureKind
import io.github.yogevm15.grafana.assistant.engine.ChatMessage
import io.github.yogevm15.grafana.assistant.engine.Step
import io.github.yogevm15.grafana.assistant.engine.ToolStatus
import io.github.yogevm15.grafana.assistant.net.GrafanaInfo
import io.github.yogevm15.grafana.assistant.net.UserStorage
import io.github.yogevm15.grafana.assistant.state.AssistantController
import io.github.yogevm15.grafana.assistant.state.ChatState
import io.github.yogevm15.grafana.assistant.state.GrafanaTools
import io.github.yogevm15.grafana.assistant.state.Health
import io.github.yogevm15.grafana.data.GrafanaUser
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Runs the engine against a real Grafana whose assistant plugin talks to the
 * scripted provider. Skipped when no such server runs on this machine. It
 * only reads there, except for one user storage record of its own.
 */
class EndToEndTest {
    @get:Rule
    val tmp = TemporaryFolder()
    private lateinit var session: TestSession
    private lateinit var c: AssistantController

    @Before
    fun signIn() {
        val up = runCatching { Socket().use { it.connect(InetSocketAddress("127.0.0.1", 3005), 500) } }.isSuccess
        assumeTrue("No test server", up)
        session = TestSession("http://127.0.0.1:3005/".toHttpUrl(), GrafanaUser(1, 1, "admin", "Admin", "", "Admin", true))
        session.signIn("admin", "admin-dev")
        // One that costs nothing, since the server may have a monthly limit.
        session.settings = mapOf("preferences" to """{"model":"mock/free"}""")
        c = AssistantController(session, ConversationStore(tmp.root), backoff = 0.1)
        runBlocking {
            val s = until { health != Health.Loading && tools != GrafanaTools.Loading && toolChars > 0 }
            assumeTrue("The plugin isn't set up with the scripted provider", s.config?.models.orEmpty().any { it.id.startsWith("mock/") })
        }
    }

    @After
    fun close() {
        if (::c.isInitialized) c.close()
    }

    private suspend fun until(what: ChatState.() -> Boolean): ChatState = withTimeout(60_000) { c.state.first { it.what() } }
    private fun ask(text: String) = runBlocking {
        val before = c.state.value.current.exchanges.size
        c.send(text)
        until { live == null && current.exchanges.size > before && !current.exchanges.last().pending }.lastExchange!!
    }

    private fun tools(e: io.github.yogevm15.grafana.assistant.data.Exchange) = e.steps.filterIsInstance<Step.Tool>()

    @Test
    fun `finds the server's tools and data sources`() {
        val s = c.state.value
        assertEquals(Health.Ready, s.health)
        assertEquals(GrafanaTools.Ready, s.tools)
        assertTrue(s.datasources.any { it.type == "prometheus" })
    }

    @Test
    fun `queries metrics and writes a table`() {
        val e = ask("How much memory does it use?")
        assertNull(e.failure)
        assertEquals("query_prometheus" to ToolStatus.Done, tools(e).single().let { it.name to it.status })
        assertTrue(e.answer.contains("| Time | Memory | Change |"))
        assertTrue(e.usage!!.promptTokens > 0)
    }

    @Test
    fun `draws a chart from real data`() = runBlocking {
        val e = ask("Show a chart")
        val spec = tools(e).single().chart!!
        assertTrue(tools(e).single().result!!.contains("points"))
        assertTrue(c.chartData(spec, fresh = true).series.isNotEmpty())
    }

    @Test
    fun `reads dashboards with several calls`() {
        val e = ask("Look at the dashboard")
        assertEquals(listOf(ToolStatus.Done, ToolStatus.Done), tools(e).map { it.status })
        assertTrue(tools(e)[1].result!!.contains("title"))
    }

    @Test
    fun `survives tool errors, broken, empty and cut-off answers in one conversation`() {
        val tool = ask("tool error")
        assertEquals(ToolStatus.Error, tools(tool).single().status)
        assertNull(tool.failure)
        val broken = ask("midstream")
        assertEquals(FailureKind.Provider, broken.failure!!.kind)
        assertEquals("Upstream model overloaded", broken.failure!!.message)
        assertEquals("This answer breaks off here", broken.answer)
        assertEquals(FailureKind.Empty, ask("empty").failure!!.kind)
        assertTrue(ask("cut off").cutOff)
        assertNull(ask("hebrew").failure)
        assertEquals(5, c.state.value.current.exchanges.size)
    }

    @Test
    fun `provider errors come with their status`() {
        assertEquals(FailureKind.RateLimited, ask("error 429").failure!!.kind)
        val key = ask("error 401").failure!!
        assertEquals(FailureKind.Provider, key.kind)
        assertTrue(key.message, key.message.contains("API key"))
    }

    @Test
    fun `stops a slow answer`() = runBlocking {
        c.send("slow")
        until { liveSteps.orEmpty().any { it is Step.Text && it.text.length > 20 } }
        c.stop()
        val e = until { live == null }.lastExchange!!
        assertEquals(FailureKind.Stopped, e.failure!!.kind)
        assertTrue((c.state.value.current.messages.last() as ChatMessage.Assistant).content.startsWith("word word"))
    }

    @Test
    fun `summarizes on request and goes on`() = runBlocking {
        ask("hello one")
        ask("hello two")
        c.compactNow()
        until { !busy && current.compaction != null }
        assertNull(ask("data sources").failure)
    }

    @Test
    fun `writes its own user storage record`() = runBlocking {
        val storage = UserStorage({ session }, service = "companion-test")
        val info = GrafanaInfo.load(session)
        val path = "apis/userstorage.grafana.app/v0alpha1/namespaces/${info.namespace}/user-storage/companion-test:${info.userUid}"
        try {
            storage.write(info, "rules", "[]")
            storage.write(info, "preferences", "{}")
            assertEquals(mapOf("rules" to "[]", "preferences" to "{}"), storage.read(info))
        } finally {
            session.open(session.request(path).delete().build()).close()
        }
        assertNull(storage.read(info))
    }

    @Test
    fun `reads all models and the month's usage`() = runBlocking {
        val before = until { usage != null }.usage!!
        // The remembered model isn't a recommended one, so the whole list is read.
        val s = until { config!!.models.any { !it.recommended } && !modelsLoading }
        assertEquals("mock/free", s.model)
        assertTrue(s.config!!.models.any { !it.recommended && it.promptPrice != null })
        assertEquals(s.config!!.models.size, s.config!!.models.distinctBy { it.id }.size)
        assertNull(s.modelsError)
        assertNull(ask("Hello").failure)
        until { usage!!.tokens > before.tokens }
        Unit
    }
}
