package io.github.yogevm15.grafana.dashboard.panels.category

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.IntSize
import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.strings
import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.field.ReducedValue
import io.github.yogevm15.grafana.dashboard.field.ResolvedLink
import io.github.yogevm15.grafana.dashboard.field.classicColor
import io.github.yogevm15.grafana.dashboard.field.formatNumber
import io.github.yogevm15.grafana.dashboard.field.reduceValues
import io.github.yogevm15.grafana.dashboard.model.text
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin
import org.json.JSONObject

internal class PieOptions(o: JSONObject) {
    val isDonut = o.text("pieType") == "donut"
    private val labels = o.arr("displayLabels")?.strings().orEmpty()
    val hasName = "name" in labels
    val hasValue = "value" in labels
    val hasPercent = "percent" in labels
    val hasLabels = hasName || hasValue || hasPercent
    val sort = o.text("sort") ?: "desc"
    val reduceOptions: JSONObject? = o.obj("reduceOptions")
    private val legend = o.obj("legend")
    private val legendValues = legend?.arr("values")?.strings() ?: if (legend == null) listOf("percent") else emptyList()
    val legendHasValue = "value" in legendValues
    val legendHasPercent = "percent" in legendValues
}

internal class Slice(
    /** Its title, and a number when others have the same one. */
    val key: String,
    val title: String,
    val value: Double,
    val text: String,
    val color: Color,
    val unit: String?,
    val decimals: Int?,
    val links: List<ResolvedLink>,
    val isHidden: Boolean,
    val inLegend: Boolean,
    val inTooltip: Boolean,
) {
    /** The part of the circle it takes. A value below zero can't have one. */
    val weight: Double get() = max(0.0, value)
}

internal fun slices(frames: List<DisplayFrame>, options: PieOptions): List<Slice> {
    val seen = HashMap<String, Int>()
    val all = reduceValues(frames, options.reduceOptions).filter { it.value.numeric.isFinite() }.mapIndexed { i, v: ReducedValue ->
        val times = seen.merge(v.title, 1, Int::plus)!!
        Slice(
            if (times == 1) v.title else "${v.title}\u0000$times", v.title, v.value.numeric, v.value.full, v.color.orElse(classicColor(i, v.field.isDark)), v.field.config.unit,
            v.field.config.decimals, v.links, v.field.isHidden("viz"), !v.field.isHidden("legend"), !v.field.isHidden("tooltip"),
        )
    }
    return when (options.sort) {
        "asc" -> all.sortedBy { it.value }
        "desc" -> all.sortedByDescending { it.value }
        else -> all
    }
}

/** All slices together, or null when their units differ. */
internal fun totalText(slices: List<Slice>): String? {
    if (slices.isEmpty() || slices.distinctBy { it.unit }.size > 1) return null
    return formatNumber(slices.sumOf { it.weight }, slices[0].unit, slices.mapNotNull { it.decimals }.maxOrNull()).full
}

/** A share of the whole. Without [decimals], small ones still get one, and nothing that's there reads as 0%. */
internal fun percentText(share: Double, decimals: Int?): String {
    val p = share * 100
    if (decimals != null) return String.format(Locale.US, "%.${decimals.coerceIn(0, 10)}f%%", p)
    return if (p > 0 && p < 0.1) "<0.1%" else if (p < 9.95 && abs(p - Math.rint(p)) >= 0.05) String.format(Locale.US, "%.1f%%", p) else "${Math.rint(p).toInt()}%"
}

/** Start and length of every slice in radians, clockwise from the top. */
internal fun angles(weights: List<Double>): List<Pair<Float, Float>> {
    val total = weights.sum()
    var at = 0.0
    return weights.map { w ->
        val sweep = if (total > 0) w / total * 2 * PI else 0.0
        (at.toFloat() to sweep.toFloat()).also { at += sweep }
    }
}

/** The angle of a point around the center, clockwise from the top, 0 to 2π. */
internal fun angleOf(p: Offset): Float = atan2(p.x, -p.y).let { if (it < 0) it + 2 * PI.toFloat() else it }

internal fun onCircle(angle: Float, radius: Float) = Offset(sin(angle) * radius, -cos(angle) * radius)

private val RADII = listOf(0.66f, 0.62f, 0.7f, 0.58f, 0.74f, 0.54f, 0.5f)
private val TURNS = listOf(0f, 0.06f, -0.06f, 0.12f, -0.12f, 0.18f, -0.18f)

/** A place for a text of [size] on a slice, relative to the center of the pie, or null when it's too big for it. */
internal fun insideSlice(start: Float, sweep: Float, size: IntSize, inner: Float, outer: Float, margin: Float): Offset? {
    val middle = start + sweep / 2
    if (sweep > 6.2f && inner <= 0f) return if (hypot(size.width.toFloat(), size.height.toFloat()) / 2 < outer - margin) Offset.Zero else null
    // First on the line through its middle, from far out, where slices are wide, to the center; then a bit to the side.
    val radii = if (inner > 0) listOf((inner + outer) / 2) else RADII.map { it * outer }
    val places = TURNS.asSequence().flatMap { turn -> radii.asSequence().map { onCircle(middle + turn * sweep, it) } }
    return places.firstOrNull { c ->
        val x = size.width / 2f
        val y = size.height / 2f
        // Its outline, since the round hole can reach between two corners.
        val points = listOf(-1f, 0f, 1f).flatMap { a -> listOf(-1f, 0f, 1f).map { b -> Offset(c.x + a * x, c.y + b * y) } }
        points.all { p ->
            val r = p.getDistance()
            val from = (angleOf(p) - start).mod(2 * PI.toFloat())
            val slack = asin((margin / max(r, margin)).coerceIn(0f, 1f))
            r <= outer - margin && (inner <= 0f || r >= inner + margin) && (sweep > 6.2f || from >= slack && from <= sweep - slack)
        }
    }
}

/** A label beside the pie. [box] and [line] are relative to its center. */
internal class OutsideLabel(val index: Int, val box: Rect, val line: List<Offset>)

/**
 * Puts labels to the left and right of a pie at the height of their slices, moved apart as little as possible where they'd
 * overlap. The smallest slices go without when there's no room for all, or when the line to them would cross the pie.
 */
internal fun outsideLabels(
    slices: List<Pair<Int, Pair<Float, Float>>>, sizes: Map<Int, IntSize>, radius: Float, halfHeight: Float, reach: Float, gap: Float,
): List<OutsideLabel> =
    slices.groupBy { (_, a) -> (a.first + a.second / 2) < PI }.flatMap { (isRight, side) ->
        var kept = side
        while (kept.isNotEmpty()) {
            val sorted = kept.sortedBy { (_, a) -> onCircle(a.first + a.second / 2, radius).y }
            val heights = sorted.map { sizes.getValue(it.first).height + gap }
            if (heights.sum() <= halfHeight * 2 + gap) {
                val wanted = sorted.mapIndexed { i, (_, a) -> onCircle(a.first + a.second / 2, radius + reach / 2).y - (heights[i] - gap) / 2 }
                val tops = settle(wanted, heights, -halfHeight, halfHeight + gap)
                val labels = sorted.mapIndexed { i, (index, a) -> outside(index, a.first + a.second / 2, isRight, tops[i], sizes.getValue(index), radius, reach, gap) }
                if (labels.none { crosses(it.line, radius) }) return@flatMap labels
            }
            kept = kept - kept.minBy { it.second.second }
        }
        emptyList()
    }

private fun outside(index: Int, angle: Float, isRight: Boolean, top: Float, size: IntSize, radius: Float, reach: Float, gap: Float): OutsideLabel {
    val near = radius + reach
    val y = top + size.height / 2f
    val box = if (isRight) Rect(near, top, near + size.width, top + size.height) else Rect(-near - size.width, top, -near, top + size.height)
    val end = Offset(if (isRight) near - gap * 1.5f else gap * 1.5f - near, y)
    // Out along the slice, then to the text.
    return OutsideLabel(index, box, listOf(onCircle(angle, radius + gap * 0.7f), onCircle(angle, radius + reach * 0.4f), end))
}

private fun crosses(line: List<Offset>, radius: Float): Boolean = (1..9).any { i -> (line[1] + (line[2] - line[1]) * (i / 10f)).getDistance() < radius }

/** Moves things of the given [sizes] from where they'd like to start, in order, until none overlaps, all between [low] and [high]. */
internal fun settle(wanted: List<Float>, sizes: List<Float>, low: Float, high: Float): FloatArray {
    // Those that touch move together, to where all of them are off by the least.
    class Group(val from: Int, var sum: Float, var count: Int, var size: Float) {
        val at: Float get() = (sum / count).coerceIn(low, max(low, high - size))
    }
    val groups = ArrayList<Group>()
    wanted.forEachIndexed { i, w ->
        var last = Group(i, w, 1, sizes[i])
        while (groups.isNotEmpty() && groups.last().let { it.at + it.size > last.at }) {
            val before = groups.removeAt(groups.lastIndex)
            last = Group(before.from, before.sum + last.sum - last.count * before.size, before.count + last.count, before.size + last.size)
        }
        groups += last
    }
    val out = FloatArray(wanted.size)
    for (g in groups) {
        var at = g.at
        for (i in g.from until g.from + g.count) { out[i] = at; at += sizes[i] }
    }
    return out
}
