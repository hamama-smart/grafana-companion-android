package io.github.yogevm15.grafana.web

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.webkit.WebResourceRequest
import io.github.yogevm15.grafana.data.ConnectProblem
import io.github.yogevm15.grafana.data.MemoryCookieStore
import io.github.yogevm15.grafana.data.SessionHttp
import io.github.yogevm15.grafana.util.GrafanaUrls
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WebPaneTest {
    private val host = object : WebPaneHost {
        override val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        override val downloads = Downloads(activity, CoroutineScope(Dispatchers.Main), SessionHttp(MemoryCookieStore())) {}
        val checks = mutableListOf<(SessionCheck) -> Unit>()
        override fun chooseFiles(intent: Intent, onResult: (Array<Uri>?) -> Unit) = Unit
        override fun checkSession(onResult: (SessionCheck) -> Unit) {
            checks += onResult
        }
    }
    private var logins = 0

    private fun pane(path: String): WebPane {
        val urls = GrafanaUrls.of("http://nas.local:3000")!!
        return WebPane(host, urls, WebPane.Kind.PAGE, urls.pageUrl(path, dark = false, kiosk = true, orgId = 1)!!, dark = false)
            .also { it.onLoginRequired = { logins++ } }
    }

    private fun WebPane.loaded() = shadowOf(webView!!).lastLoadedUrl

    /** Whether the page kept the WebView from following the redirect. */
    private fun WebPane.redirect(target: String): Boolean = webView!!.webViewClient.shouldOverrideUrlLoading(
        webView!!,
        object : WebResourceRequest {
            override fun getUrl(): Uri = Uri.parse(target)
            override fun isForMainFrame() = true
            override fun isRedirect() = true
            override fun hasGesture() = false
            override fun getMethod() = "GET"
            override fun getRequestHeaders() = emptyMap<String, String>()
        },
    )

    @Test
    fun `follows a short link to the address in use`() {
        val pane = pane("goto/abc?orgId=1")
        assertTrue(pane.redirect("http://localhost:3000/d/a/web?from=now-6h&orgId=1"))
        assertEquals("the session comes first", 0, logins)
        host.checks.single()(SessionCheck.Valid)
        assertEquals("http://nas.local:3000/d/a/web?from=now-6h&orgId=1&theme=light&kiosk=true", pane.loaded())
        assertEquals(0, logins)
        assertNull(pane.failure)
    }

    @Test
    fun `a guard that wants a new sign-in gets it, also for a short link`() {
        val pane = pane("goto/abc?orgId=1")
        val start = pane.loaded()
        pane.redirect("https://sso.example.com/login?next=abc")
        host.checks.single()(SessionCheck.Ended)
        assertEquals(1, logins)
        assertNull(pane.failure)
        // The page kept its place and loads it afterwards.
        pane.webView!!.loadUrl("about:blank")
        pane.resumeAfterSignIn()
        assertEquals(start, pane.loaded())
        pane.webView!!.loadUrl("about:blank")
        pane.resumeAfterSignIn()
        assertEquals("about:blank", pane.loaded())
    }

    @Test
    fun `a page that leads elsewhere says so instead of asking to sign in`() {
        val pane = pane("d/a?orgId=1")
        val start = pane.loaded()
        pane.redirect("https://other.example.com/x")
        host.checks.single()(SessionCheck.Valid)
        assertEquals(PageFailure.LeadsElsewhere("other.example.com"), pane.failure)
        assertEquals(0, logins)
        pane.reload()
        assertNull(pane.failure)
        assertEquals(start, pane.loaded())
    }

    @Test
    fun `without an answer about the session the page can be tried again`() {
        val pane = pane("goto/abc?orgId=1")
        pane.redirect("http://localhost:3000/d/a")
        host.checks.single()(SessionCheck.Unknown(ConnectProblem.TimedOut("nas.local")))
        assertEquals(PageFailure.Unreachable(ConnectProblem.TimedOut("nas.local")), pane.failure)
    }

    @Test
    fun `an answer about an earlier load changes nothing`() {
        val pane = pane("goto/abc?orgId=1")
        pane.redirect("http://localhost:3000/d/a")
        pane.load("http://nas.local:3000/d/b")
        val now = pane.loaded()
        host.checks.single()(SessionCheck.Valid)
        assertEquals(now, pane.loaded())
        pane.destroy()
        host.checks.single()(SessionCheck.Ended)
        assertEquals(0, logins)
    }

    @Test
    fun `a dashboard that the app shows itself doesn't take the place of the page`() {
        val pane = pane("explore")
        val before = pane.url
        val asked = mutableListOf<String>()
        pane.takesOver = {
            asked += it
            "/d/a" in it
        }
        fun visit(path: String) = pane.webView!!.webViewClient.doUpdateVisitedHistory(pane.webView!!, "http://nas.local:3000/$path", false)
        visit("d/a")
        // Grafana fills in the time range of the dashboard before the page is back.
        visit("d/a/web?from=now-6h")
        assertEquals(before, pane.url)
        assertEquals(1, asked.size)
        pane.webView!!.webViewClient.doUpdateVisitedHistory(pane.webView!!, before, false)
        visit("d/a")
        assertEquals("once more", 2, asked.size)
        visit("d/b")
        assertEquals("http://nas.local:3000/d/b", pane.url)
        visit("d/b?from=now-1h")
        assertEquals("http://nas.local:3000/d/b?from=now-1h", pane.url)
    }

    @Test
    fun `the way to the sign-in page keeps the address of the page`() {
        val pane = pane("d/a?from=now-1h")
        val before = pane.url
        assertFalse(pane.redirect("http://nas.local:3000/d/a/web?from=now-1h"))
        assertTrue(pane.redirect("http://nas.local:3000/login"))
        assertEquals(1, logins)
        assertEquals(before, pane.url)
    }

    private fun loginPane(path: String): WebPane = WebPane(
        host, GrafanaUrls.of("http://nas.local:3000")!!, WebPane.Kind.LOGIN, "http://nas.local:3000/$path", dark = false,
    ).also { it.onLoginRequired = { logins++ } }

    @Test
    fun `a sign-in service ends where Grafana's own form would begin`() {
        val pane = loginPane("login/github")
        assertFalse(pane.redirect("https://github.com/login/oauth/authorize?client_id=x"))
        assertFalse("back with the answer", pane.redirect("http://nas.local:3000/login/github?code=abc"))
        assertFalse("signed in", pane.redirect("http://nas.local:3000/"))
        assertEquals(0, logins)
        assertTrue("before the page uses up the explanation", pane.redirect("http://nas.local:3000/login"))
        assertEquals(1, logins)
    }

    @Test
    fun `also when the page of a new account leads there by itself`() {
        val pane = loginPane("signup")
        pane.webView!!.webViewClient.doUpdateVisitedHistory(pane.webView!!, "http://nas.local:3000/login", false)
        assertEquals(1, logins)
        assertEquals("http://nas.local:3000/signup", pane.url)
    }

    @Test
    fun `Grafana's form shows for those who asked for it`() {
        val pane = loginPane("login")
        assertFalse(pane.redirect("http://nas.local:3000/login?redirectTo=%2F"))
        pane.webView!!.webViewClient.doUpdateVisitedHistory(pane.webView!!, "http://nas.local:3000/login", false)
        assertEquals(0, logins)
    }
}
