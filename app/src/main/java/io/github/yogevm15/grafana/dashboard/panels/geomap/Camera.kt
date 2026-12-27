package io.github.yogevm15.grafana.dashboard.panels.geomap

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import io.github.yogevm15.grafana.dashboard.geo.Bounds
import io.github.yogevm15.grafana.dashboard.geo.worldX
import io.github.yogevm15.grafana.dashboard.geo.worldY
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.pow
import org.json.JSONObject

/** What part of the map to show at first: `options.view`. */
internal class ViewOptions(
    val lat: Double, val lon: Double, val zoom: Double?, val minZoom: Double, val maxZoom: Double,
    /** Shows all data instead of a fixed place. */
    val isFit: Boolean = false,
    /** More room around the data, in percent. */
    val padding: Double = 5.0, val lastOnly: Boolean = false, /** Only this layer counts. */ val layer: String? = null,
    /** One world is all there is, instead of the same again to the left and right. */
    val noRepeat: Boolean = false,
) {
    companion object {
        fun of(json: JSONObject?): ViewOptions {
            val id = json?.text("id") ?: "zero"
            val preset = PLACES[id]
            val max = json?.opt("maxZoom").asDouble()?.takeIf { it > 0 }
            return ViewOptions(
                lat = preset?.get(0) ?: json?.opt("lat").asDouble() ?: 0.0, lon = preset?.get(1) ?: json?.opt("lon").asDouble() ?: 0.0,
                zoom = json?.opt("zoom").asDouble()?.takeIf { it > 0 } ?: preset?.get(2)?.takeIf { it > 0 },
                minZoom = json?.opt("minZoom").asDouble() ?: 0.0, maxZoom = max ?: MAX_ZOOM, isFit = id == "fit",
                padding = (json?.opt("padding").asDouble() ?: 5.0).coerceIn(0.0, 200.0), lastOnly = json?.optBoolean("lastOnly") == true,
                layer = json?.text("layer").takeIf { json?.optBoolean("allLayers", true) == false },
                noRepeat = json?.optBoolean("noRepeat") == true,
            )
        }

        const val MAX_ZOOM = 20.0

        /** Latitude, longitude and zoom. */
        private val PLACES = mapOf(
            "zero" to listOf(0.0, 0.0, 0.0), "north-america" to listOf(40.0, -100.0, 4.0), "south-america" to listOf(-20.0, -60.0, 3.0),
            "europe" to listOf(46.0, 14.0, 4.0), "africa" to listOf(0.0, 30.0, 3.0), "west-asia" to listOf(26.0, 53.0, 4.0),
            "s-asia" to listOf(19.5, 80.0, 4.0),
            "se-asia" to listOf(10.0, 106.0, 4.0), "e-asia" to listOf(33.0, 120.0, 4.0), "australia" to listOf(-25.0, 135.0, 4.0),
            "oceania" to listOf(-10.0, -140.0, 3.0),
        )
    }
}

/** Where a map looks. [x] and [y] are the middle of the view on the world, which is 0 to 1 wide and high; it's 256 dp wide at zoom 0. */
@Stable
internal class Camera(
    private val view: ViewOptions, private val density: Float,
    /** How much of the right side buttons cover, in dp. Less than 0 for the left side. */ private val covered: Float = 0f,
) {
    var x by mutableDoubleStateOf(0.5)
        private set
    var y by mutableDoubleStateOf(0.5)
        private set
    var zoom by mutableDoubleStateOf(1.0)
        private set
    var width by mutableDoubleStateOf(0.0)
        private set
    var height by mutableDoubleStateOf(0.0)
        private set

    /** The user chose what to see, which stays when new data comes. */
    var isMoved by mutableStateOf(false)
    /** Until it looks somewhere, there's nothing to draw. */
    var isReady by mutableStateOf(false)
        private set

    /** How wide the world is, in pixels. */
    val world: Double get() = worldAt(zoom)
    private fun worldAt(zoom: Double) = 256.0 * density * 2.0.pow(zoom)

    fun screenX(wx: Double): Float = ((wx - x) * world + width / 2).toFloat()
    fun screenY(wy: Double): Float = ((wy - y) * world + height / 2).toFloat()
    fun worldXOf(sx: Float): Double = x + (sx - width / 2) / world
    fun worldYOf(sy: Float): Double = y + (sy - height / 2) / world

    /** Which copies of the world are in sight. */
    val copies: IntRange get() = if (view.noRepeat || width <= 0) 0..0 else floor(worldXOf(0f)).toInt()..floor(worldXOf(width.toFloat())).toInt()

    fun resize(width: Float, height: Float) {
        this.width = width.toDouble()
        this.height = height.toDouble()
        if (isReady) moveTo(x, y, zoom)
    }

    val minZoom: Double get() {
        // The whole world, but large enough to fill the map unless that's much higher than wide.
        val whole = log2((minOf(width * 1.2, height) / (256 * density)).coerceAtLeast(0.01))
        return maxOf(view.minZoom, whole, 0.0).coerceAtMost(view.maxZoom)
    }

    fun moveTo(x: Double, y: Double, zoom: Double) {
        this.zoom = (if (zoom.isNaN()) 1.0 else zoom).coerceIn(minZoom, view.maxZoom)
        val halfHigh = height / 2 / world
        val halfWide = width / 2 / world
        this.y = if (halfHigh >= 0.5) 0.5 else y.coerceIn(halfHigh, 1 - halfHigh)
        this.x = if (!view.noRepeat) x - floor(x) else if (halfWide >= 0.5) 0.5 else x.coerceIn(halfWide, 1 - halfWide)
        isReady = true
    }

    fun pan(by: Offset) = moveTo(x - by.x / world, y - by.y / world, zoom)

    /** Makes everything [factor] times as large, while what's at [around] stays there. */
    fun zoomBy(factor: Float, around: Offset) = zoomTo(zoom + ln(factor.toDouble().coerceIn(0.01, 100.0)) / ln(2.0), around)

    fun zoomTo(to: Double, around: Offset) {
        val wx = worldXOf(around.x)
        val wy = worldYOf(around.y)
        val next = worldAt(to.coerceIn(minZoom, view.maxZoom))
        moveTo(wx - (around.x - width / 2) / next, wy - (around.y - height / 2) / next, to)
    }

    /** Where the dashboard wants it to look. [data] is where the things to fit in are. */
    fun home(data: Bounds): Triple<Double, Double, Double> {
        // Dashboards are made on wide screens. A bit further out, a phone shows about the same region.
        val narrower = log2(WIDE * density / width.coerceAtLeast(1.0)).coerceIn(0.0, 1.0)
        val usual = Triple(worldX(view.lon), worldY(view.lat), (view.zoom ?: 1.0) - if (view.isFit) 0.0 else narrower)
        if (!view.isFit) return usual
        if (data.isEmpty) return Triple(0.5, worldY(20.0), 0.0)
        // Markers reach over the place they stand on.
        val room = 28.0 * density
        val side = covered * density
        val wide = (width - 2 * room - abs(side)).coerceAtLeast(width / 3)
        val high = (height - 2 * room).coerceAtLeast(height / 3)
        val more = view.padding / 100 + 1
        val fits = minOf(
            wide / ((data.right - data.left).coerceAtLeast(1e-9) * more), high / ((data.bottom - data.top).coerceAtLeast(1e-9) * more),
        )
        val most = view.zoom ?: view.maxZoom.coerceAtMost(15.0)
        val zoom = minOf(log2(fits / (256 * density)), most)
        // One place alone stands in the middle.
        val aside = if (data.right > data.left) side / 2 / worldAt(zoom.coerceAtLeast(minZoom)) else 0.0
        return Triple((data.left + data.right) / 2 + aside, (data.top + data.bottom) / 2, zoom)
    }

    private companion object {
        /** In dp. */
        const val WIDE = 640.0
    }
}

/** The tiles in sight, the ones in the middle first. */
internal fun Camera.tiles(level: Int, noRepeat: Boolean): List<Pair<Tile, Int>> {
    if (width <= 0 || height <= 0) return emptyList()
    val count = 1 shl level
    val left = floor(worldXOf(0f) * count).toInt()
    val right = floor(worldXOf(width.toFloat() - 1) * count).toInt()
    val top = floor(worldYOf(0f) * count).toInt().coerceIn(0, count - 1)
    val bottom = floor(worldYOf(height.toFloat() - 1) * count).toInt().coerceIn(0, count - 1)
    val result = ArrayList<Pair<Tile, Int>>()
    for (ty in top..bottom) for (tx in left..right) if (!noRepeat || tx in 0 until count) result += Tile(level, Math.floorMod(tx, count), ty) to Math.floorDiv(tx, count)
    val mx = x * count - 0.5
    val my = y * count - 0.5
    return result.sortedBy { (t, copy) -> (t.x + copy * count - mx).pow(2) + (t.y - my).pow(2) }.take(MOST_TILES)
}

private const val MOST_TILES = 120
