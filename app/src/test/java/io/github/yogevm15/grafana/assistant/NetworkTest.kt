package io.github.yogevm15.grafana.assistant

import io.github.yogevm15.grafana.assistant.engine.AssistantTurn
import io.github.yogevm15.grafana.assistant.engine.ChatMessage
import io.github.yogevm15.grafana.assistant.net.*
import io.github.yogevm15.grafana.data.UnauthorizedException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackendTest {
    private val grafana = FakeGrafana("/grafana")
    private val session = grafana.session()
    private val backend = AssistantBackend({ session }, backoff = 0.0)
    private val request = CompletionRequest("m", "low", listOf(ChatMessage.User("hi")))

    @After
    fun close() = grafana.close()

    private fun failure(block: suspend () -> Unit): Throwable = runBlocking { runCatching { block() }.exceptionOrNull()!! }

    @Test
    fun `reads the configuration below a sub-path`() = runBlocking {
        val c = backend.config()
        assertTrue(c.configured && c.isAdmin)
        assertEquals(listOf("Example Large", "Example Small"), c.models.map { it.label })
        assertEquals(128000, c.models[0].contextSize(null))
        assertEquals(32000, c.models[1].contextSize(64000))
        assertEquals("Times are in UTC.", c.orgRules.single().text)
        assertEquals("/grafana/api/plugins/grafana-assistant-app/resources/config", grafana.requests.single().path)
    }

    @Test
    fun `the configuration wins over an older list of models`() {
        val fresh = AssistantConfig(true, listOf(ModelOption("a", "A new", contextLength = 1000, recommended = true)), "a", emptyList(), "", emptyList(), false)
        val list = ModelCatalog(listOf(ModelOption("a", "A old", contextLength = 500, recommended = true), ModelOption("b", "B", recommended = true)))
        val models = fresh.with(list).models
        assertEquals(listOf("A new" to true, "B" to false), models.map { it.label to it.recommended })
        assertEquals(1000, models[0].contextLength)
    }

    @Test
    fun `streams an answer`() = runBlocking {
        grafana.replies += Reply.text("Hello there, this is a longer text", "hm")
        val seen = mutableListOf<AssistantTurn>()
        val turn = backend.complete(request, { seen += it })
        assertEquals("Hello there, this is a longer text", turn.content)
        assertEquals("hm", turn.reasoning)
        assertEquals(12400L, turn.usage!!.promptTokens)
        assertEquals(12400L, turn.usage.contextTokens)
        assertEquals(turn.content, seen.last().content)
        val sent = grafana.completions.single()
        assertEquals("low", sent.getString("effort"))
        assertTrue(!sent.has("tools"))
    }

    @Test
    fun `tries again when the provider is busy, and says so`() = runBlocking {
        grafana.replies += Reply.error(502, "The AI provider is rate limiting requests (429).", 429)
        grafana.replies += Reply.error(502, "Overloaded (529)")
        grafana.replies += Reply.text("OK")
        val retries = mutableListOf<Int?>()
        assertEquals("OK", backend.complete(request, {}, { retries += it?.status }).content)
        assertEquals(listOf(429, 529, null), retries)
    }

    @Test
    fun `gives up after four attempts`() {
        grafana.replies += Reply.error(502, "Busy (503)", 503)
        val e = failure { backend.complete(request, {}) } as ProviderException
        assertEquals(503, e.status)
        assertEquals("Busy (503).", e.message)
        assertEquals(4, grafana.completions.size)
    }

    @Test
    fun `errors that stay are not repeated`() {
        grafana.replies += Reply.error(502, "The API key was refused (401).", 401)
        assertEquals(401, (failure { backend.complete(request, {}) } as ProviderException).status)
        grafana.replies.clear()
        grafana.replies += Reply.error(400, "model \"x\" is not allowed")
        assertEquals(400, (failure { backend.complete(request, {}) } as ProviderException).status)
        assertEquals(2, grafana.completions.size)
    }

    @Test
    fun `a connection lost during an answer is not repeated and keeps the text`() {
        grafana.replies += Reply.broken("Half an answer that ")
        val seen = mutableListOf<AssistantTurn>()
        val e = failure { backend.complete(request, { seen += it }) }
        assertTrue(e.toString(), e is LostConnectionException)
        assertEquals("Half an answer that ", seen.last().content)
        assertEquals(1, grafana.completions.size)
    }

    @Test
    fun `text that arrived just before the connection broke is kept on a busy phone`() {
        grafana.replies += Reply.broken("Half an answer that ")
        val seen = mutableListOf<AssistantTurn>()
        val e = failure {
            coroutineScope {
                // Whoever shows the text is busy while it arrives and the connection breaks.
                launch {
                    delay(1)
                    Thread.sleep(700)
                }
                backend.complete(request, { seen += it })
            }
        }
        assertTrue(e.toString(), e is LostConnectionException)
        assertEquals("Half an answer that ", seen.lastOrNull()?.content)
    }

    @Test
    fun `an error during an answer keeps the text`() {
        grafana.replies += Reply.midstreamError("Half", "Upstream overloaded")
        val seen = mutableListOf<AssistantTurn>()
        val e = failure { backend.complete(request, { seen += it }) } as ProviderException
        assertEquals("Upstream overloaded", e.message)
        assertEquals("Half", seen.last().content)
    }

    @Test
    fun `tells a missing plugin, an ended session and no connection apart`() {
        grafana.config = { MockResponse().setResponseCode(404).setBody("""{"message":"Plugin not found"}""") }
        assertTrue(failure { backend.config() } is PluginMissingException)
        grafana.signedOut = true
        assertTrue(failure { backend.config() } is UnauthorizedException)
        assertTrue(failure { backend.complete(request, {}) } is UnauthorizedException)
        grafana.close()
        assertTrue(failure { backend.complete(request, {}) } is OfflineException)
    }

    @Test
    fun `cancelling ends the request at once`() = runBlocking {
        grafana.replies += Reply.hanging("Something")
        val started = CompletableDeferred<Unit>()
        val job = launch(Dispatchers.IO) { backend.complete(request, { started.complete(Unit) }) }
        withTimeout(10_000) {
            started.await()
            job.cancel()
            job.join()
        }
    }
}

class McpTest {
    private val grafana = FakeGrafana()
    private val session = grafana.session()
    private val mcp = McpClient { session }

    @After
    fun close() = grafana.close()

    @Test
    fun `lists and calls tools, as JSON and as events`() = runBlocking {
        assertEquals(6, mcp.listTools().size)
        assertEquals("Result of list_datasources", mcp.callTool("list_datasources", JSONObject()).text)
        grafana.mcpAsEvents = true
        assertEquals("Result of x", mcp.callTool("x", JSONObject()).text)
        assertEquals(1, grafana.requests.count { it.body.clone().readUtf8().contains("\"initialize\"") })
    }

    @Test
    fun `keeps a session id and starts again when it is gone`() = runBlocking {
        var fail = false
        grafana.toolResult = { _, _ -> if (fail) MockResponse().setResponseCode(404).also { fail = false } else null }
        mcp.callTool("a", JSONObject())
        fail = true
        assertEquals("Result of b", mcp.callTool("b", JSONObject()).text)
        assertEquals(2, grafana.requests.count { it.body.clone().readUtf8().contains("\"initialize\"") })
    }

    @Test
    fun `knows whether the tools are there`() = runBlocking {
        assertEquals(McpAvailability.Ready, mcp.availability())
        grafana.llmSettings = { grafana.json("""{"enabled":false}""") }
        assertEquals(McpAvailability.Off, mcp.availability())
        grafana.llmSettings = { grafana.json("""{"enabled":true,"jsonData":{"mcp":{"disabled":true}}}""") }
        assertEquals(McpAvailability.Off, mcp.availability())
        grafana.llmSettings = { MockResponse().setResponseCode(404) }
        assertEquals(McpAvailability.NotInstalled, mcp.availability())
    }

    @Test
    fun `splits images from text`() {
        val r = McpClient.toolResult(listOf(JSONObject("""{"type":"image","data":"QUJD","mimeType":"image/png"}""")), false)
        assertEquals("data:image/png;base64,QUJD", r.image)
        assertTrue(r.historyText!!.contains("image was shown"))
        assertEquals("(no output)", McpClient.toolResult(emptyList(), false).text)
    }
}

class UserStorageTest {
    private val grafana = FakeGrafana()
    private val session = grafana.session()
    private val storage = UserStorage({ session })

    @After
    fun close() = grafana.close()

    @Test
    fun `reads what Grafana knows about the server and user`() = runBlocking {
        val info = GrafanaInfo.load(session)
        assertEquals("default", info.namespace)
        assertEquals("u1", info.userUid)
        assertEquals("UTC", info.zone.id)
        assertEquals(listOf("prom"), info.datasources.map { it.uid })
    }

    @Test
    fun `the time zone may be the organization's`() = runBlocking {
        val g = FakeGrafana()
        suspend fun zone() = GrafanaInfo.load(g.session()).zone.id
        g.bootTimezone = "Asia/Tokyo"
        assertEquals("UTC", zone())
        g.timezone = ""
        assertEquals("Asia/Tokyo", zone())
        g.bootTimezone = "browser"
        assertEquals(java.time.ZoneId.systemDefault().id, zone())
        g.bootTimezone = null
        assertEquals(java.time.ZoneId.systemDefault().id, zone())
        g.timezone = "browser"
        g.bootTimezone = "Asia/Tokyo"
        assertEquals(java.time.ZoneId.systemDefault().id, zone())
        g.close()
    }

    @Test
    fun `an answer that isn't the record is not an empty one`() {
        val g = FakeGrafana()
        g.storageAnswer = { MockResponse().setBody("<html>Sign in</html>") }
        val info = runBlocking { GrafanaInfo.load(g.session()) }
        org.junit.Assert.assertThrows(org.json.JSONException::class.java) { runBlocking { UserStorage({ g.session() }).read(info) } }
        g.close()
    }

    @Test
    fun `creates the record once, then changes only one key`() = runBlocking {
        val info = GrafanaInfo.load(session)
        grafana.storageExists = false
        assertNull(storage.read(info))
        storage.write(info, "rules", "[]")
        storage.write(info, "preferences", "{}")
        assertEquals(mapOf("rules" to "[]", "preferences" to "{}"), storage.read(info))
        val writes = grafana.requests.filter { it.method != "GET" && it.path!!.contains("userstorage") }
        assertEquals(listOf("PATCH", "POST", "PATCH"), writes.map { it.method })
        assertEquals("application/merge-patch+json", writes[0].getHeader("Content-Type"))
        assertEquals("/apis/userstorage.grafana.app/v0alpha1/namespaces/default/user-storage/grafana-assistant-app:u1", writes[0].path)
        val meta = JSONObject(writes[1].body.clone().readUtf8()).getJSONObject("metadata")
        assertEquals("grafana-assistant-app:u1", meta.getString("name"))
        assertEquals("u1", meta.getJSONObject("labels").getString("user"))
    }

    @Test
    fun `every word of a search must match the name or ID`() {
        val models = listOf(
            io.github.yogevm15.grafana.assistant.net.ModelOption("acme/open-mini:free", "Open Mini", false, false),
            io.github.yogevm15.grafana.assistant.net.ModelOption("acme/writer", "Acme Writer", false, false),
        )
        fun find(q: String) = io.github.yogevm15.grafana.assistant.ui.searchModels(models, q).map { it.label }
        assertEquals(listOf("Open Mini", "Acme Writer"), find("  "))
        assertEquals(listOf("Open Mini"), find("FREE open"))
        assertEquals(listOf("Open Mini", "Acme Writer"), find("acme/"))
        assertEquals(emptyList<String>(), find("writer mini"))
    }
}
