package io.github.yogevm15.grafana.data

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private class InMemoryCookieStore : SessionCookieStore {
    private val cookies = mutableMapOf<String, String>()

    override fun getCookieHeader(url: String): String? =
        cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }.ifBlank { null }

    override fun setCookie(url: String, setCookieHeader: String) {
        val pair = setCookieHeader.substringBefore(';').trim()
        val idx = pair.indexOf('=')
        if (idx > 0) {
            cookies[pair.substring(0, idx).trim()] = pair.substring(idx + 1).trim()
        }
    }

    override fun flush() {}
    override fun clearAll() = cookies.clear()
}

class GrafanaApiClientTest {
    private lateinit var server: MockWebServer
    private lateinit var store: InMemoryCookieStore
    private lateinit var api: GrafanaApiClient
    private lateinit var baseUrl: String

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        store = InMemoryCookieStore()
        api = GrafanaApiClient(store)
        baseUrl = server.url("").toString().trimEnd('/')
        store.setCookie(baseUrl, "grafana_session=old-session; HttpOnly")
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun rotatesSessionCookieOnceOnTokenRotate401() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(401)
                .setBody("""{"messageId":"session.token.rotate","message":"rotate"}"""),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Set-Cookie", "grafana_session=new-session; Path=/; HttpOnly")
                .setBody("{}"),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""[{"uid":"d1","title":"Web servers","url":"/d/d1","tags":["temp"],"isStarred":true}]"""),
        )

        val list = api.dashboards(baseUrl)
        assertEquals(1, list.size)
        assertEquals("d1", list[0].uid)
        assertTrue(list[0].isStarred)

        val first = server.takeRequest()
        assertEquals("grafana_session=old-session", first.getHeader("Cookie"))
        val rotate = server.takeRequest()
        assertEquals("POST", rotate.method)
        assertEquals("/api/user/auth-tokens/rotate", rotate.path)
        val retry = server.takeRequest()
        assertEquals("grafana_session=new-session", retry.getHeader("Cookie"))
    }

    @Test
    fun probesAssistantInstalledAndNotInstalled() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"configured":true,"defaultModel":"deepseek/deepseek-v4.1-flash-1214","models":[{},{}]}"""),
        )
        val available = api.probeAssistant(baseUrl) as AssistantStatus.Available
        assertTrue(available.configured)
        assertEquals(2, available.modelCount)
        assertEquals("deepseek/deepseek-v4.1-flash-1214", available.defaultModel)

        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"message":"Plugin not found"}"""))
        assertEquals(AssistantStatus.NotInstalled, api.probeAssistant(baseUrl))
    }

    @Test
    fun starsAndUnstarsDashboardUsingCorrectMethods() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))

        api.setStarred(baseUrl, "mobile-demo", true)
        api.setStarred(baseUrl, "mobile-demo", false)

        val starReq = server.takeRequest()
        assertEquals("POST", starReq.method)
        assertEquals("/api/user/stars/dashboard/uid/mobile-demo", starReq.path)
        val unstarReq = server.takeRequest()
        assertEquals("DELETE", unstarReq.method)
        assertEquals("/api/user/stars/dashboard/uid/mobile-demo", unstarReq.path)
    }

    @Test
    fun parsesUnconfiguredAssistantAndNonRotate401() = runBlocking {
        val parsed = GrafanaApiClient.parseAssistantConfig("""{"configured":false,"models":[]}""")
        assertFalse(parsed.configured)
        assertEquals(0, parsed.modelCount)

        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"message":"Unauthorized"}"""))
        var threwUnauthorized = false
        try {
            api.dashboards(baseUrl)
        } catch (_: UnauthorizedException) {
            threwUnauthorized = true
        }
        assertTrue(threwUnauthorized)
    }
}
