package io.github.yogevm15.grafana.dashboard.panels.content

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private val LIGHT = HtmlPalette(Color(0xFF1F1B19), Color(0xFF504440), Color(0xFFA23F00), Color(0xFFFBF2EF), Color(0xFFEAE1DE), Color(0xFFD4C3BD))
private val DARK = HtmlPalette(Color(0xFFEAE1DE), Color(0xFFD4C3BD), Color(0xFFFFB595), Color(0xFF1F1B19), Color(0xFF393432), Color(0xFF504440))

/** HTML in, boxes out. */
class TextTest {
    private fun tree(node: Node): String = when (node) {
        is TextNode -> node.text
        is Element -> "<${node.tag}>" + node.children.joinToString("") { tree(it) } + "</>"
    }

    private fun parsed(html: String) = parseHtml(html).children.joinToString("") { tree(it) }

    private fun page(html: String, palette: HtmlPalette = LIGHT) = layOut(parseHtml(html), palette).flows

    private fun all(flows: List<Flow>): List<Flow> = flows.flatMap { f ->
        listOf(f) + when (f) {
            is Stack -> all(f.children)
            is Items -> f.items.flatMap { all(it.children) }
            is HtmlTable -> f.rows.flatten().flatMap { all(it.children) }
            is Fold -> all(f.summary + f.children)
            else -> emptyList()
        }
    }

    private fun lines(html: String, palette: HtmlPalette = LIGHT) = all(page(html, palette)).filterIsInstance<Lines>()
    private fun text(html: String) = lines(html).map { l -> l.runs.joinToString("") { it.text } }

    @Test fun readsHtmlLikeABrowser() {
        assertEquals("<b>x</>y", parsed("<b>x</b>y"))
        assertEquals("<ul><li>a</><li>b<ul><li>c</></></></>", parsed("<ul><li>a<li>b<ul><li>c</ul></ul>"))
        assertEquals("<p>a</><p>b</>", parsed("<p>a<p>b"))
        assertEquals("<p>a</><div>b</>", parsed("<p>a<div>b</div>"))
        assertEquals("<table><tr><td>1</><td>2</></><tr><td>3</></></>", parsed("<table><tr><td>1<td>2<tr><td>3</table>"))
        assertEquals("a < b <3 & <c>", parsed("a < b <3 &amp; &lt;c&gt;"))
        assertEquals("<div>a</>b", parsed("</p></b><div>a</span></div></div>b"))
        assertEquals("a<br></>b", parsed("a<br/>b"))
        assertEquals("ab", parsed("a<!-- <b>no</b> -->b"))
        assertEquals("<a>x</>", parsed("<a title='1 > 0' href=\"y\">x</a>"))
        assertEquals("<b>open", parsed("<b>open").removeSuffix("</>"))
    }

    @Test fun knowsTheLettersOfOtherLanguages() {
        assertEquals("Información, ação, Über, Ærø, naïve", decodeEntities("Informaci&oacute;n, a&ccedil;&atilde;o, &Uuml;ber, &AElig;r&oslash;, na&iuml;ve"))
        assertEquals("&bogus; a&b", decodeEntities("&bogus; a&b"))
    }

    @Test fun anAddressWithoutQuotesMayEndWithASlash() {
        assertEquals("https://grafana.com/", lines("<a href=https://grafana.com/>Grafana</a> and").single().runs.first().look.link)
        // Browsers ignore the slash, and people write it.
        assertEquals("https://a.b", lines("<a href=\"https://a.b\" target=\"_blank\"/>Repo</a> and").single().runs.first().look.link)
        assertEquals("80px", (parseHtml("<img src=a.png width=80px/>").children.single() as Element).attributes["width"])
    }

    @Test fun aLineOfCodeInThreeMarksDoesNotSwallowTheRest() {
        val html = markdownToHtml("Run:\n\n```kubectl get pods```\n\nThen <b>look</b>\n\n<div>box</div>")
        assertTrue(html, "<code>kubectl get pods</code>" in html && "<b>look</b>" in html && "<div>box</div>" in html)
    }

    @Test fun indentedLinesAreCode() {
        assertEquals("<p>Run</p><pre data-language=\"\">a &lt;b&gt;\n\n  c</pre><p>then</p>", markdownToHtml("Run\n\n    a <b>\n\n      c\n\nthen"))
        assertFalse("<pre" in markdownToHtml("- one\n\n    more of it\n- two\n\n        and this"))
        assertFalse("<pre" in markdownToHtml("words\n    go on"))
    }

    @Test fun linksCanHaveTheirAddressElsewhere() {
        val html = markdownToHtml("See [the docs][1], [Runbook] and ![x][pic], not [this][no] or [that].\n\n[1]: https://a.b/c\n[runbook]: <https://r.b> \"Title\"\n[pic]: /p.png")
        assertEquals("<p>See <a href=\"https://a.b/c\">the docs</a>, <a href=\"https://r.b\">Runbook</a> and <img src=\"/p.png\" alt=\"x\">, not [this][no] or [that].</p>", html)
    }

    @Test fun cellsOverSeveralRowsKeepTheirPlace() {
        val table = all(page("<table><tr><th rowspan=2>Host</th><th colspan=2>CPU</th></tr><tr><th>user</th><th>sys</th></tr><tr><td>web</td><td>1</td><td>2</td></tr></table>")).filterIsInstance<HtmlTable>().single()
        assertEquals(listOf("0:0", "0:1", "1:1", "1:2", "2:0", "2:1", "2:2"), table.places().map { "${it.row}:${it.column}" })
    }

    @Test fun nothingThatRunsIsKept() {
        assertEquals("ab", parsed("a<script>alert('<b>')</script>b"))
        assertEquals("a", parsed("a<style>.x { color: red }"))
        assertEquals("<b>x</>", parsed("<svg><text>no</text></svg><b onclick=\"alert(1)\">x</b>"))
        val link = lines("<a href='javascript:alert(1)'>x</a><a href='https://a.b'>y</a>").single().runs
        assertNull(link[0].look.link)
        assertEquals("https://a.b", link[1].look.link)
        assertTrue(parseStyle("background: url(http://evil/x.png); color: red").keys == setOf("color"))
    }

    @Test fun survivesAnything() {
        val deep = "<div>".repeat(5000) + "x"
        assertEquals(listOf("x"), text(deep))
        listOf("", "<", "<<<>>>", "</", "<a", "<a href=\"", "&", "&#99999999;", "&#xD800;", "<table></table>", "<table><tr></tr></table>", "<ul></ul>", "<img>", "<img src=''>", "<hr", "<pre></pre>", "<!--", "<td>x", "\u0000")
            .forEach { page(it); page(markdownToHtml(it)) }
        page("<div style=\"${"padding:".repeat(2000)}\">x</div>")
        page(markdownToHtml("<" + "a ".repeat(20_000)))
    }

    @Test fun decodesEntities() {
        assertEquals("a & b © “x” → é A ’ &nope; &", decodeEntities("a &amp; b &copy; &ldquo;x&rdquo; &rarr; &eacute; &#65; &#x2019; &nope; &"))
        assertEquals("&lt;a b=&quot;c&quot;&gt; &amp;", escapeHtml("<a b=\"c\"> &"))
    }

    @Test fun oneSpaceForMany() {
        assertEquals(listOf("a b c"), text("  a \n  b<b> </b> c "))
        assertEquals(listOf("a\nb"), text("a <br> b<br>"))
        assertEquals(listOf("a", "b"), text("<div> a </div> <div>\n b</div>"))
        assertEquals(listOf("  a\n   b"), text("<pre>\n  a\n   b\n</pre>"))
        assertEquals(listOf("“x”"), text("<q>x</q>"))
        assertEquals(listOf("ABC Def"), text("<span style='text-transform:uppercase'>abc</span> <span style='text-transform:capitalize'>def</span>"))
    }

    @Test fun readsColors() {
        assertEquals(Color(0xFFFF0000), cssColor("red"))
        assertEquals(Color(0xFFFF8800), cssColor("#F80"))
        assertEquals(Color(0x80FF8800), cssColor("#ff880080"))
        assertEquals(Color(1f, 0.5f, 0f, 0.5f), cssColor("rgba(255, 50%, 0, .5)"))
        assertEquals(Color(0xFF00FF00), cssColor("hsl(120, 100%, 50%)"))
        listOf("", "#12", "#ggg", "rgb(1,2)", "var(--x)", "inherit", "rgb(a,b,c)").forEach { assertNull(it, cssColor(it)) }
        assertEquals(2, cssFill("linear-gradient(to right, #111 10%, rgba(0,0,0,0.5))")!!.colors.size)
        assertTrue(cssFill("linear-gradient(to right, #111, #222)")!!.isHorizontal)
        assertEquals(Color(0xFF333333), cssFill("#333 no-repeat")!!.colors.single())
        assertNull(cssFill("none"))
        assertNull(cssFill("transparent"))
    }

    @Test fun readsLengths() {
        assertEquals(12f, cssLength("12px"))
        assertEquals(28f, cssLength("2em"))
        assertEquals(16f, cssLength("12pt"))
        assertEquals(50f, cssLength("25%", whole = 200f))
        assertNull(cssLength("25%"))
        assertNull(cssLength("calc(1px + 2px)"))
        assertEquals(Sides(1f, 2f, 3f, 2f), cssSides(parseStyle("padding: 1px 2px 3px"), "padding", 14f))
        assertEquals(Sides(4f, 4f, 4f, 9f), cssSides(parseStyle("padding: 4px; padding-left: 9px"), "padding", 14f))
        assertEquals(56f, cssFontSize("200px", 14f))
        assertEquals(28f, cssFontSize("200%", 14f))
        assertEquals(2f, cssBorder("2px solid #fff")!!.width)
        assertNull(cssBorder("none"))
    }

    @Test fun textStaysReadable() {
        val white = "<span style='color:white'>x</span>"
        assertEquals(LIGHT.text, lines(white, LIGHT).single().runs.single().look.color)
        assertEquals(Color.White, lines(white, DARK).single().runs.single().look.color)
        val yellow = lines("<b style='color:#FADE2A'>x</b>", LIGHT).single().runs.single().look.color
        assertTrue(contrast(yellow, LIGHT.ground) >= 2.5f && yellow != LIGHT.text)
        assertEquals(Color(0xFFFADE2A), lines("<b style='color:#FADE2A'>x</b>", DARK).single().runs.single().look.color)
        // Plain text follows the ground it stands on.
        assertEquals(Color(0xFF1B1B1F), lines("<div style='background:#ffeecc'>x</div>", DARK).single().runs.single().look.color)
        assertEquals(Color.White, lines("<table><tr bgcolor=navy><td>x</table>", LIGHT).single().runs.single().look.color)
    }

    @Test fun stylesText() {
        val run = lines("<p style='font-size:20px;text-align:center'><span style='font-weight:bold;font-style:italic;text-decoration:underline'>x</span></p>").single()
        assertEquals(TextAlign.Center, run.align)
        with(run.runs.single().look) { assertTrue(size == 20f && weight == 700 && italic && underline) }
        assertEquals(TextAlign.Center, lines("<center><h1>x</h1></center>").single().align)
        assertEquals(24f, lines("<h1>x</h1>").single().runs.single().look.size)
        with(lines("<font color='#00f' size='+2'>x</font>").single().runs.single().look) { assertEquals(22f, size); assertEquals(Color.Blue, color) }
        assertEquals(1, lines("a<sup>2</sup>").single().runs[1].look.shift)
        assertNotNull(lines("<code>x</code>").single().runs.single().look.badge)
        assertTrue(lines("<b style='display:none'>x</b>").isEmpty())
    }

    @Test fun boxes() {
        val box = page("<div style='padding:8px;border-left:4px solid red;border-radius:50%;width:50%;margin:0 auto'>x</div>").single().box
        assertEquals(4f, box.start!!.width)
        assertNull(box.top)
        assertTrue(box.isRound && box.isCentered && box.widthShare == 0.5f && box.padding.top == 8f)
        val row = page("<div style='display:flex;gap:4px'><div style='flex:1'>a</div><div style='margin-left:auto'>b</div></div>").single() as Stack
        assertEquals(4f, row.flex!!.gap)
        assertEquals(1f, row.children[0].box.grow)
        assertTrue(row.children[1].box.isPushed)
        assertEquals(2, (page("<div style='float:left'>a</div><div style='float:left'>b</div>").single() as Stack).children.size)
        assertTrue(layOut(parseHtml("<div class='center-vh'>x</div>"), LIGHT).isCentered)
        assertFalse(layOut(parseHtml("<div>x</div>"), LIGHT).isCentered)
        // The margin of a title counts through the div around it.
        assertEquals(14f, page("<div><h1>x</h1></div>").single().box.margin.top)
    }

    @Test fun pictures() {
        val picture = page("<center><a href='/d/x'><img src='/public/a.png' width='100' alt='Logo'></a></center>").let(::all).filterIsInstance<Picture>().single()
        assertEquals("/d/x", picture.link)
        assertEquals(100f, picture.width)
        assertEquals(TextAlign.Center, picture.align)
        assertEquals("Logo", picture.alt)
        assertTrue(page("<img src=a height=20> text").single().let { it is Stack && it.flex != null && it.children.size == 2 })
        assertEquals(2, page("<img src=a height=200> text").size)
        assertEquals("https://x.y/z", (page("<iframe src='https://x.y/z'>no</iframe>").single() as Embed).url)
    }

    @Test fun tables() {
        val table = page("<table><thead><tr><th>A<th>B</thead><tbody><tr><td colspan=2 align=right>c</table>").single() as HtmlTable
        assertTrue(table.hasLines)
        assertEquals(2, table.rows[1].single().span)
        assertEquals(TextAlign.End, table.rows[1].single().align)
        assertFalse((page("<table border=0><tr><td>x</table>").single() as HtmlTable).hasLines)
    }

    @Test fun columnsShareTheRoom() {
        fun widths(room: Int, isWide: Boolean, min: List<Int>, max: List<Int>) = columnWidths(min.size, min.indices.map { it to 1 }, room, isWide, 240, min::get, max::get)
        assertArrayEquals(intArrayOf(50, 80), widths(300, false, listOf(20, 20), listOf(50, 80)))
        assertArrayEquals(intArrayOf(135, 165), widths(300, true, listOf(20, 20), listOf(50, 80)))
        assertEquals(200, widths(200, false, listOf(20, 60), listOf(100, 240)).sum())
        assertArrayEquals(intArrayOf(150, 150), widths(200, false, listOf(150, 150), listOf(200, 200)))
        assertArrayEquals(intArrayOf(10), widths(Constraints.Infinity, true, listOf(5), listOf(10)))
    }

    private fun md(markdown: String) = markdownToHtml(markdown)

    @Test fun markdown() {
        assertEquals("<h1>Title</h1><p>a <b>b</b> <i>c</i> <s>d</s> <code>e</code></p>", md("# Title\n\na **b** *c* ~~d~~ `e`"))
        assertEquals("<ul><li>a</li><li>b<ul><li>c</li></ul></li></ul>", md("* a\n* b\n    * c"))
        assertEquals("<ol start=\"3\"><li>a</li></ol>", md("3. a"))
        assertEquals("<ul><li data-checked=\"true\">a</li></ul>", md("- [x] a"))
        assertEquals("<p><a href=\"https://a.b/?c=1&amp;d\">x</a></p>", md("[x](https://a.b/?c=1&d)"))
        assertEquals("<pre data-language=\"yaml\">a: &lt;b&gt;</pre>", md("```yaml\na: <b>\n```"))
        assertEquals("<h1>Big</h1><h2>Less</h2><p>x</p>", md("Big\n===\n\nLess\n---\nx"))
        assertEquals("<p>a</p><hr><p>b</p>", md("a\n\n---\n\nb"))
        assertTrue(md("| a | b |\n|---|:-:|\n| 1 | 2 |").contains("<th align=\"center\">b</th></tr><tr><td>1</td>"))
        assertEquals("<p>1 &lt; 2 &amp; 3 &#123;</p>", md("1 < 2 & 3 &#123;"))
    }

    @Test fun htmlInMarkdown() {
        assertEquals("<p><span style=\"color: #*a*\">b</span> <i>c</i></p>", md("<span style=\"color: #*a*\">b</span> *c*"))
        assertEquals("<div>\n* no\n</div><p><b>x</b></p>", md("<div>\n* no\n</div>\n\n**x**"))
        assertEquals("<div><p><b>x</b></p></div>", md("<div>\n\n**x**\n\n</div>"))
        assertEquals("<pre>\na\n\nb\n</pre>", md("<pre>\na\n\nb\n</pre>"))
        assertEquals("<p><code>&lt;b&gt;</code></p>", md("`<b>`"))
        assertEquals("<p><a href=\"https://a.b/c_d_e\">x</a></p>", md("<a href=\"https://a.b/c_d_e\">x</a>"))
        assertEquals("<p><a href=\"l\"><img src=\"i.png\" alt=\"a\"></a></p>", md("[![a](i.png)](l)"))
        assertEquals("<p><img src=\"i.png\" alt=\"\" width=\"20\"></p>", md("![](i.png =20x)"))
        assertEquals("<pre data-language=\"\">&lt;div&gt;\n![a](b)</pre>", md("```\n<div>\n![a](b)\n```"))
    }

    @Test fun themeMacros() {
        val scheme = androidx.compose.material3.darkColorScheme()
        fun filled(text: String) = fillTheme(text, scheme, isDark = true)
        assertEquals("color: #6ccf8e; Dark 14px", filled("color: \${__theme.colors.success.text}; \${__theme.name} \${__theme.typography.fontSize}px"))
        assertEquals("red light-red #ff7383", filled("\${__theme.visualization.hues.0.name} \${__theme.visualization.hues.0.shades.1.name} \${__theme.visualization.hues.0.shades.1.color}"))
        // What isn't a plain value stays as written, so that a mistake is easy to see.
        listOf("\${__theme.colors}", "\${__theme.spacing}", "\${__theme.colors.nope}", "\${__theme.colors.error}", "\${__theme.visualization.hues.9.name}").forEach { assertEquals(it, filled(it)) }
        assertEquals(Color(0xFF3D71D9).copy(alpha = 0.15f), cssColor(filled("\${__theme.colors.info.transparent}")))
    }

    @Test fun wordsOfHtml() {
        assertEquals("Deployed v2\nby me & you", plainText("<b>Deployed</b> v2<br>by me &amp; you"))
        assertEquals("a\nb", plainText("<p>a</p><p>b</p>"))
        assertEquals("plain", plainText(" plain "))
    }
}
