package io.github.yogevm15.grafana.dashboard

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.dashboard.field.ResolvedLink
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.frame.FrameMeta
import io.github.yogevm15.grafana.dashboard.model.DataLink
import io.github.yogevm15.grafana.dashboard.model.FieldColor
import io.github.yogevm15.grafana.dashboard.model.FieldConfig
import io.github.yogevm15.grafana.dashboard.model.Panel
import io.github.yogevm15.grafana.dashboard.panels.PANEL_TYPES
import io.github.yogevm15.grafana.dashboard.panels.PanelHost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h900dp-xhdpi")
class NodeGraphScreensTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun draw(name: String, look: Look, vararg panels: Triple<Panel, List<Frame>, Dp>, isExpanded: Boolean = false, act: () -> Unit = {}) {
        rule.setContent {
            Themed(look) {
                Column(Modifier.background(MaterialTheme.colorScheme.surface).padding(if (isExpanded) 0.dp else 8.dp)) {
                    panels.forEach { (panel, frames, height) ->
                        Surface(Modifier.padding(4.dp), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                            Column {
                                Text(panel.title, Modifier.padding(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 4.dp), style = MaterialTheme.typography.titleSmall)
                                Box(Modifier.fillMaxWidth().height(height)) {
                                    PANEL_TYPES.getValue(panel.type).view(props(panel, frames, look.isDark, isExpanded), Modifier.fillMaxSize())
                                }
                            }
                        }
                    }
                }
            }
        }
        ready(panels.size)
        act()
        rule.save(name)
    }

    /** The graphs are laid out in the background. */
    private fun ready(count: Int = 1) = rule.waitUntil(20_000) {
        ShadowLooper.idleMainLooper()
        rule.onAllNodes(DESCRIPTION).fetchSemanticsNodes().size >= count
    }

    private fun pick(name: String) = rule.onNodeWithContentDescription(name, substring = true).performSemanticsAction(SemanticsActions.OnClick)

    private fun graph(title: String, options: String = "{}") = panel("nodeGraph", options, title = title)

    @Test fun cards() = draw(
        "nodegraph-cards", Look.LIGHT,
        Triple(graph("Shop"), Graphs.shop(), 340.dp), Triple(graph("Request path"), Graphs.path(), 220.dp), Triple(graph("One node"), Graphs.one(), 200.dp),
    )

    @Test fun cardsDark() = draw(
        "nodegraph-cards-dark", Look.DARK,
        Triple(graph("Shop", """{"layoutAlgorithm":"force"}"""), Graphs.shop(), 340.dp), Triple(graph("Hosts, only edges"), Graphs.edgesOnly(), 320.dp),
    )

    @Test fun large() = draw("nodegraph-large", Look.BLUE_LIGHT, Triple(graph("120 services"), Graphs.random(120, 5), 400.dp), Triple(graph("120, force", """{"layoutAlgorithm":"force"}"""), Graphs.random(120, 5), 400.dp))

    @Test fun huge() = draw("nodegraph-huge", Look.BLUE_DARK, Triple(graph("900 services"), Graphs.random(900, 7, 3000), 400.dp), Triple(graph("A hub", ), Graphs.hub(60), 400.dp))

    @Test fun odd() = draw("nodegraph-odd", Look.LIGHT, Triple(graph("Cycles, loops, doubles, parts"), Graphs.odd(), 420.dp), Triple(graph("Grid", """{"layoutAlgorithm":"grid"}"""), Graphs.colored(), 340.dp))

    @Test fun expanded() = draw("nodegraph-expanded", Look.DARK, Triple(graph("Shop"), Graphs.shop(), 820.dp), isExpanded = true) {
        pick("checkout-service, shop")
    }

    @Test fun expandedLarge() = draw("nodegraph-expanded-large", Look.LIGHT, Triple(graph("120 services"), Graphs.random(120, 5), 820.dp), isExpanded = true) {
        rule.onNodeWithContentDescription("Show the whole graph").performClick()
    }

    @Test fun expandedEdge() = draw("nodegraph-expanded-edge", Look.BLUE_DARK, Triple(graph("Request path"), Graphs.path(), 640.dp), isExpanded = true) {
        fun at(name: String) = rule.onNodeWithContentDescription(name, substring = true).fetchSemanticsNode().boundsInRoot.center
        val graph = rule.onNode(DESCRIPTION)
        graph.performTouchInput { click((at("auth service, highlighted") + at("db, bigger")) / 2f - graph.fetchSemanticsNode().boundsInRoot.topLeft) }
        rule.onNodeWithText("17 ms").assertIsDisplayed()
    }

    @Test fun expandedMore() = draw("nodegraph-expanded-more", Look.BLUE_LIGHT, Triple(graph("900 services"), Graphs.random(900, 7, 3000), 820.dp), isExpanded = true) {
        pick("api-308, Average")
        rule.onNodeWithText("Show 7 neighbours").performClick()
        rule.waitUntil(20_000) { ShadowLooper.idleMainLooper(); rule.onAllNodesWithText("Show 7 neighbours").fetchSemanticsNodes().isEmpty() }
    }

    /** Taps, two fingers and a second tap do what they should, on a card and on the full screen. */
    @Test fun touch() {
        var isExpanded by mutableStateOf(false)
        var shift by mutableStateOf(0.0)
        val opened = ArrayList<String>()
        val host = object : PanelHost by PanelHost.None { override fun openLinks(title: String, links: List<ResolvedLink>) { links.mapTo(opened) { "$title ${it.url}" } } }
        rule.setContent {
            Themed(Look.LIGHT) {
                val panel = graph("Shop", """{"layoutAlgorithm":"force"}""")
                val frames = remember(shift) { Graphs.shop(shift) }
                Box(Modifier.fillMaxWidth().height(400.dp)) {
                    key(isExpanded) { PANEL_TYPES.getValue("nodeGraph").view(props(panel, frames, isExpanded = isExpanded, host = host), Modifier.fillMaxSize()) }
                }
            }
        }
        ready()
        val graph = rule.onNode(DESCRIPTION)
        fun middleOf(name: String): Offset = rule.onNodeWithContentDescription(name, substring = true).fetchSemanticsNode().boundsInRoot.center - graph.fetchSemanticsNode().boundsInRoot.topLeft
        graph.performTouchInput { click(middleOf("payment, shop")) }
        rule.onNodeWithText("40%").assertIsDisplayed()
        rule.onNodeWithText("Open service").performClick()
        assertEquals(listOf("payment /d/svc?var-s=payment"), opened)
        // New data, and it's still open.
        shift = 0.05
        rule.waitUntil(20_000) { ShadowLooper.idleMainLooper(); rule.onAllNodesWithText("45%").fetchSemanticsNodes().isNotEmpty() }
        val before = middleOf("redis, cache")
        graph.performTouchInput { pinch(center - Offset(50f, 0f), center - Offset(200f, 0f), center + Offset(50f, 0f), center + Offset(200f, 0f)) }
        rule.onNodeWithText("45%").assertDoesNotExist()
        assertTrue((middleOf("redis, cache") - before).getDistance() > 50)
        // One finger up and down is for the page.
        val now = middleOf("redis, cache")
        graph.performTouchInput { swipeUp() }
        assertEquals(now, middleOf("redis, cache"))
        rule.onNodeWithContentDescription("Show the whole graph").performClick()
        rule.waitForIdle()
        assertTrue((middleOf("redis, cache") - before).getDistance() < 4)

        isExpanded = true
        ready()
        val start = middleOf("redis, cache")
        graph.performTouchInput { swipe(center, center - Offset(0f, 200f), 400) }
        rule.waitForIdle()
        assertTrue(middleOf("redis, cache").y < start.y - 150)
        rule.onNodeWithContentDescription("Layout").performClick()
        rule.onNodeWithText("Grid").performClick()
        rule.waitUntil(20_000) { ShadowLooper.idleMainLooper(); middleOf("browser, client").x == middleOf("frontend, web").x }
        val apart = { (middleOf("frontend, web") - middleOf("browser, client")).getDistance() }
        rule.waitForIdle()
        val close = apart()
        graph.performTouchInput { doubleClick(Offset(4f, 4f)) }
        rule.waitForIdle()
        assertTrue(apart() > close * 1.3f)
        rule.onNodeWithContentDescription("Show the whole graph").performClick()
        rule.waitForIdle()
        graph.performTouchInput { click(middleOf("redis, cache")) }
        rule.onNodeWithText("0.600 ms").assertIsDisplayed()
        rule.onNodeWithContentDescription("Close").performClick()
        rule.onNodeWithText("0.600 ms").assertDoesNotExist()
    }

    @Test @Config(qualifiers = "iw-w411dp-h900dp-xhdpi", fontScale = 1.5f) fun hebrewLarge() =
        draw("nodegraph-hebrew", Look.LIGHT, Triple(graph("חנות"), Graphs.shop(), 400.dp), Triple(graph("נתיב"), Graphs.path(), 280.dp))

    @Test @Config(qualifiers = "w1100dp-h800dp-mdpi") fun tablet() = draw("nodegraph-tablet", Look.DARK, Triple(graph("45 services"), Graphs.random(45, 3), 700.dp), isExpanded = true)
}

private val DESCRIPTION = hasContentDescription("Node graph", substring = true) or hasContentDescription("תרשים צמתים", substring = true)

/** Made-up graphs, each with something else that can go wrong. */
internal object Graphs {
    private val META = FrameMeta(preferredVisualization = "nodeGraph")

    private fun arc(name: String, title: String, color: String, vararg values: Number?) =
        Field("arc__$name", FieldType.NUMBER, values.map { it?.toDouble() }, config = FieldConfig(displayName = title, color = FieldColor("fixed", color)))

    private fun Field.with(config: FieldConfig) = copy(config = config)

    private val MS = FieldConfig(displayName = "Average response time", unit = "ms")
    private val RATE = FieldConfig(displayName = "Requests", unit = "reqps")

    fun edges(vararg pairs: String, main: (Int) -> Double = { 3.0 + it * 7 }, extra: List<Field> = emptyList()): Frame {
        val ends = pairs.map { it.split('>') }
        return Frame(
            "edges", "A",
            listOf(
                Field("id", FieldType.STRING, pairs.toList()), Field("source", FieldType.STRING, ends.map { it[0] }), Field("target", FieldType.STRING, ends.map { it[1] }),
                Field("mainstat", FieldType.NUMBER, pairs.indices.map(main), config = MS), Field("secondarystat", FieldType.NUMBER, pairs.indices.map { 0.4 + it * 1.3 }, config = RATE),
            ) + extra,
            META,
        )
    }

    fun shop(shift: Double = 0.0): List<Frame> {
        val names = listOf("browser", "frontend-proxy", "frontend", "cart-service", "checkout-service", "product-catalog-service", "payment", "email", "orders-db", "redis", "currency")
        val failed = listOf(0.0, 0.01, 0.02, 0.0, 0.18, 0.0, 0.4, 0.0, 0.05, 0.0, 0.0).map { (it + shift).coerceIn(0.0, 1.0) }
        return listOf(
            Frame(
                "nodes", "A",
                listOf(
                    Field("id", FieldType.STRING, names, config = FieldConfig(links = listOf(DataLink("Open service", "/d/svc?var-s=\${__value.text}")))),
                    Field("title", FieldType.STRING, names),
                    texts("subtitle", "client", "edge", "web", "shop", "shop", "shop", "shop", "shop", "postgres", "cache", "shop"),
                    numbers("mainstat", null, 184.2, 176.5, 12.4, 341.0, 8.1, 212.0, 31.0, 4.7, 0.6, 2.1).with(MS),
                    numbers("secondarystat", null, 1250, 1244, 320, 48.2, 980, 48, 47.1, 96, 640, 210).with(RATE),
                    arc("success", "Success", "green", *failed.map { 1 - it }.toTypedArray()), arc("errors", "Errors", "red", *failed.toTypedArray()),
                    texts("icon", "user", "", "", "", "", "", "credit-card", "envelope", "database", "database", ""),
                    texts("detail__zone", "eu", "eu", "eu", "eu-1a", "eu-1b", "eu-1b", "eu-1c", "eu-1a", "eu-1a", "eu-1a", "eu-1b"),
                    Field("isinstrumented", FieldType.BOOLEAN, names.map { it != "email" }),
                ),
                META,
            ),
            edges(
                "browser>frontend-proxy", "frontend-proxy>frontend", "frontend>cart-service", "frontend>checkout-service", "frontend>product-catalog-service", "checkout-service>payment",
                "checkout-service>email", "checkout-service>orders-db", "cart-service>redis", "checkout-service>cart-service", "checkout-service>product-catalog-service", "checkout-service>currency", "frontend>currency",
            ),
        )
    }

    fun path(): List<Frame> = listOf(
        Frame(
            "nodes", "A",
            listOf(
                texts("id", "1", "2", "3", "4"), texts("title", "root", "app service", "auth service", "db"), texts("subtitle", "client", "with icon", "highlighted", "bigger"),
                numbers("mainstat", 1234, 1.2, 3.4, 9876.123), numbers("secondarystat", 5678, 2.3, 4.5, 123.9), arc("ok", "Success", "green", 0.5, 1, 0, 0.9), arc("bad", "Errors", "red", 0.5, 0, 1, 0.1),
                texts("icon", "", "apps", "", "database"), numbers("noderadius", 40, 40, 40, 60), Field("highlighted", FieldType.BOOLEAN, listOf(false, false, true, false)),
            ),
        ),
        edges("1>2", "1>3", "3>4", extra = listOf(numbers("thickness", 4, 8, 2), texts("color", "", "red", "blue"), texts("strokeDasharray", "", "", "6 4"))),
    )

    fun one(): List<Frame> = listOf(Frame("nodes", "A", listOf(texts("id", "lonely"), texts("title", "Lonely service"), numbers("mainstat", 42).with(MS))))

    fun edgesOnly(): List<Frame> = listOf(edges("10.0.0.1>10.0.0.7", "10.0.0.2>10.0.0.7", "10.0.0.3>10.0.0.7", "10.0.0.7>10.0.0.9", "10.0.0.7>10.0.0.8", "10.0.0.8>10.0.0.9", main = { 1.5e6 * (it + 1) }))

    fun hub(count: Int): List<Frame> = listOf(edges(*(1..count).map { "gateway>worker-$it" }.toTypedArray(), "worker-3>storage", "worker-9>storage"))

    fun random(count: Int, seed: Int, extra: Int = count / 3): List<Frame> {
        val random = kotlin.random.Random(seed)
        val names = List(count) { listOf("api", "worker", "billing", "search", "auth", "feed", "media")[it % 7] + "-" + it }
        val bad = List(count) { if (random.nextInt(5) == 0) random.nextDouble() * 0.5 else 0.0 }
        val pairs = (1 until count).map { names[random.nextInt(maxOf(1, it / 4), it + 1).coerceAtMost(it - 1)] + ">" + names[it] } + List(extra) { names[random.nextInt(count)] + ">" + names[random.nextInt(count)] }
        return listOf(
            Frame(
                "nodes", "A",
                listOf(
                    Field("id", FieldType.STRING, names), Field("title", FieldType.STRING, names), Field("mainstat", FieldType.NUMBER, List(count) { random.nextDouble() * 900 }, config = MS),
                    arc("ok", "Success", "green", *bad.map { 1 - it }.toTypedArray()), arc("bad", "Errors", "red", *bad.toTypedArray()),
                ),
                META,
            ),
            edges(*pairs.toTypedArray()),
        )
    }

    /** A circle, loops, two edges between the same nodes, one twice, a node only an edge knows, the same id twice, empty ids. */
    fun odd(): List<Frame> = listOf(
        Frame("nodes", "A", listOf(texts("id", "a", "b", "c", "d", "d", "alone", null, "x", "y"), texts("title", "Alpha", "Beta", null, "Old", "Delta", "Alone", "nobody", "Xi", "Ypsilon"), numbers("mainstat", 1, Double.NaN, 3, 4, 5, 6, 7, Double.POSITIVE_INFINITY, 0))),
        edges("a>b", "b>c", "c>a", "c>d", "d>c", "d>d", "a>b", "b>ghost", "x>y", "y>x", "y>y"),
    )

    /** Colors from a number, and counts instead of parts. */
    fun colored(): List<Frame> = listOf(
        Frame(
            "nodes", "A",
            listOf(
                Field("id", FieldType.NUMBER, List(14) { it.toDouble() }), Field("title", FieldType.STRING, List(14) { "node-$it" }), Field("mainstat", FieldType.NUMBER, List(14) { it * 7.0 }),
                Field("color", FieldType.NUMBER, List(14) { it * 7.0 }, config = FieldConfig(color = FieldColor("continuous-GrYlRd"), min = 0.0, max = 100.0, unit = "percent")),
            ),
            META,
        ),
        Frame("edges", "A", listOf(Field("source", FieldType.NUMBER, List(13) { 0.0 }), Field("target", FieldType.NUMBER, List(13) { it + 1.0 }))),
    )
}
