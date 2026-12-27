package io.github.yogevm15.grafana.dashboard.panels.live

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.dashboard.FakeSocket
import io.github.yogevm15.grafana.dashboard.Look
import io.github.yogevm15.grafana.dashboard.NOW
import io.github.yogevm15.grafana.dashboard.Themed
import io.github.yogevm15.grafana.dashboard.panel
import io.github.yogevm15.grafana.dashboard.panels.PANEL_TYPES
import io.github.yogevm15.grafana.dashboard.panels.PanelHost
import io.github.yogevm15.grafana.dashboard.props
import io.github.yogevm15.grafana.dashboard.query.LiveClient
import io.github.yogevm15.grafana.dashboard.save
import io.github.yogevm15.grafana.dashboard.series
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class LiveScreensTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    /** Sends the same few messages on each channel. */
    private fun server(channels: Map<String, List<String>>) = LiveClient({ listener ->
        FakeSocket(listener).also { socket ->
            socket.answer = { request ->
                val id = request.optInt("id")
                val name = request.optJSONObject("subscribe")?.getString("channel")
                val messages = channels[name?.removePrefix("1/")]
                when {
                    request.has("connect") -> socket.say("""{"id":$id,"connect":{"ping":25,"pong":true}}""")
                    messages != null -> {
                        socket.say("""{"id":$id,"subscribe":{}}""")
                        messages.forEach { socket.say("""{"push":{"channel":"$name","pub":{"data":$it}}}""") }
                    }
                    name != null -> socket.say("""{"id":$id,"error":{"code":100,"message":"stream not found"}}""")
                }
            }
            socket.open()
        }
    }, { "1" }, {})

    private val weather = List(12) { i ->
        val fields = """{"fields":[{"name":"Time","type":"time"},{"name":"temperature","type":"number","labels":{"location":"west"},"config":{"unit":"celsius"}},{"name":"humidity","type":"number","config":{"unit":"percent"}},{"name":"sky","type":"string"}]}"""
        """{${if (i == 0) "\"schema\":$fields," else ""}"data":{"values":[[${NOW - 60_000 * (12 - i)}],[${18 + i * 0.7}],[${61 - i}],["${if (i % 3 == 0) "clouds" else "clear"}"]]}}"""
    }
    private val deploy = """{"service":"checkout","version":"2.41.0","regions":["eu-west-1","us-east-2"],"ok":true,"took":12.5,"by":{"name":"Maya","team":null}}"""

    private fun draw(name: String, look: Look, isExpanded: Boolean = false) {
        val client = server(mapOf("stream/home/weather" to weather, "stream/ci/deploys" to listOf(deploy), "stream/ci/quiet" to emptyList()))
        val host = object : PanelHost by PanelHost.None {
            override val live = client
        }
        fun options(stream: String, path: String, more: String) = """{"channel":{"scope":"stream","stream":"$stream","path":"$path"},$more}"""
        val panels = listOf(
            panel("live", options("home", "weather", """"display":"auto""""), title = "Weather station") to 260,
            panel("live", options("ci", "deploys", """"display":"json""""), title = "Deployments") to 300,
            panel("live", options("ci", "quiet", """"display":"none","publish":"json""""), title = "Announcements") to 160,
            panel("live", options("ci", "gone", """"display":"raw""""), title = "Broken") to 140,
        )
        rule.setContent {
            Themed(look) {
                Column(Modifier.padding(8.dp)) {
                    panels.forEach { (panel, height) ->
                        Surface(Modifier.padding(4.dp), MaterialTheme.shapes.large, MaterialTheme.colorScheme.surfaceContainerLow) {
                            Column {
                                Text(panel.title, Modifier.padding(16.dp, 12.dp, 16.dp, 4.dp), style = MaterialTheme.typography.titleSmall)
                                Box(Modifier.height(height.dp).padding(12.dp)) {
                                    PANEL_TYPES.getValue("live").view(props(panel, emptyList(), look.isDark, isExpanded, host = host), Modifier.fillMaxSize())
                                }
                            }
                        }
                    }
                }
            }
        }
        rule.waitUntil(10_000) {
            rule.onAllNodesWithText("2.41.0", substring = true).fetchSemanticsNodes().isNotEmpty() &&
                rule.onAllNodes(hasText("25.7", true) or hasContentDescription("25.7", true)).fetchSemanticsNodes().isNotEmpty() &&
                rule.onAllNodesWithText("stream not found").fetchSemanticsNodes().isNotEmpty()
        }
        rule.onAllNodesWithText("stream/ci/deploys", substring = true).onFirst().assertExists()
        rule.save(name)
        client.close()
    }

    @Test @Config(qualifiers = "w411dp-h1100dp-xhdpi") fun light() = draw("live-light", Look.LIGHT)
    @Test @Config(qualifiers = "iw-w411dp-h1100dp-xhdpi") fun hebrew() = draw("live-hebrew", Look.BLUE_DARK)
    @Test @Config(qualifiers = "w411dp-h1100dp-xhdpi", fontScale = 1.6f) fun large() = draw("live-large", Look.DARK, isExpanded = true)

    @Test
    fun `names channels as the server does`() {
        assertEquals("stream/devenv/weather", channelOf(JSONObject("""{"scope":"stream","namespace":"devenv","path":"weather"}""")))
        assertNull(channelOf(JSONObject("""{"scope":"stream"}""")))
        assertNull(channelOf(null))
    }

    @Test @Config(qualifiers = "w411dp-h500dp-xhdpi")
    fun `shows what a debug panel got`() {
        val frames = series("web-1" to listOf(1.0, 2.5), "web-2" to listOf(3.0, null))
        val text = describe(props(panel("debug"), frames))
        assertTrue(text, "rows: 2" in text && "web-1 (number)" in text && "labels: instance=web-1" in text && "last: 2.50" in text)
        rule.setContent { Themed(Look.LIGHT) { DebugPanel(props(panel("debug"), frames), Modifier.padding(16.dp)) } }
        rule.save("debug")
    }
}
