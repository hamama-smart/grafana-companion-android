package io.github.yogevm15.grafana.ui

import io.github.yogevm15.grafana.alerts.RuleId
import io.github.yogevm15.grafana.ui.nav.BackStack
import io.github.yogevm15.grafana.ui.nav.Destination
import io.github.yogevm15.grafana.ui.nav.PageState
import io.github.yogevm15.grafana.ui.nav.Tab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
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
        val stack = (1..6).fold(BackStack()) { stack, n -> stack.openPage("explore?n=$n").openPage("d/$n") }
        val paths = stack.entries.filterIsInstance<Destination.Page>().map { it.path }
        assertEquals("web pages take a lot of memory", listOf("explore?n=3", "explore?n=4", "explore?n=5", "explore?n=6"), paths.filter { "explore" in it })
        assertEquals(6, paths.count { it.startsWith("d/") })
        assertEquals(10, stack.pages.size)
        assertEquals(home, stack.entries.first())
        assertEquals(10, (1..20).fold(BackStack()) { all, n -> all.openPage("d/$n") }.pages.size)
    }

    @Test
    fun `a dashboard and Grafana's own page of it are two pages`() {
        val stack = BackStack().openPage("d/a").openPage("d/a", "A", isWeb = true)
        val (native, web) = stack.entries.filterIsInstance<Destination.Page>()
        assertFalse(stack.isWeb(native))
        assertTrue(stack.isWeb(web))
        assertEquals("page-1", stack.openPage("d/a").current.key)
        assertEquals("page-2", stack.openPage("d/a", isWeb = true).current.key)
        val restored = BackStack.fromJson(stack.toJson())
        assertEquals(listOf(false, true), restored.entries.filterIsInstance<Destination.Page>().map(restored::isWeb))
        listOf("explore", "d/a?editPanel=3", "dashboard/new").forEach { assertTrue(it, BackStack().openPage(it).pages.getValue(1).isWeb) }
        // Saved before the app drew dashboards itself.
        val old = BackStack.fromJson("""{"next":3,"entries":[{"tab":"HOME"},{"page":1,"path":"d/a"},{"page":2,"path":"alerting/list"}]}""")
        assertEquals(listOf(false, true), old.entries.filterIsInstance<Destination.Page>().map(old::isWeb))
        assertEquals("page-1", stack.removePage(2).current.key)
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
    fun `alert rules are restored too`() {
        val grafana = RuleId("grafana", "disk")
        val mimir = RuleId("mimir", null, "kube/apps", "group \"a\"", "Pod is down", "2")
        val stack = BackStack().openAlertRules("state:firing").openAlertRule(grafana).openAlertRule(mimir).openPage("d/a")
        val restored = BackStack.fromJson(stack.toJson())
        assertEquals(stack.entries, restored.entries)
        assertEquals(listOf(Destination.AlertRules("state:firing"), Destination.AlertRule(grafana), Destination.AlertRule(mimir)), restored.entries.subList(1, 4))
        assertEquals(4, stack.entries.map { it.key }.distinct().size - 1)
    }

    @Test
    fun `next to the list one rule replaces another`() {
        val (a, b) = listOf(RuleId("grafana", "a"), RuleId("grafana", "b"))
        val list = BackStack().openAlertRules()
        assertEquals(list.openAlertRule(b), list.openAlertRule(a, replacesOpenRule = true).openAlertRule(b, replacesOpenRule = true))
        assertEquals(list, list.openAlertRule(a).openAlertRule(a, replacesOpenRule = true).back())
        assertEquals("on a phone they pile up", Destination.AlertRule(a), list.openAlertRule(a).openAlertRule(b).back().current)
        assertEquals("the same place isn't there twice", 3, list.openAlertRule(a).openAlertRules().entries.size)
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
