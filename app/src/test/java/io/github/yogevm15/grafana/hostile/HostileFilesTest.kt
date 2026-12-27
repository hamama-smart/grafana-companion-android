package io.github.yogevm15.grafana.hostile

import io.github.yogevm15.grafana.dashboard.chart.parseSvg
import io.github.yogevm15.grafana.dashboard.panels.content.FeedException
import io.github.yogevm15.grafana.dashboard.panels.content.parseFeed
import io.github.yogevm15.grafana.dashboard.panels.geomap.readSvg
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.xmlpull.v1.XmlPullParserException

/** Files of other sites, read with Android's own XML parser. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class HostileFilesTest {
    private val problems = LinkedHashMap<String, String>()

    private fun read(name: String, texts: List<String>, isExpected: (Throwable) -> Boolean = { false }, reader: (String) -> Any?) {
        for (text in texts) trouble(isExpected) { reader(text) }?.let { problems.putIfAbsent(name + it.lines().take(2), "$name: $it\n  with ${text.take(600)}") }
    }

    /** Few letters that say a hundred million, if someone writes them all out. */
    private fun bomb(root: String, middle: String) = "<?xml version=\"1.0\"?><!DOCTYPE $root [<!ENTITY a0 \"aaaaaaaaaa\">" +
        (1..8).joinToString("") { "<!ENTITY a$it \"${"&a${it - 1};".repeat(10)}\">" } + "]>" + middle.replace("BOMB", "&a8;")

    @Test
    fun `pictures and news`() {
        val svg = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" width="24"><defs><linearGradient id="g"><stop offset="5%" stop-color="#f00"/></linearGradient><style>.a{fill:red;stroke:url(#g)} b , #c{x:y}</style></defs>
            <g transform="rotate(10 2 3) translate(1)"><path class="a" d="M1 2l3 4a1 1 0 01.5.5zC1 2 3 4 5 6"/><circle cx="1" r="2" style="fill:blue;opacity:.5"/><use href="#c" x="1"/><polygon id="c" points="1,2 3,4 5,6"/></g><text x="1" y="2">a&amp;b</text></svg>"""
        val feed = """<rss><channel><title>n</title><item><title>A &lt;b&gt;</title><link>http://x/a</link><pubDate>Sun, 27 Dec 2026 12:00:00 GMT</pubDate><enclosure url="http://x/i.png"/></item></channel></rss>"""
        val mutations = Mutations(7)
        fun variants(text: String) = List(500) { mutations.of(if (it % 2 == 0) text else mutations.of(text)) }
        read("svg", variants(svg) + "<svg><style>${"a ".repeat(500_000)}</style><path d=\"M0 0L1 1\"/></svg>" + bomb("svg", "<svg><text>BOMB</text><path d=\"M0 0L1 1\"/></svg>")) { parseSvg(it) }
        read("symbol", variants(svg) + bomb("svg", "<svg><text>BOMB</text><path d=\"M0 0L1 1\"/></svg>")) { readSvg(it) }
        read(
            "feed", variants(feed) + bomb("rss", "<rss><item><title>BOMB</title></item></rss>"), { it is IOException || it is XmlPullParserException || it is FeedException },
        ) { parseFeed(it.encodeToByteArray()) }
        assertEquals("", problems.values.joinToString("\n\n"))
        val drawn = "<?xml version=\"1.0\"?><!DOCTYPE svg [<!ENTITY ns \"http://ns.adobe.com/\">]><svg xmlns:x=\"&ns;\" viewBox=\"0 0 9 9\"><path d=\"M0 0L1 1\"/></svg>"
        assertTrue("a drawing program's own entities do no harm", parseSvg(drawn) != null && readSvg(drawn) != null)
    }
}
