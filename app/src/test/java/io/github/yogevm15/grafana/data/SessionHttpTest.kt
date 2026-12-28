package io.github.yogevm15.grafana.data

import io.github.yogevm15.grafana.dashboard.model.Dashboard
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import io.github.yogevm15.grafana.dashboard.query.DataSourceInfo
import io.github.yogevm15.grafana.dashboard.query.DataSources
import io.github.yogevm15.grafana.dashboard.query.LiveClient
import io.github.yogevm15.grafana.dashboard.query.LiveEvent
import io.github.yogevm15.grafana.dashboard.query.PanelQueryRunner
import io.github.yogevm15.grafana.dashboard.query.QueryContext
import io.github.yogevm15.grafana.dashboard.queryPanel
import io.github.yogevm15.grafana.dashboard.vars.Interpolator
import io.github.yogevm15.grafana.util.TimeRange
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import okio.GzipSink
import okio.buffer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

private const val ROTATE = "/grafana/api/user/auth-tokens/rotate"
private const val NEEDS_ROTATION = """{"message":"Token needs to be rotated","messageId":"session.token.rotate","statusCode":401}"""
private const val REVOKED = """{"message":"Unauthorized","messageId":"session.token.not-found","statusCode":401}"""

class SessionHttpTest {
    private val server = MockWebServer()
    private val cookies = RecordingCookies("grafana_session=old")
    private lateinit var base: HttpUrl
    private lateinit var session: GrafanaSession

    /** Remembers the raw headers on top of a simple store. */
    private class RecordingCookies(header: String) : SessionCookieStore {
        private val store = MemoryCookieStore(header)
        val received = mutableListOf<String>()
        override fun getCookieHeader(url: String) = store.getCookieHeader(url)
        override fun setCookie(url: String, setCookieHeader: String) {
            synchronized(received) { received += setCookieHeader }
            store.setCookie(url, setCookieHeader)
        }
        override fun flush() = Unit
        override suspend fun clearAll() = store.clearAll()
    }

    @Before
    fun setUp() {
        server.start()
        base = server.url("/grafana/")
        val client = OkHttpClient.Builder().readTimeout(5, TimeUnit.SECONDS).build()
        session = CookieGrafanaSession(base, GrafanaUser(1, 1, "viewer", "", "", "Viewer", false), SessionHttp(cookies, client))
    }

    @After
    fun tearDown() = server.shutdown()

    private fun answer(handler: (RecordedRequest) -> MockResponse) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = handler(request)
        }
    }

    private suspend fun get(path: String) = session.open(session.request(path).build()).use { it.body.string() }

    /** A panel with one query to a data source. */
    private suspend fun PanelQueryRunner.ask(source: String, panel: Int) = run(
        queryPanel(panel, "up{panel=\"$panel\"}", dataSource = source),
        QueryContext(Dashboard("abc", "Test"), TimeRange("now-1h", "now"), Instant.now(), ZoneId.of("UTC"), Interpolator.None),
    )

    @Test
    fun `a data source that takes forever holds up nothing else`() = runBlocking {
        val slow = AtomicInteger()
        answer { request ->
            when {
                request.path!!.startsWith("/grafana/api/user") -> MockResponse().setBody("ok")
                "slow" !in request.body.readUtf8() -> MockResponse().setBody("""{"results":{"A":{"frames":[]}}}""")
                else -> MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE).also { slow.incrementAndGet() }
            }
        }
        val http = SessionHttp(cookies)
        val session = CookieGrafanaSession(base, GrafanaUser(1, 1, "viewer", "", "", "Viewer", false), http)
        val sources = DataSources(listOf("slow", "quick").map { DataSourceInfo(it, it, "prometheus", isDefault = false, hasBackend = true, JSONObject()) })
        val runner = PanelQueryRunner(GrafanaRest(session)) { sources }
        val stuck = List(30) { async(Dispatchers.Default) { runner.ask("slow", it) } }
        withTimeout(5.seconds) { while (slow.get() < 5) delay(10) }
        assertNull(withTimeout(5.seconds) { runner.ask("quick", 1) }.error)
        assertEquals("ok", withTimeout(5.seconds) { session.open(session.request("api/user").build()).use { it.body.string() } })
        assertTrue("${slow.get()}", slow.get() <= 6)
        stuck.forEach { it.cancelAndJoin() }
    }

    @Test
    fun `an answer that never ends is given up on`() = runBlocking {
        // Compressed, a lot of nothing is only a little.
        val megabytes = (MOST_MEMORY / 2 shr 20).toInt() + 2
        val blank = Buffer().also { zipped -> GzipSink(zipped).buffer().use { out -> repeat(megabytes) { out.write(ByteArray(1 shl 20) { ' '.code.toByte() }) } } }
        answer { MockResponse().addHeader("Content-Encoding", "gzip").setBody(blank.clone()) }
        val failure = runCatching { GrafanaRest(session).text("api/search") }.exceptionOrNull()
        assertTrue("$failure", failure is TooMuchDataException)
    }

    @Test
    fun `a sign-in page in front of Grafana means the session is over`() = runBlocking {
        answer { MockResponse().setResponseCode(302).addHeader("Location", "https://sso.example.com/login") }
        try {
            get("api/plugins/x/resources/config")
            fail("no exception")
        } catch (_: UnauthorizedException) {
        }
    }

    @Test
    fun `sends the shared cookie to the sub-path`() = runBlocking {
        answer { MockResponse().setBody("ok") }
        assertEquals("ok", get("api/user"))
        val request = server.takeRequest()
        assertEquals("/grafana/api/user", request.path)
        assertEquals("grafana_session=old", request.getHeader("Cookie"))
    }

    @Test
    fun `renews the token once and repeats the request`() = runBlocking {
        val setCookie = "grafana_session=new; Path=/grafana; Max-Age=2592000; HttpOnly; Secure; SameSite=None"
        answer { request ->
            when {
                request.path == ROTATE -> MockResponse().addHeader("Set-Cookie", setCookie).setBody("{}")
                request.getHeader("Cookie") == "grafana_session=new" -> MockResponse().setBody("ok")
                else -> MockResponse().setResponseCode(401).setBody(NEEDS_ROTATION)
            }
        }
        assertEquals("ok", get("api/user"))
        assertEquals(3, server.requestCount)
        assertEquals("the cookie keeps every attribute", listOf(setCookie), cookies.received)
    }

    @Test
    fun `many requests share one renewal`() = runBlocking {
        val rotations = AtomicInteger()
        answer { request ->
            when {
                request.path == ROTATE -> {
                    rotations.incrementAndGet()
                    MockResponse().setBodyDelay(150, TimeUnit.MILLISECONDS)
                        .addHeader("Set-Cookie", "grafana_session=new; Path=/").setBody("{}")
                }
                request.getHeader("Cookie") == "grafana_session=new" -> MockResponse().setBody("ok")
                else -> MockResponse().setResponseCode(401).setBody(NEEDS_ROTATION)
            }
        }
        withContext(Dispatchers.Default) {
            assertEquals(List(8) { "ok" }, List(8) { async { get("api/search?n=$it") } }.awaitAll())
        }
        assertEquals(1, rotations.get())
    }

    @Test
    fun `a renewal without a new cookie still repeats the request`() = runBlocking {
        val asked = AtomicInteger()
        answer { request ->
            when {
                request.path == ROTATE -> MockResponse().setBody("{}")
                asked.incrementAndGet() > 1 -> MockResponse().setBody("ok")
                else -> MockResponse().setResponseCode(401).setBody(NEEDS_ROTATION)
            }
        }
        assertEquals("ok", get("api/user"))
    }

    @Test
    fun `a revoked session is unauthorized`() = runBlocking {
        answer { MockResponse().setResponseCode(401).setBody(REVOKED) }
        assertThrows<UnauthorizedException> { get("api/user") }
        assertEquals("nothing to renew", 1, server.requestCount)
    }

    @Test
    fun `a refused renewal is unauthorized`() = runBlocking {
        answer { MockResponse().setResponseCode(401).setBody(if (it.path == ROTATE) REVOKED else NEEDS_ROTATION) }
        assertThrows<UnauthorizedException> { get("api/user") }
    }

    @Test
    fun `a renewal that can't be asked for does not end the session`() = runBlocking {
        answer { request ->
            if (request.path == ROTATE) MockResponse().setResponseCode(503) else MockResponse().setResponseCode(401).setBody(NEEDS_ROTATION)
        }
        assertThrows<IOException> { get("api/user") }

        answer { request ->
            if (request.path == ROTATE) {
                MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
            } else {
                MockResponse().setResponseCode(401).setBody(NEEDS_ROTATION)
            }
        }
        assertThrows<IOException> { get("api/user") }
        assertEquals("grafana_session=old", cookies.getCookieHeader(""))
    }

    @Test
    fun `a late 401 doesn't erase a newer cookie`() = runBlocking {
        answer { request ->
            if (request.getHeader("Cookie") == "grafana_session=newer") {
                MockResponse().setBody("ok")
            } else {
                // The WebView signs in again while this answer is on its way.
                cookies.setCookie("", "grafana_session=newer; Path=/")
                MockResponse().setResponseCode(401).setBody(REVOKED).addHeader("Set-Cookie", "grafana_session=; Path=/; Max-Age=0")
            }
        }
        assertEquals("ok", get("api/user"))
        assertEquals("grafana_session=newer", cookies.getCookieHeader(""))
    }

    @Test
    fun `other statuses are returned as they are`() = runBlocking {
        answer { MockResponse().setResponseCode(403).setBody("no") }
        session.open(session.request("api/admin").build()).use { assertEquals(403, it.code) }
    }

    @Test
    fun `a stream may be quiet for longer than an ordinary answer`() = runBlocking {
        val http = SessionHttp(cookies, OkHttpClient.Builder().readTimeout(300, TimeUnit.MILLISECONDS).build())
        session = CookieGrafanaSession(base, session.user, http)
        answer { MockResponse().setHeader("Content-Type", "text/event-stream").setBody("data: hello\n\n").setBodyDelay(900, TimeUnit.MILLISECONDS) }
        val stream = session.request("stream").header("Accept", "text/event-stream").build()
        session.open(stream).use { assertEquals("data: hello\n\n", it.body.string()) }
        assertThrows<IOException> { get("plain") }
    }

    @Test
    fun `cancelling while waiting for the answer cancels the call`() = runBlocking {
        answer { MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE) }
        val job = launch(Dispatchers.Default) { get("slow") }
        withContext(Dispatchers.IO) { server.takeRequest(5, TimeUnit.SECONDS) }
        withTimeout(2.seconds) { job.cancelAndJoin() }
    }

    @Test
    fun `cancelling while reading a stream cancels the call`() = runBlocking {
        answer {
            MockResponse().setHeader("Content-Type", "text/event-stream").setBody("data: first\n\n" + "x".repeat(200_000))
                .throttleBody(13, 60, TimeUnit.SECONDS)
        }
        val gotFirst = CompletableDeferred<Unit>()
        val job = launch(Dispatchers.IO) {
            session.open(session.request("stream").header("Accept", "text/event-stream").build()).use { response ->
                assertEquals("data: first", response.body.source().readUtf8Line())
                gotFirst.complete(Unit)
                response.body.source().readUtf8()
            }
        }
        withTimeout(5.seconds) { gotFirst.await() }
        delay(100)
        withTimeout(2.seconds) { job.cancelAndJoin() }
    }

    private inline fun <reified T : Throwable> assertThrows(block: () -> Unit) {
        try {
            block()
        } catch (e: Throwable) {
            assertTrue("Expected ${T::class.simpleName} but got $e", e is T)
            return
        }
        fail("Expected ${T::class.simpleName}")
    }

    @Test
    fun `a proxy that changes its own cookie doesn't stop the renewal`() = runBlocking {
        val answers = AtomicInteger()
        answer { request ->
            val signedIn = request.getHeader("Cookie")!!.contains("grafana_session=new")
            when {
                request.path == ROTATE -> MockResponse().addHeader("Set-Cookie", "grafana_session=new; Path=/").setBody("{}")
                signedIn -> MockResponse().setBody("ok")
                else -> MockResponse().setResponseCode(401).setBody(NEEDS_ROTATION)
            }.addHeader("Set-Cookie", "balancer=${answers.incrementAndGet()}; Path=/")
        }
        assertEquals("ok", get("api/user"))
        assertEquals(listOf("/grafana/api/user", ROTATE, "/grafana/api/user"), List(server.requestCount) { server.takeRequest().path })
    }

    @Test
    fun `a proxy that changes its own cookie doesn't make an ended session look renewed`() = runBlocking {
        val answers = AtomicInteger()
        answer { MockResponse().setResponseCode(401).setBody(REVOKED).addHeader("Set-Cookie", "balancer=${answers.incrementAndGet()}; Path=/") }
        assertThrows<UnauthorizedException> { get("api/user") }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `live messages come over a socket of the session, which is renewed when it has to be`() = runBlocking {
        var isRenewed = false
        answer { request ->
            when {
                request.path == ROTATE -> MockResponse().setBody("{}").also { isRenewed = true }
                !isRenewed -> MockResponse().setResponseCode(401).setBody(NEEDS_ROTATION)
                request.path != "/grafana/api/live/ws" -> MockResponse().setBody("{}")
                else -> MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        val id = JSONObject(text).optInt("id")
                        if ("connect" in text) webSocket.send("""{"id":$id,"connect":{"ping":25,"pong":true}}""")
                        else webSocket.send("""{"id":$id,"subscribe":{}}""" + "\n" + """{"push":{"channel":"1/a/b/c","pub":{"data":{"x":1}}}}""")
                    }

                    // As servers do. Without an answer, the connection would stay for a while.
                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        webSocket.close(code, null)
                    }
                })
            }
        }
        val client = LiveClient.of(GrafanaRest(session)) { "1" }
        val message = withTimeout(10.seconds) { client.listen("a/b/c").filterIsInstance<LiveEvent.Message>().first() }
        client.close()
        assertEquals("""{"x":1}""", message.message.value.toString())
        val asked = server.takeRequest()
        assertEquals(base.toString().removeSuffix("/grafana/"), asked.getHeader("Origin"))
        assertTrue("grafana_session" in asked.getHeader("Cookie").orEmpty())
    }

    @Test
    fun `never reads the network on the calling thread`() = runBlocking {
        val client = OkHttpClient.Builder().socketFactory(ForbiddenThreadSockets(Thread.currentThread())).build()
        session = CookieGrafanaSession(base, session.user, SessionHttp(cookies, client))
        // Larger than what arrives together with the headers.
        val rest = " ".repeat(300_000)
        answer { MockResponse().setResponseCode(401).setBody((if (it.path == ROTATE) "{}" else NEEDS_ROTATION) + rest) }
        assertThrows<UnauthorizedException> { session.open(session.request("api/user").build()) }
        answer { MockResponse().setResponseCode(if (it.path == ROTATE) 200 else 401).setBody(NEEDS_ROTATION + rest) }
        assertThrows<UnauthorizedException> { session.open(session.request("api/user").build()) }
    }

    @Test
    fun `an answer to the former user leaves no cookies behind`() = runBlocking {
        val http = SessionHttp(cookies, OkHttpClient())
        server.enqueue(MockResponse().addHeader("Set-Cookie", "grafana_session=renewed; Path=/").setHeadersDelay(500, TimeUnit.MILLISECONDS))
        val late = async(Dispatchers.IO) { http.send(Request.Builder().url(base).build()).close() }
        server.takeRequest()
        http.clearCookies()
        late.await()
        assertEquals(null, cookies.getCookieHeader(""))
        server.enqueue(MockResponse().addHeader("Set-Cookie", "grafana_session=next; Path=/"))
        http.send(Request.Builder().url(base).build()).close()
        assertEquals("grafana_session=next", cookies.getCookieHeader(""))
    }
}
