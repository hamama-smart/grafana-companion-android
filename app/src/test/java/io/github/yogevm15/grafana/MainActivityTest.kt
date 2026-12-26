package io.github.yogevm15.grafana

import android.content.Intent
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import io.github.yogevm15.grafana.ui.AppViewModel
import io.github.yogevm15.grafana.ui.nav.Tab
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MainActivityTest {
    private fun tabAfter(flags: Int): Tab {
        val intent = Intent(Shortcuts.ACTION_ASSISTANT).setClass(ApplicationProvider.getApplicationContext(), MainActivity::class.java).addFlags(flags)
        Robolectric.buildActivity(MainActivity::class.java, intent).use { controller ->
            controller.create()
            return ViewModelProvider(controller.get(), AppViewModel.Factory)[AppViewModel::class.java].backStack.value.currentTab
        }
    }

    @Test
    fun `a shortcut counts once, not when the app comes back from the recent apps`() {
        assertEquals(Tab.ASSISTANT, tabAfter(0))
        assertEquals(Tab.HOME, tabAfter(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY))
    }
}
