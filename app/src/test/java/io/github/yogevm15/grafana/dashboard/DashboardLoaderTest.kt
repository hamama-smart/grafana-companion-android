package io.github.yogevm15.grafana.dashboard

import io.github.yogevm15.grafana.assistant.TestSession
import io.github.yogevm15.grafana.assistant.net.HttpStatusException
import io.github.yogevm15.grafana.dashboard.load.DashboardLoader
import io.github.yogevm15.grafana.dashboard.load.UnreadableDashboard
import io.github.yogevm15.grafana.dashboard.load.dashboardsByTag
import io.github.yogevm15.grafana.dashboard.load.resolve
import io.github.yogevm15.grafana.dashboard.load.toDashboard
import io.github.yogevm15.grafana.dashboard.model.DashboardLink
import io.github.yogevm15.grafana.dashboard.model.DataLink
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import io.github.yogevm15.grafana.dashboard.state.GrafanaDashboards
import io.github.yogevm15.grafana.dashboard.vars.Interpolator
import io.github.yogevm15.grafana.dashboard.vars.ScopedVar
import io.github.yogevm15.grafana.data.UnauthorizedException
import io.github.yogevm15.grafana.util.TimeRange
import java.time.DayOfWeek
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DashboardLoaderTest {
    private val asked = CopyOnWriteArrayList<String>()
    private val answers: MutableMap<String, Pair<Int, String>> = ConcurrentHashMap()
    private val server = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path!!.trimStart('/')
                asked += path
                val (code, body) = answers[path] ?: (404 to """{"message": "the server could not find the requested resource"}""")
                return MockResponse().setResponseCode(code).setBody(body)
            }
        }
    }
    private val rest = GrafanaRest(TestSession(server.url("/")))
    private val loader = DashboardLoader(rest)

    @After
    fun stop() = server.shutdown()

    private fun api(version: String, namespace: String = "default") = "apis/dashboard.grafana.app/$version/namespaces/$namespace/dashboards/u/dto"
    private val classic = "api/dashboards/uid/u"
    private val old = 200 to """{"meta": {"canEdit": true, "folderUid": "f"}, "dashboard": {"title": "Old"}}"""

    private fun new(title: String, elements: String = "{}") = 200 to """{"metadata": {"annotations": {"grafana.app/folder": "f"}}, "access": {"canEdit": true},
        "spec": {"title": "$title", "elements": $elements, "layout": {"kind": "GridLayout", "spec": {"items": []}}}}"""

    private fun load() = runBlocking { loader.load("u") }

    @Test
    fun `the new format, with panels from the library`() {
        answers[api("v2")] = new(
            "New",
            """{"a": {"kind": "LibraryPanel", "spec": {"id": 1, "title": "", "libraryPanel": {"uid": "lib/1", "name": "L"}}}, "b": {"kind": "LibraryPanel", "spec": {"id": 2, "libraryPanel": {"uid": "gone"}}}}""",
        )
        answers["api/library-elements/lib%2F1"] = 200 to """{"result": {"model": {"type": "stat", "title": "From the library"}}}"""
        val d = load()
        assertEquals("New", d.title)
        assertEquals("f", d.folderUid)
        assertTrue(d.canEdit)
        assertEquals(listOf("stat", "library-panel"), d.panels.values.sortedBy { it.id }.map { it.type })
        assertEquals("From the library", d.panels.getValue("panel-1").title)
    }

    @Test
    fun `the time zone of the user or the organization`() = runBlocking {
        answers[classic] = old
        suspend fun zone() = GrafanaDashboards(rest).let { it.load("u"); it.timezone }
        assertEquals("browser", zone())
        answers["bootdata"] = 200 to """{"user": {"timezone": "Asia/Tokyo"}}"""
        assertEquals("Asia/Tokyo", zone())
        answers["api/user/preferences"] = 200 to """{"timezone": "utc"}"""
        assertEquals("utc", zone())
        // The dashboard shows without an answer, too.
        answers["api/user/preferences"] = 401 to "{}"
        assertNull(zone())
    }

    @Test
    fun `older servers only write the preferences of the organization into their page`() = runBlocking {
        answers[classic] = old
        answers["api/user/preferences"] = 200 to "{}"
        answers[""] = 200 to """<html><script nonce="">
            window.grafanaBootData = {
              user: {"id":1,"name":"a}, b","timezone":"Asia/Tokyo","weekStart":"monday"},
              settings: {"timezone":"no"},
            };</script></html>"""
        val dashboards = GrafanaDashboards(rest)
        assertEquals(DayOfWeek.MONDAY, dashboards.load("u").weekStart)
        assertEquals("Asia/Tokyo", dashboards.timezone)
        answers[""] = 302 to ""
        assertEquals("browser", GrafanaDashboards(rest).let { it.load("u"); it.timezone })
    }

    @Test
    fun `the first day of the week of the user or the organization`() = runBlocking {
        answers[classic] = old
        suspend fun first() = GrafanaDashboards(rest).load("u").weekStart
        assertEquals(DayOfWeek.SUNDAY, first())
        answers["bootdata"] = 200 to """{"user": {"timezone": "Asia/Tokyo", "weekStart": "monday"}}"""
        assertEquals(DayOfWeek.MONDAY, first())
        answers["api/user/preferences"] = 200 to """{"timezone": "utc", "weekStart": "saturday"}"""
        assertEquals(DayOfWeek.SATURDAY, first())
        // One thing may be the user's own choice, and the other one the organization's.
        answers["api/user/preferences"] = 200 to """{"timezone": "utc", "weekStart": ""}"""
        assertEquals(DayOfWeek.MONDAY, first())
        assertEquals("utc", GrafanaDashboards(rest).let { it.load("u"); it.timezone })
        answers[classic] = 200 to """{"meta": {}, "dashboard": {"uid": "u", "title": "T", "weekStart": "sunday", "panels": []}}"""
        assertEquals(DayOfWeek.SUNDAY, first())
    }

    @Test
    fun `servers without the new format are remembered`() {
        answers[classic] = old
        repeat(2) { assertEquals("Old", load().title) }
        assertEquals(listOf(api("v2"), classic, classic), asked.toList())
        assertTrue(load().canEdit)
        assertEquals("f", load().folderUid)
    }

    @Test
    fun `very old servers answer with their web page`() {
        answers[api("v2")] = 200 to "<html>"
        answers[classic] = old
        repeat(2) { assertEquals("Old", load().title) }
        assertEquals(1, asked.count { it.startsWith("apis/") })
    }

    @Test
    fun `a missing dashboard says nothing about the server`() {
        answers[api("v2")] = 404 to """{"message": "dashboards.dashboard.grafana.app \"u\" not found"}"""
        answers[classic] = 404 to """{"message": "Dashboard not found"}"""
        assertEquals(404, assertThrows(HttpStatusException::class.java) { load() }.code)
        answers[api("v2")] = new("New")
        assertEquals("New", load().title)
        answers[api("v2")] = 403 to "{}"
        answers[classic] = 403 to "{}"
        assertEquals(403, assertThrows(HttpStatusException::class.java) { load() }.code)
        answers[classic] = 401 to "{}"
        assertThrows(UnauthorizedException::class.java) { load() }
    }

    @Test
    fun `hosted servers have a namespace of their own`() {
        answers[api("v2")] = 403 to """{"message": "namespace mismatch"}"""
        answers["api/frontend/settings"] = 200 to """{"namespace": "stacks-7"}"""
        answers[api("v2", namespace = "stacks-7")] = new("Hosted")
        repeat(2) { assertEquals("Hosted", load().title) }
        assertEquals(1, asked.count { it == api("v2") })
    }

    @Test
    fun `dashboards the server can't translate`() {
        answers[api("v2")] = 200 to """{"status": {"conversion": {"failed": true, "storedVersion": "v1beta1"}}, "spec": {"elements": {}, "layout": {}}}"""
        answers[classic] = old
        assertEquals("Old", load().title)
        // One with tabs on a server that only has the first versions of the new format.
        answers.remove(api("v2"))
        answers[classic] = 406 to """{"message": "dashboard api version not supported"}"""
        answers[api("v2alpha1")] = new("Tabs")
        assertEquals("Tabs", load().title)
        answers[classic] = 200 to """{"meta": {"apiVersion": "v2beta1"}, "dashboard": {"title": "Flattened"}}"""
        assertEquals("Tabs", load().title)
        answers.remove(api("v2alpha1"))
        assertEquals("Flattened", load().title)
        answers[classic] = 406 to "{}"
        assertThrows(UnreadableDashboard::class.java) { load() }
    }

    private val variables = listOf("var-dc" to "eu 1", "var-dc" to "us")
    private val range = TimeRange("now-1h", "now")
    private val interpolator = object : Interpolator {
        override fun replace(text: String, scoped: Map<String, ScopedVar>, format: String?) = text.replace("\$dc", "eu")
    }

    @Test
    fun `links take time and variables along`() {
        fun link(url: String?, time: Boolean = false, vars: Boolean = false) =
            DashboardLink("In \$dc", "link", url, includeVars = vars, keepTime = time).resolve(interpolator, variables, range)?.url
        assertEquals("/d/x", link("/d/x"))
        assertEquals("/d/x?from=now-1h&to=now&var-dc=eu%201&var-dc=us", link("/d/x", time = true, vars = true))
        assertEquals("/d/x?a=\$b&from=now-1h&to=now#top", link("/d/x?a=\$b#top", time = true))
        // What the link sets itself stays.
        assertEquals("/d/x?var-dc=eu&to=5&from=now-1h", link("/d/x?var-dc=\$dc&to=5", time = true, vars = true))
        assertNull(link(null))
        assertNull(link(" "))
        assertNull(link("javascript:alert(1)"))
        val blank = DashboardLink("", "link", "https://x.org", tooltip = "Docs of \$dc", targetBlank = true).resolve(interpolator, emptyList(), range)!!
        assertEquals("Docs of eu" to true, blank.title to blank.opensOutside)

        val panel = DataLink("To \$dc", "/d/y?\${__url_time_range}&\$__all_variables", targetBlank = true).resolve(interpolator, variables, range)!!
        assertEquals("/d/y?from=now-1h&to=now&var-dc=eu%201&var-dc=us", panel.url)
        assertEquals("To eu", panel.title)
    }

    @Test
    fun `links to all dashboards with a tag`() {
        answers["api/search?type=dash-db&limit=100&tag=a%20b&tag=c"] = 200 to """[{"uid": "x 1", "title": "X"}, {"title": "no uid"}]"""
        val link = DashboardLink("Others", "dashboards", null, tags = listOf("a b", "c"), keepTime = true)
        val found = runBlocking { dashboardsByTag(rest, link) }
        assertEquals(listOf("x 1" to "X"), found)
        assertEquals("d/x%201?from=now-1h&to=now", link.toDashboard("x 1", "X", variables, range).url)
    }
}
