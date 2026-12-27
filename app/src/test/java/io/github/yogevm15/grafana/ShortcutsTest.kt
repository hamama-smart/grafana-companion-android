package io.github.yogevm15.grafana

import android.content.Context
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.test.core.app.ApplicationProvider
import io.github.yogevm15.grafana.data.DashboardSummary
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ShortcutsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun shortcuts(starred: Int, offersAssistant: Boolean): List<String> {
        Shortcuts.update(context, List(starred) { DashboardSummary("d$it", "Dashboard $it", "", null, null, emptyList(), true) }, offersAssistant)
        return ShortcutManagerCompat.getDynamicShortcuts(context).map { it.id }.sorted()
    }

    @Test
    fun `alerts get a shortcut where there is room`() {
        assertEquals(listOf("alerts", "assistant"), shortcuts(0, true))
        assertEquals(listOf("alerts", "dashboard-d0", "dashboard-d1", "dashboard-d2"), shortcuts(5, false))
        assertEquals("the ones from before stay", listOf("assistant", "dashboard-d0", "dashboard-d1", "dashboard-d2"), shortcuts(3, true))
    }
}
