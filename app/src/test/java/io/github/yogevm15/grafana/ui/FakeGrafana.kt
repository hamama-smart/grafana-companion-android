package io.github.yogevm15.grafana.ui

import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject

/** Answers like a small Grafana with one user and two dashboards. */
class FakeGrafana : Dispatcher() {
    @Volatile var isSignedIn = true
    @Volatile var userId = 1
    @Volatile var orgId = 1
    @Volatile var starAnswer = 200
    @Volatile var starredOnServer = false
    @Volatile var searchDelayMs = 0L
    @Volatile var userAnswer = 200
    @Volatile var userDelayMs = 0L
    @Volatile var alertsAnswer = 200
    @Volatile var isFiring = true
    @Volatile var starDelayMs = 0L
    @Volatile var hasNewDashboard = false
    val alertRequests = AtomicInteger()

    /** What the sign-in page says, or null when something else answers in its place. */
    @Volatile var loginSettings: String? = "{}"
    @Volatile var loginDelayMs = 0L
    @Volatile var givesCookie = true
    val logins = AtomicInteger()

    override fun dispatch(request: RecordedRequest): MockResponse {
        val path = request.path!!
        val signedIn = isSignedIn && request.getHeader("Cookie")?.contains("grafana_session=ok") == true
        return when {
            path == "/api/health" -> json("""{"database":"ok","version":"13.4.0"}""")
            path == "/login" && request.method == "POST" -> login(request).setHeadersDelay(loginDelayMs, TimeUnit.MILLISECONDS)
            path.startsWith("/login?") || path == "/login" -> loginSettings.let { settings ->
                if (settings == null) MockResponse().setResponseCode(302).addHeader("Location", "https://sso.example.com/")
                else json("<script>window.grafanaBootData = { settings: $settings };</script>")
            }
            path == "/bootdata" -> MockResponse().setResponseCode(302).addHeader("Location", "/login")
            path == "/logout" -> MockResponse().setResponseCode(302).addHeader("Location", "/login")
            !signedIn -> json("""{"message":"Unauthorized"}""").setResponseCode(401)
            path == "/api/user" -> json("""{"id":$userId,"login":"sam","orgId":$orgId}""").setResponseCode(userAnswer)
                .setHeadersDelay(userDelayMs, TimeUnit.MILLISECONDS)
            path == "/api/user/password" -> json("""{"message":"User password changed"}""")
            path == "/api/user/orgs" -> json("""[{"orgId":1,"name":"Main","role":"Viewer"}]""")
            path.startsWith("/api/user/stars") -> json("{}").setResponseCode(starAnswer).setHeadersDelay(starDelayMs, TimeUnit.MILLISECONDS)
            path.contains("dash-folder") -> json("""[{"uid":"ops","title":"Ops"}]""")
            path.contains("dash-db") -> json(
                """[{"uid":"a","title":"Web servers","folderUid":"ops","isStarred":$starredOnServer},{"uid":"b","title":"Orders"}""" +
                    (if (hasNewDashboard) """,{"uid":"n","title":"New - one","folderUid":"ops"}""" else "") + "]",
            ).setHeadersDelay(searchDelayMs, TimeUnit.MILLISECONDS)
            path.contains("alertmanager") -> {
                alertRequests.incrementAndGet()
                json(if (isFiring) """[{"labels":{"alertname":"Disk full"},"annotations":{},"status":{"state":"active"}}]""" else "[]").setResponseCode(alertsAnswer)
            }
            path.contains("grafana-assistant-app") -> json("""{"configured":true,"defaultModel":"m","models":[]}""")
            else -> MockResponse().setResponseCode(404)
        }
    }

    private fun login(request: RecordedRequest): MockResponse {
        logins.incrementAndGet()
        val sent = JSONObject(request.body.readUtf8())
        if (sent.getString("password") !in setOf("right", "admin")) {
            return json("""{"messageId":"password-auth.failed","message":"Invalid username or password"}""").setResponseCode(401)
        }
        isSignedIn = true
        return json("""{"message":"Logged in"}""").apply { if (givesCookie) addHeader("Set-Cookie", "grafana_session=ok; Path=/") }
    }

    private fun json(body: String) = MockResponse().setBody(body)
}
