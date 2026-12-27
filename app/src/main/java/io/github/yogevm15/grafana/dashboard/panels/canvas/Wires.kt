package io.github.yogevm15.grafana.dashboard.panels.canvas

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.tan
import org.json.JSONObject

/** A line between two elements, through all of its [points]. */
internal class Wire(val json: JSONObject, val points: List<Offset>) {
    val bounds: Rect = Rect(points.minOf { it.x }, points.minOf { it.y }, points.maxOf { it.x }, points.maxOf { it.y })

    private val style = json.opt("lineStyle")
    /** solid, dashed or dotted */
    val dash: String = (style as? JSONObject)?.text("style") ?: style as? String ?: "solid"
    val isMoving: Boolean = (style as? JSONObject)?.optBoolean("animate") == true && dash != "solid"
}

private fun JSONObject.point(key: String): Offset? = obj(key)?.point()
private fun JSONObject.point(): Offset? {
    val x = opt("x").asDouble()?.toFloat()?.takeIf { it.isFinite() } ?: return null
    return Offset(x, opt("y").asDouble()?.toFloat()?.takeIf { it.isFinite() } ?: return null)
}

/**
 * Ends are given as shares of an element: 0 is its middle, 1 its right or upper edge, -1 the left or lower one. For one that is turned, they're
 * shares of the upright box around it, as on the web.
 */
private fun Spot.anchor(at: Offset) = Offset(center.x + at.x * bounds.width / 2, center.y - at.y * bounds.height / 2)

internal fun wiresOf(spots: List<Spot>, whole: Size): List<Wire> {
    val byName = HashMap<String, Spot>()
    spots.forEach { byName[it.node.name] = it }
    return spots.flatMap { spot ->
        spot.node.wires.mapNotNull { json ->
            val from = spot.anchor(json.point("source") ?: Offset.Zero)
            val end = json.point("target") ?: Offset.Zero
            val name = json.text("targetName")
            val to = when {
                name != null -> (byName[name] ?: return@mapNotNull null).anchor(end)
                // A free end is a share of the whole canvas, or in newer dashboards simply its place.
                abs(end.x) > 2 || abs(end.y) > 2 -> end
                else -> Offset(whole.width / 2 * (1 + end.x), whole.height / 2 * (1 - end.y))
            }
            // The corners between are shares of the way there was when they were made, so they stay when an element moves.
            val fromThen = json.point("sourceOriginal")
            val toThen = json.point("targetOriginal")
            val (a, b) = if (fromThen != null && toThen != null) fromThen to toThen else from to to
            val corners = json.arr("vertices")?.objects().orEmpty().take(200).mapNotNull { it.point() }
                .map { Offset(a.x + it.x * (b.x - a.x), a.y + it.y * (b.y - a.y)) }
            Wire(json, listOf(from) + corners + to)
        }
    }
}

/** Which ends have an arrow. */
internal enum class Direction(val atStart: Boolean, val atEnd: Boolean) {
    FORWARD(false, true), REVERSE(true, false), BOTH(true, true), NONE(false, false);

    companion object {
        fun of(name: String?): Direction = entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: FORWARD
    }
}

/** The line itself, with its corners rounded by [radius]. It ends [cutStart] and [cutEnd] early, where an arrow goes on. */
internal fun linePath(points: List<Offset>, radius: Float, cutStart: Float, cutEnd: Float): Path {
    val all = points.toMutableList()
    fun shorten(end: Int, next: Int, by: Float) {
        val d = all[next] - all[end]
        val length = d.getDistance()
        if (length > 0.01f) all[end] += d * (by / length).coerceAtMost(0.9f)
    }
    if (cutStart > 0) shorten(0, 1, cutStart)
    if (cutEnd > 0) shorten(all.lastIndex, all.lastIndex - 1, cutEnd)
    return Path().apply {
        moveTo(all[0].x, all[0].y)
        for (i in 1 until all.lastIndex) {
            val corner = all[i]
            val back = all[i - 1] - corner
            val on = all[i + 1] - corner
            val before = back.getDistance()
            val after = on.getDistance()
            if (radius <= 0 || before < 0.1f || after < 0.1f) { lineTo(corner.x, corner.y); continue }
            // The sharper the turn, the earlier an arc of this radius has to start.
            val turn = Math.PI - acos(((back.x * on.x + back.y * on.y) / (before * after)).toDouble().coerceIn(-1.0, 1.0))
            val early = (radius * tan(turn / 2)).toFloat().coerceIn(0f, minOf(before, after) / 2)
            val start = corner + back * (early / before)
            val end = corner + on * (early / after)
            lineTo(start.x, start.y)
            quadraticTo(corner.x, corner.y, end.x, end.y)
        }
        lineTo(all.last().x, all.last().y)
    }
}

/** An arrow of this [length] whose tip is at [tip], coming from [from]. */
internal fun arrowPath(tip: Offset, from: Offset, length: Float): Path? {
    val d = tip - from
    val distance = d.getDistance()
    if (distance < 0.01f) return null
    val along = d * (length / distance)
    val side = Offset(-along.y, along.x) * 0.38f
    val base = tip - along
    return Path().apply {
        moveTo(tip.x, tip.y)
        (base + side).let { lineTo(it.x, it.y) }
        (tip - along * 0.82f).let { lineTo(it.x, it.y) }
        (base - side).let { lineTo(it.x, it.y) }
        close()
    }
}
