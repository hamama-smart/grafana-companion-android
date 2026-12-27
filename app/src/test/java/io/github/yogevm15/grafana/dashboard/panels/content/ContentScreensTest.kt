package io.github.yogevm15.grafana.dashboard.panels.content

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.assistant.TEST_USER
import io.github.yogevm15.grafana.dashboard.HOUR
import io.github.yogevm15.grafana.dashboard.Look
import io.github.yogevm15.grafana.dashboard.NOW
import io.github.yogevm15.grafana.dashboard.Themed
import io.github.yogevm15.grafana.dashboard.field.ResolvedLink
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import io.github.yogevm15.grafana.dashboard.panel
import io.github.yogevm15.grafana.dashboard.panels.PANEL_TYPES
import io.github.yogevm15.grafana.dashboard.panels.PanelHost
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import io.github.yogevm15.grafana.dashboard.props
import io.github.yogevm15.grafana.dashboard.save
import io.github.yogevm15.grafana.dashboard.texts
import io.github.yogevm15.grafana.dashboard.vars.Interpolator
import io.github.yogevm15.grafana.dashboard.vars.ScopedVar
import io.github.yogevm15.grafana.data.GrafanaSession
import java.io.File
import java.io.IOException
import java.time.Instant
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

private const val PHONE = "w411dp-h891dp-xhdpi"
private const val TABLET = "w1280dp-h800dp-land-mdpi"

/** Answers by the start of the path, and remembers what was asked and opened. */
private class FakeHost(private vararg val answers: Pair<String, String?>) : PanelHost {
    val asked = mutableListOf<String>()
    val opened = mutableListOf<String>()
    var code = 200
    var isOffline = false
    var zoomed: Pair<Long, Long>? = null

    override val rest = GrafanaRest(object : GrafanaSession {
        override val baseUrl = "http://grafana.test/sub/".toHttpUrl()
        override val user = TEST_USER
        override suspend fun open(request: Request): Response {
            val path = request.url.encodedPath.removePrefix("/sub/") + request.url.encodedQuery?.let { "?$it" }.orEmpty()
            synchronized(asked) { asked += path }
            val body = answers.firstOrNull { path.startsWith(it.first) && !isOffline }?.second ?: throw IOException("offline")
            return Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("").body(body.toResponseBody()).build()
        }
    })

    override fun openLinks(title: String, links: List<ResolvedLink>) { opened += links.map { it.url } }
    override fun openUrl(url: String) { opened += url }
    override fun openDashboard(uid: String, title: String?) { opened += uid }
    override fun zoom(from: Long, to: Long) { zoomed = from to to }
}

private object Filled : Interpolator {
    override fun replace(text: String, scoped: Map<String, ScopedVar>, format: String?) =
        text.replace("\${__dashboard.uid}", "abc").replace("\${__url_time_range}", "from=now-6h&to=now").replace("\${__all_variables}", "var-host=a").replace("\$env", "production")
}

private fun ago(minutes: Int) = System.currentTimeMillis() - minutes * 60_000L

private val DASHBOARDS = """[
 {"uid":"c","title":"Payments overview","folderTitle":"Production","isStarred":true,"tags":["prod"]},
 {"uid":"a","title":"Kubernetes / Compute resources / Namespace (Pods) with quite a long name to wrap","folderTitle":"Infrastructure","isStarred":true},
 {"uid":"b","title":"API latency","isStarred":true}]"""

private val ANNOTATIONS get() = """[
 {"id":1,"time":${ago(12)},"timeEnd":${ago(4)},"text":"Deployed <b>checkout v2.41.0</b> to eu-west-1","tags":["deploy","checkout"],"login":"maya","dashboardUID":"abc"},
 {"id":2,"time":${ago(95)},"text":"High error rate on checkout","alertName":"High error rate on checkout","newState":"Alerting","tags":[],"login":"","dashboardUID":"abc","panelId":4},
 {"id":3,"time":${ago(60 * 26)},"text":"Moved the primary database to larger machines. Expect slower queries until the caches are warm again, and a short read-only window around midnight.","tags":["maintenance","database","postgres","eu-west-1"],"login":"admin","dashboardUID":"xyz"},
 {"id":4,"time":${ago(60 * 24 * 40)},"text":"","tags":[],"newState":"Normal","alertName":"Disk almost full"}]"""

private val HTTP_LINE = "level=%s ts=2026-12-27T11:59:%02d.123Z caller=http.go:173 msg=\"Request completed\" method=GET path=/api/datasources/proxy/152/api/prom/label status=%d duration=%dms"

/** Lines of several kinds, newest first. */
private fun logs(count: Int = 40): Frame {
    val lines = List(count) { i ->
        when (i % 9) {
            1 -> HTTP_LINE.format("error", 59 - i % 60, 502, 1203)
            2 -> """{"level":"warn","msg":"Slow query","query":"SELECT * FROM orders WHERE customer_id = $1","took_ms":4821,"user":{"id":7,"org":"acme"},"tags":["db","slow"]}"""
            3 -> "\u001B[32m✓\u001B[0m \u001B[1mcheckout\u001B[0m passed in \u001B[33m1.24s\u001B[0m \u001B[90m(cached)\u001B[0m"
            4 -> "java.lang.IllegalStateException: Connection pool is closed\n\tat com.acme.db.Pool.borrow(Pool.java:118)\n\tat com.acme.orders.OrderService.load(OrderService.java:64)\n\tat java.base/java.lang.Thread.run(Thread.java:1583)"
            5 -> "DEBUG cache miss for key session:8f3a"
            6 -> "[CRITICAL] payment provider unreachable, giving up after 5 attempts"
            else -> HTTP_LINE.format("info", 59 - i % 60, 200, 12 + i)
        }
    }
    val levels = listOf("info", "error", "warn", "info", "error", "debug", "critical", "info", "info")
    return Frame(
        null, "A",
        listOf(
            Field("labels", FieldType.OTHER, List(count) { JSONObject("""{"app":"checkout","cluster":"eu-west-1","pod":"checkout-7d9f6b-${it % 3}","level":"${levels[it % 9]}"}""") }),
            Field("timestamp", FieldType.TIME, List(count) { NOW - it * 7_350L }),
            Field("body", FieldType.STRING, lines),
            Field("id", FieldType.STRING, List(count) { "id$it" }),
        ),
    )
}

private const val HTML = """
<h2 style="text-align:center">Checkout <span style="color:#F2495C">●</span> <span style="color:white">production</span></h2>
<center><small>Owned by <a href="/a/team"><b>Payments</b></a> &middot; on call: <u>Maya</u></small></center>
<div style="display:flex; gap:8px; margin:12px 0">
  <div style="flex:1; background:#1a7f37; color:#fff; padding:10px; border-radius:8px; text-align:center"><div style="font-size:26px;font-weight:bold">99.98%</div>uptime</div>
  <div style="flex:1; background:#FF9830; padding:10px; border-radius:8px; text-align:center"><div style="font-size:26px;font-weight:bold">312 ms</div>p95</div>
  <div style="flex:1; border:1px solid #8884; padding:10px; border-radius:8px; text-align:center"><div style="font-size:26px;font-weight:bold">4</div>incidents</div>
</div>
<div style="padding:10px 14px; background:rgba(255,152,48,.15); border-left:4px solid #FF9830; border-radius:4px"><b style="color:#FF9830">Degraded</b><br>The EU queue is 12 minutes behind. <span style="background:#c4162a;color:#fff;border-radius:10px;padding:2px 8px">P2</span> <span style="border:1px solid #5794F2;border-radius:10px;padding:2px 8px;color:#5794F2">in progress</span></div>
<table width="100%"><tr><th>Service</th><th align="right">Status</th></tr><tr><td>API</td><td align="right" style="color:green">Healthy</td></tr><tr><td>Web</td><td align="right" bgcolor="#F2495C">Degraded</td></tr></table>
<ul><li>First<ul><li>Nested <code>kubectl get pods</code></li></ul></li><li>Second<sup>2</sup> and H<sub>2</sub>O</li></ul>
<p><img src="data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==" width="32" height="32"> next to a picture</p>
<p><img src="/public/img/missing.svg" alt="Architecture"></p>
<iframe src="https://status.example.com/board"></iframe>
<details><summary>Runbook</summary><p>Restart it.</p></details>
<script>alert(1)</script>
"""

private const val MARKDOWN = """# Checkout service

The path from **cart** to _receipt_, with ~~two~~ `three` payment providers. See the [runbook](/d/runbook) for ${"$"}env.

> Page the owner **before** you roll back.

## Limits

| Endpoint | Limit | Now |
| --- | :-: | ---: |
| `/pay` | 200 rps | <span style="color: #73BF69">112</span> |
| `/refund` | 20 rps | <span style="color: #F2495C">19</span> |

1. Look at the error rate
2. Compare with yesterday
   - [x] Deploys
   - [ ] Providers

```promql
sum by (status) (rate(http_requests_total{app="checkout"}[5m]))
```

<div style="background:#1f60c4;color:white;padding:8px 12px;border-radius:6px">HTML in between</div>
"""

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = PHONE)
class ContentScreensTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private class Card(val type: String, val options: String, val height: Dp? = 320.dp, val frames: List<Frame> = emptyList(), val title: String = "Panel title")

    /** Cards as the dashboard draws them; without a height they are as tall as they like. */
    private fun show(look: Look, host: PanelHost, vararg cards: Card, isExpanded: Boolean = false) = rule.setContent {
        Themed(look) {
            Column(if (isExpanded) Modifier.fillMaxSize() else Modifier.verticalScroll(rememberScrollState()).padding(8.dp)) {
                cards.forEach { card ->
                    val type = PANEL_TYPES.getValue(card.type)
                    val base = props(panel(card.type, card.options), card.frames, look.isDark, isExpanded, host = host)
                    val props = PanelProps(base.id, base.panel, base.frames, base.window, base.zone, base.isDark, Filled, isExpanded = isExpanded, host = host)
                    Surface(Modifier.padding(4.dp).then(if (isExpanded) Modifier.weight(1f) else Modifier), MaterialTheme.shapes.large, MaterialTheme.colorScheme.surfaceContainerLow) {
                        Column {
                            Text(card.title, Modifier.padding(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 4.dp), style = MaterialTheme.typography.titleSmall)
                            val body = Modifier.fillMaxWidth().padding(if (type.isFullBleed) 0.dp else 12.dp)
                            if (card.height != null || isExpanded) Box(if (isExpanded) body.weight(1f) else body.height(card.height!!)) { type.view(props, Modifier.fillMaxSize()) }
                            else Box(body) { type.view(props, Modifier.fillMaxWidth()) }
                        }
                    }
                }
            }
        }
    }

    private fun saveDialog(name: String) {
        repeat(4) { ShadowLooper.idleMainLooper(); rule.waitForIdle() }
        val image = rule.onNode(isDialog()).captureToImage().asAndroidBitmap()
        File("build/dashboard-screens/$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun waitFor(text: String) = rule.waitUntil(10_000) {
        ShadowLooper.idleMainLooper()
        rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    }

    private fun json(mode: String, content: String, more: String = "") = JSONObject("{$more}").put("mode", mode).put("content", content).toString()

    // --- text ---------------------------------------------------------------------------------

    @Test fun htmlLight() {
        show(Look.LIGHT, FakeHost(), Card("text", json("html", HTML), null))
        waitFor("Architecture")
        rule.save("text-html-light")
        rule.onAllNodesWithText("alert(1)", substring = true).assertCountEquals(0)
    }

    @Test fun htmlDark() {
        val host = FakeHost()
        show(Look.BLUE_DARK, host, Card("text", json("html", HTML), null))
        waitFor("Architecture")
        rule.save("text-html-dark")
        rule.onNodeWithText("status.example.com/board").performClick()
        assertEquals(listOf("https://status.example.com/board"), host.opened)
        assertEquals(listOf("public/img/missing.svg"), host.asked)
    }

    @Test fun markdownLight() {
        show(Look.LIGHT, FakeHost(), Card("text", json("markdown", MARKDOWN), null))
        rule.save("text-markdown-light")
        rule.onNodeWithText("production", substring = true).assertIsDisplayed()
    }

    @Test @Config(fontScale = 1.6f) fun markdownLargeText() {
        show(Look.DARK, FakeHost(), Card("text", json("markdown", MARKDOWN), null))
        rule.save("text-markdown-large")
    }

    @Test fun textInAFixedHeight() {
        show(
            Look.BLUE_LIGHT, FakeHost(), Card("text", json("markdown", MARKDOWN), 180.dp), Card("text", json("html", "<div class=\"center-vh\"><h1>Payments</h1></div>"), 96.dp),
            Card("text", json("markdown", "# שירות התשלומים\n\nהלוח הזה מציג את **זמני התגובה** של `checkout`.\n\n* ראשון\n* שני\n\n> ציטוט קצר"), null),
            Card("text", json("code", "{\n  \"retries\": 3,\n  \"url\": \"https://example.com/a/rather/long/path/that/wraps\"\n}", "\"code\":{\"language\":\"json\",\"showLineNumbers\":true}"), null),
            Card("text", json("markdown", ""), null), Card("text", "{}", null),
        )
        rule.save("text-fixed")
    }

    @Test @Config(qualifiers = TABLET) fun textOnATablet() {
        show(Look.DARK, FakeHost(), Card("text", json("html", HTML), null), isExpanded = true)
        rule.save("text-tablet")
    }

    // --- logs ---------------------------------------------------------------------------------

    @Test fun logsLight() {
        show(
            Look.LIGHT, FakeHost(), Card("logs", """{"showTime":true,"wrapLogMessage":false}""", 380.dp, listOf(logs())),
            Card("logs", """{"showTime":false,"showLabels":true,"showCommonLabels":true,"wrapLogMessage":true,"dedupStrategy":"signature","sortOrder":"Descending"}""", 400.dp, listOf(logs())),
        )
        rule.save("logs-light")
    }

    @Test fun logsDark() {
        show(
            Look.BLUE_DARK, FakeHost(), Card("logs", """{"showTime":true,"wrapLogMessage":true,"prettifyLogMessage":true}""", 560.dp, listOf(logs())),
            Card("logs", """{"showTime":true}""", 200.dp, listOf(Frame(fields = listOf(texts("body"))))),
        )
        rule.save("logs-dark")
    }

    @Test fun logsExpanded() {
        val host = FakeHost()
        show(Look.LIGHT, host, Card("logs", """{"showTime":true,"wrapLogMessage":true,"showLabels":true}""", null, listOf(logs(400))), isExpanded = true)
        rule.onNode(hasSetTextAction()).performTextInput("slow 4821")
        rule.save("logs-expanded")
        rule.onAllNodesWithText("Request completed", substring = true).assertCountEquals(0)
        rule.onAllNodesWithText("Slow query", substring = true)[0].performClick()
        saveDialog("logs-details")
        rule.onNodeWithText("Labels").assertExists()
        rule.onNodeWithContentDescription("Next line").performClick()
        rule.waitForIdle()
    }

    /** Lines "line 1" to "line [last]", newest first. */
    private fun numbered(last: Int, level: String = "info") = Frame(
        null, "A", listOf(
            Field("timestamp", FieldType.TIME, List(last) { NOW + (last - it) * 1000L }), Field("body", FieldType.STRING, List(last) { "level=$level line ${last - it};" }),
        ),
    )

    @Test fun theNextLineIsNextToTheOneThatIsOpenAlsoAfterARefresh() {
        var frames by mutableStateOf(listOf(numbered(9)))
        rule.setContent { Themed(Look.LIGHT) { LogsPanel(props(panel("logs"), frames), Modifier.fillMaxSize()) } }
        rule.onNodeWithText("line 6;", substring = true).performClick()
        frames = listOf(numbered(12))
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Next line").performClick()
        rule.waitForIdle()
        rule.onNode(hasText("line 5;", substring = true) and hasAnyAncestor(isDialog())).assertExists()
    }

    @Test fun aLevelThatIsGoneAfterARefreshCanStillBeTurnedOff() {
        var frames by mutableStateOf(listOf(numbered(3), numbered(1, "error")))
        rule.setContent { Themed(Look.LIGHT) { LogsPanel(props(panel("logs"), frames, isExpanded = true), Modifier.fillMaxSize()) } }
        rule.onNodeWithText("Error 1").performClick()
        rule.onNodeWithText("line 3;", substring = true).assertDoesNotExist()
        frames = listOf(numbered(3))
        rule.waitForIdle()
        rule.onNodeWithText("Error 0").performClick()
        rule.onNodeWithText("line 3;", substring = true).assertExists()
    }

    @Test @Config(qualifiers = TABLET) fun logsOnATablet() {
        show(Look.DARK, FakeHost(), Card("logs", """{"showTime":true,"showLabels":true}""", null, listOf(logs())), isExpanded = true)
        rule.save("logs-tablet")
    }

    @Test @Config(qualifiers = "iw-ldrtl-$PHONE") fun logsRtl() {
        show(Look.LIGHT, FakeHost(), Card("logs", """{"showTime":true,"wrapLogMessage":true,"showCommonLabels":true}""", null, listOf(logs())), isExpanded = true)
        rule.save("logs-rtl")
    }

    // --- lists --------------------------------------------------------------------------------

    @Test fun lists() {
        val host = FakeHost("api/search" to DASHBOARDS, "api/annotations" to ANNOTATIONS)
        show(
            Look.LIGHT, host, Card("dashlist", """{"showStarred":true,"showSearch":true,"tags":["${"$"}env"],"folderUID":"","maxItems":3,"keepTime":true,"includeVars":true}""", 420.dp),
            Card("annolist", """{"limit":5,"onlyFromThisDashboard":true,"onlyInTimeRange":true}""", 420.dp),
        )
        waitFor("API latency")
        waitFor("checkout v2.41.0")
        rule.save("lists-light")
        assertTrue(host.asked.toString(), "api/search?type=dash-db&limit=3&folderUIDs=general&tag=production" in host.asked)
        assertTrue("api/search?type=dash-db&limit=3&starred=true" in host.asked)
        assertTrue("api/annotations?type=annotation&limit=5&dashboardUID=abc&from=${NOW - 6 * HOUR}&to=$NOW" in host.asked)
        rule.onAllNodesWithText("API latency")[0].performClick()
        assertEquals("/d/b?from=now-6h&to=now&var-host=a", host.opened.single())
        rule.onNodeWithText("Deployed", substring = true).performClick()
        assertTrue(host.zoomed!!.let { (from, to) -> to - from in 27 * 60_000L..29 * 60_000L })
        rule.onNodeWithText("High error rate", substring = true).performClick()
        assertTrue(host.opened.last(), host.opened.last().startsWith("/d/abc?from=") && host.opened.last().endsWith("viewPanel=panel-4"))
    }

    @Test fun alerts() {
        val now = System.currentTimeMillis()
        val rules = Regex("2026-12-2\\dT[\\d:]+Z").replace(RULES) { m -> Instant.ofEpochMilli(now - (NOW - Instant.parse(m.value).toEpochMilli())).toString() }
        val host = FakeHost("api/prometheus/grafana/api/v1/rules" to rules)
        show(
            Look.LIGHT, host, Card("alertlist", """{"sortOrder":3,"showInstances":true}""", null),
            Card("alertlist", """{"viewMode":"stat"}""", null),
            Card("alertlist", """{"alertName":"nothing like it"}""", 140.dp),
        )
        waitFor("High error rate")
        rule.save("alerts-light")
        rule.onNodeWithText("High error rate on checkout").performClick()
        assertEquals("/alerting/grafana/r1/view", host.opened.single())
    }

    @Test fun alertsByLabel() {
        val host = FakeHost("api/prometheus/grafana/api/v1/rules" to RULES)
        show(Look.BLUE_DARK, host, Card("alertlist", """{"groupMode":"custom","groupBy":["team"],"stateFilter":{"noData":true,"normal":true},"showInactiveAlerts":true}""", 640.dp), Card("alertlist", "{}", 300.dp))
        waitFor("High error rate")
        rule.save("alerts-dark")
    }

    @Test @Config(qualifiers = "iw-ldrtl-$PHONE", fontScale = 1.5f) fun listsRtl() {
        val host = FakeHost("api/search" to DASHBOARDS, "api/annotations" to ANNOTATIONS, "api/prometheus/grafana/api/v1/rules" to RULES)
        show(Look.DARK, host, Card("alertlist", """{"showInstances":true}""", 420.dp), Card("annolist", "{}", 380.dp))
        waitFor("checkout v2.41.0")
        waitFor("High error rate")
        rule.save("lists-rtl")
    }

    @Test fun aListIsKeptUntilTheNextRefresh() {
        val host = FakeHost("api/search" to DASHBOARDS)
        val base = props(panel("dashlist", "{}"), emptyList(), host = host)
        fun refreshed() = PanelProps(base.id, base.panel, base.frames, base.window, base.zone, false, object : Interpolator by Filled {}, host = host)
        var props by mutableStateOf(refreshed())
        var isShown by mutableStateOf(true)
        rule.setContent { Themed(Look.LIGHT) { if (isShown) DashboardListPanel(props) } }
        waitFor("API latency")
        assertEquals(1, host.asked.size)
        isShown = false
        rule.waitForIdle()
        isShown = true
        // There at once, without grey rows, and nobody asked again.
        rule.onNodeWithText("API latency").assertIsDisplayed()
        assertEquals(1, host.asked.size)
        // The time of a dashboard may stay the same when it's refreshed.
        props = refreshed()
        rule.waitUntil(10_000) { rule.waitForIdle(); host.asked.size == 2 }
    }

    @Test fun aListThatCouldNotBeUpdatedSaysSo() {
        val host = FakeHost("api/prometheus/grafana/api/v1/rules" to RULES)
        val bases = listOf("{}", """{"alertName":"nothing like it"}""", """{"viewMode":"stat"}""").map { props(panel("alertlist", it), emptyList(), host = host) }
        fun refreshed() = bases.map { PanelProps(it.id, it.panel, it.frames, it.window, it.zone, false, object : Interpolator by Filled {}, host = host) }
        var all by mutableStateOf(refreshed())
        rule.setContent { Themed(Look.LIGHT) { Column { all.forEach { key(it.panel) { AlertListPanel(it, Modifier.height(240.dp)) } } } } }
        waitFor("High error rate")
        rule.onNodeWithText("No alerts are firing").assertIsDisplayed()
        rule.onAllNodesWithText("Couldn't update").assertCountEquals(0)

        host.isOffline = true
        all = refreshed()
        // Nothing may look quiet when nobody knows.
        waitFor("Can't reach Grafana")
        rule.onNodeWithText("No alerts are firing").assertDoesNotExist()
        rule.onNodeWithText("High error rate on checkout").assertIsDisplayed()
        rule.onAllNodesWithText("Couldn't update").assertCountEquals(2)
        rule.save("alerts-stale")

        host.isOffline = false
        rule.onAllNodesWithText("Couldn't update").onFirst().performClick()
        rule.waitUntil(10_000) { rule.onAllNodesWithText("Couldn't update").fetchSemanticsNodes().size == 1 }
    }

    @Test fun listsWithoutAnything() {
        val host = FakeHost("api/search" to "[]", "api/annotations" to "[]")
        show(
            Look.LIGHT, host, Card("dashlist", "{}", null), Card("dashlist", """{"showStarred":false,"showRecentlyViewed":true}""", 170.dp),
            Card("annolist", "{}", 140.dp), Card("alertlist", "{}", 180.dp),
        )
        waitFor("No starred dashboards")
        waitFor("Can't reach Grafana")
        rule.save("lists-empty")
    }

    @Test fun listsLoadingAndForbidden() {
        val waiting = PanelHost.None
        show(Look.DARK, waiting, Card("dashlist", "{}", 260.dp), Card("annolist", "{}", 260.dp))
        rule.save("lists-loading")
    }

    @Test fun news() {
        val feed = """<?xml version="1.0"?><rss xmlns:media="x"><channel><title>Blog</title>
            <item><title>Grafana 13.4 is out &amp; faster</title><link>https://a.b/1</link><pubDate>Sat, 26 Dec 2026 10:00:00 GMT</pubDate><description><![CDATA[<b>x</b>]]></description></item>
            <item><title><![CDATA[How we <i>halved</i> our metrics bill in a weekend]]></title><link>https://a.b/2</link><pubDate>Mon, 21 Dec 2026 10:00:00 +0000</pubDate></item></channel></rss>"""
        val host = FakeHost("feed.xml" to feed, "bad.xml" to "<html><body>no")
        show(Look.LIGHT, host, Card("news", """{"feedUrl":"http://grafana.test/sub/feed.xml"}""", 240.dp), Card("news", """{"feedUrl":"http://grafana.test/sub/bad.xml"}""", 220.dp))
        waitFor("halved")
        waitFor("load the news")
        rule.save("news")
        rule.onNodeWithText("Grafana 13.4 is out & faster").performClick()
        assertEquals("https://a.b/1", host.opened.single())
    }

    @Test fun readsAtom() {
        val item = parseFeed("""<feed><title>f</title><entry><title>T</title><link rel="self" href="s"/><link href="l"/><updated>2026-12-26T10:00:00Z</updated><content>c</content></entry></feed>""".toByteArray()).single()
        assertEquals("T l ${Instant.parse("2026-12-26T10:00:00Z").toEpochMilli()}", "${item.title} ${item.link} ${item.time}")
    }
}
