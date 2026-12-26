package io.github.yogevm15.grafana.ui

import io.github.yogevm15.grafana.ui.nav.BackStack
import io.github.yogevm15.grafana.ui.nav.Destination
import io.github.yogevm15.grafana.ui.nav.PageState
import io.github.yogevm15.grafana.ui.nav.Tab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class BackStackTest {
    private val home = Destination.TopLevel(Tab.HOME)

    @Test
    fun `back goes from a tab to home and then out`() {
        val stack = BackStack().selectTab(Tab.BROWSE).selectTab(Tab.SETTINGS)
        assertEquals(listOf(home, Destination.TopLevel(Tab.SETTINGS)), stack.entries)
        assertEquals(listOf(home), stack.back().entries)
        val start = BackStack()
        assertSame(start, start.back())
    }

    @Test
    fun `asking about a dashboard returns to the dashboard`() {
        val page = BackStack().selectTab(Tab.BROWSE).openPage("d/a").updatePage(1, PageState("d/a?from=now-1h", "A"))
        val asked = page.openAssistant()
        assertEquals(Tab.ASSISTANT, asked.currentTab)
        assertEquals(page, asked.back())
        assertEquals("d/a?from=now-1h", asked.back().pages[1]?.path)
    }

    @Test
    fun `asking twice doesn't pile up assistants`() {
        val stack = BackStack().openAssistant().openPage("d/a").openAssistant()
        assertEquals(1, stack.entries.count { it == Destination.TopLevel(Tab.ASSISTANT) })
        assertEquals(Destination.TopLevel(Tab.ASSISTANT), stack.current)
    }

    @Test
    fun `keeps a limited number of pages`() {
        val stack = (1..6).fold(BackStack()) { stack, n -> stack.openPage("d/$n") }
        assertEquals(listOf("d/3", "d/4", "d/5", "d/6"), stack.entries.filterIsInstance<Destination.Page>().map { it.path })
        assertEquals(4, stack.pages.size)
        assertEquals(home, stack.entries.first())
    }

    @Test
    fun `is restored where it was`() {
        val stack = BackStack().selectTab(Tab.BROWSE).openPage("d/a").updatePage(1, PageState("d/a?var-x=1", "A")).openWebAssistant()
        val restored = BackStack.fromJson(stack.toJson())
        assertEquals(stack.entries.map { it.key }, restored.entries.map { it.key })
        assertEquals(stack.pages, restored.pages)
        assertEquals("page-2", restored.openPage("d/b").current.key)
        assertEquals(BackStack(), BackStack.fromJson("broken"))
        assertEquals(BackStack(), BackStack.fromJson(null))
    }

    @Test
    fun `a dashboard that is open comes back as it was left`() {
        val stack = BackStack().openPage("d/a").updatePage(1, PageState("d/a/web?from=now-1h", "A")).openPage("explore").openAssistant()
        val again = stack.openPage("d/a")
        assertEquals("page-1", again.current.key)
        assertEquals("d/a/web?from=now-1h", again.pages[1]?.path)
        assertEquals(stack.entries.size, again.entries.size)
        assertEquals(again, again.openPage("d/a"))
        // It may have become another dashboard since.
        assertEquals("page-3", again.updatePage(1, PageState("d/b")).openPage("d/a").current.key)
        // Asking for a certain time or panel is something else.
        assertEquals("page-3", again.openPage("d/a?from=now-6h").current.key)
        assertEquals("page-3", again.openPage("explore").current.key)
    }
}
