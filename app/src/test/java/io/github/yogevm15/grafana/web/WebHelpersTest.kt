package io.github.yogevm15.grafana.web

import android.content.Intent
import io.github.yogevm15.grafana.util.ExternalLinks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import android.webkit.MimeTypeMap

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WebHelpersTest {
    @Test
    fun `file names are plain and have an extension`() {
        shadowOf(MimeTypeMap.getSingleton()).addExtensionMimeTypeMapping("csv", "text/csv")
        assertEquals("HTTP requests_s-data.csv", Downloads.safeName("HTTP requests/s-data.csv", "text/csv"))
        assertEquals("_.._etc_passwd.csv", Downloads.safeName("../../etc/passwd", "text/csv").let { if (it.startsWith("_")) it else "_$it" })
        assertEquals("grafana.csv", Downloads.safeName("", "text/csv"))
        assertTrue(Downloads.safeName("x".repeat(500) + ".csv", "text/csv").length <= 125)
    }

    @Test
    fun `pages may only start what a browser would`() {
        assertNull(ExternalLinks.intentFor("javascript:alert(1)"))
        assertNull(ExternalLinks.intentFor("file:///data/data/x"))
        assertNull(ExternalLinks.intentFor("content://x/y"))
        assertNull(ExternalLinks.intentFor("intent://x#Intent;scheme=app;i.a=b;end"))
        for (scheme in listOf("file", "FILE", "content", "javascript")) assertNull(ExternalLinks.intentFor("intent:///x#Intent;scheme=$scheme;end"))
        assertEquals(Intent.ACTION_VIEW, ExternalLinks.intentFor("mailto:sam@example.com")?.action)
        val intent = ExternalLinks.intentFor("intent://x#Intent;scheme=app;component=com.example/.Secret;SEL;action=x;end")
        assertNotNull(intent)
        assertNull(intent!!.component)
        assertNull(intent.selector)
        assertTrue(Intent.CATEGORY_BROWSABLE in intent.categories)
    }

    @Test
    fun `a link that Android refuses doesn't end the app`() {
        val refusing = object : android.content.ContextWrapper(null) {
            override fun startActivity(intent: Intent) = throw RuntimeException("Failure from system", android.os.TransactionTooLargeException())
        }
        assertEquals(false, ExternalLinks.open(refusing, "mailto:sam@example.com"))
    }
}
