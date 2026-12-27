package io.github.yogevm15.grafana.assistant

import io.github.yogevm15.grafana.assistant.net.Datasource
import io.github.yogevm15.grafana.assistant.ui.LinkTarget
import io.github.yogevm15.grafana.assistant.ui.exploreQuery
import io.github.yogevm15.grafana.assistant.ui.linkTarget
import io.github.yogevm15.grafana.assistant.ui.markdown.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownTest {
    @Test
    fun `reads the blocks models write`() {
        val b = parseMarkdown(
            "# Title\nText *one*\nsame paragraph\n\n- a\n- b\n  1. nested\n\n3. three\n4. four\n\n- [x] done\n- [ ] todo\n\n> quote\n> more\n\n---\n```sql title\nSELECT 1\n\n-- x\n```",
        )
        assertEquals(Block.Heading(1, "Title"), b[0])
        assertTrue(b[1] is Block.Paragraph)
        val list = b[2] as Block.Items
        assertEquals(2, list.items.size)
        assertTrue(list.items[1].blocks[1] is Block.Items)
        assertEquals(3, (b[3] as Block.Items).start)
        assertEquals(listOf(true, false), (b[4] as Block.Items).items.map { it.checked })
        assertTrue(b[5] is Block.Quote)
        assertEquals(Block.Rule, b[6])
        assertEquals(Block.Code("sql", "SELECT 1\n\n-- x"), b[7])
    }

    @Test
    fun `reads tables with alignment, escapes and missing cells`() {
        val t = parseMarkdown("| Name | Value |\n| :-- | --: |\n| a \\| b | 1 |\n| `x|y` |\n\nafter")
        val table = t[0] as Block.Table
        assertEquals(listOf(Align.Start, Align.End), table.aligns)
        assertEquals("a | b", table.rows[0][0].replace("\\|", "|"))
        assertEquals(2, table.rows[1].size)
        assertEquals(Block.Paragraph("after"), t[1])
    }

    @Test
    fun `an unfinished code block is code`() {
        assertEquals(Block.Code("promql", "up{", closed = false), parseMarkdown("```promql\nup{").single())
        assertEquals(Block.Code("", "", closed = false), parseMarkdown("```").single())
    }

    @Test
    fun `tabs stay in code and nowhere else`() {
        assertEquals("all:\n\tgo build\n\t\tx\ty", (parseMarkdown("```make\nall:\n\tgo build\n\t\tx\ty\n```").single() as Block.Code).code)
        val list = parseMarkdown("1. First\n\n\t```go\n\tfunc a() {\n\t\treturn\n\t}\n\t```\n\n2. Second\n\t- Inner").single() as Block.Items
        assertEquals(listOf(Block.Paragraph("First"), Block.Code("go", "func a() {\n\treturn\n}")), list.items[0].blocks)
        assertTrue(list.items[1].blocks[1] is Block.Items)
        assertEquals(Block.Code("", "a\n\tb"), (parseMarkdown("> ```\n> a\n> \tb\n> ```").single() as Block.Quote).blocks.single())
    }

    @Test
    fun `reads inline marks`() {
        val n = parseInline("a **b *c*** `d*e*` [f](/d/x?a=1) ~~g~~ https://example.com/a_b_c. snake_case_name", false)
        assertEquals("a b c d*e* f g https://example.com/a_b_c. snake_case_name", plainText(n))
        val strong = n.filterIsInstance<Inline.Strong>().single()
        assertTrue(strong.children.any { it is Inline.Emphasis })
        assertEquals(listOf("/d/x?a=1", "https://example.com/a_b_c"), n.filterIsInstance<Inline.Link>().map { it.url })
        assertEquals("d*e*", n.filterIsInstance<Inline.Code>().single().text)
        assertTrue(n.any { it is Inline.Strike })
    }

    @Test
    fun `an address in brackets ends before them`() {
        fun url(text: String) = parseInline(text).filterIsInstance<Inline.Link>().single().url
        assertEquals("https://x.org/wiki/Foo_(bar)", url("See (https://x.org/wiki/Foo_(bar))."))
        assertEquals("https://x.org/wiki/Foo_(bar)", url("https://x.org/wiki/Foo_(bar)"))
        assertEquals("https://x.org/a", url("(see https://x.org/a.)"))
        assertEquals("https://x.org/a", url("(https://x.org/a)"))
        assertEquals("https://x.org/a_(b)", url("[a](https://x.org/a_(b))"))
    }

    @Test
    fun `marks that are still being written don't flash`() {
        assertEquals("bold", plainText(parseInline("**bold", true)))
        assertEquals("**bold", plainText(parseInline("**bold", false)))
        assertEquals("see link", plainText(parseInline("see [link](/d/ab", true)))
    }

    @Test
    fun `no input is slow or loses text`() {
        val hard = listOf("*".repeat(3000), "[".repeat(3000), "`".repeat(2999), "_a".repeat(2000), "> ".repeat(500), "|".repeat(2000), "- ".repeat(800))
        val start = System.nanoTime()
        hard.forEach { t -> parseMarkdown(t); parseInline(t, true) }
        assertTrue((System.nanoTime() - start) / 1e9 < 5)
        assertEquals("a < b && c > d <b>x</b>", plainText(parseInline("a < b && c > d <b>x</b>", false)))
    }

    @Test
    fun `finds each text's direction`() {
        assertEquals(true, isRtl("הזיכרון יציב"))
        assertEquals(true, isRtl("CPU גבוה בשרת api-1"))
        assertEquals(true, isRtl("`process_resident_memory_bytes` הוא המדד הנכון"))
        assertEquals(false, isRtl("The panel named זיכרון is fine"))
        assertEquals(false, isRtl("Memory"))
        assertNull(isRtl("123 `code` 45%"))
    }
}

class LinkTest {
    private val base = "https://grafana.example.com/grafana/"
    private fun path(url: String) = (linkTarget(url, base) as? LinkTarget.Grafana)?.path
    private fun external(url: String) = (linkTarget(url, base) as? LinkTarget.External)?.url

    @Test
    fun `Grafana's pages open in the app`() {
        assertEquals("/d/abc", path("/d/abc"))
        assertEquals("/d/abc?from=now-1h", path("/grafana/d/abc?from=now-1h"))
        assertEquals("/d/abc", path("https://grafana.example.com/grafana/d/abc"))
        assertEquals("/d/abc", path("d/abc"))
        assertEquals("/", path("https://grafana.example.com/grafana"))
    }

    @Test
    fun `everything else goes to the browser, or nowhere`() {
        assertEquals("https://example.org/x", external("https://example.org/x"))
        assertEquals("https://grafana.example.com.evil.example/d/x", external("https://grafana.example.com.evil.example/d/x"))
        assertEquals("https://evil.example/d", external("//evil.example/d"))
        assertEquals("https://grafana.example.com/grafana/api/x", external("/api/x"))
        assertNull(linkTarget("javascript:alert(1)", base))
        assertNull(linkTarget("intent://x", base))
        assertNull(linkTarget("#top", base))
        assertNull(path("https://grafana.example.com/other"))
    }

    @Test
    fun `queries open in Explore when a data source runs them`() {
        val prom = Datasource("p", "prometheus", "P", true)
        assertTrue(exploreQuery("promql", "up", listOf(prom), 1)!!.contains("%22expr%22%3A%22up%22"))
        assertNull(exploreQuery("sql", "select 1", listOf(prom), 1))
        assertNull(exploreQuery("python", "x", listOf(prom), 1))
    }

    @Test
    fun `a link the server made by its own address opens in the app`() {
        // Grafana calls itself http://localhost:3000 until an admin sets its address, and its tools make links with that.
        val own = "http://localhost:3000/"
        assertEquals(LinkTarget.Grafana("/d/abc?from=now-1h"), linkTarget("http://localhost:3000/d/abc?from=now-1h", base, own))
        assertEquals(LinkTarget.External("http://localhost:30001/d/abc"), linkTarget("http://localhost:30001/d/abc", base, own))
        assertEquals(LinkTarget.External("https://example.org/x"), linkTarget("https://example.org/x", base, ""))
    }
}
