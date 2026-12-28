package io.github.yogevm15.grafana.alerts

import io.github.yogevm15.grafana.alerts.data.LiveAlerts
import io.github.yogevm15.grafana.alerts.ui.list.RuleSearch
import io.github.yogevm15.grafana.alerts.ui.list.RuleStatus
import io.github.yogevm15.grafana.alerts.ui.list.status
import io.github.yogevm15.grafana.alerts.ui.rule.end
import io.github.yogevm15.grafana.assistant.TestSession
import io.github.yogevm15.grafana.dashboard.HOUR
import io.github.yogevm15.grafana.dashboard.NOW
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import io.github.yogevm15.grafana.dashboard.query.DataSources
import io.github.yogevm15.grafana.data.GrafanaSession
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Answers from a table instead of a network. */
private class FakeServer(private val session: GrafanaSession = TestSession("http://grafana.test/".toHttpUrl())) : GrafanaSession by session {
    override val baseUrl: HttpUrl = session.baseUrl
    /** By the start of the path; the longest that fits counts. */
    val answers = HashMap<String, (Request) -> Pair<Int, String>>()
    val asked = java.util.Collections.synchronizedList(ArrayList<String>())
    @Volatile var isOffline = false
    @Volatile var isExpired = false
    /** Starts of paths that never get an answer. */
    val hanging = java.util.Collections.synchronizedSet(HashSet<String>())
    /** By its own clock, when it tells. */
    @Volatile var time: (() -> Long)? = null

    operator fun set(path: String, body: String) { answers[path] = { 200 to body } }
    fun fail(path: String, status: Int, message: String = "no") { answers[path] = { status to """{"message":"$message"}""" } }
    fun count(path: String) = synchronized(asked) { asked.count { path in it } }

    override fun request(path: String): Request.Builder = Request.Builder().url(baseUrl.resolve(path)!!)

    override suspend fun open(request: Request): Response {
        val path = request.url.encodedPath.trimStart('/') + request.url.encodedQuery?.let { "?$it" }.orEmpty()
        asked += "${request.method} $path"
        if (isOffline) throw IOException("offline")
        if (synchronized(hanging) { hanging.any { path.startsWith(it) } }) kotlinx.coroutines.awaitCancellation()
        if (isExpired) throw io.github.yogevm15.grafana.data.UnauthorizedException("over")
        val (status, body) = answers.entries.filter { path.startsWith(it.key) }.maxByOrNull { it.key.length }?.value?.invoke(request) ?: (404 to """{"message":"Not found"}""")
        return Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status).message("x")
            .apply { time?.let { header("Date", okhttp3.Headers.Builder().set("Date", java.util.Date(it())).build()["Date"]!!) } }.body(body.toResponseBody("application/json".toMediaType())).build()
    }
}

private fun Request.json() = JSONObject(Buffer().also { body!!.writeTo(it) }.readUtf8())

@OptIn(ExperimentalCoroutinesApi::class)
class LiveAlertsTest {
    private val server = FakeServer()
    private val isInFront = MutableStateFlow(true)
    private var expired = 0

    private fun rule(uid: String, name: String = uid, more: String = "", state: String = "firing", instances: String = """{"state":"Alerting","activeAt":"2026-12-27T11:00:00Z","value":"1e+00","labels":{"pod":"a"}}""") =
        """{"uid":"$uid","name":"$name","state":"$state","health":"ok","type":"alerting","isPaused":false,"lastEvaluation":"2026-12-27T11:59:00Z","alerts":[$instances]$more}"""

    private fun groups(vararg rules: String, folder: String = "Shop", token: String? = null) =
        """{"data":{"groups":[{"name":"g","file":"$folder","folderUid":"${folder.lowercase()}","rules":[${rules.joinToString()}]}]${token?.let { ""","groupNextToken":"$it"""" }.orEmpty()}}}"""

    private fun source(uid: String, type: String, settings: String = "{}") = """"$uid name":{"uid":"$uid","name":"$uid name","type":"$type","jsonData":$settings,"meta":{"backend":true}}"""

    init {
        server["api/frontend/settings"] = """{"datasources":{${source("prom", "prometheus", """{"alertmanagerUid":"am"}""")},${source("loki", "loki")},${source("off", "prometheus", """{"manageAlerts":false}""")},
            ${source("sql", "mysql")},${source("am", "alertmanager")},"-- Grafana --":{"name":"-- Grafana --","uid":"grafana","type":"datasource"}}}"""
        server["api/prometheus/grafana/api/v1/rules"] = groups(rule("b"), rule("a", state = "pending", instances = ""))
        server["api/prometheus/prom/api/v1/rules"] = groups("""{"name":"Down","query":"up == 0","state":"firing","type":"alerting","alerts":[{"state":"firing","value":"0e+00","labels":{"alertname":"Down","job":"x"}}]}""", folder = "file")
        server["api/alertmanager/grafana/api/v2/silences"] = "[]"
        server["api/alertmanager/am/api/v2/silences"] =
            """[{"id":"s","status":{"state":"active"},"startsAt":"2026-12-27T11:00:00Z","endsAt":"2026-12-27T13:00:00Z","matchers":[{"name":"alertname","value":"Down"}]}]"""
        server["api/access-control/user/permissions"] = """{"alert.silences:create":["folders:*"],"alert.rules:write":["folders:uid:shop"],"alert.instances.external:write":["datasources:*"]}"""
    }

    private fun TestScope.alerts(work: CoroutineDispatcher? = null, /** How far the phone's clock is off. */ error: () -> Long = { 0 }): LiveAlerts {
        val rest = GrafanaRest(server)
        val main = StandardTestDispatcher(testScheduler)
        return LiveAlerts(
            rest, CoroutineScope(backgroundScope.coroutineContext + main), isInFront, { expired++ }, { DataSources.parse(rest.getObject("api/frontend/settings")) },
            { NOW + currentTime + error() }, work ?: main, { nodes, condition, nameOf -> nodes.map { RuleQuery(it.refId, nameOf(it.dataSource), it.refId, it.refId == condition) } },
        )
    }

    /** Requests run on real threads, all else on virtual time. */
    private fun TestScope.until(what: String, isSo: () -> Boolean) {
        repeat(1000) {
            runCurrent()
            if (isSo()) return
            Thread.sleep(3)
        }
        throw AssertionError("Never: $what, after ${server.asked}")
    }

    private fun TestScope.pass(ms: Long) {
        repeat(5) { runCurrent(); Thread.sleep(3) }
        advanceTimeBy(ms)
        runCurrent()
    }

    private fun TestScope.watch(live: AlertsController): Job = backgroundScope.launch(StandardTestDispatcher(testScheduler)) { live.state.collect {} }
    private fun TestScope.watch(live: AlertsController, id: RuleId): Job = backgroundScope.launch(StandardTestDispatcher(testScheduler)) { live.rule(id).collect {} }
    private fun TestScope.loaded(live: LiveAlerts) = until("loaded") { live.state.value.let { it.loadedAt > 0 && !it.isLoading } }

    @Test fun `loads all rules while someone looks`() = runTest {
        val live = alerts()
        pass(60_000)
        assertEquals(emptyList<String>(), server.asked.toList())
        val job = watch(live)
        loaded(live)
        val state = live.state.value
        assertEquals(listOf("b", "a", "Down"), state.rules!!.map { it.name })
        assertEquals(listOf(true, true, false), state.rules!!.map { it.canBePaused })
        assertTrue(state.canSilence && state.canPause && state.rules!!.all { it.canBeSilenced })
        // Grafana's silences don't count for the alerts of data sources, but those of their Alertmanager do.
        assertTrue(state.rules!![2].isSilenced)
        assertEquals("s", state.silences.single().id)
        // A Loki without a ruler isn't worth a word, and what is switched off isn't even asked.
        assertEquals(emptyList<Any>(), state.brokenSources)
        assertEquals(0, server.count("prometheus/off") + server.count("prometheus/sql"))
        assertEquals(1, server.count("prometheus/grafana"))
        pass(31_500)
        until("again") { server.count("prometheus/grafana") == 2 }
        loaded(live)
        assertEquals(1, server.count("permissions"))
        isInFront.value = false
        pass(200_000)
        assertEquals(2, server.count("prometheus/grafana"))
        isInFront.value = true
        until("back") { server.count("prometheus/grafana") == 3 }
        loaded(live)
        job.cancel()
        pass(200_000)
        assertEquals(3, server.count("prometheus/grafana"))
    }

    @Test fun `keeps old rules when something fails, and says so`() = runTest {
        val live = alerts()
        watch(live)
        loaded(live)
        val seen = java.util.concurrent.CountDownLatch(1)
        server.answers["api/prometheus/grafana/api/v1/rules"] = { seen.await(); 500 to """{"message":"database is locked"}""" }
        server.fail("api/prometheus/prom/api/v1/rules", 502, "")
        live.refresh()
        until("refreshing") { live.state.value.isRefreshing }
        seen.countDown()
        until("failed") { live.state.value.problem != null && !live.state.value.isLoading }
        assertEquals(AlertsProblem.Failed("database is locked"), live.state.value.problem)
        assertFalse(live.state.value.isRefreshing)
        assertEquals(3, live.state.value.rules!!.size)
        assertEquals(listOf("prom name"), live.state.value.brokenSources.map { it.first.name })
        server.isOffline = true
        live.refresh()
        until("offline") { live.state.value.problem == AlertsProblem.Offline }
        server.isOffline = false
        server.fail("api/prometheus/grafana/api/v1/rules", 403)
        live.refresh()
        until("not allowed") { live.state.value.problem == AlertsProblem.NotAllowed }
        // Alerting is off in Grafana.
        server.fail("api/prometheus/grafana/api/v1/rules", 404)
        live.refresh()
        until("gone") { live.state.value.problem == null && live.state.value.rules!!.size == 1 }
        assertEquals(0, expired)
        server.isExpired = true
        live.refresh()
        until("expired") { expired == 1 }
        pass(100_000)
        assertEquals(1, expired)
        assertFalse(live.state.value.isLoading)
    }

    @Test fun `a slow data source keeps nobody waiting`() = runTest {
        val gate = java.util.concurrent.CountDownLatch(1)
        val answer = server.answers.getValue("api/prometheus/prom/api/v1/rules")
        server.answers["api/prometheus/prom/api/v1/rules"] = { gate.await(); answer(it) }
        val live = alerts()
        watch(live)
        until("first ones") { live.state.value.rules?.size == 2 }
        assertTrue(live.state.value.isLoading)
        assertFalse(live.state.value.isRefreshing)
        gate.countDown()
        until("all") { live.state.value.rules?.size == 3 }
    }

    @Test fun `reads thousands of rules in parts`() = runTest {
        server.answers["api/prometheus/grafana/api/v1/rules"] = { request ->
            val token = request.url.queryParameter("group_next_token")?.toInt() ?: 0
            assertEquals("200", request.url.queryParameter("group_limit"))
            200 to groups(*Array(100) { rule("r${token * 100 + it}") }, token = (token + 1).toString().takeIf { token < 4 })
        }
        val live = alerts()
        watch(live)
        loaded(live)
        assertEquals(501, live.state.value.rules!!.size)
    }

    @Test fun `asks Grafana 8 for the rules of a data source by its number`() = runTest {
        server["api/frontend/settings"] = """{"datasources":{"P":{"id":7,"uid":"prom","name":"P","type":"prometheus","meta":{"backend":true}}}}"""
        server["api/prometheus/7/api/v1/rules"] = groups(down("Disk"))
        server.fail("api/prometheus/prom/api/v1/rules", 400, "invalid recipient (datasource) identifier format. Only integer is expected")
        val live = alerts()
        watch(live)
        loaded(live)
        until("the rule") { live.state.value.rules.orEmpty().any { it.name == "Disk" } }
        assertEquals(emptyList<Any>(), live.state.value.brokenSources)
    }

    @Test fun `older servers say more in their listing`() = runTest {
        server["api/prometheus/grafana/api/v1/rules"] = """{"data":{"groups":[{"name":"g","file":"Shop","rules":[{"name":"One","state":"firing","health":"ok","type":"alerting","alerts":[{"state":"Alerting","labels":{}}]},
            {"name":"Two","state":"inactive","health":"ok","type":"alerting","alerts":[]}]}]}}"""
        server["api/ruler/grafana/api/v1/rules"] = """{"Shop":[{"name":"g","rules":[{"grafana_alert":{"uid":"1","title":"One","namespace_uid":"shop","provenance":"file","data":[]}},{"grafana_alert":{"uid":"2","title":"Two","namespace_uid":"shop","is_paused":true,"data":[]}}]}]}"""
        val live = alerts()
        watch(live)
        loaded(live)
        val rules = live.state.value.rules!!.take(2)
        assertEquals(listOf(RuleId("grafana", "1") to RuleState.FIRING, RuleId("grafana", "2") to RuleState.PAUSED), rules.map { it.id to it.state })
        assertEquals(listOf(false, true), rules.map { it.canBePaused })
        assertEquals("shop", rules[0].folderUid)
    }

    @Test fun `silences show at once and can be changed and ended`() = runTest {
        var sent: JSONObject? = null
        val live = alerts()
        watch(live)
        loaded(live)
        server.answers["api/alertmanager/grafana/api/v2/silences"] = { r -> if (r.method == "GET") 200 to "[]" else { sent = r.json(); 202 to """{"silenceID":"new"}""" } }
        var done: Pair<AlertsProblem?, Int>? = null
        fun act(times: Int, what: suspend () -> AlertsProblem?) = backgroundScope.launch { done = what() to times }
        fun quiet() = live.state.value.rules!![0].instances[0].silencedBy
        act(1) { live.silence(listOf(LabelMatcher("pod", "a|b", isRegex = true)), 3600_000, "Deploy", RuleId("grafana", "b")) }
        until("silenced") { done?.second == 1 }
        assertNull(done!!.first)
        assertEquals("""__alert_rule_uid__:b pod:a|b""", sent!!.getJSONArray("matchers").let { m -> (0 until m.length()).joinToString(" ") { m.getJSONObject(it).run { getString("name") + ":" + getString("value") } } })
        assertEquals("demo", sent!!.getString("createdBy"))
        assertTrue(sent!!.getString("endsAt").startsWith("2026-12-27T13:00"))
        assertEquals(listOf("new"), quiet())
        act(2) { live.silence(listOf(LabelMatcher("pod", "a")), 7200_000, "Longer", RuleId("grafana", "b"), replaces = "new") }
        until("changed") { done?.second == 2 }
        assertEquals("new", sent!!.getString("id"))
        assertEquals("Longer", live.state.value.silences.single { it.id == "new" }.comment)
        server.fail("api/alertmanager/grafana/api/v2/silence/new", 403)
        act(3) { live.endSilence("new") }
        until("refused") { done?.second == 3 }
        assertEquals(AlertsProblem.NotAllowed, done!!.first)
        assertEquals(listOf("new"), quiet())
        server["api/alertmanager/grafana/api/v2/silence/new"] = "{}"
        act(4) { live.endSilence("new") }
        until("ended") { done?.second == 4 }
        assertEquals(emptyList<String>(), quiet())
        // One of a data source goes to its own Alertmanager.
        server.answers["api/alertmanager/am/api/v2/silences"] = { 202 to """{"silenceID":"out"}""" }
        act(5) { live.silence(listOf(LabelMatcher("alertname", "Down")), 1000, "", RuleId("prom", null, "file", "g", "Down")) }
        until("outside") { done?.second == 5 }
        assertNull(done!!.first)
        assertEquals(1, server.count("POST api/alertmanager/am/api/v2/silences"))
    }

    @Test fun `a silence that starts later ends when it was said, and comes back as it was`() = runTest {
        var sent: JSONObject? = null
        server.answers["api/alertmanager/grafana/api/v2/silences"] = { r ->
            if (r.method != "GET") { sent = r.json(); 202 to """{"silenceID":"new"}""" }
            else 200 to """[{"id":"later","status":{"state":"pending"},"startsAt":"2026-12-27T18:00:00Z","endsAt":"2026-12-27T20:00:00Z","comment":"Night","matchers":[{"name":"__alert_rule_uid__","value":"b"}]}]"""
        }
        server["api/alertmanager/grafana/api/v2/silence/later"] = "{}"
        val live = alerts()
        watch(live)
        loaded(live)
        val later = live.state.value.silences.single { it.id == "later" }
        assertTrue(later.isPending)
        fun change(durationMs: Long) {
            sent = null
            backgroundScope.launch { live.silence(later.matchers, durationMs, "Night", RuleId("grafana", "b"), replaces = "later") }
            until("sent") { sent != null }
        }
        change(later.endsAt - NOW)
        assertEquals("2026-12-27T18:00:00Z 2026-12-27T20:00:00Z", sent!!.getString("startsAt") + " " + sent!!.getString("endsAt"))
        change(HOUR)
        assertTrue("one that would end before it starts, starts now", sent!!.getString("startsAt").startsWith("2026-12-27T12:00"))
        assertTrue(sent!!.getString("endsAt").startsWith("2026-12-27T13:00"))

        sent = null
        backgroundScope.launch { live.end(later) { NOW }.second!!.invoke() }
        until("undone") { sent != null }
        assertEquals("2026-12-27T18:00:00Z", sent!!.getString("startsAt"))
        assertEquals("2026-12-27T20:00:00Z", java.time.Instant.parse(sent!!.getString("endsAt")).truncatedTo(java.time.temporal.ChronoUnit.MINUTES).toString())
    }

    @Test fun `silenced trouble with the data is taken care of too`() = runTest {
        server["api/prometheus/grafana/api/v1/rules"] = groups(
            rule("b", instances = """{"state":"NoData","activeAt":"2026-12-27T11:00:00Z","value":"","labels":{}}""", state = "inactive"),
            rule("a", instances = """{"state":"Error","activeAt":"2026-12-27T11:00:00Z","value":"","labels":{}}""", state = "inactive"),
        )
        server["api/alertmanager/grafana/api/v2/silences"] =
            """[{"id":"s1","status":{"state":"active"},"startsAt":"2026-12-27T11:00:00Z","endsAt":"2026-12-27T13:00:00Z","matchers":[{"name":"__alert_rule_uid__","value":"b"}]}]"""
        val live = alerts()
        watch(live)
        loaded(live)
        val rules = live.state.value.rules!!.filter { it.source.isGrafana }.associateBy { it.id.uid }
        assertEquals(RuleState.NO_DATA to RuleStatus.SILENCED, rules["b"]!!.let { it.state to it.status })
        assertEquals(RuleState.ERROR to RuleStatus.ERROR, rules["a"]!!.let { it.state to it.status })
        assertTrue("still found by its state", RuleSearch("state:nodata").matches(rules["b"]!!) && RuleSearch("health:nodata").matches(rules["b"]!!))
    }

    @Test fun `old rules don't pass for new ones when the server fails`() = runTest {
        val live = alerts()
        watch(live)
        loaded(live)
        val loadedAt = live.state.value.loadedAt
        server.fail("api/prometheus/grafana/api/v1/rules", 500)
        pass(31_000)
        until("failed") { live.state.value.let { it.problem != null && !it.isLoading } }
        assertEquals(loadedAt, live.state.value.loadedAt)
        val asked = server.count("api/prometheus/grafana/api/v1/rules")
        pass(5_000)
        assertEquals("not again and again", asked, server.count("api/prometheus/grafana/api/v1/rules"))
        server["api/prometheus/grafana/api/v1/rules"] = groups(rule("b"))
        pass(31_000)
        until("back") { live.state.value.let { it.problem == null && !it.isLoading } }
        assertTrue(live.state.value.loadedAt > loadedAt)
    }

    @Test fun `loads at once for someone who comes back after leaving too early`() = runTest {
        val mayAnswer = java.util.concurrent.CountDownLatch(1)
        val answer = server.answers.getValue("api/prometheus/grafana/api/v1/rules")
        server.answers["api/prometheus/grafana/api/v1/rules"] = { mayAnswer.await(); answer(it) }
        val live = alerts()
        val job = watch(live)
        until("asked") { server.count("api/prometheus/grafana/api/v1/rules") > 0 }
        job.cancel()
        runCurrent()
        mayAnswer.countDown()
        until("stopped") { !live.state.value.isLoading }
        assertNull(live.state.value.rules)
        watch(live)
        // Without any time passing.
        until("rules") { live.state.value.rules != null }
    }

    @Test fun `goes on loading after the phone's clock was set back`() = runTest {
        var error = 5 * HOUR
        val live = alerts { error }
        watch(live)
        loaded(live)
        val asked = server.count("api/prometheus/grafana/api/v1/rules")
        error = 0
        pass(62_000)
        until("loaded again") { server.count("api/prometheus/grafana/api/v1/rules") > asked }
    }

    @Test fun `a silence works also when the phone's clock is wrong`() = runTest {
        for (error in listOf(5 * HOUR, -5 * HOUR)) {
            val start = currentTime
            server.time = { NOW + currentTime }
            var sent: JSONObject? = null
            server.answers["api/alertmanager/grafana/api/v2/silences"] = { r ->
                if (r.method != "GET") { sent = r.json(); 202 to """{"silenceID":"new"}""" }
                else 200 to (sent?.let { """[{"id":"new","status":{"state":"active"},"startsAt":"${it.getString("startsAt")}","endsAt":"${it.getString("endsAt")}","matchers":${it.getJSONArray("matchers")}}]""" } ?: "[]")
            }
            val live = alerts { error }
            val job = watch(live)
            loaded(live)
            backgroundScope.launch { live.silence(listOf(LabelMatcher("pod", "a")), HOUR, "Deploy", RuleId("grafana", "b")) }
            until("sent") { sent != null }
            assertEquals(NOW + start, java.time.Instant.parse(sent!!.getString("startsAt")).toEpochMilli(), 60_000)
            assertEquals(NOW + start + HOUR, java.time.Instant.parse(sent!!.getString("endsAt")).toEpochMilli(), 60_000)
            // It shows after the next load as well, with an end by the clock that the user looks at.
            pass(31_000)
            until("loaded again") { !live.state.value.isLoading && live.state.value.silences.isNotEmpty() }
            val shown = live.state.value.silences.single { it.id == "new" }
            assertEquals(NOW + start + error + HOUR, shown.endsAt, 60_000)
            assertEquals(listOf("new"), live.state.value.rules!![0].instances[0].silencedBy)
            job.cancel()
            live.close()
        }
    }

    private fun assertEquals(expected: Long, actual: Long, tolerance: Long) = assertTrue("$expected, not $actual", kotlin.math.abs(expected - actual) <= tolerance)

    @Test fun `pausing changes nothing else`() = runTest {
        val written = { paused: Boolean -> """{"shop":[{"name":"g","interval":"1m","rules":[{"for":"5m","x":1.5,"grafana_alert":{"uid":"a","title":"a","rule_group":"g","namespace_uid":"shop","is_paused":false,"data":[]}},
            {"for":"1m","labels":{"l":"m"},"grafana_alert":{"uid":"b","title":"b","rule_group":"g","namespace_uid":"shop","is_paused":$paused,"data":[{"refId":"A"}],"unknown":{"kept":[1,null]}}}]},{"name":"other","rules":[]}]}""" }
        var isPaused = false
        var isStubborn = false
        var sent: JSONObject? = null
        server.answers["api/ruler/grafana/api/v1/rules"] = { r ->
            if (r.method == "GET") 200 to written(isPaused) else {
                sent = r.json()
                if (!isStubborn) isPaused = !isPaused
                202 to "{}"
            }
        }
        val live = alerts()
        watch(live)
        loaded(live)
        var done: AlertsProblem? = AlertsProblem.Offline
        fun state() = live.state.value.rules!!.first { it.name == "b" }.state
        backgroundScope.launch { done = live.setPaused(RuleId("grafana", "b"), true) }
        // Before the server has answered.
        until("shown") { state() == RuleState.PAUSED }
        until("paused") { done == null }
        assertEquals(1, server.count("POST api/ruler/grafana/api/v1/rules/shop"))
        val expected = JSONObject(written(true)).getJSONArray("shop").getJSONObject(0)
        assertEquals(expected.toString(), sent.toString())
        assertEquals(RuleState.PAUSED, state())
        // An answer that comes later counts.
        live.refresh()
        until("corrected") { state() == RuleState.FIRING }
        loaded(live)
        isStubborn = true
        backgroundScope.launch { done = live.setPaused(RuleId("grafana", "b"), false) }
        until("no change") { done is AlertsProblem.Failed }
        server["api/ruler/grafana/api/v1/rule/b"] = """{"grafana_alert":{"uid":"b","title":"b","provenance":"file"}}"""
        backgroundScope.launch { done = live.setPaused(RuleId("grafana", "b"), true) }
        until("provisioned") { done == AlertsProblem.NotAllowed }
        assertEquals(RuleState.FIRING, state())
        assertEquals(2, server.count("POST"))
    }

    @Test fun `one rule of a link by itself`() = runTest {
        server["api/prometheus/grafana/api/v1/rules?rule_uid=b"] =
            groups(rule("b", more = ""","annotations":{"__dashboardUid__":"d1","__panelId__":"4","runbook_url":"https://r"}"""))
        server["api/ruler/grafana/api/v1/rule/b"] = """{"for":"5m","keep_firing_for":"2m","grafana_alert":{"uid":"b","title":"b","condition":"C","no_data_state":"OK","exec_err_state":"Error","updated":"2026-12-01T00:00:00Z",
            "updated_by":{"name":"dana"},"notification_settings":{"receiver":"ops"},"data":[{"refId":"A","datasourceUid":"prom","relativeTimeRange":{"from":600,"to":0},"model":{"expr":"up"}},
            {"refId":"B","datasourceUid":"__expr__","model":{"type":"reduce","expression":"A","reducer":"last"}},{"refId":"C","datasourceUid":"__expr__","model":{"type":"threshold","expression":"B","conditions":[{"evaluator":{"type":"gt","params":[5]}}]}}]}}"""
        server["api/v1/rules/history"] = """{"schema":{"fields":[{"name":"time"},{"name":"text"},{"name":"prev"},{"name":"next"},{"name":"data"}]},"data":{"values":[[],[],[],[],[]]}}"""
        server["api/annotations"] = """[{"alertUID":"b","newState":"Alerting","prevState":"Normal","time":1798300000000,"text":"b {pod=a} - B=1"}]"""
        server["api/search"] = """[{"uid":"d1","title":"Shop"}]"""
        server["api/ds/query"] = """{"results":{"A":{"frames":[{"schema":{"refId":"A","fields":[{"name":"Time","type":"time"},{"name":"Value","type":"number","labels":{"pod":"a"}}]},"data":{"values":[[${NOW - 60_000},$NOW],[3,7.5]]}}]}}}"""
        val live = alerts()
        val id = RuleId("grafana", "b")
        assertEquals(RuleDetailsState(isLoading = true), live.rule(id).value)
        val job = watch(live, id)
        fun page() = live.rule(id).value
        until("loaded") { !page().isLoading && page().details?.history != null }
        val details = page().details!!
        assertNull(page().problem)
        assertEquals("b", page().rule!!.name)
        // The reading, not whether it's too high.
        assertEquals("7.5", page().rule!!.instances[0].value)
        assertEquals(RuleDetails.Link("d1", 4, "Shop"), details.dashboard)
        assertEquals(listOf("ops", "dana", "OK", "C", "https://r"), listOf(details.contactPoint, details.updatedBy, details.noDataState, details.condition, details.runbookUrl))
        assertEquals(120_000L, details.keepFiringMs)
        assertEquals(mapOf("pod" to "a"), details.history!!.single().labels)
        assertEquals(listOf("A", "B", "C"), details.queries.map { it.refId })
        assertEquals(5.0, details.chart!!.fieldConfig.defaults.thresholds!!.steps[1].value, 0.0)
        assertEquals(2, details.chartState!!.frames!!.single().rows)
        // The list wasn't needed, and isn't there.
        assertNull(live.state.value.rules)
        assertEquals(0, server.count("group_limit"))
        pass(31_500)
        until("again") { server.count("rule_uid=b") == 2 && server.count("ds/query") == 2 && !page().isLoading }
        assertEquals(1, server.count("ruler/grafana/api/v1/rule/b"))
        assertEquals(1, server.count("api/search"))
        assertNotNull(page().details!!.chart)
        job.cancel()
        pass(100_000)
        assertEquals(2, server.count("rule_uid=b"))
    }

    @Test fun `a rule of a data source by the names in a link`() = runTest {
        val live = alerts()
        val id = RuleId("prom name", null, "file", "g", "Down")
        watch(live, id)
        until("loaded") { live.rule(id).value.let { !it.isLoading && it.details != null } }
        val state = live.rule(id).value
        assertEquals(RuleId("prom", null, "file", "g", "Down"), state.rule!!.id)
        assertEquals("0", state.rule!!.instances[0].value)
        assertEquals(listOf(RuleQuery("A", "prom name", "up == 0", true)), state.details!!.queries)
        assertEquals("up", state.details!!.chart!!.queries.single().model.getString("expr"))
        // The data didn't come, which the chart says itself.
        assertNotNull(state.details!!.chartState!!.problem)
        assertNull(state.details!!.history)
    }

    @Test fun `a rule that isn't there`() = runTest {
        val live = alerts()
        val id = RuleId("grafana", "nope")
        watch(live, id)
        until("said") { live.rule(id).value.let { !it.isLoading } }
        assertTrue(live.rule(id).value.problem is AlertsProblem.Failed)
        assertNull(live.rule(id).value.rule)
        assertNull(live.rule(id).value.details)
        server.isOffline = true
        live.refresh()
        until("offline") { live.rule(id).value.problem == AlertsProblem.Offline }
    }

    // What fires in data sources, without the list

    private fun TestScope.watchOutside(live: LiveAlerts): Job = backgroundScope.launch(StandardTestDispatcher(testScheduler)) { live.outside.collect {} }
    private fun LiveAlerts.firing() = outside.value.firing.map { it.name }
    private fun down(name: String = "Down") =
        """{"name":"$name","query":"up == 0","state":"firing","type":"alerting","alerts":[{"state":"firing","activeAt":"2026-12-27T11:00:00Z","value":"0e+00","labels":{"alertname":"$name","job":"x"}}]}"""

    @Test fun `tells what fires in data sources, but not what is silenced there`() = runTest {
        server["api/prometheus/loki/api/v1/rules"] = groups(down("Errors"), """{"name":"Calm","state":"inactive","type":"alerting","alerts":[]}""")
        val live = alerts()
        watchOutside(live)
        until("all are read") { live.outside.value.isComplete }
        assertEquals("Down is silenced in its own Alertmanager", listOf("Errors"), live.firing())
        assertFalse(live.outside.value.isMissing)
        assertEquals("Grafana's own are read elsewhere", 0, server.count("api/prometheus/grafana"))
        assertNull(live.state.value.rules)
        server["api/alertmanager/am/api/v2/silences"] = "[]"
        live.refreshOutside()
        until("no longer silenced") { live.firing().toSet() == setOf("Down", "Errors") }
    }

    @Test fun `never seems quiet just before the news arrive`() = runTest {
        server["api/alertmanager/am/api/v2/silences"] = "[]"
        server["api/prometheus/loki/api/v1/rules"] = groups(down("Errors"))
        // Putting the list together takes a while, in which other sources answer.
        val slow = object : CoroutineDispatcher() {
            override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) {
                backgroundScope.launch { delay(50); block.run() }
            }
        }
        val live = alerts(slow)
        val seen = ArrayList<OutsideAlerts>()
        backgroundScope.launch(StandardTestDispatcher(testScheduler)) { live.outside.collect { seen += it } }
        repeat(200) { pass(10) }
        assertEquals(setOf("Down", "Errors"), live.firing().toSet())
        assertTrue(live.outside.value.isComplete)
        assertEquals(emptyList<OutsideAlerts>(), seen.filter { it.isComplete && it.firing.size < 2 })
    }

    @Test fun `what another alert inhibits is quiet on both screens`() = runTest {
        server["api/alertmanager/am/api/v2/silences"] = "[]"
        server["api/alertmanager/am/api/v2/alerts?active=false&silenced=false&inhibited=true"] =
            """[{"labels":{"alertname":"Down","job":"x","cluster":"added by the server"},"status":{"state":"suppressed","inhibitedBy":["f"],"silencedBy":[]}}]"""
        val live = alerts()
        val job = watchOutside(live)
        until("read") { live.outside.value.isComplete }
        assertEquals(emptyList<String>(), live.firing())
        job.cancel()
        watch(live)
        loaded(live)
        assertEquals(RuleStatus.SILENCED, live.state.value.rules!!.single { it.name == "Down" }.status)
    }

    @Test fun `a source that hangs holds nobody up, and is told of in the end`() = runTest {
        server["api/alertmanager/am/api/v2/silences"] = "[]"
        server.hanging += "api/prometheus/loki"
        val live = alerts()
        watchOutside(live)
        until("the other one") { live.firing() == listOf("Down") }
        assertFalse(live.outside.value.isComplete)
        pass(21_000)
        until("given up") { live.outside.value.run { isComplete && isMissing } }
        assertEquals(listOf("Down"), live.firing())
    }

    @Test fun `a source that fails is told of, one without rules is not`() = runTest {
        server.fail("api/prometheus/loki/api/v1/rules", 404)
        val live = alerts()
        watchOutside(live)
        until("read") { live.outside.value.isComplete }
        assertFalse(live.outside.value.isMissing)
        server.fail("api/prometheus/loki/api/v1/rules", 502)
        live.refreshOutside()
        until("failed") { live.outside.value.isMissing }
        assertEquals(emptyList<String>(), live.firing())
        server.answers.remove("api/frontend/settings")
        val other = alerts()
        watchOutside(other)
        until("nobody knows which there are") { other.outside.value.run { isComplete && isMissing } }
    }

    @Test fun `sources are asked again only when that is due, and only in front`() = runTest {
        val live = alerts()
        val list = watch(live)
        loaded(live)
        list.cancel()
        val asked = server.count("api/prometheus/prom")
        var home = watchOutside(live)
        until("known from the list") { live.outside.value.isComplete }
        home.cancel()
        pass(10_000)
        home = watchOutside(live)
        pass(5_000)
        assertEquals("coming back soon", asked, server.count("api/prometheus/prom"))
        isInFront.value = false
        pass(600_000)
        assertEquals("in the background", asked, server.count("api/prometheus/prom"))
        isInFront.value = true
        until("due") { server.count("api/prometheus/prom") == asked + 1 }
        home.cancel()
    }

    @Test fun `the end of the session is noticed while sources are asked`() = runTest {
        val live = alerts()
        server.isExpired = true
        watchOutside(live)
        until("told") { expired == 1 }
        pass(120_000)
        assertEquals("once", 1, expired)
        assertFalse(live.outside.value.isComplete)
    }
}
