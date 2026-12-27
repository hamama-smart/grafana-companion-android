package io.github.yogevm15.grafana.assistant

import androidx.compose.ui.text.input.TextFieldValue
import io.github.yogevm15.grafana.assistant.data.Conversation
import io.github.yogevm15.grafana.assistant.data.ConversationStore
import io.github.yogevm15.grafana.assistant.data.FailureKind
import io.github.yogevm15.grafana.assistant.engine.*
import io.github.yogevm15.grafana.assistant.state.*
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ControllerTest {
    @get:Rule
    val tmp = TemporaryFolder()
    private val grafana = FakeGrafana()
    private val session = grafana.session()
    private lateinit var c: AssistantController

    private fun controller() = AssistantController(session, ConversationStore(tmp.root), backoff = 0.0)

    @Before
    fun start() {
        c = controller()
    }

    @After
    fun close() {
        c.close()
        grafana.close()
    }

    private suspend fun until(what: ChatState.() -> Boolean): ChatState = withTimeout(20_000) { c.state.first { it.what() } }
    private suspend fun ready() = until { health == Health.Ready && tools == GrafanaTools.Ready && toolChars > 0 }
    private suspend fun ask(text: String): ChatState {
        val before = c.state.value.current.exchanges.size
        c.send(text)
        return until { live == null && current.exchanges.size > before && !current.exchanges.last().pending }
    }

    private fun sentTools(i: Int = 0) = grafana.completions[i].getJSONArray("tools").objects().map { it.getJSONObject("function").getString("name") }
    private fun sentRoles(i: Int) = grafana.completions[i].getJSONArray("messages").objects().map { it.getString("role") }

    @Test
    fun `answers with tools and saves the conversation`() = runBlocking {
        ready()
        grafana.replies += Reply.calls("list_datasources" to "{}", "update_dashboard" to "{}", "query_loki_logs" to "{}")
        grafana.replies += Reply.text("Two data sources")
        val s = ask("What data is here?")
        val e = s.current.exchanges.single()
        assertEquals("Two data sources", e.answer)
        assertNull(e.failure)
        assertEquals(listOf(ToolStatus.Done, ToolStatus.Error, ToolStatus.Error), e.steps.filterIsInstance<Step.Tool>().map { it.status })
        // What wasn't offered was refused without asking Grafana.
        assertEquals(listOf("list_datasources"), grafana.toolCalls.toList())
        assertEquals(23400L, e.usage!!.promptTokens)
        val tools = sentTools()
        assertTrue(tools.containsAll(listOf("list_datasources", "query_prometheus", "show_chart", "offer_web_version")))
        assertFalse(tools.any { it in setOf("update_dashboard", "query_loki_logs", "get_panel_image") })
        assertEquals("What data is here?", s.current.title)
        assertEquals(s.current, ConversationStore(tmp.root).load(s.current.id))
        assertEquals(listOf(s.current.id), s.conversations.map { it.id })
    }

    @Test
    fun `a failed answer stays in the history and can be continued`() = runBlocking {
        ready()
        grafana.replies += Reply.calls("list_datasources" to "{}")
        grafana.replies += Reply.midstreamError("Half", "Overloaded")
        grafana.replies += Reply.text("The rest")
        val failed = ask("Question").current.exchanges.single()
        assertEquals(FailureKind.Provider, failed.failure!!.kind)
        assertEquals("Half", failed.answer)
        val s = ask("Continue")
        assertEquals("The rest", s.lastExchange!!.answer)
        assertEquals(listOf("system", "user", "assistant", "tool", "assistant", "user"), sentRoles(2))
    }

    @Test
    fun `stop keeps what was written`() = runBlocking {
        ready()
        grafana.replies += Reply.hanging("The start of an answer")
        c.send("Question")
        until { liveSteps.orEmpty().any { it is Step.Text && it.text.startsWith("The start") } }
        c.stop()
        val s = until { live == null }
        assertEquals(FailureKind.Stopped, s.lastExchange!!.failure!!.kind)
        assertEquals("The start of an answer", s.lastExchange!!.answer)
        assertFalse(s.busy)
    }

    @Test
    fun `an answer goes on in another conversation`() = runBlocking {
        ready()
        grafana.replies += Reply.hanging("Working on it")
        c.send("First")
        val first = until { liveSteps.orEmpty().isNotEmpty() }.current.id
        c.newChat()
        val s = until { current.id != first }
        assertNull(s.liveSteps)
        assertTrue(s.busy)
        c.delete(first) { error("deleted while running") }
        c.select(first)
        assertNotNull(until { current.id == first }.liveSteps)
        c.stop()
        until { live == null }
        Unit
    }

    @Test
    fun `an interrupted answer is saved and can be resumed`() = runBlocking {
        ready()
        grafana.replies += Reply.calls("list_datasources" to "{}", text = "Let me look.")
        grafana.replies += Reply.hanging("Half")
        c.send("Question")
        until { liveSteps.orEmpty().any { it is Step.Text && it.text == "Half" } }
        // The assistant is closed; what was written goes with the conversation.
        c.close().join()
        c = controller()
        val s = until { health == Health.Ready && current.exchanges.isNotEmpty() }
        val e = s.lastExchange!!
        assertTrue(e.pending)
        assertFalse(s.busy)
        assertEquals("Let me look.\n\nHalf", e.answer)
        grafana.replies.clear()
        grafana.replies += Reply.text("Finished")
        assertEquals("Finished", ask("Continue").lastExchange!!.answer)
        val sent = grafana.completions.last().getJSONArray("messages").objects()
        assertEquals("Result of list_datasources", sent.first { it.getString("role") == "tool" }.getString("content"))
        assertTrue(sent.any { it.optString("content") == "Half\n\n$INTERRUPTED_NOTE" })
    }

    @Test
    fun `asking again keeps every answer`() = runBlocking {
        ready()
        grafana.replies += Reply.text("One")
        grafana.replies += Reply.text("Two")
        ask("Question")
        c.retry()
        var s = until { live == null && lastExchange!!.versions.size == 2 && !lastExchange!!.pending }
        assertEquals("Two", s.lastExchange!!.answer)
        assertEquals(1, s.current.exchanges.size)
        assertEquals(listOf("system", "user"), sentRoles(1))
        c.showVersion(0)
        s = until { lastExchange!!.version == 0 }
        assertEquals("One", s.lastExchange!!.answer)
        assertEquals("One", (s.current.messages.last() as ChatMessage.Assistant).content)
    }

    @Test
    fun `editing asks the changed question and gives the draft back`() = runBlocking {
        ready()
        ask("Frist question")
        c.input = TextFieldValue("a draft")
        c.startEdit()
        assertEquals("Frist question", c.input.text)
        c.cancelEdit()
        assertEquals("a draft", c.input.text)
        c.startEdit()
        c.input = TextFieldValue("First question")
        c.sendInput()
        assertEquals("a draft", c.input.text)
        val s = until { live == null && lastExchange!!.versions.size == 2 && !lastExchange!!.pending }
        assertEquals("First question", s.lastExchange!!.user)
        assertEquals(1, s.current.exchanges.size)
    }

    @Test
    fun `sends the dashboard the user came from, once per launch`() = runBlocking {
        val launch = AssistantLaunch(1, AssistantPageContext("abc", "Server health", "/d/abc?from=now-6h", "2"), "What is this?", autoSend = true)
        c.handle(launch)
        c.handle(launch)
        val s = until { live == null && current.exchanges.isNotEmpty() && !current.exchanges.last().pending }
        assertEquals("What is this?", s.current.exchanges.single().user)
        assertEquals("Memory", until { panelTitle != null }.panelTitle)
        val sent = grafana.completions.single().getJSONArray("messages").objects().last().getString("content")
        assertTrue(sent, sent.startsWith("What is this?$CONTEXT_MARKER"))
        assertTrue(sent.contains("/d/abc?from=now-6h"))
    }

    @Test
    fun `a question from elsewhere isn't about the dashboard of an earlier one`() = runBlocking {
        c.handle(AssistantLaunch(1, AssistantPageContext("abc", "Server health", "/d/abc", "2"))).join()
        assertNotNull(c.state.value.context)
        c.handle(AssistantLaunch(2, null, "Which servers are down?", autoSend = true, newConversation = true))
        val s = until { live == null && current.exchanges.isNotEmpty() && !current.exchanges.last().pending }
        assertNull(s.context)
        assertNull(s.panelTitle)
        assertNull(s.current.exchanges.single().context)
        assertEquals("Which servers are down?", grafana.completions.single().getJSONArray("messages").objects().last().getString("content"))
    }

    @Test
    fun `a question is sent once the assistant can be reached again`() = runBlocking {
        c.close()
        val works = grafana.config
        grafana.config = { MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AFTER_REQUEST) }
        c = controller()
        until { health == Health.Offline }
        grafana.config = works
        c.handle(AssistantLaunch(1, null, "Which servers are down?", autoSend = true, newConversation = true))
        var s = until { live == null && current.exchanges.isNotEmpty() && !current.exchanges.last().pending }
        assertEquals("Which servers are down?", s.current.exchanges.single().user)
        assertEquals("", c.input.text)
        // The same after signing in again, when a configuration is known already.
        grafana.signedOut = true
        c.refresh()
        until { health == Health.SessionEnded }
        grafana.signedOut = false
        // Without waiting for what may take longer than the configuration.
        grafana.storageAnswer = { grafana.json("{}").setHeadersDelay(30, java.util.concurrent.TimeUnit.SECONDS) }
        c.handle(AssistantLaunch(2, null, "And now?", autoSend = true, newConversation = true))
        s = until { live == null && current.exchanges.singleOrNull()?.let { it.user == "And now?" && !it.pending } == true }
        assertNull(s.lastExchange!!.failure)
    }

    @Test
    fun `a notification opens the conversation it is about`() = runBlocking {
        ready()
        val first = ask("First").current.id
        c.newChat().join()
        ask("Second")
        c.handle(AssistantLaunch(1, conversationId = first)).join()
        assertEquals(first, c.state.value.current.id)
        c.handle(AssistantLaunch(2, conversationId = "../gone")).join()
        assertEquals(first, c.state.value.current.id)
    }

    @Test
    fun `an app tool draws a chart and opens pages only from the chat on screen`() = runBlocking {
        ready()
        val chart = """{"title":"Memory","datasourceUid":"prom","queries":[{"expr":"up"}],"unit":"bytes"}"""
        grafana.replies += Reply.calls("show_chart" to chart, "open_dashboard" to """{"uid":"abc"}""", "get_current" to "{}")
        grafana.replies += Reply.text("There")
        val tools = ask("Show it").lastExchange!!.steps.filterIsInstance<Step.Tool>()
        val spec = tools[0].chart!!
        assertTrue(tools[0].result!!.contains("api-1: last"))
        assertTrue(tools[1].result!!.contains("isn't on screen"))
        assertEquals("/d/abc", tools[1].link!!.path)
        // The chart is drawn from the data of the call.
        val queries = grafana.requests.count { it.path == "/api/ds/query" }
        assertEquals(3, c.chartData(spec).series.size)
        assertEquals(queries, grafana.requests.count { it.path == "/api/ds/query" })
        c.visible = true
        val event = async(start = CoroutineStart.UNDISPATCHED) { c.events.first { it is AssistantEvent.OpenPage } }
        grafana.replies.clear()
        grafana.replies += Reply.calls("open_dashboard" to """{"uid":"abc","from":"now-24h"}""")
        grafana.replies += Reply.text("Opened")
        ask("Open it")
        assertEquals(AssistantEvent.OpenPage("/d/abc?from=now-24h"), withTimeout(5000) { event.await() })
    }

    @Test
    fun `summarizes older messages when the context fills up`() = runBlocking {
        ready()
        c.setModel("example/small")
        until { model == "example/small" }
        repeat(3) { n ->
            grafana.replies.clear()
            grafana.replies += Reply.text("word ".repeat(6000) + n, prompt = 0)
            ask("Question $n")
        }
        grafana.replies.clear()
        grafana.replies += Reply.text("- the facts", prompt = 0)
        grafana.replies += Reply.text("Short", prompt = 0)
        val s = ask("Next")
        assertEquals("- the facts", s.current.compaction!!.summary)
        assertEquals(4, s.current.exchanges.size)
        val summarizer = grafana.completions[3]
        assertEquals("none", summarizer.getString("effort"))
        assertFalse(summarizer.has("tools"))
        val sent = grafana.completions[4].getJSONArray("messages").objects()
        assertTrue(sent[1].getString("content").contains("- the facts"))
        assertEquals("Next", sent.last().getString("content"))
        assertEquals(COMPACT_STEP, (s.lastExchange!!.steps.first() as Step.Tool).name)
        assertTrue(c.contextInfo(s, "")!!.percent in 1..99)
    }

    @Test
    fun `a summary made on request leaves the last message out`() = runBlocking {
        ready()
        ask("One")
        ask("Two")
        grafana.replies += Reply.text("summary")
        c.compactNow()
        val s = until { current.compaction != null && !busy }
        assertTrue(s.current.compaction!!.upTo <= s.lastExchange!!.messagesBefore)
        c.retry()
        assertNotNull(until { live == null && lastExchange!!.versions.size == 2 && !lastExchange!!.pending }.current.compaction)
    }

    @Test
    fun `says what is missing`() = runBlocking {
        c.close()
        grafana.config = { grafana.json(JSONObject(FakeGrafana.CONFIG).put("configured", false).toString()) }
        grafana.llmSettings = { MockResponse().setResponseCode(404) }
        c = controller()
        assertEquals(Health.NotConfigured(true), until { health != Health.Loading }.health)
        assertEquals(GrafanaTools.NotInstalled, until { tools != GrafanaTools.Loading }.tools)
        grafana.config = { MockResponse().setResponseCode(404).setBody("{}") }
        c.close()
        c = controller()
        assertEquals(Health.PluginMissing, until { health != Health.Loading }.health)
    }

    @Test
    fun `an ended session keeps the chat and works again after signing in`() = runBlocking {
        ready()
        ask("One")
        grafana.signedOut = true
        val s = ask("Two")
        assertEquals(FailureKind.SessionEnded, s.lastExchange!!.failure!!.kind)
        until { health == Health.SessionEnded }
        grafana.signedOut = false
        c.useSession(grafana.session())
        until { health == Health.Ready }
        assertEquals("Hello", ask("Three").lastExchange!!.answer)
    }

    @Test
    fun `says when Grafana can't be reached`() = runBlocking {
        c.close()
        grafana.close()
        c = controller()
        assertEquals(Health.Offline, until { health != Health.Loading }.health)
    }

    @Test
    fun `shares rules and preferences with the web version`() = runBlocking {
        c.close()
        grafana.storage["rules"] = """[{"id":"1","text":"Use Celsius","enabled":true}]"""
        grafana.storage["preferences"] = """{"model":"example/small","effort":"high","contextSizes":{"example/small":16000}}"""
        c = controller()
        val s = until { health == Health.Ready && userRules.isNotEmpty() && model == "example/small" && contextSize == 16000 }
        assertEquals("high", s.effort)
        ask("Hi")
        assertTrue(grafana.completions.single().getJSONArray("messages").getJSONObject(0).getString("content").contains("- Use Celsius"))
        assertEquals("example/small", grafana.completions.single().getString("model"))
        c.setEffort("low").join()
        assertEquals("low", JSONObject(grafana.storage["preferences"]!!).getString("effort"))
        assertEquals("example/small", JSONObject(grafana.storage["preferences"]!!).getString("model"))
        c.saveRules(emptyList()).join()
        assertEquals("[]", grafana.storage["rules"])
    }

    private fun broken(r: okhttp3.mockwebserver.RecordedRequest) = MockResponse().setResponseCode(if (r.method == "GET") 500 else 200).setBody("{}")
    private fun writes() = grafana.requests.count { "user-storage" in it.path!! && it.method != "GET" }
    private fun webRules() = parseRules(grafana.storage["rules"]).map { it.text }

    @Test
    fun `rules that weren't read are not overwritten`() = runBlocking {
        c.close().join()
        grafana.storage["rules"] = """[{"id":"1","text":"From the web","enabled":true}]"""
        grafana.storage["preferences"] = """{"model":"example/small","effort":"high","contextSizes":{"example/small":16000}}"""
        grafana.storageAnswer = ::broken
        c = controller()
        ready()
        val told = async(start = CoroutineStart.UNDISPATCHED) { c.events.first { it is AssistantEvent.SettingsNotSaved } }
        c.saveRules(c.state.value.userRules + newRule("From the phone")).join()
        c.setEffort("low").join()
        withTimeout(5000) { told.await() }
        assertEquals(0, writes())
        assertEquals(listOf("From the phone"), c.state.value.userRules.map { it.text })
        // Even after a restart, both changes find their place once Grafana answers again.
        c.close().join()
        grafana.storageAnswer = { null }
        c = controller()
        until { userRules.size == 2 && model == "example/small" && effort == "low" }
        withTimeout(5000) { while (writes() < 2) kotlinx.coroutines.delay(20) }
        assertEquals(listOf("From the web", "From the phone"), webRules())
        assertEquals(sorted("""{"model":"example/small","effort":"low","contextSizes":{"example/small":16000}}"""), sorted(grafana.storage["preferences"]!!))
    }

    @Test
    fun `changes made on the web meanwhile are kept`() = runBlocking {
        c.close().join()
        grafana.storage["rules"] = """[{"id":"1","text":"One","enabled":true},{"id":"2","text":"Two","enabled":true}]"""
        c = controller()
        ready()
        until { userRules.size == 2 }
        grafana.storage["rules"] = """[{"id":"1","text":"One, changed","enabled":true},{"id":"2","text":"Two","enabled":true},{"id":"3","text":"Three","enabled":true}]"""
        grafana.storage["preferences"] = """{"model":"example/small"}"""
        c.saveRules(c.state.value.userRules.filter { it.id != "2" }).join()
        assertEquals(listOf("One, changed", "Three"), webRules())
        c.setEffort("high").join()
        assertEquals(sorted("""{"model":"example/small","effort":"high"}"""), sorted(grafana.storage["preferences"]!!))
        assertEquals("example/small", c.state.value.model)
    }

    @Test
    fun `a choice made while the settings are read stays`() = runBlocking {
        c.close().join()
        grafana.storage["rules"] = """[{"id":"1","text":"One","enabled":true}]"""
        grafana.storage["preferences"] = """{"model":"example/small","effort":"high"}"""
        val stored = JSONObject().put("spec", JSONObject().put("data", JSONObject(grafana.storage.toMap()))).toString()
        val asked = java.util.concurrent.CountDownLatch(1)
        grafana.storageAnswer = { r ->
            if (asked.count > 0 && r.method == "GET") { asked.countDown(); grafana.json(stored).setHeadersDelay(700, java.util.concurrent.TimeUnit.MILLISECONDS) } else null
        }
        c = controller()
        until { health == Health.Ready }
        asked.await()
        val saves = listOf(c.setEffort("low"), c.saveRules(listOf(newRule("New"))))
        until { effort == "low" }
        saves.forEach { it.join() }
        val s = c.state.value
        assertEquals("low" to "example/small", s.effort to s.model)
        assertEquals(listOf("One", "New"), webRules())
        assertEquals("low", JSONObject(grafana.storage["preferences"]!!).getString("effort"))
    }

    @Test
    fun `the list of models is read again when a model is refused`() = runBlocking {
        grafana.models = { grafana.json(FakeGrafana.MODELS) }
        ready()
        c.loadModels()
        until { config!!.models.size > 2 }
        c.setModel("acme/writer").join()
        // An admin took it away meanwhile.
        grafana.models = { grafana.json(FakeGrafana.MODELS.replace("acme/writer", "acme/other")) }
        grafana.replies += Reply.error(400, "This model isn't offered")
        grafana.replies += Reply.text("Hi")
        ask("Hello")
        until { model == "example/large" }
        assertEquals(2, grafana.count("/resources/models"))
    }

    @Test
    fun `renaming or deleting during a summary stays`() = runBlocking {
        ready()
        ask("One")
        val id = ask("Two").current.id
        grafana.replies += Reply.late(700, Reply.text("summary"))
        c.compactNow()
        until { compacting }
        c.rename(id, "New name").join()
        val s = until { !compacting && current.compaction != null }
        assertEquals("New name", s.current.title)
        assertEquals("New name", ConversationStore(tmp.root).load(id)!!.title)
        c.compactNow().join()
        ask("Three")
        c.compactNow()
        until { compacting }
        c.delete(id) {}.join()
        until { !compacting }
        assertNull(ConversationStore(tmp.root).load(id))
        assertTrue(c.state.value.conversations.isEmpty())
    }

    @Test
    fun `a full phone doesn't end the app`() = runBlocking {
        ready()
        val id = ask("Question").current.id
        java.io.File(tmp.root, "index.json").delete()
        java.io.File(tmp.root, "index.json/x").mkdirs()
        c.delete(id) {}.join()
        assertTrue(until { conversations.isEmpty() }.conversations.isEmpty())
        assertEquals("Hello", ask("Still there?").lastExchange!!.answer)
    }

    @Test
    fun `the token estimate settles within a long answer`() = runBlocking {
        ready()
        fun size() = c.contextInfo(c.state.value, "")!!.let { i -> i.parts.first { it.key == ContextKey.Tools }.tokens + i.parts.first { it.key == ContextKey.Instructions }.tokens }
        val before = size()
        val prompt = (before * 1.3).toInt()
        repeat(12) { grafana.replies += Reply.calls("list_datasources" to "{}", prompt = prompt) }
        grafana.replies += Reply.text("Done", prompt = prompt)
        ask("Question")
        assertTrue("$before -> ${size()}", size() <= before * 1.35)
    }

    @Test
    fun `a model that is gone is replaced by the default`() = runBlocking {
        c.close()
        grafana.storage["preferences"] = """{"model":"example/gone"}"""
        c = controller()
        val event = async(start = CoroutineStart.UNDISPATCHED) { c.events.first { it is AssistantEvent.ModelReplaced } }
        // The old one may show until the list is there.
        until { health == Health.Ready && model == "example/large" }
        assertEquals("example/large", c.state.value.model)
        assertEquals(AssistantEvent.ModelReplaced("Example Large"), withTimeout(5000) { event.await() })
    }

    @Test
    fun `a deleted conversation can be brought back`() = runBlocking {
        ready()
        val s = ask("Question")
        var removed: Conversation? = null
        c.delete(s.current.id) { removed = it }.join()
        until { conversations.isEmpty() && current.exchanges.isEmpty() }
        c.restore(removed!!).join()
        assertEquals(1, until { conversations.isNotEmpty() }.conversations.size)
        c.rename(s.current.id, " New   name ").join()
        assertEquals("New name", c.search("new")[0].title)
        c.select(s.current.id).join()
        assertEquals("Hello", c.state.value.lastExchange!!.answer)
    }

    @Test
    fun `busy means one answer at a time`() = runBlocking {
        ready()
        grafana.replies += Reply.hanging("One")
        c.send("First")
        until { liveSteps.orEmpty().isNotEmpty() }
        c.send("Second")
        c.retry()
        launch(Dispatchers.Default) { c.stop() }
        val s = until { live == null }
        assertEquals(1, s.current.exchanges.size)
        assertEquals(1, grafana.completions.size)
    }

    // --- models and limits -----------------------------------------------------------

    private fun remember(model: String) {
        grafana.storage["preferences"] = JSONObject().put("model", model).toString()
    }

    @Test
    fun `older versions of the plugin have only the recommended models and no limits`() = runBlocking {
        ready()
        c.loadModels()
        until { !modelsLoading && grafana.count("/resources/models") == 1 }
        val s = ask("Hello")
        assertNull(s.modelsError)
        assertNull(s.usage)
        assertEquals(listOf("example/large", "example/small"), s.config!!.models.map { it.id })
        assertTrue(s.canAsk)
    }

    @Test
    fun `the full list is read only when needed`() = runBlocking {
        grafana.models = { grafana.json(FakeGrafana.MODELS) }
        ready()
        ask("Hello")
        assertEquals(0, grafana.count("/resources/models"))
        c.loadModels()
        val s = until { config!!.models.size > 2 }
        assertEquals(155, s.config!!.models.size)
        assertEquals(listOf("example/large", "example/small"), s.config!!.models.filter { it.recommended }.map { it.id })
        assertEquals(3.0, s.config!!.model("example/large")!!.promptPrice!!, 0.0)
        c.setModel("acme/writer")
        until { model == "acme/writer" }
        ask("And you?")
        assertEquals("acme/writer", grafana.completions.last().getString("model"))
        c.loadModels()
        c.refresh()
        ask("Still?")
        assertEquals(1, grafana.count("/resources/models"))
        assertEquals("acme/writer", c.state.value.model)
    }

    @Test
    fun `a remembered model outside the recommended ones is kept`() = runBlocking {
        remember("acme/writer")
        c.close()
        grafana.models = { grafana.json(FakeGrafana.MODELS).setBodyDelay(600, java.util.concurrent.TimeUnit.MILLISECONDS) }
        c = controller()
        val seen = java.util.concurrent.CopyOnWriteArrayList<AssistantEvent>()
        val listener = launch(Dispatchers.Default, CoroutineStart.UNDISPATCHED) { c.events.collect { seen += it } }
        // Kept before the list has been read; a question waits for it.
        until { model == "acme/writer" && modelsLoading && health == Health.Ready }
        ask("Hello")
        assertEquals("acme/writer", grafana.completions.single().getString("model"))
        val s = c.state.value
        assertEquals(1, grafana.count("/resources/models"))
        assertEquals("acme/writer", s.model)
        assertEquals(1_048_576, s.config!!.model(s.model)!!.contextLength)
        assertTrue(seen.none { it is AssistantEvent.ModelReplaced })
        listener.cancel()
    }

    @Test
    fun `a remembered model is replaced only once the whole list says it's gone`() = runBlocking {
        remember("acme/removed")
        c.close()
        grafana.models = { MockResponse().setResponseCode(502).setBody("""{"error":"The provider can't be reached"}""") }
        c = controller()
        assertEquals("acme/removed", until { modelsError != null }.model)
        grafana.models = { grafana.json(FakeGrafana.MODELS) }
        val replaced = async(start = CoroutineStart.UNDISPATCHED) { c.events.first { it is AssistantEvent.ModelReplaced } }
        c.loadModels()
        assertEquals("example/large", until { model != "acme/removed" }.model)
        withTimeout(5000) { assertEquals(AssistantEvent.ModelReplaced("Example Large"), replaced.await()) }
    }

    @Test
    fun `a remembered model is replaced when the plugin only has recommended ones`() = runBlocking {
        remember("acme/writer")
        c.close()
        c = controller()
        assertEquals("example/large", until { model == "example/large" && grafana.count("/resources/models") > 0 }.model)
    }

    @Test
    fun `a failed list later on changes nothing`() = runBlocking {
        remember("acme/writer")
        c.close()
        grafana.models = { grafana.json(FakeGrafana.MODELS) }
        var time = 0L
        c = AssistantController(session, ConversationStore(tmp.root), backoff = 0.0, clock = { System.currentTimeMillis() + time })
        until { config?.models.orEmpty().size > 2 }
        time = 3600_000
        grafana.models = { grafana.json("""{"models":[{"id":"example/large","label":"Example Large","recommended":true}],"error":"The provider's list can't be read"}""") }
        c.loadModels()
        val s = until { modelsError != null }
        assertEquals(155, s.config!!.models.size)
        assertEquals("acme/writer", s.model)
    }

    @Test
    fun `an incomplete list says why`() = runBlocking {
        remember("acme/writer")
        c.close()
        grafana.models = { grafana.json("""{"models":[{"id":"example/large","label":"Example Large","recommended":true}],"error":"The provider's list can't be read"}""") }
        c = controller()
        val s = until { modelsError != null }
        assertEquals("The provider's list can't be read", s.modelsError)
        assertEquals("acme/writer", s.model)
    }

    @Test
    fun `the usage is read on opening and after each answer`() = runBlocking {
        c.close()
        var used = 7.0
        grafana.usage = { grafana.usage(10.0, used) }
        c = controller()
        assertEquals(70, until { usage != null }.usage!!.percent)
        assertFalse(c.state.value.usage!!.near)
        ready()
        used = 9.99
        ask("Hello")
        val near = until { usage!!.used > 9 }.usage!!
        assertEquals(99, near.percent)
        assertTrue(near.near && !near.reached)
        assertTrue(c.state.value.canAsk)
    }

    @Test
    fun `nothing is sent at the limit until it's raised`() = runBlocking {
        c.close()
        grafana.usage = { grafana.usage(10.0, 10.0) }
        c = controller()
        ready()
        until { usage != null }
        assertFalse(c.state.value.canAsk)
        c.input = TextFieldValue("Question")
        c.sendInput()
        c.send("Suggestion").join()
        c.handle(AssistantLaunch(5, null, "From a panel", autoSend = true)).join()
        assertEquals(0, grafana.completions.size)
        // What was asked for waits in the message field.
        assertTrue(c.input.text, c.input.text.contains("From a panel"))
        grafana.usage = { grafana.usage(20.0, 10.0) }
        c.checkUsage()
        until { canAsk }
        c.sendInput()
        until { live == null && current.exchanges.isNotEmpty() && !current.exchanges.last().pending }
        assertEquals(1, grafana.completions.size)
    }

    @Test
    fun `a limit of zero is no access`() = runBlocking {
        c.close()
        grafana.usage = { grafana.usage(0.0, 0.0) }
        c = controller()
        val s = until { usage != null && health == Health.Ready }
        assertEquals(100, s.usage!!.percent)
        assertFalse(s.canAsk)
    }

    @Test
    fun `too many answers at once is waited out, unlike the limit`() = runBlocking {
        grafana.usage = { grafana.usage(10.0, 2.0) }
        ready()
        fun busy() = Reply { grafana.json("""{"error":"You already have 3 answers running. Wait for one to finish.","code":"usage_busy","status":429,"retryAfter":5}""").setResponseCode(429) }
        grafana.replies += busy()
        grafana.replies += Reply.text("Here you go")
        val notices = java.util.concurrent.CopyOnWriteArrayList<RetryNotice>()
        val listener = launch(Dispatchers.Default, CoroutineStart.UNDISPATCHED) { c.state.collect { s -> s.retry?.let { notices += it } } }
        val s = ask("Hello")
        listener.cancel()
        assertEquals("Here you go", s.lastExchange!!.answer)
        assertEquals(2, grafana.completions.size)
        grafana.replies.clear()
        grafana.replies += busy()
        val failure = ask("Again").lastExchange!!.failure!!
        assertTrue(notices.isNotEmpty() && notices.all { it.ownAnswers })
        assertEquals(FailureKind.OwnAnswers, failure.kind)
        assertEquals("You already have 3 answers running. Wait for one to finish.", failure.message)
        assertTrue(c.state.value.canAsk)
    }

    @Test
    fun `refusals about money are shown as they are and not retried`() = runBlocking {
        ready()
        grafana.replies += Reply.refusal(400, "unknown_cost", "This model has no known price. Pick another (429)")
        grafana.replies += Reply.refusal(402, "usage_limit", "You've reached your monthly limit")
        val unknown = ask("One").lastExchange!!.failure!!
        assertEquals(FailureKind.UnknownCost to "This model has no known price. Pick another (429)", unknown.kind to unknown.message)
        assertEquals(1, grafana.completions.size)
        val limit = ask("Two").lastExchange!!.failure!!
        assertEquals(FailureKind.UsageLimit to "You've reached your monthly limit", limit.kind to limit.message)
        assertEquals(2, grafana.completions.size)
    }

    @Test
    fun `tools that never answer don't hold up a question`() = runBlocking {
        ready()
        c.close()
        grafana.tools = "hang"
        c = AssistantController(session, ConversationStore(tmp.root), backoff = 0.0, toolsTimeoutMs = 500)
        until { health == Health.Ready }
        val s = withTimeout(10_000) { ask("Hello") }
        assertEquals("Hello", s.lastExchange!!.answer)
        assertTrue(until { tools is GrafanaTools.Failed }.tools is GrafanaTools.Failed)
    }

    @Test
    fun `a panel is asked about by the name the user sees`() = runBlocking {
        ready()
        grafana.dashboard = """{"dashboard":{"uid":"abc","title":"Server health","panels":[{"id":2,"title":"Memory of ${'$'}host"}]}}"""
        val copy = AssistantPageContext("abc", "Server health", "/d/abc?viewPanel=api-1${'$'}panel-2", "panel-2", "Memory of api-1")
        c.handle(AssistantLaunch(1, copy, "Why?", autoSend = true)).join()
        until { live == null && current.exchanges.size == 1 && !current.exchanges[0].pending }
        assertEquals("Memory of api-1", c.state.value.panelTitle)
        val sent = grafana.completions.last().getJSONArray("messages").objects().last().getString("content")
        assertTrue(sent, "\"Memory of api-1\"" in sent)
        // A link of Grafana's own page to a copy, which has no name of its own.
        grafana.dashboard = FakeGrafana.DASHBOARD
        c.handle(AssistantLaunch(2, AssistantPageContext("abc", "Server health", "/d/abc", "api-1${'$'}panel-2"))).join()
        assertEquals("Memory", until { panelTitle != null }.panelTitle)
    }

    @Test
    fun `the panel asked about is read whole, however long the dashboard is`() = runBlocking {
        ready()
        val panels = (1..60).joinToString(",") { """{"id":$it,"title":"Panel $it","description":"${"x".repeat(1000)}","targets":[{"expr":"metric_$it"}]}""" }
        grafana.dashboard = """{"meta":{"folderTitle":"Servers"},"dashboard":{"uid":"abc","title":"Server health","panels":[$panels]}}"""
        grafana.replies += Reply.calls("get_current" to "{}")
        grafana.replies += Reply.text("There")
        c.handle(AssistantLaunch(1, AssistantPageContext("abc", "Server health", "/d/abc", "panel-55"), "Why?", autoSend = true)).join()
        val s = until { live == null && current.exchanges.size == 1 && !current.exchanges[0].pending }
        val result = s.lastExchange!!.steps.filterIsInstance<Step.Tool>().single().result!!
        assertTrue(result.take(3000), "metric_55" in result)
        assertTrue(result.length.toString(), result.length < 21_000)
    }

    @Test
    fun `a panel and times are understood as models write them`() = runBlocking {
        ready()
        suspend fun path(args: String): String {
            grafana.replies.clear()
            grafana.replies += Reply.calls("open_dashboard" to args)
            grafana.replies += Reply.text("There")
            return ask("Open it").lastExchange!!.steps.filterIsInstance<Step.Tool>().single().link!!.path
        }
        assertEquals("/d/abc?viewPanel=2", path("""{"uid":"abc","panel_id":2}"""))
        assertEquals("/d/abc?viewPanel=panel-2", path("""{"uid":"abc","panel_id":"panel-2"}"""))
        assertEquals("/d/abc?from=1700000000000&to=1700003600000", path("""{"uid":"abc","from":1700000000000,"to":1700003600000}"""))
    }

    @Test
    fun `a damaged chat says so and leaves the list`() = runBlocking {
        ready()
        val broken = ask("First").current.id
        c.newChat().join()
        val good = ask("Second").current.id
        java.io.File(tmp.root, "c-$broken.json").writeText("")
        val event = async(start = CoroutineStart.UNDISPATCHED) { c.events.first { it is AssistantEvent.Damaged } }
        c.select(broken).join()
        withTimeout(5000) { event.await() }
        assertEquals(listOf(good), c.state.value.conversations.map { it.id })
        assertEquals(good, c.state.value.current.id)
    }

    @Test
    fun `a question that can't be sent joins what was being written`() = runBlocking {
        ready()
        grafana.replies += Reply.hanging("Working on it")
        c.send("First")
        until { liveSteps.orEmpty().isNotEmpty() }
        c.input = TextFieldValue("My long draft")
        c.handle(AssistantLaunch(1, prompt = "Why is it firing?", autoSend = true)).join()
        assertTrue(c.input.text, "My long draft" in c.input.text && "Why is it firing?" in c.input.text)
        c.stop()
        until { live == null }
        Unit
    }
}
