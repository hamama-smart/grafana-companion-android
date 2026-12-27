package io.github.yogevm15.grafana.dashboard

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import io.github.yogevm15.grafana.assistant.TestSession
import io.github.yogevm15.grafana.dashboard.load.allPanels
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import io.github.yogevm15.grafana.dashboard.state.GrafanaDashboards
import io.github.yogevm15.grafana.dashboard.panels.geomap.TileStore
import io.github.yogevm15.grafana.dashboard.state.LiveDashboard
import io.github.yogevm15.grafana.dashboard.ui.DashboardActions
import io.github.yogevm15.grafana.dashboard.ui.DashboardScreen
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * Draws dashboards of a real server into build/live-screens, to look at and to compare with the web. Only runs when asked:
 * GRAFANA_URL is a server that needs no sign-in, GRAFANA_BOARDS the paths to open, such as "d/abc?from=now-1h d/def".
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class LiveServerTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val boards = System.getenv("GRAFANA_BOARDS").orEmpty().split(' ').filter { it.isNotBlank() }

    @Test @Config(qualifiers = "w411dp-h2600dp-xhdpi") fun phone() = draw("phone", isDark = false)
    @Test @Config(qualifiers = "w411dp-h2600dp-xhdpi") fun phoneDark() = draw("dark", isDark = true)
    @Test @Config(qualifiers = "w1100dp-h2200dp-mdpi") fun tablet() = draw("tablet", isDark = true)

    private fun draw(name: String, isDark: Boolean) {
        val url = System.getenv("GRAFANA_URL").orEmpty()
        assumeTrue(url.isNotEmpty() && boards.isNotEmpty())
        val rest = GrafanaRest(TestSession(url.toHttpUrl()))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        var path by mutableStateOf(boards.first())
        var current: LiveDashboard? = null
        rule.setContent {
            key(path) {
                val live = remember {
                    LiveDashboard(path.removePrefix("d/").substringBefore('?').substringBefore('/'), path, scope, GrafanaDashboards(rest)).also { current = it }
                }
                Themed(if (isDark) Look.DARK else Look.LIGHT) {
                    DashboardScreen(live, live.uid, "Folder", isStarred = false, isDark, DashboardActions(), rest)
                }
            }
        }
        for (board in boards) {
            path = board
            val problem = runCatching { settle { current } }.exceptionOrNull()
            val live = current!!
            val state = live.state.value
            println("LIVE $name $board: ${state.dashboard?.title} ${state.problem} $problem")
            state.layout?.allPanels().orEmpty().forEach { placed ->
                live.panel(placed.id).value.let { p ->
                    if (p.problem != null || p.missingTransformations.isNotEmpty()) println("  ${placed.id} ${placed.panel.type} '${placed.panel.title}': ${p.problem} ${p.missingTransformations}")
                }
            }
            val file = File("build/live-screens/${live.uid}-$name.png")
            file.parentFile!!.mkdirs()
            runCatching { rule.onRoot().captureToImage().asAndroidBitmap() }
                .onSuccess { image -> file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) } }
                .onFailure { println("  no picture: $it") }
            live.close()
        }
    }

    /** Until nothing has loaded for a second, or it takes too long. */
    private fun settle(live: () -> LiveDashboard?) {
        val end = System.currentTimeMillis() + 20_000
        var quietSince = 0L
        while (System.currentTimeMillis() < end) {
            ShadowLooper.idleMainLooper()
            rule.waitForIdle()
            val state = live()?.state?.value
            val isBusy = state == null || state.isLoading || state.dashboard == null && state.problem == null || TileStore.of(rule.activity).isBusy
            if (isBusy) quietSince = 0 else if (quietSince == 0L) quietSince = System.currentTimeMillis()
            if (quietSince != 0L && System.currentTimeMillis() - quietSince > 1000) return
            Thread.sleep(50)
        }
        println("  still loading")
    }
}
