package io.github.yogevm15.grafana

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.AndroidRuntimeException
import android.webkit.CookieManager
import android.webkit.WebView
import androidx.test.core.app.ApplicationProvider
import io.github.yogevm15.grafana.data.MemoryCookieStore
import io.github.yogevm15.grafana.data.SessionHttp
import io.github.yogevm15.grafana.data.WebViewCookieStore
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
        context.applicationInfo.javaClass.getField("dataExtractionRulesRes").setInt(context.applicationInfo, R.xml.data_extraction_rules)
        val left = listOf(0, 1).map { destination ->
            val scheme = Class.forName("android.app.backup.FullBackup")
                .getDeclaredMethod("getBackupScheme", Context::class.java, Int::class.javaPrimitiveType).apply { isAccessible = true }.invoke(null, context, destination)!!
            val excluded = scheme.javaClass.getMethod("maybeParseAndGetCanonicalExcludePaths").apply { isAccessible = true }.invoke(scheme) as Set<*>
            excluded.map { it!!.javaClass.getMethod("getPath").apply { isAccessible = true }.invoke(it) as String }.toSet()
        }
        val folders = listOf(context.dataDir, context.filesDir, File(context.dataDir, "shared_prefs"), context.getDatabasePath("a").parentFile!!, context.getExternalFilesDir(null)!!)
        for (excluded in left) assertEquals(emptyList<String>(), folders.map { it.canonicalPath }.filter { it !in excluded })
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
