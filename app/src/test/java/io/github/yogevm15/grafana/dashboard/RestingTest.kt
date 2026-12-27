package io.github.yogevm15.grafana.dashboard

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.snapshots.Snapshot
import io.github.yogevm15.grafana.dashboard.ui.DashboardActions
import io.github.yogevm15.grafana.dashboard.ui.DashboardScreen
import java.time.Duration
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowLooper

/** What goes on when nothing happens. The rule for Compose tests stops endless animations, so this does without it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class RestingTest {
    /** How often anything on the screen changes within a second, once all is loaded and drawn. */
    private fun changes(content: @Composable () -> Unit): Int {
        // Frames come with the time. Otherwise an endless animation would never let go of the looper.
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        controller.get().setContent(content = content)
        fun pass(ms: Long) = repeat((ms / 16).toInt()) { ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS) }
        repeat(10) {
            pass(400)
            // Values get their units and colors on another thread.
            Thread.sleep(20)
        }
        var count = 0
        val observer = Snapshot.registerGlobalWriteObserver { count++ }
        pass(1_000)
        observer.dispose()
        controller.pause().stop().destroy()
        ShadowLooper.idleMainLooper()
        return count
    }

    @Test fun `a dashboard at rest lets the phone rest`() {
        val dashboard = FakeDashboard.controller()
        assertEquals(0, changes { Themed(Look.LIGHT) { DashboardScreen(dashboard, "Shop", null, isStarred = false, isDark = false, DashboardActions(), null) } })
    }
}
