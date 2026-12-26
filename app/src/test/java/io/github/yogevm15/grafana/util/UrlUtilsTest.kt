package io.github.yogevm15.grafana.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UrlUtilsTest {

    @Test
    fun normalizeServerUrl_acceptsHttpsAndTrimsSlash() {
        val result = UrlUtils.normalizeServerUrl("https://Grafana.Example.COM/")
        assertEquals("https://grafana.example.com", result.getOrThrow())
    }

    @Test
    fun normalizeServerUrl_prependsHttpsForRemoteHost() {
        val result = UrlUtils.normalizeServerUrl("grafana.example.com")
        assertEquals("https://grafana.example.com", result.getOrThrow())
    }

    @Test
    fun normalizeServerUrl_allowsLoopbackHttpOnly() {
        assertEquals("http://127.0.0.1:3000", UrlUtils.normalizeServerUrl("127.0.0.1:3000").getOrThrow())
        assertEquals("http://localhost:3000", UrlUtils.normalizeServerUrl("http://localhost:3000/").getOrThrow())
        assertTrue(UrlUtils.normalizeServerUrl("http://grafana.example.com").isFailure)
    }

    @Test
    fun normalizeServerUrl_rejectsCredentialsQueryFragmentAndTraversal() {
        assertTrue(UrlUtils.normalizeServerUrl("https://user:pass@grafana.example.com").isFailure)
        assertTrue(UrlUtils.normalizeServerUrl("https://grafana.example.com?foo=bar").isFailure)
        assertTrue(UrlUtils.normalizeServerUrl("https://grafana.example.com#frag").isFailure)
        assertTrue(UrlUtils.normalizeServerUrl("https://grafana.example.com/../admin").isFailure)
        assertTrue(UrlUtils.normalizeServerUrl("javascript:alert(1)").isFailure)
    }

    @Test
    fun normalizeServerUrl_preservesSubpathAndRemovesDefaultPort() {
        val result = UrlUtils.normalizeServerUrl("https://example.com:443/grafana/")
        assertEquals("https://example.com/grafana", result.getOrThrow())
    }

    @Test
    fun sameOriginAndLoginPathChecks() {
        val base = "https://grafana.example.com/grafana"
        assertTrue(UrlUtils.isSameOrigin(base, "https://grafana.example.com:443/grafana/d/abc"))
        assertFalse(UrlUtils.isSameOrigin(base, "https://evil.example.com/grafana/d/abc"))
        assertFalse(UrlUtils.isSameOrigin(base, "http://grafana.example.com/grafana/d/abc"))
        assertTrue(UrlUtils.isLoginPath(base, "https://grafana.example.com/grafana/login"))
        assertTrue(UrlUtils.isLoginPath(base, "https://grafana.example.com/grafana/login/generic_oauth"))
        assertFalse(UrlUtils.isLoginPath(base, "https://grafana.example.com/grafana/d/abc"))
    }

    @Test
    fun dashboardAndAssistantUrlBuilders() {
        assertEquals(
            "https://grafana.example.com/d/demo-1?orgId=1&theme=dark&kiosk",
            UrlUtils.dashboardUrl("https://grafana.example.com", "demo-1", 1, darkTheme = true, kiosk = true),
        )
        assertEquals(
            "https://grafana.example.com/d/demo-1?orgId=2&theme=light&viewPanel=panel-4",
            UrlUtils.dashboardUrl(
                "https://grafana.example.com",
                "demo-1",
                2,
                darkTheme = false,
                kiosk = false,
                panelId = "panel-4",
            ),
        )
        assertEquals(
            "https://grafana.example.com/a/grafana-assistant-app/chat?orgId=1&theme=dark",
            UrlUtils.assistantChatUrl("https://grafana.example.com", 1, darkTheme = true),
        )
    }

    @Test
    fun safeExternalUrlChecks() {
        assertTrue(UrlUtils.isSafeExternalUrl("https://example.com/docs"))
        assertTrue(UrlUtils.isSafeExternalUrl("http://127.0.0.1:3000/api/health"))
        assertFalse(UrlUtils.isSafeExternalUrl("intent://open.grafana.com/#Intent;end"))
        assertFalse(UrlUtils.isSafeExternalUrl("file:///etc/passwd"))
        assertFalse(UrlUtils.isSafeExternalUrl("javascript:void(0)"))
    }
}
