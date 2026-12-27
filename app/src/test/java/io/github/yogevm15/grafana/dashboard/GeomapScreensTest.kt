package io.github.yogevm15.grafana.dashboard

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.geo.Bounds
import io.github.yogevm15.grafana.dashboard.geo.worldX
import io.github.yogevm15.grafana.dashboard.geo.worldY
import io.github.yogevm15.grafana.dashboard.panels.geomap.Camera
import io.github.yogevm15.grafana.dashboard.panels.geomap.Ground
import io.github.yogevm15.grafana.dashboard.panels.geomap.MapColors
import io.github.yogevm15.grafana.dashboard.panels.geomap.NameStyle
import io.github.yogevm15.grafana.dashboard.panels.geomap.Tile
import io.github.yogevm15.grafana.dashboard.panels.geomap.TileMap
import io.github.yogevm15.grafana.dashboard.panels.geomap.TileStore
import io.github.yogevm15.grafana.dashboard.panels.geomap.ViewOptions
import io.github.yogevm15.grafana.dashboard.panels.geomap.placeNames
import io.github.yogevm15.grafana.dashboard.panels.geomap.readSvg
import io.github.yogevm15.grafana.dashboard.panels.geomap.tiles
import io.github.yogevm15.grafana.hostile.Mutations
import io.github.yogevm15.grafana.hostile.trouble
import io.github.yogevm15.grafana.ui.WallpaperLight
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.Random
import kotlin.math.cos
import kotlin.math.sin
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** Pictures of maps in build/dashboard-screens, and what touching them does. The ground is made up, unless GRAFANA_URL asks for the real one. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class GeomapScreensTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val isReal = !System.getenv("GRAFANA_URL").isNullOrEmpty()

    @Before fun fakeTiles() { if (!isReal) TileStore.use(TileStore(null) { tile() }) }
    @After fun realTiles() = TileStore.use(null)

    // Tiles

    /** Writes messages of protocol buffers. */
    private class Out {
        val bytes = ByteArrayOutputStream()
        fun varint(v: Long) { var n = v; while (n and 127L.inv() != 0L) { bytes.write((n and 127 or 128).toInt()); n = n ushr 7 }; bytes.write(n.toInt()) }
        fun number(field: Int, v: Long) { varint(field.toLong() shl 3); varint(v) }
        fun bytes(field: Int, v: ByteArray) { varint(field.toLong() shl 3 or 2); varint(v.size.toLong()); bytes.write(v) }
        fun inner(field: Int, write: Out.() -> Unit) = bytes(field, Out().apply(write).bytes.toByteArray())
        fun packed(field: Int, vararg v: Int) = bytes(field, Out().apply { v.forEach { varint(it.toLong()) } }.bytes.toByteArray())
    }

    private fun zigzag(v: Int) = (v shl 1) xor (v shr 31)

    /** A layer with one feature after the other, each with a kind of geometry, its points and tags. */
    private fun Out.layer(name: String, vararg features: Triple<Boolean, List<Pair<Int, Int>>, Map<String, Any>>) = inner(3) {
        val keys = features.flatMap { it.third.keys }.distinct()
        val values = features.flatMap { it.third.values }.distinct()
        bytes(1, name.toByteArray())
        for ((isArea, points, tags) in features) inner(2) {
            packed(2, *tags.flatMap { (k, v) -> listOf(keys.indexOf(k), values.indexOf(v)) }.toIntArray())
            val commands = ArrayList<Int>()
            points.forEachIndexed { i, (x, y) ->
                if (i == 0) commands += 1 or (1 shl 3)
                if (i == 1) commands += 2 or (points.size - 1 shl 3)
                commands += zigzag(x - if (i == 0) 0 else points[i - 1].first)
                commands += zigzag(y - if (i == 0) 0 else points[i - 1].second)
            }
            if (isArea) commands += 7 or (1 shl 3)
            packed(4, *commands.toIntArray())
        }
        keys.forEach { bytes(3, it.toByteArray()) }
        values.forEach { v -> inner(4) { if (v is String) bytes(1, v.toByteArray()) else number(5, (v as Int).toLong()) } }
        number(5, 4096)
    }

    private fun tile(): ByteArray = Out().apply {
        layer("ocean", Triple(true, listOf(0 to 0, 1500 to 0, 900 to 2200, 0 to 2600), emptyMap()))
        layer("land", Triple(true, listOf(2400 to 900, 3700 to 1100, 3300 to 2000), mapOf("kind" to "forest")))
        layer("boundaries", Triple(false, listOf(1000 to 3000, 2500 to 2600, 4096 to 2700), mapOf("admin_level" to 2)), Triple(false, listOf(0 to 100, 4096 to 100), mapOf("admin_level" to 2, "maritime" to 1)))
        layer("streets", Triple(false, listOf(1400 to 4000, 2600 to 1500, 4000 to 300), mapOf("kind" to "motorway")))
        layer("boundary_labels", Triple(false, listOf(2600 to 1700), mapOf("admin_level" to 2, "name" to "Land", "name_en" to "Longest Land", "name_he" to "ארץ")))
        layer("place_labels", Triple(false, listOf(2600 to 1750), mapOf("kind" to "town", "name" to "Too close")), Triple(false, listOf(3000 to 3300), mapOf("kind" to "city", "name" to "City", "population" to 900000)))
    }.bytes.toByteArray()

    @Test fun readsTiles() {
        val map = TileMap.read(tile(), "de")
        assertEquals(setOf(Ground.WATER, Ground.GREEN, Ground.BORDER, Ground.MOTORWAY), map.ground.keys)
        assertEquals(listOf("Longest Land", "Too close", "City"), map.names.map { it.text })
        assertEquals("ארץ", TileMap.read(tile(), "he").names[0].text)
        val style = NameStyle(MapColors.of(WallpaperLight, false), 2f, 1f)
        val placed = placeNames(listOf(Tile(4, 8, 5) to map.names), 7.5, 256 * 2.0 * 22, 2f, style)
        // The most important one wins where two would touch.
        assertEquals(listOf("Longest Land", "City"), placed.map { it.name.text }.sortedDescending())
        assertTrue(runCatching { TileMap.read(byteArrayOf(26, 100, 1), "en") }.isFailure)
        assertTrue(TileMap.read(ByteArray(0), "en").ground.isEmpty())
    }

    @Test fun damagedTiles() {
        val mutations = Mutations(3)
        val problems = List(2000) { mutations.of(tile()) }.mapNotNull { bytes -> trouble({ it is RuntimeException }) { TileMap.read(bytes, "en") } }
        assertEquals("", problems.distinct().joinToString("\n"))
    }

    @Test fun readsSimpleSvg() {
        val path = readSvg("""<svg viewBox="0 0 24 24"><rect x="0" y="0" width="24" height="12"/><path fill="none" d="M0 0h24v24z"/></svg>""")!!
        val bounds = android.graphics.RectF().also { path.computeBounds(it, true) }
        assertEquals(android.graphics.RectF(-1f, -1f, 1f, 0f), bounds)
        assertNull(readSvg("not a picture"))
        assertNull(readSvg("<svg></svg>"))
    }

    // Camera

    private fun camera(view: String, width: Float = 800f, height: Float = 600f, data: Bounds = Bounds()) = Camera(ViewOptions.of(JSONObject(view)), 2f).apply {
        resize(width, height)
        home(data).let { (x, y, z) -> moveTo(x, y, z) }
    }

    @Test fun camerasLookWhereTheyShould() {
        val c = camera("""{"id": "coords", "lat": 48.0, "lon": 11.0, "zoom": 10}""")
        assertEquals(worldX(11.0), c.x, 1e-9)
        // 400 dp are narrower than a dashboard's panel, so it's a bit further out.
        assertEquals(9.32, c.zoom, 0.01)
        c.zoomBy(2f, Offset(100f, 100f))
        assertEquals(10.32, c.zoom, 0.01)
        val at = c.worldXOf(100f)
        c.zoomBy(1.7f, Offset(100f, 100f))
        assertEquals(at, c.worldXOf(100f), 1e-9)
        val far = camera("""{"id": "zero", "zoom": 1}""")
        far.moveTo(1.3, -4.0, -3.0)
        assertEquals(0.3, far.x, 1e-9)
        assertTrue(far.screenY(0.0) <= 0.01f && far.screenY(1.0) >= 599.9f)
        val box = Bounds().apply { add(worldX(0.0), worldY(10.0)); add(worldX(20.0), worldY(0.0)) }
        val fit = camera("""{"id": "fit", "zoom": 15}""", data = box)
        assertEquals(worldX(10.0), fit.x, 1e-9)
        assertTrue(fit.screenX(box.left) in 50f..200f && fit.screenY(box.top) >= 50f)
        val point = Bounds().apply { add(0.5, 0.5) }
        assertEquals(6.0, camera("""{"id": "fit", "zoom": 6}""", data = point).zoom, 1e-9)
        assertEquals(15.0, camera("""{"id": "fit"}""", data = point).zoom, 1e-9)
        assertTrue(camera("""{"id": "fit"}""").isReady)
    }

    @Test fun tilesInSight() {
        val c = camera("""{"id": "coords", "lat": 0, "lon": 179.9, "zoom": 3}""")
        val all = c.tiles(3, noRepeat = false)
        assertTrue(all.any { it.first.x == 7 && it.second == 0 } && all.any { it.first.x == 0 && it.second == 1 })
        assertTrue(all.all { it.first.y in 0..7 })
        assertTrue(c.tiles(3, noRepeat = true).none { it.second != 0 })
        assertEquals(Tile(2, 1, 1), TileStore.coarser(Tile(3, 3, 2)))
        assertEquals(Tile(14, 1, 0), TileStore.coarser(Tile(16, 7, 3)))
        assertEquals(Tile(0, 0, 0), TileStore.coarser(Tile(0, 0, 0)))
    }

    // Pictures

    private val cities = Frame(
        "cities", "A", listOf(
            texts("City", "Berlin", "Paris", "Madrid", "Rome", "Warsaw", "Vienna", "London", "Rome 2"), numbers("lat", 52.5, 48.86, 40.4, 41.9, 52.2, 48.2, 51.5, 41.9),
            numbers("lon", 13.4, 2.35, -3.7, 12.5, 21.0, 16.4, -0.1, 12.5), numbers("Requests", 120, 480, 65, 90, 30, 210, 900, 14), numbers("Latency", 12.5, 80, 45, 230, 20, 33, 150, 9),
        ),
    )
    private val fields = """{"defaults": {"color": {"mode": "thresholds"}, "unit": "ms", "links": [{"title": "Open", "url": "https://example.com"}],
        "thresholds": {"steps": [{"color": "green"}, {"color": "orange", "value": 40}, {"color": "red", "value": 100}]}}, "overrides": [{"matcher": {"id": "byName", "options": "Requests"}, "properties": [{"id": "unit", "value": "short"}]}]}"""

    private fun map(layers: String, view: String = """{"id": "fit"}""", title: String = "Requests by city", config: String = fields, more: String = "") =
        panel("geomap", """{"view": $view, "layers": [$layers] $more}""", config, title)

    private val markers = """{"type": "markers", "name": "Cities", "config": {"style": {"size": {"field": "Requests", "min": 5, "max": 22}, "color": {"field": "Latency"}, "opacity": 0.6}}}"""
    private val route = """{"type": "route", "name": "Trip", "config": {"arrow": 1, "style": {"size": {"fixed": 4}, "color": {"field": "Latency"}}}}"""

    private fun draw(name: String, look: Look, vararg panels: Pair<io.github.yogevm15.grafana.dashboard.model.Panel, List<Frame>>, height: Int = 330, isExpanded: Boolean = false) {
        rule.drawPanels(name, look, *panels.map { (p, f) -> Triple(p, f, height.dp) }.toTypedArray(), isExpanded = isExpanded)
        settle()
        rule.save(name)
    }

    /** Tiles come from another thread. */
    private fun settle() = repeat(if (isReal) 60 else 12) { Thread.sleep(50); ShadowLooper.idleMainLooper(); rule.mainClock.advanceTimeBy(50); rule.waitForIdle() }

    @Test fun light() = draw("geomap-light", Look.LIGHT, map(markers) to listOf(cities), map(route, title = "Trip") to listOf(cities))
    @Test fun dark() = draw("geomap-dark", Look.DARK, map(markers) to listOf(cities), map(route, title = "Trip") to listOf(cities))
    @Test @Config(qualifiers = "w411dp-h891dp-xhdpi", fontScale = 1.6f) fun largeText() = draw("geomap-large-text", Look.BLUE_DARK, map(markers) to listOf(cities), map(markers, title = "Small") to listOf(cities), height = 220)
    @Test fun wallpaper() = draw("geomap-blue", Look.BLUE_LIGHT, map(markers) to listOf(cities), map(route, title = "Trip") to listOf(cities))
    @Test @Config(qualifiers = "iw-ldrtl-w411dp-h891dp-xhdpi", fontScale = 1.6f) fun hebrewLarge() = draw("geomap-hebrew", Look.BLUE_DARK, map(markers, more = """, "controls": {"showScale": true}""") to listOf(cities), map(route, title = "Trip") to listOf(cities))

    @Test fun shapesTextsAndNetworks() {
        val symbols = listOf("square", "triangle", "star", "cross", "x-mark").mapIndexed { i, s ->
            """{"type": "markers", "name": "$s", "location": {"mode": "coords", "latitude": "lat", "longitude": "lon$i"}, "config": {"style": {"rotation": {"fixed": ${i * 10}}, "size": {"fixed": 10}, "color": {"fixed": "${listOf("red", "blue", "purple", "orange", "green")[i]}"},
                "symbol": {"fixed": "img/icons/marker/$s.svg"}, "text": {"mode": "field", "field": "City"}, "textConfig": {"offsetY": 18}}}}"""
        }.joinToString()
        val shifted = Frame(fields = cities.fields + (0..4).map { n -> numbers("lon$n", *cities.fields[2].numbers.map { it + n * 6 }.toTypedArray()) })
        val nodes = Frame("nodes", "A", listOf(texts("id", "a", "b", "c"), numbers("lat", 50, 42, 53), numbers("lon", 2, 12, 20), numbers("load", 3, 9, 5)))
        val edges = Frame("edges", "A", listOf(texts("id", "1", "2", "3"), texts("source", "a", "b", "z"), texts("target", "b", "c", "a"), numbers("rate", 1, 8, 3)))
        val network = """{"type": "network", "name": "Links", "config": {"arrow": 2, "style": {"size": {"fixed": 9}, "opacity": 1}, "edgeStyle": {"opacity": 0.8, "size": {"field": "rate", "min": 2, "max": 6}, "text": {"mode": "field", "field": "rate"}, "color": {"fixed": "purple"}}}}"""
        draw("geomap-symbols", Look.LIGHT, map(symbols, title = "Symbols") to listOf(shifted), map(network, title = "Network") to listOf(nodes, edges))
    }

    @Test fun heatNightPhotosAndPins() {
        val random = Random(3)
        val many = Frame(fields = listOf(numbers("lat", *Array(400) { 48 + random.nextGaussian() * 4 }), numbers("lon", *Array(400) { 10 + random.nextGaussian() * 6 })))
        val heat = """{"type": "heatmap", "name": "Heat", "config": {"radius": 12, "blur": 14, "weight": {"fixed": 0.3}}}"""
        val others = """{"type": "dayNight", "name": "Night", "config": {"nightColor": "#00000088", "sun": true}}, {"type": "photos", "name": "Photos", "config": {"kind": "circle", "color": "blue"}}, {"type": "last-point-tracker", "name": "Last"}"""
        draw("geomap-others", Look.DARK, map(heat, title = "Heat") to listOf(many), map(others, """{"id": "zero"}""", title = "Night") to listOf(cities))
    }

    @Test fun oddData() {
        val broken = Frame(fields = listOf(numbers("lat", null, Double.NaN, 999, 10), numbers("lon", 1, 2, 3, Double.POSITIVE_INFINITY)))
        draw(
            "geomap-odd", Look.LIGHT, map(markers) to emptyList(), map("$markers, $route, {\"type\": \"unknown\"}, {}") to listOf(broken), panel("geomap") to listOf(Frame(fields = emptyList())),
            panel("geomap", """{"view": 4, "layers": "x", "basemap": []}""") to listOf(cities.copy(fields = cities.fields.drop(1).take(2))), height = 150,
        )
    }

    @Test fun manyMarkersAndNoNetwork() {
        TileStore.use(TileStore(null) { throw IOException("No network") })
        val n = 12_000
        val spiral = Frame(fields = listOf(
            numbers("lat", *Array(n) { 48 + it * 8.0 / n * sin(it / 300.0) }), numbers("lon", *Array(n) { 10 + it * 12.0 / n * cos(it / 300.0) }),
            numbers("Requests", *Array(n) { it % 100 }), numbers("Latency", *Array(n) { it * 150.0 / n }),
        ))
        draw("geomap-many", Look.LIGHT, map(markers) to listOf(spiral))
        rule.onNodeWithText("The map can't be loaded").assertExists()
    }

    // Touch

    /** The map and the window with the tooltip on it. */
    private fun saveWithTip(name: String) {
        val image = rule.onAllNodes(isRoot())[0].captureToImage().asAndroidBitmap().copy(Bitmap.Config.ARGB_8888, true)
        val popups = rule.onAllNodes(isPopup())
        popups.fetchSemanticsNodes().forEachIndexed { i, node -> Canvas(image).drawBitmap(popups[i].captureToImage().asAndroidBitmap(), node.positionOnScreen.x, node.positionOnScreen.y, null) }
        File("build/dashboard-screens/$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun onMap(): SemanticsNodeInteraction = rule.onNode(hasContentDescription("Map with", substring = true))

    @Test fun aTapTellsAboutAPlace() {
        draw("geomap-tap", Look.LIGHT, map(markers) to listOf(cities), height = 500)
        // Rome, twice: data at the same place comes as a list.
        val size = onMap().fetchSemanticsNode().size
        val c = Camera(ViewOptions.of(JSONObject("""{"id": "fit"}""")), 2f, 36f)
        c.resize(size.width.toFloat(), size.height.toFloat())
        c.home(Bounds().apply { for (i in 0 until cities.rows) add(worldX(cities.fields[2].numbers[i]), worldY(cities.fields[1].numbers[i])) }).let { (x, y, z) -> c.moveTo(x, y, z) }
        val rome = Offset(c.screenX(worldX(12.5)), c.screenY(worldY(41.9)))
        onMap().performTouchInput { down(rome); up() }
        settle()
        rule.onNodeWithText("Rome").assertIsDisplayed()
        rule.onNodeWithText("230 ms").assertIsDisplayed()
        rule.onNodeWithText("1 of 2").assertIsDisplayed()
        saveWithTip("geomap-tip")
        rule.onNodeWithContentDescription("Next").performClick()
        settle()
        rule.onNodeWithText("Rome 2").assertIsDisplayed()
        assertTrue(rule.onAllNodesWithText("Rome").fetchSemanticsNodes().isEmpty())
    }

    @Test fun movingOnACardTakesTwoFingers() {
        draw("geomap-move", Look.LIGHT, map(markers) to listOf(cities), height = 500)
        val home = "Back to the start"
        onMap().performTouchInput { swipeLeft() }
        rule.mainClock.advanceTimeBy(300)
        rule.onNodeWithText("Move the map with two fingers").assertExists()
        rule.onNodeWithContentDescription(home).assertDoesNotExist()
        onMap().performTouchInput { pinch(Offset(300f, 400f), Offset(200f, 400f), Offset(500f, 400f), Offset(600f, 400f)) }
        settle()
        rule.onNodeWithContentDescription(home).performClick()
        settle()
        rule.onNodeWithContentDescription(home).assertDoesNotExist()
        onMap().performTouchInput { doubleClick(Offset(20f, 20f)) }
        settle()
        rule.onNodeWithContentDescription(home).assertExists()
    }

    @Test fun oneFingerMovesTheLargeMap() {
        draw("geomap-large", Look.DARK, map(markers) to listOf(cities), height = 760, isExpanded = true)
        onMap().performTouchInput { swipeLeft() }
        settle()
        assertNotNull(rule.onNodeWithContentDescription("Back to the start").fetchSemanticsNode())
    }
}
