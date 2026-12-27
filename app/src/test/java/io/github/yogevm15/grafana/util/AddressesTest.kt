package io.github.yogevm15.grafana.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AddressesTest {
    private fun candidates(input: String) =
        (ServerAddress.parse(input) as ServerAddress.Parsed.Candidates).urls.map { it.toString() }

    @Test
    fun `understands typed and pasted addresses`() {
        assertEquals(listOf("https://grafana.example.com/"), candidates(" grafana.example.com "))
        assertEquals(listOf("https://example.com/grafana/", "https://example.com/"), candidates("https://example.com/grafana/d/abc/title?orgId=1"))
        assertEquals(listOf("https://example.com/"), candidates("example.com/login"))
        assertEquals(
            listOf("https://192.168.1.20/", "http://192.168.1.20/", "http://192.168.1.20:3000/"),
            candidates("192.168.1.20"),
        )
        assertEquals(listOf("https://nas.local:3000/", "http://nas.local:3000/"), candidates("nas.local:3000"))
        assertEquals(listOf("http://[fd00::1]:3000/"), candidates("http://[fd00::1]:3000"))
        assertEquals("without the brackets", "https://[fd00::1]/", candidates("fd00::1").first())
    }

    @Test
    fun `finds a server below a word that Grafana uses as well`() {
        assertEquals(listOf("https://example.com/", "https://example.com/monitoring/"), candidates("https://example.com/monitoring"))
        assertEquals(listOf("https://example.com/", "https://example.com/monitoring/"), candidates("https://example.com/monitoring/d/abc/title"))
        assertEquals(listOf("https://example.com/", "https://example.com/admin/grafana/"), candidates("example.com/admin/grafana/login"))
    }

    @Test
    fun `takes an address that was pasted twice for one`() {
        assertEquals(listOf("https://example.com/grafana/", "https://example.com/"), candidates("https://example.com/grafanahttps://example.com/grafana"))
        assertEquals(listOf("https://example.com/"), candidates("https://https://example.com"))
        assertEquals("https://example.com/", candidates("https://example.com/login?redirectTo=https://example.org/").first())
    }

    @Test
    fun `refuses what can't work`() {
        assertEquals(ServerAddress.Parsed.Invalid, ServerAddress.parse(""))
        assertEquals(ServerAddress.Parsed.Invalid, ServerAddress.parse("ftp://example.com"))
        assertEquals(ServerAddress.Parsed.Invalid, ServerAddress.parse("my grafana"))
        assertEquals(ServerAddress.Parsed.PublicHttp("example.com"), ServerAddress.parse("http://example.com"))
    }

    @Test
    fun `knows private networks`() {
        listOf("10.0.0.1", "172.20.1.1", "100.100.1.1", "127.0.0.1", "nas", "grafana.lan", "[fe80::1]", "::1").forEach {
            assertTrue(it, ServerAddress.isLocalHost(it))
        }
        listOf("172.32.0.1", "8.8.8.8", "100.128.0.1", "example.com", "10.example.com", "2001:db8::1").forEach {
            assertFalse(it, ServerAddress.isLocalHost(it))
        }
    }

    private val urls = GrafanaUrls.of("https://example.com/grafana")!!

    @Test
    fun `turns links into paths and back`() {
        assertEquals("d/abc/web?from=now-6h&var-host=a", urls.pathOf("https://example.com/grafana/d/abc/web?from=now-6h&var-host=a"))
        assertEquals("", urls.pathOf("https://example.com/grafana"))
        assertNull(urls.pathOf("https://example.com/other"))
        assertNull(urls.pathOf("https://example.org/grafana/d/abc"))
        val expected = "https://example.com/grafana/d/abc?from=now-6h"
        listOf("d/abc?from=now-6h", "/d/abc?from=now-6h", "/grafana/d/abc?from=now-6h", expected).forEach {
            assertEquals(it, expected, urls.resolve(it).toString())
        }
        listOf("https://example.org/d/abc", "javascript:alert(1)", "//example.org/d/abc", "../secret").forEach {
            assertNull(it, urls.resolve(it)?.takeIf { url -> url.host != "example.com" || !url.encodedPath.startsWith("/grafana/") })
        }
    }

    @Test
    fun `keeps variables and adds only what is missing`() {
        assertEquals(
            "https://example.com/grafana/d/abc?var-q=a%20b&var-q=c&theme=dark&kiosk=true&orgId=3",
            urls.pageUrl("d/abc?var-q=a%20b&var-q=c", dark = true, kiosk = true, orgId = 3),
        )
        assertEquals(
            "https://example.com/grafana/d/abc?orgId=1&theme=light",
            urls.pageUrl("d/abc?orgId=1&kiosk", dark = false, kiosk = false, orgId = 3),
        )
        assertEquals("https://example.com/grafana/d/abc?from=now-1h", urls.shareUrl("https://example.com/grafana/d/abc?from=now-1h&kiosk=true&theme=dark"))
    }

    @Test
    fun `makes links to share`() {
        assertEquals("https://example.com/grafana/d/abc?from=now-1h&orgId=2", urls.pageLink("d/abc?from=now-1h", 2))
        assertEquals("https://example.com/grafana/d/abc?orgId=1", urls.pageLink("d/abc?orgId=1", 2))
        assertEquals(listOf("var-a" to "1", "var-a" to "x&y", "b" to ""), parametersOf("d/abc?var-a=1&var-a=x%26y&b#top"))
        assertEquals(emptyList<Pair<String, String>>(), parametersOf("d/abc"))
        assertEquals("web", GrafanaUrls.dashboardSlugOfPath("d/abc/web?x=1"))
        assertNull(GrafanaUrls.dashboardSlugOfPath("d/abc"))
    }

    @Test
    fun `recognises pages`() {
        assertTrue(urls.isLoginPage("https://example.com/grafana/login?redirectTo=%2F"))
        assertTrue(urls.isLoginPage("https://example.com/grafana/login/generic_oauth"))
        assertFalse(urls.isLoginPage("https://example.com/login"))
        assertFalse(urls.isLoginPage("https://example.com/grafana/d/login"))
        assertEquals("abc", GrafanaUrls.dashboardUidOfPath("d/abc/title?x=1"))
        assertNull(GrafanaUrls.dashboardUidOfPath("dashboards/f/abc"))
        assertEquals("https://example.com/d/a", GrafanaUrls.findLink("Look at this: https://example.com/d/a."))
        assertNull(GrafanaUrls.findLink("nothing here"))
    }

    @Test
    fun `reads and writes time ranges`() {
        val url = "https://example.com/d/a?from=now-90m&to=now&var-x=1"
        assertEquals(90 to 'm', TimeRange.of(url)?.last)
        assertNull(TimeRange.of("https://example.com/d/a"))
        assertEquals(1700000000000 to 1700003600000, TimeRange("1700000000000", "1700003600000").absolute)
        assertEquals(1700000000000, TimeRange("2023-11-14T22:13:20.000Z", "now").from.let { java.time.Instant.parse(it).toEpochMilli() })
        assertEquals("https://example.com/d/a?var-x=1&from=now-1h", withParameters(url, mapOf("from" to "now-1h", "to" to null)))
    }
}
