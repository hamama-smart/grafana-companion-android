package io.github.yogevm15.grafana.dashboard.panels.geomap

import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import io.github.yogevm15.grafana.dashboard.vars.Interpolator
import java.util.concurrent.ConcurrentHashMap
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

/** What the administrator of the server says about maps. */
internal class MapSettings(val defaultLayer: JSONObject? = null, val onlyDefault: Boolean = false, val cartoKey: String? = null) {
    companion object {
        private val known = ConcurrentHashMap<String, MapSettings>()

        /** At once, when it was asked before. */
        fun known(rest: GrafanaRest?): MapSettings? = if (rest == null) MapSettings() else known[rest.session.baseUrl.toString()]

        /** Asked once for each server. Without an answer, all is as usual. */
        suspend fun of(rest: GrafanaRest?): MapSettings {
            val address = rest?.session?.baseUrl?.toString() ?: return MapSettings()
            return known[address] ?: try {
                val json = rest.getObject("api/frontend/settings")
                MapSettings(
                    json.obj("geomapDefaultBaseLayerConfig"), json.optBoolean("geomapDisableCustomBaseLayer"),
                    json.text("geomapCartoApiKey"),
                ).also { known[address] = it }
            } catch (_: java.io.IOException) {
                MapSettings()
            }
        }
    }
}

/** What a tile layer is painted with when it's this app that paints it. */
internal class MapLook(val isDark: Boolean, val language: String, val colorsOf: (isDark: Boolean) -> MapColors) {
    fun painted(isDark: Boolean = this.isDark, hasNames: Boolean = true) = PaintedTiles(colorsOf(isDark), hasNames, language)
}

/** The map below the data. Null leaves the ground empty: who keeps maps on a server of their own may not want anyone else asked for them. */
internal fun baseMap(options: JSONObject?, settings: MapSettings, look: MapLook, interpolator: Interpolator): TileSource? {
    val type = options?.text("type")
    val layer = if (type == null || type == "default" || settings.onlyDefault) settings.defaultLayer else options
    if (layer?.text("type") == "protomaps" && isOwnFile(layer.obj("config"))) return null
    return tileSource(layer, settings, look, interpolator) ?: carto(null, settings, look)
}

private fun isOwnFile(config: JSONObject?): Boolean =
    config?.text("url")?.toHttpUrlOrNull()?.host?.let { it != "protomaps.com" && !it.endsWith(".protomaps.com") } ?: (config?.text("url") != null)

/** Where the tiles of a layer come from. Null when it's something else than tiles. */
internal fun tileSource(layer: JSONObject?, settings: MapSettings, look: MapLook, interpolator: Interpolator): TileSource? {
    val config = layer?.obj("config")
    return when (layer?.text("type")) {
        "carto", "default" -> carto(config, settings, look)
        "osm-standard" -> PictureTiles("https://tile.openstreetmap.org/{z}/{x}/{y}.png", listOf(OPEN_STREET_MAP))
        "esri-xyz" -> {
            val service = ESRI[config?.text("server") ?: "streets"]
            if (service == null) ownTiles(config, interpolator) else {
                val address = "https://services.arcgisonline.com/ArcGIS/rest/services/$service/MapServer"
                PictureTiles("$address/tile/{z}/{y}/{x}", listOf(Credit("Esri, ArcGIS", address)), 0..if (service in COARSE) 13 else 18)
            }
        }
        "xyz" -> ownTiles(config, interpolator)
        // Drawn by a browser from data and styles of all kinds. The same streets are on the app's own map.
        "protomaps" -> look.painted(
            when (config?.text("flavor")) { "dark", "black" -> true; "light", "white", "grayscale" -> false; else -> look.isDark },
            config?.optBoolean("showLabels", true) != false,
        )
        "maplibre" -> look.painted(config?.text("url").orEmpty().let { url -> if ("dark" in url) true else if ("light" in url || "smooth" in url) false else look.isDark })
        else -> null
    }
}

/**
 * CARTO only gives its maps to those who have a key, which a server can have. Without one, the app paints OpenStreetMap's data, which CARTO's
 * maps are made of as well, in the same quiet way.
 */
private fun carto(config: JSONObject?, settings: MapSettings, look: MapLook): TileSource {
    val isDark = when (config?.text("theme")) { "light" -> false; "dark" -> true; else -> look.isDark }
    val hasNames = config?.optBoolean("showLabels", true) != false
    val key = settings.cartoKey ?: return look.painted(isDark, hasNames)
    val style = (if (isDark) "dark" else "light") + if (hasNames) "_all" else "_nolabels"
    return PictureTiles(
        "https://basemaps.cartocdn.com/rastertiles/$style/{z}/{x}/{y}{r}.png?key=$key",
        listOf(Credit("© CARTO", "https://carto.com/attribution/"), OPEN_STREET_MAP), 0..20, isRetina = true,
    )
}

private fun ownTiles(config: JSONObject?, interpolator: Interpolator): TileSource {
    val topo = "https://services.arcgisonline.com/ArcGIS/rest/services/World_Topo_Map/MapServer"
    val url = config?.text("url")?.let { interpolator.replace(it) }
    val credits = config?.text("attribution")?.let { credits(interpolator.replace(it)) } ?: if (url == null) listOf(Credit("Esri, ArcGIS", topo)) else emptyList()
    val from = config?.opt("minZoom").asDouble()?.toInt()?.coerceIn(0, 22) ?: 0
    return PictureTiles(
        url ?: "$topo/tile/{z}/{y}/{x}", credits, from..maxOf(from, config?.opt("maxZoom").asDouble()?.toInt()?.coerceIn(0, 22) ?: 18),
        url?.contains("@2x") == true,
    )
}

/** Reads the names and links out of a line of HTML. */
internal fun credits(html: String): List<Credit> {
    val links = Regex(
        "<a\\b[^>]*?href=[\"']?([^\"'\\s>]+)[^>]*>(.*?)</a>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    ).findAll(html)
        .map { Credit(
            plain(it.groupValues[2]), it.groupValues[1].takeIf { url -> url.startsWith("http") },
        ) }.filter { it.text.isNotEmpty() }.toList()
    // A name next to a link counts as well, such as "contributors".
    return if (links.isEmpty()) listOfNotNull(plain(html).takeIf { it.isNotEmpty() }?.let { Credit(it, null) }) else links
}

private fun plain(html: String) = html.replace(Regex("<[^>]*>"), " ").replace("&copy;", "©").replace("&amp;", "&").replace("&nbsp;", " ").replace(Regex("\\s+"), " ").trim()

private val ESRI = mapOf(
    "streets" to "World_Street_Map", "world-imagery" to "World_Imagery", "world-physical" to "World_Physical_Map", "topo" to "World_Topo_Map",
    "usa-topo" to "USA_Topo_Maps", "ocean" to "Ocean/World_Ocean_Base",
)
private val COARSE = setOf("World_Physical_Map", "Ocean/World_Ocean_Base")
