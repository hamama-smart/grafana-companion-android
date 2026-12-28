package io.github.yogevm15.grafana.data

import io.github.yogevm15.grafana.util.GrafanaUrls
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class GrafanaApiClientTest {
    private val server = MockWebServer()
    private lateinit var base: HttpUrl
    private val api = GrafanaApiClient(SessionHttp(MemoryCookieStore("grafana_session=abc"), OkHttpClient()))

    @Before
    fun setUp() {
        server.start()
        base = server.url("/")
    }

    @After
    fun tearDown() = server.shutdown()

    private fun answer(handler: (RecordedRequest) -> MockResponse) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = handler(request)
        }
    }

    private fun dashboards(range: IntRange) = JSONArray(
        range.map { JSONObject().put("uid", "d$it").put("title", "Dashboard $it").put("tags", JSONArray(listOf("a", "b"))) },
    ).toString()

    @Test
    fun `loads every page of dashboards and the folder tree`() = runBlocking {
        answer { request ->
            val url = request.requestUrl!!
            val page = url.queryParameter("page")!!.toInt()
            MockResponse().setBody(
                when {
                    url.queryParameter("type") == "dash-folder" ->
                        """[{"uid":"ops","title":"Ops"},{"uid":"db","title":"Databases","folderUid":"ops","folderTitle":"Ops"}]"""
                    page == 1 -> dashboards(1..1000)
                    page == 2 -> dashboards(1001..1200)
                    else -> "[]"
                },
            )
        }
        val library = api.library(base)
        assertEquals(1200, library.dashboards.size)
        assertEquals("Dashboard 1200", library.dashboards.last().title)
        assertEquals(listOf("a", "b"), library.dashboards.first().tags)
        assertEquals("ops", library.folder("db")?.parentUid)
        assertNull(library.folder("ops")?.parentUid)
    }

    @Test
    fun `reads the user with the role in the current organization`() = runBlocking {
        answer { request ->
            MockResponse().setBody(
                if (request.path == "/api/user") {
                    """{"id":7,"login":"sam","name":"","orgId":2,"isGrafanaAdmin":false}"""
                } else {
                    """[{"orgId":1,"name":"Main","role":"Viewer"},{"orgId":2,"name":"Lab","role":"Editor"}]"""
                },
            )
        }
        val user = api.currentUser(base)
        assertEquals("sam", user.displayName)
        assertEquals("Editor", user.role)
        assertEquals("Lab", user.orgName)
    }

    @Test
    fun `stars and unstars`() = runBlocking {
        answer { MockResponse().setBody("""{"message":"ok"}""") }
        api.setStarred(base, "a/b", true)
        api.setStarred(base, "x", false)
        server.takeRequest().let { assertEquals("POST /api/user/stars/dashboard/uid/a%2Fb", "${it.method} ${it.path}") }
        server.takeRequest().let { assertEquals("DELETE /api/user/stars/dashboard/uid/x", "${it.method} ${it.path}") }
    }

    @Test
    fun `stars by number on Grafana 8`() = runBlocking {
        val asked = mutableListOf<String>()
        answer { request ->
            asked += "${request.method} ${request.path}"
            when {
                "stars/dashboard/uid" in request.path!! -> MockResponse().setResponseCode(404).setBody("""{"message":"Not found"}""")
                request.path == "/api/dashboards/uid/abc" -> MockResponse().setBody("""{"meta":{},"dashboard":{"id":17,"uid":"abc"}}""")
                else -> MockResponse().setBody("""{"message":"Dashboard starred!"}""")
            }
        }
        api.setStarred(base, "abc", true)
        api.setStarred(base, "abc", false)
        assertEquals(listOf("POST /api/user/stars/dashboard/17", "DELETE /api/user/stars/dashboard/17"), asked.filter { "17" in it })
    }

    @Test
    fun `alerts the user may not see are not an error`() = runBlocking {
        answer { MockResponse().setResponseCode(403).setBody("""{"message":"Forbidden"}""") }
        assertNull(api.firingAlerts(base))
    }

    @Test
    fun `groups alert instances by rule, worst first`() {
        val body = """[
            {"labels":{"alertname":"High CPU","__alert_rule_uid__":"r1","severity":"warning","instance":"a","grafana_folder":"Ops"},
             "annotations":{"summary":"CPU is high"},"startsAt":"2026-05-01T10:05:00.000Z","status":{"state":"active"}},
            {"labels":{"alertname":"High CPU","__alert_rule_uid__":"r1","severity":"warning","instance":"b"},
             "annotations":{},"startsAt":"2026-05-01T10:00:00.000Z","status":{"state":"active"}},
            {"labels":{"alertname":"Disk full","__alert_rule_uid__":"r2","severity":"critical"},
             "annotations":{"__dashboardUid__":"disks","__panelId__":"4"},"startsAt":"2026-05-01T11:00:00+02:00","status":{"state":"active"}},
            {"labels":{"alertname":"No date","severity":"critical"},"annotations":{},"status":{"state":"active"}},
            {"labels":{"alertname":"Quiet"},"annotations":{},"status":{"state":"suppressed"}}
        ]"""
        val alerts = GrafanaApiClient.parseAlerts(body, GrafanaUrls.of("https://grafana.example.com")!!)
        assertEquals(listOf("Disk full", "No date", "High CPU"), alerts.map { it.name })
        assertEquals("alerting/grafana/r2/view", alerts[0].path)
        assertEquals("alerting/grafana/r1/view", alerts[2].path)
        assertEquals(2, alerts[2].count)
        assertEquals("CPU is high", alerts[2].summary)
        assertEquals(java.time.Instant.parse("2026-05-01T10:00:00Z").toEpochMilli(), alerts[2].since)
    }

    @Test
    fun `tells a missing assistant from a failed check`() = runBlocking {
        answer { MockResponse().setResponseCode(404).setBody("""{"message":"Plugin not found"}""") }
        assertEquals(AssistantStatus.NotInstalled, api.probeAssistant(base))
        answer { MockResponse().setResponseCode(503) }
        assertEquals(AssistantStatus.Unreachable, api.probeAssistant(base))
        answer { MockResponse().setBody("""{"configured":true,"defaultModel":"m1","models":[{"id":"m1"},{"id":"m2"}]}""") }
        assertEquals(AssistantStatus.Available(true, "m1", 2), api.probeAssistant(base))
    }

    @Test
    fun `signs out with a GET, after renewing a token that is due`() = runBlocking {
        val renewed = "grafana_session=def"
        answer { request ->
            when {
                request.path!!.endsWith("rotate") -> MockResponse().addHeader("Set-Cookie", "$renewed; Path=/").setBody("{}")
                request.path == "/logout" -> MockResponse().setResponseCode(302).addHeader("Location", "/login")
                request.getHeader("Cookie") == renewed -> MockResponse().setBody("{}")
                else -> MockResponse().setResponseCode(401).setBody("""{"messageId":"session.token.rotate"}""")
            }
        }
        api.logout(base)
        val requests = List(server.requestCount) { server.takeRequest() }
        assertEquals("GET /logout", requests.last().let { "${it.method} ${it.path}" })
        assertEquals(renewed, requests.last().getHeader("Cookie"))
    }

    @Test
    fun `a sign-in page in front of Grafana means the session is over`() = runBlocking {
        for (location in listOf("https://sso.example.com/start", "/oauth2/start")) {
            answer { MockResponse().setResponseCode(302).addHeader("Location", location) }
            try {
                api.currentUser(base)
                fail("Expected UnauthorizedException")
            } catch (_: UnauthorizedException) {
            }
        }
    }

    @Test
    fun `passes on what Grafana says`() = runBlocking {
        answer { MockResponse().setResponseCode(500).setBody("""{"message":"Failed to star dashboard"}""") }
        try {
            api.setStarred(base, "x", true)
            fail("Expected GrafanaApiException")
        } catch (e: GrafanaApiException) {
            assertEquals("Failed to star dashboard", e.message)
            assertTrue(e.statusCode == 500)
        }
    }

    @Test
    fun `an answer that isn't Grafana's is an error like any other`() = runBlocking {
        for (body in listOf("", "OK", "{}", "<html></html>")) {
            answer { MockResponse().setBody(body) }
            try {
                api.firingAlerts(base)
                fail("Expected GrafanaApiException for '$body'")
            } catch (_: GrafanaApiException) {
            }
        }
    }

    @Test
    fun `never reads the network on the calling thread`() = runBlocking {
        val client = OkHttpClient.Builder().socketFactory(ForbiddenThreadSockets(Thread.currentThread())).build()
        val api = GrafanaApiClient(SessionHttp(MemoryCookieStore("grafana_session=abc"), client))
        answer { MockResponse().setResponseCode(302).addHeader("Location", "/login").setBody("x".repeat(300_000)) }
        try {
            api.currentUser(base)
            fail("Expected UnauthorizedException")
        } catch (_: UnauthorizedException) {
        }
        answer {
            if (it.path == "/logout") MockResponse().setResponseCode(302).addHeader("Location", "/login").setBody("x".repeat(300_000))
            else MockResponse().setBody("{}")
        }
        api.logout(base)
    }
}
