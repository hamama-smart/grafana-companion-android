package io.github.yogevm15.grafana.ui

import android.text.format.DateUtils
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.LeaveNothingBehind
import io.github.yogevm15.grafana.alerts.ui.spanLabel
import io.github.yogevm15.grafana.data.BrowseFilter
import io.github.yogevm15.grafana.data.BrowseIndex
import io.github.yogevm15.grafana.dashboard.panels.PANEL_TYPES
import io.github.yogevm15.grafana.dashboard.panel
import io.github.yogevm15.grafana.dashboard.props
import io.github.yogevm15.grafana.dashboard.series
import io.github.yogevm15.grafana.ui.screens.BrowseActions
import io.github.yogevm15.grafana.ui.screens.BrowseScreen
import io.github.yogevm15.grafana.ui.screens.HomeActions
import io.github.yogevm15.grafana.ui.screens.HomeScreen
import io.github.yogevm15.grafana.ui.theme.GrafanaCompanionTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What only goes wrong from right to left. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "iw-ldrtl-w411dp-h891dp-xhdpi")
class HebrewTest {
    @get:Rule(order = 0) val leaveNothingBehind = LeaveNothingBehind()
    @get:Rule(order = 1) val rule = createAndroidComposeRule<ComponentActivity>()

    private fun show(content: @Composable () -> Unit) = rule.setContent { GrafanaCompanionTheme(false, wallpaperColors = false, content = content) }

    /** Whether every sign of an English name comes after the one before it. */
    private fun assertReadsWell(name: String) {
        val texts = rule.onAllNodes(hasText(name, substring = true), useUnmergedTree = true).fetchSemanticsNodes()
        assertTrue(name, texts.isNotEmpty())
        for (node in texts) {
            val layout = mutableListOf<TextLayoutResult>().also { node.config[SemanticsActions.GetTextLayoutResult].action!!(it) }.single()
            val from = layout.layoutInput.text.text.indexOf(name)
            val places = (from until from + name.length).filter { name[it - from] != ' ' }.map { layout.getBoundingBox(it).left }
            assertEquals(name, places.sorted(), places)
        }
    }

    private val names = listOf("Node exporter (prod)", "1. Traffic!")
    private val state = Fakes.ready.copy(
        library = Fakes.library.copy(dashboards = Fakes.library.dashboards.filter { it.isStarred }.zip(names) { d, name -> d.copy(title = name) }), recents = emptyList(),
    )

    @Test fun `names on the home page keep their direction`() {
        show { HomeScreen(state, HomeActions(), PaddingValues()) }
        names.forEach(::assertReadsWell)
    }

    @Test fun `names in the list keep their direction`() {
        val index = BrowseIndex(state.library!!)
        val filter = BrowseFilter(starredOnly = true)
        show { BrowseScreen(state, BrowseState(filter, index, index.browse(filter, emptyList())), TextFieldState(), BrowseActions(), PaddingValues()) }
        names.forEach(::assertReadsWell)
    }

    @Test fun `a minus stays in front in a legend`() {
        val panel = panel("timeseries", """{"legend":{"showLegend":true,"displayMode":"list","placement":"bottom"}}""")
        show { PANEL_TYPES.getValue("timeseries").view(props(panel, series("-25" to listOf(1.0, 2.0), "+50" to listOf(2.0, 1.0))), Modifier.size(300.dp, 200.dp)) }
        assertReadsWell("-25")
        assertReadsWell("+50")
    }

    @Test fun `days are counted as people say them`() {
        val said = ArrayList<String>()
        show { for (days in listOf(1, 2, 3)) said += spanLabel(days * DateUtils.DAY_IN_MILLIS) }
        rule.waitForIdle()
        assertEquals(listOf("יום אחד", "יומיים", "3 ימים"), said.map { it.replace('\u00A0', ' ') })
    }
}
