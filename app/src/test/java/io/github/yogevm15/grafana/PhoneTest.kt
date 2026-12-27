package io.github.yogevm15.grafana

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.AndroidRuntimeException
import android.webkit.CookieManager
import android.webkit.WebView
import androidx.test.core.app.ApplicationProvider
import io.github.yogevm15.grafana.data.GrafanaApiClient
import io.github.yogevm15.grafana.data.MemoryCookieStore
import io.github.yogevm15.grafana.data.SessionHttp
import io.github.yogevm15.grafana.data.WebViewCookieStore
import io.github.yogevm15.grafana.login.SignInOptions
import io.github.yogevm15.grafana.util.GrafanaUrls
import io.github.yogevm15.grafana.web.Downloads
import io.github.yogevm15.grafana.web.PageFailure
import io.github.yogevm15.grafana.web.SessionCheck
import io.github.yogevm15.grafana.web.WebPane
import io.github.yogevm15.grafana.web.WebPaneHost
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowWebView

/** What Android and the state of the phone decide. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PhoneTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    /** Asks Android itself what it would leave out. It compares whole paths, so a folder above doesn't count. */
    @Test
    fun `nothing moves to another phone`() {
        val scheme = Class.forName("android.app.backup.FullBackup").getMethod("getBackupSchemeForTest", Context::class.java).invoke(null, context)!!
        val read = scheme.javaClass.methods.first { it.name == "parseNewBackupSchemeFromXmlLocked" }.apply { isAccessible = true }
        val left = listOf("cloud-backup", "device-transfer").map { section ->
            val excluded = HashSet<Any>()
            read.invoke(scheme, context.resources.getXml(R.xml.data_extraction_rules), section, excluded, HashMap<String, Set<Any>>())
            excluded.map { it.javaClass.getMethod("getPath").apply { isAccessible = true }.invoke(it) as String }.toSet()
        }
        val own = Context::class.java.getMethod("createCredentialProtectedStorageContext").invoke(context) as Context
        val folders = listOf(own, context.createDeviceProtectedStorageContext()).flatMap { c ->
            listOf(c.dataDir, c.filesDir, File(c.dataDir, "shared_prefs"), c.getDatabasePath("a").parentFile!!)
        } + context.getExternalFilesDir(null)!!
        for (excluded in left) assertEquals(emptyList<String>(), folders.map { it.canonicalPath }.filter { it !in excluded })
    }

    /** Android's own JSON library makes the word "null" of a null; the one of plain tests doesn't. */
    @Test
    fun `nothing is called null`() {
        assertEquals("null", JSONObject("""{"a":null}""").optString("a"))
        val user = GrafanaApiClient.parseUser(JSONObject("""{"id":1,"login":"ann","name":null,"email":null}"""), "Admin")
        assertEquals("ann", user.displayName)
        assertEquals("", user.email)
        val dashboard = GrafanaApiClient.parseDashboard(JSONObject("""{"uid":"a","title":"A","url":null,"folderUid":null,"folderTitle":null,"tags":["x",null]}"""))!!
        assertEquals(listOf("/d/a", null, null, listOf("x")), dashboard.run { listOf(url, folderUid, folderTitle, tags) })
        assertNull(GrafanaApiClient.parseFolder(JSONObject("""{"uid":null,"title":"A"}""")))
        val options = SignInOptions.of(JSONObject("""{"oauth":{"github":{"name":null}},"samlEnabled":true,"samlName":null,"loginHint":null,"passwordHint":null}"""))
        assertEquals(listOf("SAML", "GitHub"), options.providers.map { it.name })
        assertNull(options.userHint)
    }

    @Implements(CookieManager::class)
    class NoCookies {
        companion object {
            @JvmStatic @Implementation fun getInstance(): CookieManager = throw AndroidRuntimeException("Failed to load WebView provider: No WebView installed")
        }
    }

    @Implements(WebView::class)
    class NoWebView : ShadowWebView() {
        @Implementation
        @Suppress("FunctionName", "unused")
        fun __constructor__(context: Context) {
            throw AndroidRuntimeException("Failed to load WebView provider: No WebView installed for $context")
        }
    }

    @Test
    @Config(shadows = [NoCookies::class])
    fun `the session works without a WebView`() {
        val cookies = WebViewCookieStore()
        assertNull(cookies.getCookieHeader("http://a.local/"))
        cookies.setCookie("http://a.local/", "grafana_session=abc; Path=/; HttpOnly")
        cookies.flush()
        assertEquals("grafana_session=abc", cookies.getCookieHeader("http://a.local/api/user"))
        assertNull("nobody else's", cookies.getCookieHeader("http://b.local/api/health"))
        CoroutineScope(Dispatchers.Main).launch { cookies.clearAll() }
        ShadowLooper.idleMainLooper()
        assertNull(cookies.getCookieHeader("http://a.local/"))
    }

    @Test
    @Config(shadows = [NoCookies::class, NoWebView::class])
    fun `a page says that it needs a WebView`() {
        val host = object : WebPaneHost {
            override val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
            override val downloads = Downloads(activity, CoroutineScope(Dispatchers.Main), SessionHttp(MemoryCookieStore())) {}
            override fun chooseFiles(intent: Intent, onResult: (Array<Uri>?) -> Unit) = Unit
            override fun checkSession(onResult: (SessionCheck) -> Unit) = Unit
        }
        val pane = WebPane(host, GrafanaUrls.of("http://nas.local:3000")!!, WebPane.Kind.PAGE, "http://nas.local:3000/explore", dark = false)
        assertEquals(PageFailure.NoWebView, pane.failure)
        pane.reload()
        assertEquals(PageFailure.NoWebView, pane.failure)
        assertTrue(!pane.isLoading)
        pane.goBack()
        pane.destroy()
    }
}
