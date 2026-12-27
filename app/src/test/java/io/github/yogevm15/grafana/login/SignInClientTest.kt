package io.github.yogevm15.grafana.login

import io.github.yogevm15.grafana.data.ConnectProblem
import io.github.yogevm15.grafana.data.MemoryCookieStore
import io.github.yogevm15.grafana.data.SessionHttp
import io.github.yogevm15.grafana.util.GrafanaUrls
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SignInClientTest {
    private val server = MockWebServer().apply { start() }
    private val elsewhere = MockWebServer().apply { start() }
    private val cookies = MemoryCookieStore("other=1")
    private val client = SignInClient(SessionHttp(cookies, OkHttpClient.Builder().readTimeout(1, TimeUnit.SECONDS).build()))
    private val urls = GrafanaUrls.of(server.url("/graf").toString())!!
    private val host = server.hostName

    @After
    fun tearDown() {
        server.shutdown()
        elsewhere.shutdown()
    }

    private fun answer(body: String = "", code: Int = 200, vararg headers: Pair<String, String>) = server.enqueue(
        MockResponse().setResponseCode(code).setBody(body).apply { headers.forEach { (name, value) -> addHeader(name, value) } },
    )

    private fun options(afterProvider: Boolean = false) = runBlocking { client.options(urls, afterProvider) }
    private fun signIn() = runBlocking { client.signIn(urls, "sam", SECRET) }

    private fun page(settings: String) = "<script>window.grafanaBootData = {\n user: {},\n settings: $settings,\n navTree: []\n};</script>"

    @Test
    fun `asks for the page and leaves the cookies alone`() {
        answer(page("""{"disableLoginForm":true,"loginError":""}"""), 200, "Set-Cookie" to "redirect_to=%2Fx")
        assertEquals(OptionsAnswer.Known(SignInOptions(hasForm = false), null), options())
        val request = server.takeRequest()
        assertEquals("/graf/login?disableAutoLogin=true", request.path)
        assertEquals("other=1", request.getHeader("Cookie"))
        assertEquals("other=1", cookies.getCookieHeader(""))
    }

    @Test
    fun `asks the newer way when the page has no settings`() {
        answer("<script>window.grafanaBootData = fetch()</script>")
        answer("""{"user":{},"settings":{"ldapEnabled":true}}""")
        assertEquals(OptionsAnswer.Known(SignInOptions(hasForeignPasswords = true), null), options())
        server.takeRequest()
        assertEquals("/graf/bootdata", server.takeRequest().path)

        answer("<script>window.grafanaBootData = fetch()</script>")
        answer("", 302, "Location" to "/graf/login")
        assertEquals(OptionsAnswer.Unreadable, options())
        answer("", 404)
        answer("", 404)
        assertEquals(OptionsAnswer.Unreadable, options())
    }

    @Test
    fun `a sign-in in front of Grafana is told apart`() {
        repeat(2) { answer("", 302, "Location" to "https://sso.example.com/start") }
        assertEquals(OptionsAnswer.Guarded, options())
        repeat(2) { answer("<html><title>Sign in to grafana.example.com</title></html>") }
        assertEquals(OptionsAnswer.Guarded, options())
        repeat(2) { answer("<html>403</html>", 403) }
        assertEquals(OptionsAnswer.Guarded, options())
        repeat(2) { answer("", 302, "Location" to "/oauth2/start?rd=x") }
        assertEquals("on the same host, outside of Grafana", OptionsAnswer.Guarded, options())
    }

    @Test
    fun `Grafana's own redirects`() {
        answer("", 302, "Location" to "/graf/")
        assertEquals(OptionsAnswer.SignedIn, options())
        answer("", 307, "Location" to "/graf/login/okta?redirectTo=x")
        assertEquals(OptionsAnswer.Known(SignInOptions(hasForm = false, providers = listOf(SignInProvider("okta", "Okta"))), null), options())
    }

    @Test
    fun `without an answer`() {
        answer("", 502)
        assertEquals(OptionsAnswer.Failed(ConnectProblem.ServerError(host, 502)), options())
        server.shutdown()
        assertEquals(OptionsAnswer.Failed(ConnectProblem.Refused(host)), options())
    }

    @Test
    fun `takes the message a service left behind`() {
        answer(page("""{"loginError":"User not a member"}"""), 200, "Set-Cookie" to "login_error=; Max-Age=0")
        cookies.setCookie("", "login_error=abc")
        assertEquals(OptionsAnswer.Known(SignInOptions(), "User not a member"), options(afterProvider = true))
        assertEquals("/graf/login", server.takeRequest().path)
        assertEquals("it is there only once", "other=1", cookies.getCookieHeader(""))
    }

    @Test
    fun `a password that is right leaves a session`() {
        server.enqueue(
            MockResponse().setBody("""{"message":"Logged in","redirectUrl":"/graf/"}""")
                .addHeader("Set-Cookie", "grafana_session=abc; Path=/graf; HttpOnly").addHeader("Set-Cookie", "grafana_session_expiry=1; Path=/graf"),
        )
        assertEquals(SignInAnswer.Accepted, signIn())
        val request = server.takeRequest()
        assertEquals("POST /graf/login HTTP/1.1", request.requestLine)
        val sent = JSONObject(request.body.readUtf8())
        assertEquals("sam", sent.getString("user"))
        assertEquals(SECRET, sent.getString("password"))
        assertFalse(request.headers.toString().contains(SECRET))
        assertEquals("other=1; grafana_session=abc; grafana_session_expiry=1", cookies.getCookieHeader(""))
    }

    @Test
    fun `every refusal has its own words`() {
        fun refused(code: Int, body: String): SignInProblem {
            answer(body, code)
            return (signIn() as SignInAnswer.Refused).problem.also { assertFalse(it.toString().contains(SECRET)) }
        }
        val wrong = SignInProblem.WrongPassword(1, false)
        assertEquals(wrong, refused(401, """{"statusCode":401,"messageId":"password-auth.failed","message":"Invalid username or password"}"""))
        assertEquals("Grafana 9", wrong, refused(401, """{"message":"Invalid username or password","traceID":""}"""))
        assertEquals(wrong, refused(400, """{"statusCode":400,"messageId":"form-auth.invalid","message":"bad login data"}"""))
        assertEquals(SignInProblem.Blocked, refused(401, """{"messageId":"login-attempt.blocked","message":"Login temporarily blocked"}"""))
        assertEquals(SignInProblem.Blocked, refused(429, """{"message":"slow down"}"""))
        assertEquals(SignInProblem.Disabled, refused(401, """{"statusCode":401,"messageId":"identity.disabled","message":"Unauthorized"}"""))
        assertEquals(SignInProblem.NoPasswords, refused(401, """{"message":"Login is disabled"}"""))
        assertEquals(SignInProblem.NoPasswords, refused(400, """{"messageId":"auth.client.notConfigured","message":"BadRequest"}"""))
        assertEquals(SignInProblem.Refused("Quota reached"), refused(403, """{"message":"Quota reached"}"""))
        assertEquals(SignInProblem.Refused("Error while trying to authenticate user"), refused(500, """{"message":"Error while trying to authenticate user"}"""))
        assertEquals(SignInProblem.Unreachable(ConnectProblem.ServerError(host, 502)), refused(502, "<html>Bad gateway</html>"))
        assertEquals(SignInProblem.Unreachable(ConnectProblem.ServerError(host, 500)), refused(500, "{}"))
    }

    @Test
    fun `a password never follows a redirect`() {
        listOf(301, 302, 307, 308).forEach { code ->
            answer("", code, "Location" to elsewhere.url("/login").toString())
            assertEquals("$code", SignInAnswer.Guarded, signIn())
        }
        answer("<html>Sign in</html>")
        assertEquals(SignInAnswer.Guarded, signIn())
        assertEquals(0, elsewhere.requestCount)
        assertEquals(5, server.requestCount)
    }

    @Test
    fun `no connection and no answer`() {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        assertEquals(SignInAnswer.Refused(SignInProblem.Unreachable(ConnectProblem.TimedOut(host))), signIn())
        server.shutdown()
        assertEquals(SignInAnswer.Refused(SignInProblem.Unreachable(ConnectProblem.Refused(host))), signIn())
    }

    @Test
    fun `mail for a forgotten password`() {
        fun reset(code: Int, body: String): SignInProblem? {
            answer(body, code)
            return runBlocking { client.sendResetMail(urls, "sam") }
        }
        assertNull(reset(200, """{"message":"Email sent"}"""))
        val request = server.takeRequest()
        assertEquals("/graf/api/user/password/send-reset-email", request.path)
        assertEquals("""{"userOrEmail":"sam"}""", request.body.readUtf8())
        assertEquals(SignInProblem.NoMail, reset(500, """{"message":"Failed to send email"}"""))
        assertEquals(SignInProblem.NoPasswords, reset(401, """{"message":"Not allowed to reset password when login form is disabled"}"""))
        assertEquals(SignInProblem.ForeignPassword, reset(401, """{"message":"Not allowed to reset password for LDAP or Auth Proxy user"}"""))
        assertTrue(reset(200, "<html>Sign in</html>") is SignInProblem.Unreachable)
    }

    @Test
    fun `a new password`() {
        fun change(code: Int, body: String): SignInProblem? {
            answer(body, code)
            return runBlocking { client.changePassword(urls, "admin", SECRET) }
        }
        assertNull(change(200, """{"message":"User password changed"}"""))
        val request = server.takeRequest()
        assertEquals("PUT /graf/api/user/password HTTP/1.1", request.requestLine)
        val sent = JSONObject(request.body.readUtf8())
        assertEquals(listOf("admin", SECRET, SECRET), listOf("oldPassword", "newPassword", "confirmNew").map(sent::getString))
        assertEquals(SignInProblem.PasswordTooShort, change(400, """{"message":"New password is too short","messageId":"password.password-policy-too-short"}"""))
        assertEquals(SignInProblem.PasswordTooWeak, change(400, """{"message":"New password doesn't comply","messageId":"password.password-policy-infringe"}"""))
        assertTrue(change(401, "") is SignInProblem.Unreachable)
    }

    private companion object {
        const val SECRET = "correct horse"
    }
}
