package io.github.yogevm15.grafana.data

import java.net.ConnectException
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertPathValidatorException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class ServerProbeTest {
    private val server = MockWebServer()
    private val probe = ServerProbe(SessionHttp(MemoryCookieStore(), OkHttpClient()))
    private val healthy = """{"database":"ok","version":"13.4.0"}"""

    @Before
    fun setUp() = server.start()

    @After
    fun tearDown() = server.shutdown()

    private fun answer(handler: (RecordedRequest) -> MockResponse) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = handler(request)
        }
    }

    private fun find(input: String) = runBlocking { probe.find(input) }

    private fun problem(input: String) = (find(input) as ProbeResult.Failed).problem

    private val address get() = "${server.hostName}:${server.port}"

    @Test
    fun `finds the sub-path from a pasted page`() {
        answer { if (it.path == "/ops/grafana/api/health") MockResponse().setBody(healthy) else MockResponse().setResponseCode(404) }
        val found = find("http://$address/ops/grafana/d/abc/web-servers?from=now-6h&to=now") as ProbeResult.Found
        assertEquals("http://$address/ops/grafana/", found.baseUrl.toString())
        assertEquals("13.4.0", found.health.version)
    }

    @Test
    fun `falls back to http on a local network`() {
        answer { MockResponse().setBody(healthy) }
        assertEquals("http://$address/", (find(address) as ProbeResult.Found).baseUrl.toString())
    }

    @Test
    fun `follows a redirect to the real address`() {
        answer { request ->
            if (request.path == "/api/health") {
                MockResponse().setResponseCode(301).addHeader("Location", "/grafana/api/health")
            } else {
                MockResponse().setBody(healthy)
            }
        }
        assertEquals("http://$address/grafana/", (find("http://$address") as ProbeResult.Found).baseUrl.toString())
    }

    @Test
    fun `names what stands in the way`() {
        val host = server.hostName
        answer { MockResponse().setBody("<html>hello</html>") }
        assertEquals(ConnectProblem.NotGrafana(host), problem("http://$address"))
        answer { MockResponse().setResponseCode(503).setBody("""{"database":"failing"}""") }
        assertEquals(ConnectProblem.DatabaseDown(host), problem("http://$address"))
        answer { MockResponse().setResponseCode(502) }
        assertEquals(ConnectProblem.ServerError(host, 502), problem("http://$address"))
        answer { MockResponse().setResponseCode(401).addHeader("WWW-Authenticate", "Basic realm=x") }
        assertEquals(ConnectProblem.BasicAuth(host), problem("http://$address"))
        answer { MockResponse().setResponseCode(302).addHeader("Location", "https://sso.example.com/login") }
        assertEquals(ConnectProblem.GuardedBy("sso.example.com", server.url("/")), problem("http://$address"))
        assertEquals(ConnectProblem.InvalidAddress, problem("not an address"))
        assertEquals(ConnectProblem.PublicHttp("grafana.example.com"), problem("http://grafana.example.com"))
    }

    @Test
    fun `tells when a server only speaks http`() {
        ServerSocket(0).use { socket ->
            thread(isDaemon = true) {
                runCatching {
                    while (true) socket.accept().use { it.getOutputStream().write("HTTP/1.1 400 Bad Request\r\n\r\n".toByteArray()) }
                }
            }
            assertEquals(ConnectProblem.NotHttps("127.0.0.1"), problem("https://127.0.0.1:${socket.localPort}"))
        }
    }

    @Test
    fun `explains connection errors`() {
        fun of(e: Exception) = ServerProbe.problemOf(e, "h")
        assertEquals(ConnectProblem.HostNotFound("h"), of(UnknownHostException()))
        assertEquals(ConnectProblem.TimedOut("h"), of(SocketTimeoutException()))
        assertEquals(ConnectProblem.Refused("h"), of(ConnectException()))
        assertEquals(ConnectProblem.WrongCertificateName("h"), of(SSLPeerUnverifiedException("x")))
        assertEquals(
            ConnectProblem.UntrustedCertificate("h"),
            of(SSLHandshakeException("x").apply { initCause(CertPathValidatorException("Trust anchor not found")) }),
        )
        assertEquals(ConnectProblem.NotHttps("h"), of(SSLHandshakeException("WRONG_VERSION_NUMBER")))
    }
}
