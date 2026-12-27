package io.github.yogevm15.grafana.dashboard.panels.geomap

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.field.DisplayField
import io.github.yogevm15.grafana.dashboard.field.colorScale
import io.github.yogevm15.grafana.dashboard.field.frameMatcher
import io.github.yogevm15.grafana.dashboard.field.namedColor
import io.github.yogevm15.grafana.dashboard.field.numberOf
import io.github.yogevm15.grafana.dashboard.field.textOf
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.geo.Bounds
import io.github.yogevm15.grafana.dashboard.geo.Feature
import io.github.yogevm15.grafana.dashboard.geo.Location
import io.github.yogevm15.grafana.dashboard.geo.Shape
import io.github.yogevm15.grafana.dashboard.geo.ShapeKind
import io.github.yogevm15.grafana.dashboard.geo.loadGazetteer
import io.github.yogevm15.grafana.dashboard.geo.parseGeoJson
import io.github.yogevm15.grafana.dashboard.geo.worldX
import io.github.yogevm15.grafana.dashboard.geo.worldY
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.parseMatcher
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import io.github.yogevm15.grafana.dashboard.panels.content.fetchOutside
import io.github.yogevm15.grafana.dashboard.panels.content.fullAddress
import io.github.yogevm15.grafana.dashboard.vars.Interpolator
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject

/** Something on top of the map, with everything worked out except where it is on the screen. */
internal sealed class MapLayer(val name: String, val opacity: Float, val hasTip: Boolean) {
    /** Where its things are. */
    abstract val bounds: Bounds
    /** Where the last one is. */
    open val last: Bounds get() = bounds
    open val legend: LayerLegend? get() = null
}

internal class LayerLegend(
    val name: String, /** Whose colors are explained; null when all have [color]. */ val field: DisplayField?, val color: Color,
    val symbol: Symbol?,
)

/** Points of a layer. All lists have an entry for each. */
internal class Points(val x: DoubleArray, val y: DoubleArray, /** Their rows in the frame. */ val rows: IntArray) {
    val size: Int get() = x.size
    val bounds: Bounds by lazy(LazyThreadSafetyMode.PUBLICATION) { Bounds().also { b -> for (i in x.indices) b.add(x[i], y[i]) } }
    val last: Bounds get() = Bounds().also { b -> if (size > 0) b.add(x.last(), y.last()) }

    companion object {
        fun of(places: List<Shape?>): Points {
            val rows = places.indices.filter { places[it] != null }.toIntArray()
            return Points(DoubleArray(rows.size) { places[rows[it]]!!.centerX }, DoubleArray(rows.size) { places[rows[it]]!!.centerY }, rows)
        }
    }
}

internal class MarkerLayer(
    name: String, hasTip: Boolean, val frame: DisplayFrame, val points: Points, val style: MarkerStyle, val symbol: Symbol?,
    /** In dp. */
    val radii: FloatArray, val colors: IntArray, val angles: FloatArray?, val texts: Array<String?>?, override val legend: LayerLegend?,
    /** Lines and areas among the data. */
    val shapes: List<DrawnShape> = emptyList(),
) : MapLayer(name, 1f, hasTip) {
    override val bounds: Bounds get() = Bounds().also { b -> b.add(points.bounds); shapes.forEach { s -> b.add(s.shape.bounds) } }
    override val last: Bounds get() = if (points.size > 0) points.last else bounds
    /** From large to small, so that small ones stay visible on top. */
    val order: IntArray = radii.indices.sortedByDescending { radii[it] }.toIntArray()
}

internal class HeatLayer(
    name: String, opacity: Float, val points: Points, val weights: FloatArray, /** In dp. */ val radius: Float, val blur: Float,
    /** For 0 to 255. */ val colors: IntArray, override val legend: LayerLegend?,
) : MapLayer(name, opacity, false) {
    override val bounds: Bounds get() = points.bounds
    override val last: Bounds get() = points.last
}

internal class RouteLayer(
    name: String, opacity: Float, hasTip: Boolean, val frame: DisplayFrame, val points: Points,
    /** Null when all of it looks the same. */ val colors: IntArray?, val color: Int,
    /** In dp. */
    val widths: FloatArray?, val width: Float, /** 1 forwards, -1 backwards. */ val arrow: Int, override val legend: LayerLegend?,
) : MapLayer(name, opacity, hasTip) {
    override val bounds: Bounds get() = points.bounds
    override val last: Bounds get() = points.last
    val times: LongArray? = frame.time?.field?.times
}

internal class DrawnShape(
    val shape: Shape, /** 0 for none. */ val fill: Int, val stroke: Int, val width: Float,
    /** What a tap tells about it. */ val feature: Feature?, val row: Int = -1, val text: String? = null,
)

internal class ShapeLayer(
    name: String, opacity: Float, hasTip: Boolean, val shapes: List<DrawnShape>,
    /** Points among the features. */ val markers: MarkerLayer?, val features: List<Feature>,
) : MapLayer(name, opacity, hasTip) {
    override val bounds: Bounds get() = Bounds().also { b -> shapes.forEach { b.add(it.shape.bounds) }; markers?.let { b.add(it.bounds) } }
}

/** Lines between places. */
internal class NetworkLayer(
    name: String, hasTip: Boolean, val nodes: MarkerLayer, val edges: DisplayFrame?,
    /** Start and end of each, as points of [nodes]. */ val from: IntArray, val to: IntArray, val rows: IntArray,
    val colors: IntArray, val widths: FloatArray, val texts: Array<String?>?, val opacityOfEdges: Float, val arrow: Int,
    override val legend: LayerLegend?,
) : MapLayer(name, 1f, hasTip) {
    override val bounds: Bounds get() = nodes.bounds
    override val last: Bounds get() = nodes.last
}

internal class NightLayer(
    name: String, opacity: Float, val color: Color, val night: Shape, val sunX: Double, val sunY: Double, val hasSun: Boolean,
) : MapLayer(name, opacity, false) {
    // A fact about the whole world says nothing about where the data is.
    override val bounds: Bounds get() = Bounds()
}

internal class PhotoLayer(
    name: String, hasTip: Boolean, val frame: DisplayFrame, val points: Points,
    /** Addresses, null for a point without a picture. */ val pictures: List<String?>, val isRound: Boolean, val isAnchored: Boolean,
    val radius: Float, val border: Float, val color: Int, val hasShadow: Boolean, val crops: Boolean,
) : MapLayer(name, 1f, hasTip) {
    override val bounds: Bounds get() = points.bounds
    override val last: Bounds get() = points.last
}

/** One point with a pin or a picture of its own. */
internal class PinLayer(
    name: String, opacity: Float, hasTip: Boolean, val frame: DisplayFrame, val points: Points, val picture: String?,
) : MapLayer(name, opacity, hasTip) {
    override val bounds: Bounds get() = points.bounds
}

/** More tiles, such as a transparent map of the weather. */
internal class TilesLayer(name: String, opacity: Float, val source: TileSource) : MapLayer(name, opacity, false) {
    override val bounds: Bounds get() = Bounds()
}

/** What layers are made from. */
internal class LayerEnv(val props: PanelProps, val settings: MapSettings, val look: MapLook)

/** Works out all layers of a panel, below ones first. Loads what belongs to them. */
internal suspend fun loadLayers(env: LayerEnv): List<MapLayer> {
    val panel = env.props.panel
    // A map without layers has one with markers.
    val all = panel.options.arr("layers")?.objects()?.ifEmpty { null } ?: listOf(JSONObject().put("type", "markers"))
    return all.mapIndexedNotNull { i, json ->
        val matcher = parseMatcher(json.obj("filterData"))
        val wanted = matcher?.let(::frameMatcher)
        // A filter for a query that's gone would hide everything.
        val exists = matcher == null || panel.queries.any { it.refId == matcher.options } || env.props.frames.any { wanted!!(it.frame) }
        val frames = if (wanted == null || !exists) env.props.frames else env.props.frames.filter { wanted(it.frame) }
        try {
            loadLayer(json, json.text("name") ?: "Layer ${i + 1}", frames, env)
        } catch (_: IOException) {
            null
        }
    }
}

private suspend fun loadLayer(json: JSONObject, name: String, frames: List<DisplayFrame>, env: LayerEnv): MapLayer? {
    val config = json.obj("config")
    val opacity = (json.opt("opacity").asDouble() ?: 1.0).coerceIn(0.0, 1.0).toFloat()
    val hasTip = json.optBoolean("tooltip", true)
    val location = Location.of(json.obj("location"))
    val props = env.props
    val rest = props.host.rest
    val isDark = props.isDark

    val type = json.text("type") ?: "markers"
    tileSource(json, env.settings, env.look, props.interpolator)?.let { return TilesLayer(name, opacity, it) }
    if (type == "dayNight") return night(
        name, opacity, config, if (config?.text("show") == "from") props.window.from else props.window.to, isDark,
    )
    if (type == "geojson") return shapes(name, opacity, hasTip, config, rest, props.interpolator, isDark)

    val gazetteer = location.gazetteer(frames.map { it.frame })?.let { loadGazetteer(it, rest) }
    return withContext(Dispatchers.Default) {
        val nodes = if (type == "network") frames.filterNot(::isEdges) else frames
        val (frame, places) = nodes.firstNotNullOfOrNull { f -> location.places(f.frame, gazetteer)?.let { f to it } } ?: return@withContext null
        val points = Points.of(places)
        when (type) {
            "markers" -> markers(
                name, hasTip, frame, places, MarkerStyle.ofLayer(config), config?.optBoolean("showLegend", true) != false, rest, isDark,
            )
            "heatmap" -> heat(name, opacity, frame, points, config, isDark)
            "route" -> route(name, opacity, hasTip, frame, points, config, isDark)
            "network" -> network(name, hasTip, frame, places, frames.firstOrNull(::isEdges), config, rest, isDark)
            "photos" -> photos(name, hasTip, frame, points, config, rest, isDark)
            "last-point-tracker" -> places.indexOfLast { it != null }.takeIf { it >= 0 }?.let { row ->
                PinLayer(
                    name, opacity, hasTip, frame,
                    Points(doubleArrayOf(places[row]!!.centerX), doubleArrayOf(places[row]!!.centerY), intArrayOf(row)),
                    config?.text("icon")?.let { fullAddress(it, rest) },
                )
            }
            else -> null
        }
    }
}

private suspend fun markers(
    name: String, hasTip: Boolean, frame: DisplayFrame, places: List<Shape?>, style: MarkerStyle, hasLegend: Boolean, rest: GrafanaRest?,
    isDark: Boolean,
): MarkerLayer {
    val look = RowStyle(style, frame, isDark)
    val points = placedOnce(Points.of(places.map { it?.takeIf(Shape::isPoint) }), look)
    val shapes = places.mapIndexedNotNull { row, s ->
        if (s == null || s.isPoint) null else drawn(
            s, look.color(row), style, look.size(row).takeIf { s.kind == ShapeKind.LINES && look.hasSizes } ?: style.lineWidth, null, row,
            look.text(row),
        )
    }
    val symbol = if (style.symbol == null && style.hasText) null else Symbol.load(style.symbol ?: "circle", rest)
    return MarkerLayer(
        name, hasTip, frame, points, style, symbol,
        FloatArray(points.size) { look.size(points.rows[it]) }, IntArray(points.size) { look.color(points.rows[it]) },
        if (style.rotationField == null && style.rotation == 0f) null else FloatArray(points.size) { look.rotation(points.rows[it]) },
        if (style.hasText) Array(points.size) { look.text(points.rows[it]) } else null,
        if (hasLegend) LayerLegend(name, look.colorBy, look.fixedColor, symbol) else null, shapes,
    )
}

/** Leaves out points that look the same as another one at the same place: many see-through ones would add up to a solid one. */
private fun placedOnce(points: Points, look: RowStyle): Points {
    val seen = HashSet<List<Any?>>()
    val kept = points.x.indices.filter { i -> val row = points.rows[i]; seen.add(listOf(
        points.x[i], points.y[i], look.color(row), look.size(row), look.text(row), look.rotation(row),
    )) }
    return if (kept.size == points.size) points else Points(
        DoubleArray(kept.size) { points.x[kept[it]] }, DoubleArray(kept.size) { points.y[kept[it]] },
        IntArray(kept.size) { points.rows[kept[it]] },
    )
}

private fun drawn(shape: Shape, color: Int, style: MarkerStyle, width: Float, feature: Feature?, row: Int = -1, text: String? = null, opacity: Float = style.opacity) = DrawnShape(
    shape, if (shape.kind == ShapeKind.POLYGON) Color(color).let { it.copy(alpha = it.alpha * opacity) }.toArgb() else 0, color, width,
    feature, row, text,
)

private fun heat(name: String, opacity: Float, frame: DisplayFrame, points: Points, config: JSONObject?, isDark: Boolean): HeatLayer {
    val weight = config?.obj("weight")
    // The same settings as those of a size: a field, or one number for all.
    val style = MarkerStyle.of(JSONObject().put(
        "size",
        JSONObject().put("fixed", weight?.opt("fixed") ?: 1).put("min", weight?.opt("min") ?: 0).put("max", weight?.opt("max") ?: 1).put("field", weight?.text("field")),
    ))
    val look = RowStyle(style, frame, isDark)
    val field = (weight?.text("field")?.let { n -> frame.fields.firstOrNull { it.field.name == n || it.name == n } } ?: frame.fields.firstOrNull { it.type == FieldType.NUMBER })
    val scale = field?.config?.color?.let { c -> colorScale(c.mode, isDark)?.let { if (c.reverse) it.asReversed() else it } }
    val colors = scale ?: listOf(Color.Blue, Color.Cyan, Color.Green, Color.Yellow, Color.Red)
    val gradient = IntArray(256) { i ->
        val at = i / 255f * (colors.size - 1)
        val from = at.toInt().coerceAtMost(colors.size - 2).coerceAtLeast(0)
        androidx.compose.ui.graphics.lerp(colors[from], colors[minOf(from + 1, colors.lastIndex)], at - from).toArgb()
    }
    return HeatLayer(
        name, opacity, points, FloatArray(points.size) { look.size(points.rows[it]).coerceIn(0f, 1f) },
        (config?.opt("radius").asDouble() ?: 5.0).coerceIn(1.0, 100.0).toFloat(),
        (config?.opt("blur").asDouble() ?: 15.0).coerceIn(1.0, 100.0).toFloat(), gradient, null,
    )
}

private fun route(
    name: String, opacity: Float, hasTip: Boolean, frame: DisplayFrame, points: Points, config: JSONObject?, isDark: Boolean,
): RouteLayer {
    val json = config?.obj("style")
    val style = MarkerStyle.of(json, opacity = 1.0, lineWidth = 2.0)
    val look = RowStyle(style, frame, isDark)
    val arrow = (config?.opt("arrow").asDouble() ?: 0.0).toInt().coerceIn(-1, 1)
    val hasSize = json?.obj("size")?.opt("fixed").asDouble() != null
    return RouteLayer(
        name, opacity * style.opacity, hasTip, frame, points,
        if (look.hasColors) IntArray(points.size) { look.color(points.rows[it]) } else null, look.fixedColor.toArgb(),
        if (look.hasSizes) FloatArray(points.size) { look.size(points.rows[it]) } else null, if (hasSize) style.size else style.lineWidth, arrow,
        look.colorBy?.let { LayerLegend(name, it, look.fixedColor, null) },
    )
}

private fun isEdges(frame: DisplayFrame) = frame.name == "edges" || frame.fields.any { it.field.name == "source" }

private suspend fun network(
    name: String, hasTip: Boolean, frame: DisplayFrame, places: List<Shape?>, edges: DisplayFrame?, config: JSONObject?, rest: GrafanaRest?,
    isDark: Boolean,
): NetworkLayer {
    val hasLegend = config?.optBoolean("showLegend") == true
    val nodes = markers(name, hasTip, frame, places, MarkerStyle.of(config?.obj("style")), hasLegend, rest, isDark)
    fun column(f: DisplayFrame?, name: String) = f?.fields?.firstOrNull { it.field.name == name }?.field?.values
    val ids = column(frame, "id")
    val pointOf = HashMap<String, Int>()
    nodes.points.rows.forEachIndexed { i, row -> ids?.getOrNull(row)?.let { pointOf[textOf(it)] = i } }
    val sources = column(edges, "source")
    val targets = column(edges, "target")
    val rows = (0 until (edges?.rows ?: 0)).filter { textOf(sources?.getOrNull(it)) in pointOf && textOf(targets?.getOrNull(it)) in pointOf }
    val style = MarkerStyle.of(config?.obj("edgeStyle"))
    val look = RowStyle(style, edges, isDark)
    return NetworkLayer(
        name, hasTip, nodes, edges, IntArray(rows.size) { pointOf.getValue(textOf(sources!![rows[it]])) },
        IntArray(rows.size) { pointOf.getValue(textOf(targets!![rows[it]])) }, rows.toIntArray(),
        IntArray(rows.size) { look.color(rows[it]) }, FloatArray(rows.size) { look.size(rows[it]) },
        if (style.hasText) Array(rows.size) { look.text(rows[it]) } else null,
        style.opacity, (config?.opt("arrow").asDouble() ?: 0.0).toInt().coerceIn(-1, 2), nodes.legend,
    )
}

private fun photos(
    name: String, hasTip: Boolean, frame: DisplayFrame, points: Points, config: JSONObject?, rest: GrafanaRest?, isDark: Boolean,
): PhotoLayer {
    val source = config?.text("src")?.let { n -> frame.fields.firstOrNull { it.field.name == n || it.name == n } } ?: frame.fields.firstOrNull { it.type == FieldType.STRING }
    val kind = config?.text("kind") ?: "square"
    return PhotoLayer(
        name, hasTip, frame, points, points.rows.map { row -> source?.field?.values?.getOrNull(row)?.let(::textOf)?.takeIf { it.isNotBlank() }?.let { fullAddress(it, rest) } },
        kind == "circle", kind == "anchored", (config?.opt("radius").asDouble() ?: 20.0).coerceIn(1.0, 100.0).toFloat(),
        (config?.opt("border").asDouble() ?: 2.0).coerceIn(0.0, 20.0).toFloat(),
        namedColor(config?.text("color") ?: "rgb(200, 200, 200)", isDark).let { if (it == Color.Unspecified) Color.LightGray else it }.toArgb(),
        config?.optBoolean("shadow", true) != false, config?.optBoolean("crop", true) != false,
    )
}

/** Files that were already read. */
private val files = ConcurrentHashMap<String, List<Feature>>()

private suspend fun shapes(
    name: String, opacity: Float, hasTip: Boolean, config: JSONObject?, rest: GrafanaRest?, interpolator: Interpolator, isDark: Boolean,
): ShapeLayer? {
    val source = interpolator.replace(config?.text("src") ?: "public/maps/countries.geojson")
    val address = fullAddress(
        if (source.startsWith("http") || source.trimStart('/').startsWith("public/")) source else "public/$source", rest,
    ) ?: return null
    val features = files[address] ?: fetchOutside(address, rest).let { bytes ->
        withContext(Dispatchers.Default) { try { parseGeoJson(JSONObject(bytes.decodeToString())) } catch (_: JSONException) { null } }
    }?.also { files[address] = it } ?: return null
    return withContext(Dispatchers.Default) { styledShapes(name, opacity, hasTip, features, config, rest, isDark) }
}

/** Gives each feature the first style whose rule it fits, or colors of its own from the file. */
internal suspend fun styledShapes(
    name: String, opacity: Float, hasTip: Boolean, features: List<Feature>, config: JSONObject?, rest: GrafanaRest?, isDark: Boolean,
): ShapeLayer {
    val rules = config?.arr("rules")?.objects().orEmpty().filter { it.obj("style") != null }.map { it.obj("check") to MarkerStyle.of(it.obj("style")) }
    val usual = MarkerStyle.of(config?.obj("style"))
    val drawn = ArrayList<DrawnShape>()
    val points = ArrayList<Triple<Shape, MarkerStyle, Feature>>()
    fun color(name: String) = namedColor(name, isDark).let { if (it == Color.Unspecified) Color(0xFF37872D) else it }.toArgb()
    for (feature in features) {
        val style = rules.firstOrNull { (check, _) -> check == null || fits(feature, check) }?.second ?: usual
        fun own(key: String) = feature.properties[key]?.let(::textOf)
        val text = (style.textField?.let { own(it) } ?: style.text)
        for (shape in feature.shapes) when (shape.kind) {
            ShapeKind.POINTS -> shape.parts.forEach { p -> for (i in p.indices step 2) points += Triple(
                Shape(ShapeKind.POINTS, listOf(doubleArrayOf(p[i], p[i + 1]))), style, feature,
            ) }
            ShapeKind.LINES -> drawn += drawn(
                shape, color(own("stroke") ?: style.color), style, own("stroke-width").asDouble()?.toFloat() ?: style.lineWidth, feature,
                text = text,
            )
            ShapeKind.POLYGON -> drawn += drawn(
                shape, color(own("fill") ?: style.color), style, own("stroke-width").asDouble()?.toFloat() ?: style.lineWidth, feature,
                text = text,
                opacity = own("fill-opacity").asDouble()?.toFloat()?.coerceIn(0f, 1f) ?: style.opacity,
            )
        }
    }
    val markers = if (points.isEmpty()) null else MarkerLayer(
        name, hasTip, DisplayFrame(io.github.yogevm15.grafana.dashboard.frame.Frame(), emptyList()), Points.of(points.map { it.first }),
        usual, Symbol.load(usual.symbol ?: "circle", rest),
        FloatArray(points.size) { points[it].third.properties["marker-size"].let { s -> s.asDouble()?.toFloat() }?.coerceIn(1f, 100f) ?: points[it].second.size },
        IntArray(points.size) { color(points[it].third.properties["marker-color"] as? String ?: points[it].second.color) }, null,
        if (points.any { it.second.hasText }) Array(points.size) { i -> points[i].second.let { s -> s.textField?.let { f -> points[i].third.properties[f]?.let(::textOf) } ?: s.text } } else null,
        null,
    )
    return ShapeLayer(name, opacity, hasTip, drawn, markers, points.map { it.third })
}

private fun fits(feature: Feature, check: JSONObject): Boolean {
    val value = feature.properties[check.text("property").orEmpty()]
    val wanted = check.opt("value").takeIf { it != JSONObject.NULL }
    val a = numberOf(value)
    val b = numberOf(wanted)
    return when (check.text("operation") ?: "eq") {
        "eq" -> textOf(value) == textOf(wanted)
        "neq" -> textOf(value) != textOf(wanted)
        "lt" -> if (a.isNaN() || b.isNaN()) textOf(value) < textOf(wanted) else a < b
        "lte" -> if (a.isNaN() || b.isNaN()) textOf(value) <= textOf(wanted) else a <= b
        "gt" -> if (a.isNaN() || b.isNaN()) textOf(value) > textOf(wanted) else a > b
        "gte" -> if (a.isNaN() || b.isNaN()) textOf(value) >= textOf(wanted) else a >= b
        else -> false
    }
}

/** Where it's night at [time]: everything on the far side of the line where the sun stands on the horizon. */
private fun night(name: String, opacity: Float, config: JSONObject?, time: Long, isDark: Boolean): NightLayer {
    val (lon, lat) = sunAt(time)
    // At an equinox the line runs through the poles, and there's no height of the sun to divide by.
    val height = tan(lat * PI / 180).let { if (kotlin.math.abs(it) < 1e-6) 1e-6 else it }
    val steps = 180
    val edge = DoubleArray((steps + 3) * 2)
    for (i in 0..steps) {
        val at = -180.0 + 360.0 * i / steps
        edge[i * 2] = worldX(at)
        edge[i * 2 + 1] = worldY(atan(-cos((at - lon) * PI / 180) / height) * 180 / PI)
    }
    val dark = if (lat > 0) 1.0 else 0.0
    edge[steps * 2 + 2] = 1.0; edge[steps * 2 + 3] = dark; edge[steps * 2 + 4] = 0.0; edge[steps * 2 + 5] = dark
    val color = namedColor(config?.text("nightColor") ?: "#a7a6ba4D", isDark).let { if (it == Color.Unspecified) Color(0x4DA7A6BA) else it }
    return NightLayer(name, opacity, color, Shape(ShapeKind.POLYGON, listOf(edge)), worldX(lon), worldY(lat), config?.optBoolean("sun") == true)
}

/** The longitude and latitude that the sun is right above, to about a hundredth of a degree. By the Astronomical Almanac. */
internal fun sunAt(time: Long): Pair<Double, Double> {
    val days = time / 86_400_000.0 - 10957.5
    val mean = 280.460 + 0.9856474 * days
    val anomaly = (357.528 + 0.9856003 * days) * PI / 180
    val along = (mean + 1.915 * sin(anomaly) + 0.020 * sin(2 * anomaly)) * PI / 180
    val tilt = (23.439 - 0.0000004 * days) * PI / 180
    val right = kotlin.math.atan2(cos(tilt) * sin(along), cos(along)) * 180 / PI
    val turned = 280.46061837 + 360.98564736629 * days
    val lon = (((right - turned + 180) % 360) + 360) % 360 - 180
    return lon to asin(sin(tilt) * sin(along)) * 180 / PI
}
