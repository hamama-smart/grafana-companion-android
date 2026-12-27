package io.github.yogevm15.grafana.dashboard.panels.canvas

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.takeOrElse
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.dashboard.field.DisplayField
import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.field.DisplayValue
import io.github.yogevm15.grafana.dashboard.field.FALLBACK
import io.github.yogevm15.grafana.dashboard.field.FieldColors
import io.github.yogevm15.grafana.dashboard.field.Mappings
import io.github.yogevm15.grafana.dashboard.field.ResolvedLink
import io.github.yogevm15.grafana.dashboard.field.links
import io.github.yogevm15.grafana.dashboard.field.namedColor
import io.github.yogevm15.grafana.dashboard.field.numberOf
import io.github.yogevm15.grafana.dashboard.field.rangeOf
import io.github.yogevm15.grafana.dashboard.field.reduce
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.panels.content.readable
import io.github.yogevm15.grafana.dashboard.panels.content.textOn
import io.github.yogevm15.grafana.dashboard.vars.Interpolator
import kotlin.math.abs
import org.json.JSONObject

/** Turns the dimensions of a canvas into values: each is either fixed or comes from the last value of a field. */
internal class Values(
    private val frames: List<DisplayFrame>, private val interpolator: Interpolator, private val isDark: Boolean, private val noData: String,
) {
    private val found = HashMap<String, DisplayField?>()
    private val lasts = HashMap<DisplayField, Any?>()

    fun field(dimension: JSONObject?): DisplayField? {
        val name = dimension?.text("field") ?: return null
        return found.getOrPut(name) {
            frames.firstNotNullOfOrNull { f -> f.fields.firstOrNull { it.field.name == name || it.title == name || it.name == name } }
        }
    }

    fun last(field: DisplayField): Any? = lasts.getOrPut(field) { reduce(field.field, "lastNotNull") }

    /** [other] is for when nothing is set at all. */
    fun color(dimension: JSONObject?, other: Color = FALLBACK): Color {
        val field = field(dimension) ?: return named(dimension?.text("fixed")) ?: other
        val value = last(field)
        val config = field.config
        // The values on a canvas have nothing to do with each other, so each field has a scale of its own.
        val isShared = (config.min == null || config.max == null) && field.type == FieldType.NUMBER &&
            (config.color?.mode?.startsWith("continuous") == true || config.thresholds?.isPercentage == true)
        if (isShared && Mappings(config.mappings).find(value)?.color == null) {
            return FieldColors(config, field.type, isDark, field.origin?.index ?: 0, field.name, rangeOf(field.field, config)).of(numberOf(value), value)
        }
        return field.display(value).color.takeOrElse { field.color.takeOrElse { other } }
    }

    fun named(name: String?): Color? = namedColor(name, isDark).takeIf { it != Color.Unspecified }

    fun text(dimension: JSONObject?): DisplayValue? {
        if (dimension == null) return null
        val fixed = interpolator.replace(dimension.text("fixed").orEmpty())
        if (dimension.text("mode") != "field" || dimension.text("field") == null) return DisplayValue(fixed)
        val field = field(dimension) ?: return DisplayValue(fixed.ifEmpty { noData })
        return field.display(last(field)).let { if (it.full.isBlank() && it.icon == null && field.config.mappings.isEmpty()) DisplayValue(noData) else it }
    }

    fun number(dimension: JSONObject?): Float {
        val field = field(dimension) ?: return dimension?.opt("fixed").asDouble()?.toFloat() ?: 0f
        return numberOf(last(field)).toFloat().takeIf { it.isFinite() } ?: 0f
    }

    /** Between min and max, by where the value is among those of its field. A plain number in old dashboards stood for the usual 2. */
    fun scale(dimension: Any?, default: Float): Float {
        val json = dimension as? JSONObject ?: return default
        val field = field(json) ?: return json.opt("fixed").asDouble()?.toFloat() ?: default
        val min = json.opt("min").asDouble() ?: 0.0
        val max = json.opt("max").asDouble() ?: 1.0
        val part = rangeOf(field.field, field.config).fraction(numberOf(last(field)))
        return (min + part.coerceIn(0.0, 1.0) * (max - min)).toFloat()
    }

    fun direction(dimension: Any?): Direction {
        if (dimension is String) return Direction.of(dimension)
        val json = dimension as? JSONObject ?: return Direction.FORWARD
        val field = field(json).takeIf { json.text("mode") == "field" } ?: return Direction.of(json.text("fixed"))
        val value = numberOf(last(field))
        return if (value < 0) Direction.REVERSE else if (value == 0.0) Direction.NONE else Direction.FORWARD
    }

    /** The path or address of a picture. */
    fun picture(dimension: JSONObject?): String? {
        if (dimension == null) return null
        val mode = dimension.text("mode")
        if (mode != "field" && mode != "mapping") return dimension.text("fixed")?.let { interpolator.replace(it) }?.let(::onServer)
        val field = field(dimension) ?: return null
        val value = last(field)
        val name = field.display(value).icon?.takeIf { mode == "field" } ?: (value as? String)?.takeIf { it.isNotEmpty() }
        return name?.let(::onServer)
    }

    /** Names of files are from the folder with all that belongs to Grafana's page. */
    private fun onServer(path: String): String = when {
        ":/" in path || path.startsWith("data:") || path.startsWith("//") || path.startsWith("/") || path.startsWith("public/") -> path
        else -> "public/$path"
    }

    /** The fields an element shows something of. */
    fun fields(node: Node): List<DisplayField> = (listOf(node.config.obj("text"), node.background?.obj("color"), node.background?.obj("image"), node.border?.obj("color")) +
        CONFIGS.map(node.config::obj)).mapNotNull(::field).distinct()

    fun links(node: Node): List<ResolvedLink> {
        val fields = fields(node)
        val place = field(node.config.obj("text")) ?: fields.firstOrNull() ?: frames.firstNotNullOfOrNull { it.fields.firstOrNull() }
        val scope = place?.origin?.scope?.at(rowOf(place))
        val own = scope?.links(node.links) ?: node.links.map {
            ResolvedLink(interpolator.replace(it.title), interpolator.replace(it.url, format = "uriencode"), it.targetBlank, it.oneClick)
        }
        return (own + fields.flatMap { f -> f.links(rowOf(f)) }).distinctBy { it.title to it.url }
    }

    fun rowOf(field: DisplayField): Int = (field.field.values.size - 1).coerceAtLeast(0)

    /** When the shown values are from. */
    fun time(field: DisplayField): String? {
        val time = frames.firstOrNull { field in it.fields }?.time ?: return null
        return if (time === field || time.field.values.isEmpty()) null else time.at(rowOf(time)).full
    }

    private companion object {
        val CONFIGS = listOf(
            "color", "path", "fill", "blinkRate", "statusColor", "bulbColor", "rpm", "yawAngle", "rollAngle", "pitchAngle",
            "bRightRotorRPM", "bLeftRotorRPM", "fRightRotorRPM", "fLeftRotorRPM",
        )
    }
}

/** How an element looks with the values of now. Lengths are px of the web page. */
internal class Look(
    val value: DisplayValue?, val textColor: Color, val textSize: Float, val align: String, val valign: String,
    val fill: Color, val borderColor: Color, val image: String?, val imageSize: String,
    /** The picture of an icon, and the color of what has none of its own in it. */
    val icon: String? = null, val iconColor: Color = Color.Unspecified,
    val status: Color = Color.Transparent, val bulb: Color = Color.Transparent,
    /** What lines are drawn in that have to be seen on whatever is behind. */
    val ink: Color,
    /** Turns or blinks in a second. Those of a drone: front left, front right, back left, back right. */
    val speeds: FloatArray = NO_SPEEDS,
    val angle: Float = 0f,
) {
    val text: String get() = value?.full.orEmpty()
    val isMoving: Boolean get() = speeds.any { it != 0f }
}

private val NO_SPEEDS = FloatArray(0)

/** Shapes and buttons draw their background themselves. */
internal val SHAPES = setOf("ellipse", "triangle", "cloud", "parallelogram")

/** What Grafana takes for a shape without a color. */
private val PLAIN = Color(0xFFD9D9D9)

/** The size of text on a web page that doesn't say it. */
private const val TEXT_SIZE = 14f
private const val QUESTION = "public/img/icons/unicons/question-circle.svg"

internal class WireLook(val color: Color, val width: Float, val radius: Float, val direction: Direction)

/** Everything on the canvas with its values. */
internal class Scene(val plan: Plan, val looks: List<Look>, val wires: List<WireLook>, val ground: Color, val image: String?, val imageSize: String, val values: Values) {
    val isMoving: Boolean = looks.any { it.isMoving } || plan.wires.any { it.isMoving }
}

/**
 * [card] is the color behind the canvas, [ink] that of text on it. Colors that can't be read there, because the dashboard was made for a dark page and
 * this is a light one, are moved until they can. On a color the author chose, theirs stay as they are.
 */
internal fun sceneOf(plan: Plan, values: Values, card: Color, ink: Color): Scene {
    val rootImage = values.picture(plan.root.background?.obj("image"))
    val ground = values.color(plan.root.background?.obj("color"), Color.Transparent)
    val behindAll = if (rootImage != null) Color.Unspecified else ground.compositeOver(card)
    val looks = ArrayList<Look>(plan.spots.size)

    /** The color behind something there, or none when it's a picture. */
    fun behind(at: Offset, before: Int): Color {
        // More than that is no drawing made by hand, and would take long.
        if (before < 1500) for (i in before - 1 downTo 0) {
            val spot = plan.spots[i]
            if (looks[i].image == null && looks[i].fill.alpha < 0.5f) continue
            val inside = spot.inside(at)
            if (abs(inside.x) > spot.size.width / 2 || abs(inside.y) > spot.size.height / 2) continue
            return if (looks[i].image != null) Color.Unspecified else looks[i].fill
        }
        return behindAll
    }

    plan.spots.forEachIndexed { i, spot ->
        val node = spot.node
        val config = node.config
        val isShape = node.type in SHAPES
        // A shape whose settings went wrong in an update has its color one level higher.
        val background = node.background?.obj("color") ?: node.background?.takeIf { it.has("fixed") }
        val fill = values.color(background, if (isShape) PLAIN else Color.Transparent)
        val image = values.picture(node.background?.obj("image"))
        val under = behind(spot.center, i)
        val own = if (image != null) Color.Unspecified else if (under == Color.Unspecified) fill.takeIf { it.alpha > 0.5f } ?: Color.Unspecified else fill.compositeOver(under)
        val shownInk = if (own == Color.Unspecified) ink else textOn(own, ink)
        fun onGround(color: Color, name: String?) =
            if (own == Color.Unspecified || own != card && name != "text") color else readable(color, own, shownInk)
        looks += Look(
            value = values.text(config.obj("text")),
            textColor = onGround(values.color(config.obj("color"), shownInk), config.obj("color")?.text("fixed")),
            textSize = config.opt("size").asDouble()?.toFloat()?.coerceIn(1f, 1000f) ?: TEXT_SIZE,
            align = config.text("align") ?: "center", valign = config.text("valign") ?: "middle",
            fill = fill, borderColor = values.color(node.border?.obj("color"), PLAIN), image = image, imageSize = node.background?.text("size") ?: "contain",
            icon = if (node.type == "icon") values.picture(config.obj("path")) ?: QUESTION else null,
            iconColor = if (node.type == "icon") onGround(values.color(config.obj("fill"), PLAIN), config.obj("fill")?.text("fixed")) else Color.Unspecified,
            status = values.color(config.obj("statusColor"), Color.Transparent),
            bulb = values.color(config.obj("bulbColor"), values.named("green") ?: Color.Green),
            ink = shownInk,
            speeds = when (node.type) {
                "server" -> floatArrayOf(values.number(config.obj("blinkRate")).coerceIn(0f, MOST_BLINKS))
                "windTurbine" -> floatArrayOf(turns(values.number(config.obj("rpm"))))
                "droneTop" -> ROTORS.map { turns(values.number(config.obj(it))) }.toFloatArray()
                else -> NO_SPEEDS
            },
            angle = values.number(config.obj("yawAngle") ?: config.obj("rollAngle") ?: config.obj("pitchAngle")),
        )
    }
    val wires = plan.wires.map { wire ->
        val middle = wire.points.let { if (it.size == 2) (it[0] + it[1]) / 2f else it[it.size / 2] }
        val under = behind(middle, looks.size)
        val color = wire.json.opt("color").let { if (it is String) values.named(it) ?: ink else values.color(it as? JSONObject, ink) }
        WireLook(
            if (under == card) readable(color, card, ink) else color, values.scale(wire.json.opt("size"), 2f).coerceIn(0.5f, 100f),
            values.scale(wire.json.opt("radius"), 0f).coerceIn(0f, 1000f), values.direction(wire.json.opt("direction")),
        )
    }
    return Scene(plan, looks, wires, ground, rootImage, plan.root.background?.text("size") ?: "contain", values)
}

private val ROTORS = listOf("fLeftRotorRPM", "fRightRotorRPM", "bLeftRotorRPM", "bRightRotorRPM")

/** Faster blinking isn't seen better, and can hurt. */
private const val MOST_BLINKS = 3f

/** Turns in a second. Faster ones would seem to stand still, or to turn back. */
private fun turns(rpm: Float): Float = (rpm / 60).coerceIn(-2.5f, 2.5f)
