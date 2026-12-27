package io.github.yogevm15.grafana.assistant

import io.github.yogevm15.grafana.assistant.engine.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamTest {
    private fun turn(vararg chunks: String) = TurnBuilder().apply { chunks.forEach { apply(JSONObject(it)) } }.build()
    private fun delta(d: String) = """{"choices":[{"delta":$d}]}"""

    @Test
    fun `puts text, reasoning and usage together`() {
        val t = turn(
            delta("""{"reasoning":"Let me "}"""), delta("""{"reasoning_content":"think"}"""),
            delta("""{"content":"Hel"}"""), delta("""{"content":"lo","reasoning":null}"""),
            """{"choices":[{"delta":{},"finish_reason":"stop"}]}""",
            """{"choices":[],"usage":{"prompt_tokens":10,"completion_tokens":5,"cost":0.01,"completion_tokens_details":{"reasoning_tokens":3}}}""",
        )
        assertEquals("Hello", t.content)
        assertEquals("Let me think", t.reasoning)
        assertEquals("stop", t.finishReason)
        assertTrue(t.returnReasoning)
        assertFalse(turn(delta("""{"reasoning":"Hm"}""")).returnReasoning)
        assertEquals(Usage(10, 5, 3, 0.01), t.usage)
    }

    @Test
    fun `puts parallel tool calls together, also without an index`() {
        val t = turn(
            delta("""{"tool_calls":[{"index":0,"id":"a","function":{"name":"x","arguments":"{\"q\""}}]}"""),
            delta("""{"tool_calls":[{"index":1,"id":"b","function":{"name":"y","arguments":"{}"}}]}"""),
            delta("""{"tool_calls":[{"index":0,"function":{"arguments":":1}"}}]}"""),
        )
        assertEquals(listOf(ToolCall("a", "x", """{"q":1}"""), ToolCall("b", "y", "{}")), t.toolCalls)
        val noIndex = turn(
            delta("""{"tool_calls":[{"id":"a","function":{"name":"x","arguments":"{"}}]}"""),
            delta("""{"tool_calls":[{"function":{"arguments":"}"}}]}"""),
            delta("""{"tool_calls":[{"id":"b","function":{"name":"y","arguments":"{}"}}]}"""),
        )
        assertEquals(listOf("a" to "{}", "b" to "{}"), noIndex.toolCalls.map { it.id to it.arguments })
    }

    @Test
    fun `server-sent events end at blank lines and at the end of the stream`() {
        val p = SseParser()
        assertNull(p.line("data: one"))
        assertEquals("one", p.line(""))
        assertNull(p.line(": comment"))
        assertNull(p.line("data: a"))
        assertNull(p.line("data: b"))
        assertEquals("a\nb", p.line(""))
        assertNull(p.line(""))
        assertNull(p.line("data: last"))
        assertEquals("last", p.line(null))
    }

    @Test
    fun `knows complete arguments`() {
        assertTrue(argumentsComplete(""))
        assertTrue(argumentsComplete("""{"a":1}"""))
        assertFalse(argumentsComplete("""{"a":1"""))
        assertFalse(argumentsComplete("""{"a":"x"""))
    }
}

class AgentTest {
    private val steps = mutableListOf<List<Step>>()
    private val sent = mutableListOf<List<ChatMessage>>()
    private val question = listOf(ChatMessage.User("Question"))
    private fun call(name: String, args: String = "{}", id: String = name) = ToolCall(id, name, args)

    private fun run(
        vararg turns: AssistantTurn, together: Boolean = false, history: List<ChatMessage> = question, tool: suspend (String) -> ToolResult = { ToolResult("ok $it") },
    ): AgentOutcome = runBlocking {
        var n = 0
        val deps = AgentDeps(
            { messages, _, update -> sent += messages; turns[minOf(n++, turns.lastIndex)].also(update) },
            { name, _ -> tool(name) }, { together },
        )
        runAgent(history, deps, { steps += it })
    }

    @Test
    fun `runs tools until the model answers`() {
        val o = run(AssistantTurn("Looking", "hm", toolCalls = listOf(call("a"))), AssistantTurn("Done"))
        assertEquals(
            listOf(ChatMessage.Assistant("Looking", listOf(call("a"))), ChatMessage.Tool("a", "ok a"), ChatMessage.Assistant("Done")),
            o.added,
        )
        assertEquals(listOf("Thinking", "Text", "Tool", "Text"), steps.last().map { it.javaClass.simpleName })
        assertEquals(ToolStatus.Running, (steps.first { it.any { s -> s is Step.Tool } }.last() as Step.Tool).status)
        assertEquals(question + o.added.dropLast(1), sent.last())
        assertNull(o.failure)
    }

    @Test
    fun `cut-off arguments are not run and stored as valid JSON`() {
        val ran = mutableListOf<String>()
        val o = run(AssistantTurn(toolCalls = listOf(call("a", """{"x": "hal"""))), AssistantTurn("Done")) { ran += it; ToolResult("ok") }
        assertTrue(ran.isEmpty())
        assertEquals("{}", (o.added[0] as ChatMessage.Assistant).toolCalls[0].arguments)
        assertTrue((o.added[1] as ChatMessage.Tool).content.contains("not complete JSON"))
    }

    @Test
    fun `a failure keeps the work and leaves a valid history`() = runBlocking {
        var n = 0
        val deps = AgentDeps(
            { _, _, update ->
                if (n++ == 0) AssistantTurn(toolCalls = listOf(call("a")))
                else { update(AssistantTurn("Half an ans")); throw IllegalStateException("boom") }
            },
            { _, _ -> ToolResult("42") },
        )
        val o = runAgent(question, deps, { steps += it })
        assertEquals("boom", o.failure?.message)
        assertEquals("42", (o.added[1] as ChatMessage.Tool).content)
        assertEquals("Half an ans\n\n[This answer failed here: boom]", (o.added[2] as ChatMessage.Assistant).content)
        assertEquals("Half an ans", (steps.last().last() as Step.Text).text)
    }

    @Test
    fun `gives reasoning_content back to servers that send it, and only to them`() {
        val think = AssistantTurn(reasoning = "Hmm", returnReasoning = true, toolCalls = listOf(call("a")))
        val old = listOf(ChatMessage.User("Hi"), ChatMessage.Assistant("Hello"), ChatMessage.User("Go on"))
        val o = run(think, AssistantTurn("Done"), history = old)
        assertEquals(listOf(null), sent[0].filterIsInstance<ChatMessage.Assistant>().map { it.reasoning })
        assertEquals(listOf("", "Hmm"), sent[1].filterIsInstance<ChatMessage.Assistant>().map { it.reasoning })
        assertEquals("Hmm", (o.added[0] as ChatMessage.Assistant).reasoning)
        assertEquals(o.added[0], chatMessageFrom(o.added[0].toJson()))
        assertEquals("", withReasoning(sent[1])[1].toJson().getString("reasoning_content"))
        assertTrue(!old[1].toJson().has("reasoning_content"))
        sent.clear()
        run(think.copy(returnReasoning = false), AssistantTurn("Done"), history = old)
        assertTrue(sent[1].filterIsInstance<ChatMessage.Assistant>().all { it.reasoning == null })
    }

    @Test
    fun `calls numbered anew in every round get their own ids`() {
        val o = run(AssistantTurn(toolCalls = listOf(call("call_0"))), AssistantTurn(toolCalls = listOf(call("call_0"))), AssistantTurn("Done"))
        val asked = o.added.filterIsInstance<ChatMessage.Assistant>().flatMap { m -> m.toolCalls.map { it.id } }
        assertEquals(listOf("call_0", "call_0_1"), asked)
        assertEquals(asked, o.added.filterIsInstance<ChatMessage.Tool>().map { it.toolCallId })
    }

    @Test
    fun `stopping during a tool gives every call a result`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        var outcome: AgentOutcome? = null
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            val deps = AgentDeps(
                { _, _, _ -> AssistantTurn(toolCalls = listOf(call("a"), call("b"))) },
                { _, _ -> started.complete(Unit); awaitCancellation() },
            )
            outcome = runAgent(question, deps, {})
        }
        started.await()
        job.cancel()
        job.join()
        val o = outcome!!
        assertTrue(o.stopped)
        assertNull(o.failure)
        assertEquals(listOf("a", "b"), o.added.filterIsInstance<ChatMessage.Tool>().map { it.toolCallId })
        assertEquals(STOPPED_NOTE, (o.added.last() as ChatMessage.Assistant).content)
    }

    @Test
    fun `tool errors go to the model, an ended session ends the answer`() {
        val o = run(AssistantTurn(toolCalls = listOf(call("a"))), AssistantTurn("Sorry")) { throw IllegalStateException("no") }
        assertEquals("ERROR: Tool call failed: no", (o.added[1] as ChatMessage.Tool).content)
        val ended = run(AssistantTurn(toolCalls = listOf(call("a"), call("b"))), AssistantTurn("Sorry"), together = true) {
            throw io.github.yogevm15.grafana.data.UnauthorizedException("over")
        }
        assertTrue(ended.failure is io.github.yogevm15.grafana.data.UnauthorizedException)
        assertEquals(2, ended.added.count { it is ChatMessage.Tool })
    }

    @Test
    fun `an empty answer is a failure, a cut-off one is not`() {
        assertTrue(run(AssistantTurn("  ")).failure is EmptyAnswerException)
        val cut = run(AssistantTurn("Half", finishReason = "length"))
        assertTrue(cut.cutOff)
        assertNull(cut.failure)
    }

    @Test
    fun `stops at the round limit with one last turn without tools`() = runBlocking {
        val noTools = mutableListOf<Boolean>()
        val deps = AgentDeps(
            { _, last, _ -> noTools += last; if (last) AssistantTurn("So far") else AssistantTurn(toolCalls = listOf(call("a", """{"n":${noTools.size}}"""))) },
            { _, _ -> ToolResult("ok") },
        )
        val o = runAgent(question, deps, {})
        assertTrue(o.limitReached)
        assertEquals(MAX_TOOL_ROUNDS + 1, noTools.size)
        assertEquals(1, noTools.count { it })
        assertEquals("So far", (o.added.last() as ChatMessage.Assistant).content)
    }

    @Test
    fun `tells the model when it repeats itself`() {
        val o = run(*Array(3) { AssistantTurn(toolCalls = listOf(call("a"))) }, AssistantTurn("Done"))
        val results = o.added.filterIsInstance<ChatMessage.Tool>()
        assertFalse(results[1].content.contains("exact call"))
        assertTrue(results[2].content.contains("3 times"))
    }

    @Test
    fun `reading calls run together, others in order`() = runBlocking {
        suspend fun most(together: Boolean): Int {
            var now = 0
            var most = 0
            var n = 0
            val deps = AgentDeps(
                { _, _, _ -> if (n++ == 0) AssistantTurn(toolCalls = listOf(call("a"), call("b"), call("c"))) else AssistantTurn("x") },
                { _, _ -> most = maxOf(most, ++now); delay(20); now--; ToolResult("ok") }, { together },
            )
            runAgent(question, deps, {})
            return most
        }
        assertEquals(3, most(true))
        assertEquals(1, most(false))
    }

    @Test
    fun `images go to the model once and are described in the history`() {
        val o = run(AssistantTurn(toolCalls = listOf(call("a"))), AssistantTurn("A graph")) {
            ToolResult("The image follows.", image = "data:image/png;base64,AA", historyText = "An image was shown.")
        }
        assertEquals("An image was shown.", (o.added[1] as ChatMessage.Tool).content)
        val images = (sent.last().last() as ChatMessage.User).parts!!
        assertTrue(images.any { it is ContentPart.Image })
        assertTrue(o.added.none { it is ChatMessage.User })
    }
}

class BudgetTest {
    private val est = TokenEstimator()
    private fun user(s: String) = ChatMessage.User(s)
    private fun result(id: String, chars: Int) = listOf(ChatMessage.Assistant("", listOf(ToolCall(id, "t", "{}"))), ChatMessage.Tool(id, "x".repeat(chars)))

    /** Every tool result belongs to a call before it, and every call has its result. */
    private fun assertValid(messages: List<ChatMessage>) {
        val open = mutableSetOf<String>()
        for (m in messages) when (m) {
            is ChatMessage.Assistant -> { assertTrue(open.isEmpty()); open += m.toolCalls.map { it.id } }
            is ChatMessage.Tool -> assertTrue("orphan ${m.toolCallId}", open.remove(m.toolCallId))
            else -> assertTrue(open.isEmpty())
        }
        assertTrue(open.isEmpty())
    }

    @Test
    fun `leaves a conversation that fits alone`() {
        val m = listOf(user("hi"), ChatMessage.Assistant("hello"))
        assertEquals(FitResult(m, 0, 0), est.fit(m, 1000))
    }

    @Test
    fun `shortens old results before dropping anything`() {
        val m = listOf(user("one")) + result("a", 8000) + ChatMessage.Assistant("done") + user("two")
        val r = est.fit(m, 500)
        assertEquals(0, r.dropped)
        assertEquals(1, r.shortened)
        assertTrue(est.of(r.messages) <= 500)
        assertValid(r.messages)
    }

    @Test
    fun `keeps the summary and the question whatever happens`() {
        val summary = user("$SUMMARY_INTRO\nfacts")
        val m = listOf(summary) + (1..20).flatMap { listOf(user("q$it " + "y".repeat(400)), ChatMessage.Assistant("z".repeat(400))) } +
            user("the question") + (1..10).flatMap { result("c$it", 3000) }
        val r = est.fit(m, 1500)
        assertEquals(summary, r.messages.first())
        assertTrue(r.messages.contains(user("the question")))
        assertTrue(r.dropped > 0)
        assertTrue(est.of(r.messages) <= 1500)
        assertTrue(r.messages.any { it is ChatMessage.Tool })
        assertValid(r.messages)
    }

    @Test
    fun `learns the provider's token count`() {
        repeat(10) { est.calibrate(1000, (1000 * 1.5 / est.ratio * est.ratio).toLong()) }
        assertTrue(est.ratio > 1.4)
        val before = est.ratio
        est.calibrate(100, 900)
        assertEquals(before, est.ratio, 0.0)
    }

    @Test
    fun `splits the page context from the message`() {
        val p = est.parts(user("a".repeat(40) + CONTEXT_MARKER + "b".repeat(80)))
        assertEquals(10, p.text)
        assertEquals(23, p.context)
    }

    @Test
    fun `formats token counts`() {
        assertEquals("950", formatTokens(950))
        assertEquals("128k", formatTokens(128000))
    }

    @Test
    fun `offers sizes up to the model's window`() {
        val o = contextOptions(200000, 128000)
        assertTrue(200000 in o)
        assertTrue(128000 in o)
        assertTrue(o.all { it <= 200000 })
        assertEquals(o.sorted(), o)
    }
}

class CompactionTest {
    private val est = TokenEstimator()
    private val messages = (1..6).flatMap { listOf(ChatMessage.User("q$it"), ChatMessage.Assistant("a".repeat(400))) }

    @Test
    fun `cuts at a question and keeps the last exchange`() {
        assertEquals(10, compactionCut(est, messages, 0, 0))
        val cut = compactionCut(est, messages, 0, 330)
        assertEquals("q4", (messages[cut] as ChatMessage.User).content)
        assertEquals(0, compactionCut(est, messages.take(2), 0, 0))
        assertEquals(10, compactionCut(est, messages, 10, 0))
    }

    @Test
    fun `the model gets the summary and what follows`() {
        val h = modelHistory(messages, Compaction("facts", 10, 0, 0))
        assertEquals(3, h.size)
        assertEquals("$SUMMARY_INTRO\nfacts", (h[0] as ChatMessage.User).content)
        assertEquals(messages, modelHistory(messages, null))
    }

    @Test
    fun `the transcript names tools and shortens results`() {
        val t = transcript(listOf(ChatMessage.User("q"), ChatMessage.Assistant("", listOf(ToolCall("1", "query", "{}"))), ChatMessage.Tool("1", "r".repeat(5000))))
        assertTrue(t.contains("[tool call query {}]"))
        assertTrue(t.length < 2000)
    }
}

class JsonTest {
    // Android's parser takes all of these, the one in these tests some.
    @Test
    fun `only real JSON passes`() {
        listOf(
            "{\"a\":\"line\nbreak\"}", "{'a':1}", "{a:1}", "{\"a\":1}{\"b\":2}", "{\"a\":1} and more", "{\"a\":1", "{\"a\":1,}", "[1,]", "{\"a\"=1}",
            "{\"a\":01}", "{\"a\":\"\\x\"}", "{\"a\":\"\\u12g4\"}", "{\"a\"}", "", "nul", "// note\n{}", "[1 2]",
        ).forEach { assertFalse(it, isJson(it)) }
        listOf(
            "{}", " { } ", "[]", "\"text\"", "null", "-1.5e+3", "{\"a\":[1,true,null,{\"b\":\"\\u00e9\\n\\\"\"}], \"c\" : 0}", "{\"a\":\"שלום\"}",
        ).forEach { assertTrue(it, isJson(it)) }
        assertFalse(isJson("[".repeat(5000)))
        assertTrue(isJson("{\"q\":\"${"x".repeat(200_000)}\"}"))
    }

    @Test
    fun `two calls in one or a broken string are not run`() {
        assertFalse(argumentsComplete("{\"a\":1}{\"b\":2}"))
        assertFalse(argumentsComplete("{\"expr\":\"up\n\"}"))
        assertFalse(argumentsComplete("[1]"))
        assertTrue(argumentsComplete(" {\"a\":1}\n"))
    }

    @Test
    fun `puts changes into a copy that changed elsewhere`() {
        fun o(s: String) = JSONObject(s)
        val merged = mergeChanges(
            base = o("""{"model":"a","contextSizes":{"a":1}}"""),
            mine = o("""{"model":"b","contextSizes":{"a":1,"b":2}}"""),
            theirs = o("""{"model":"a","effort":"high","contextSizes":{"a":5,"c":3}}"""),
        )
        assertEquals(sorted("""{"model":"b","effort":"high","contextSizes":{"a":5,"b":2,"c":3}}"""), sorted(merged.toString()))
    }
}

class RulesTest {
    @Test
    fun `a rule that starts with a bracket is still a rule`() {
        assertEquals(listOf("[prod] is the live server", "Be short"), parseRules("[prod] is the live server\nBe short").map { it.text })
    }

    @Test
    fun `puts changed rules into a list that changed elsewhere`() {
        val a = Rule("a", "A")
        val b = Rule("b", "B")
        val new = Rule("n", "New")
        val theirs = listOf(a, b.copy(text = "B2"), Rule("c", "C"))
        assertEquals(theirs + new, mergeRules(listOf(a, b), listOf(a, b, new), theirs))
        assertEquals(theirs.drop(1), mergeRules(listOf(a, b), listOf(b), theirs))
        assertEquals(listOf(a.copy(enabled = false)) + theirs.drop(1), mergeRules(listOf(a, b), listOf(a.copy(enabled = false), b), theirs))
        // Never seen before: nothing of theirs is taken away.
        assertEquals(theirs + new, mergeRules(emptyList(), listOf(new), theirs))
        assertEquals(theirs, mergeRules(listOf(a, b), listOf(a, b), theirs))
    }

    @Test
    fun `reads every stored format`() {
        assertEquals(listOf("a", "b"), parseRules("a\n\nb ").map { it.text })
        val saved = parseRules("""[{"id":"1","text":"x","enabled":false},{"text":"y"}]""")
        assertEquals(listOf(false, true), saved.map { it.enabled })
        assertEquals(saved, parseRules(rulesToJson(saved)))
        assertEquals("- y", rulesForPrompt(saved))
        assertTrue(parseRules(null).isEmpty())
    }
}

class FramesTest {
    @Test(timeout = 4_000)
    fun `a long table doesn't stop the app`() {
        val n = 60_000
        val names = List(n) { "host-$it" }
        val fields = listOf(
            Field("host", FieldKind.Text, emptyMap(), null, null, names),
            Field("count", FieldKind.Number, emptyMap(), null, null, List(n) { it.toDouble() }),
        )
        val series = ChartData(listOf(Frame(null, "A", fields))).series
        assertEquals("host-59999" to 59_999.0, series.last().let { it.name to it.last })
    }
}

class ToolFilterTest {
    private fun tool(name: String, hint: Boolean? = null) = McpTool(name, "", JSONObject(), hint)

    @Test
    fun `offers only tools that read`() {
        assertTrue(isReadOnlyTool(tool("get_dashboard_by_uid", true)))
        assertFalse(isReadOnlyTool(tool("update_dashboard", false)))
        assertFalse(isReadOnlyTool(tool("get_and_delete", false)))
        assertTrue(isReadOnlyTool(tool("query_sql", false)))
        assertTrue(isReadOnlyTool(tool("alerting_rules_read")))
        assertFalse(isReadOnlyTool(tool("create_folder")))
    }

    @Test
    fun `leaves out tools without their data source`() {
        val types = setOf("prometheus", "grafana-postgresql-datasource")
        assertTrue(isAvailable("query_prometheus", types, emptySet()))
        assertTrue(isAvailable("query_sql", types, emptySet()))
        assertFalse(isAvailable("query_loki_logs", types, emptySet()))
        assertFalse(isAvailable("list_incidents", types, emptySet()))
        assertTrue(isAvailable("list_datasources", emptySet(), emptySet()))
    }

    @Test
    fun `keeps a schema's required fields and definitions`() {
        val schema = JSONObject("""{"properties":{"a":{"type":"string"}},"required":["a"],"${'$'}defs":{"x":{}},"extra":1}""")
        val p = McpTool("t", "d", schema, true).definition().getJSONObject("function").getJSONObject("parameters")
        assertEquals("a", p.getJSONArray("required").getString(0))
        assertTrue(p.has("${'$'}defs"))
        assertFalse(p.has("extra"))
    }

    @Test
    fun `Prometheus of a cloud provider is Prometheus too`() {
        val types = setOf("grafana-amazonprometheus-datasource")
        assertTrue(isAvailable("query_prometheus", types, emptySet()))
        assertTrue(isAvailable("list_prometheus_metric_names", setOf("grafana-azureprometheus-datasource"), emptySet()))
        val args = JSONObject("""{"datasourceUid":"amp","queries":[{"expr":"up"}]}""")
        val spec = chartFromArgs(args, { types.single() }, java.time.Instant.EPOCH, java.time.ZoneOffset.UTC)
        val query = org.json.JSONArray(spec.queries).getJSONObject(0)
        assertTrue(query.getBoolean("range"))
        assertEquals("__auto", chartRequest(spec).getJSONArray("queries").getJSONObject(0).getString("legendFormat"))
    }
}
