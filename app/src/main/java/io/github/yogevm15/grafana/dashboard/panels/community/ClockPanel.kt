package io.github.yogevm15.grafana.dashboard.panels.community

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.dashboard.field.namedColor
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import io.github.yogevm15.grafana.dashboard.panels.content.cssLength
import io.github.yogevm15.grafana.dashboard.panels.matrix.readable
import kotlin.math.ceil
import kotlin.math.min
import org.json.JSONObject

/** The time somewhere, or the time until or since something. Only the drawing goes on every second. */
@Composable
fun ClockPanel(props: PanelProps, modifier: Modifier = Modifier) {
    val options = props.panel.options
    val clock = remember(props.frames, options, props.zone, props.interpolator) { Clock(options, props.frames, props.interpolator, props.zone) }
    val isStill = options.text("refresh") == "dashboard"
    var now by remember(if (isStill) props.window else null) { mutableLongStateOf(System.currentTimeMillis()) }
    if (!isStill) WhileSeen({ 1000 - System.currentTimeMillis() % 1000 }) { now = System.currentTimeMillis() }
    val resources = LocalResources.current
    val measurer = rememberTextMeasurer(32)
    val scheme = MaterialTheme.colorScheme
    val ground = namedColor(options.text("bgColor"), props.isDark).takeIf { options.text("bgColor") != null && it.alpha > 0f && it != Color.Unspecified }
    val digital = options.obj("digitalSettings").takeIf { options.text("style") == "digital" }
    val ink = digital?.text("fillColor")?.let { namedColor(it, props.isDark) }?.takeIf { it != Color.Unspecified }
        ?: ground?.readable(scheme.surfaceContainerLow) ?: scheme.onSurface
    val quiet = if (ground == null && digital == null) scheme.onSurfaceVariant else ink.copy(alpha = 0.85f)
    val hasFixedWidth = options.optBoolean("fontMono") || options.text("style") == "digital"
    val style = LocalTextStyle.current.copy(
        fontFamily = if (hasFixedWidth) FontFamily.Monospace else MaterialTheme.typography.displaySmall.fontFamily, fontFeatureSettings = "tnum",
        textAlign = TextAlign.Center, textDirection = TextDirection.ContentOrLtr, lineHeight = TextUnit.Unspecified,
    )
    fun unitName(unit: TimeUnit, count: Long) = resources.getQuantityString(unit.label, count.coerceAtMost(1000).toInt())
    fun missing(face: Clock.Face) = face.missingText ?: resources.getString(R.string.dash_community_clock_missing)
    val writer = remember(options, style, measurer) { ClockWriter(options, style, measurer) }
    Canvas(
        modifier.fillMaxSize().then(if (ground == null) Modifier else Modifier.background(ground, RoundedCornerShape(12.dp))).padding(horizontal = 12.dp, vertical = 8.dp).semantics {
            val face = clock.at(now)
            val time = face.time ?: face.parts?.shown?.joinToString { (unit, n) -> "$n ${unitName(unit, n)}" } ?: missing(face)
            contentDescription = listOfNotNull(face.date, time, face.zone, face.description).joinToString()
        },
    ) {
        val face = clock.at(now)
        with(writer) { draw(face, if (face.isMissing) missing(face) else null, ::unitName, ink, quiet) }
    }
}

private val TimeUnit.label: Int
    get() = when (this) {
        TimeUnit.YEARS -> R.plurals.dash_community_years
        TimeUnit.MONTHS -> R.plurals.dash_community_months
        TimeUnit.DAYS -> R.plurals.dash_community_days
        TimeUnit.HOURS -> R.plurals.dash_community_hours
        TimeUnit.MINUTES -> R.plurals.dash_community_minutes
        TimeUnit.SECONDS -> R.plurals.dash_community_seconds
    }

/** Writes the lines of a clock as large as they fit, in the proportions the dashboard gives them. */
private class ClockWriter(options: JSONObject, private val style: TextStyle, private val measurer: TextMeasurer) {
    private class Look(val size: Float, val weight: FontWeight)

    private fun look(settings: JSONObject?, otherwise: Float) =
        Look(cssLength(settings?.text("fontSize"), whole = otherwise)?.coerceIn(6f, 400f) ?: otherwise, if (settings?.text("fontWeight") == "bold") FontWeight.Bold else FontWeight.Medium)

    private val time = look(options.obj("timeSettings"), 40f)
    private val date = look(options.obj("dateSettings"), 20f)
    private val zone = look(options.obj("timezoneSettings"), 14f)
    private val description = look(options.obj("descriptionSettings"), 14f)

    private class Line(val text: String, val look: Look, val isQuiet: Boolean, /** A number with its unit below it. */ val columns: List<Pair<String, String>>? = null)

    private fun lines(face: Clock.Face, missing: String?, unitName: (TimeUnit, Long) -> String, perRow: Int): List<Line> = buildList {
        face.date?.let { add(Line(it, date, true)) }
        when {
            missing != null -> add(Line(missing, zone, true))
            face.time != null -> add(Line(face.time, time, false))
            else -> face.parts!!.shown.map { (unit, n) -> (if (unit >= TimeUnit.HOURS) n.toString().padStart(2, '0') else "$n") to unitName(unit, n) }.chunked(perRow)
                .forEach { add(Line("", time, false, it)) }
        }
        face.zone?.let { add(Line(it, zone, true)) }
        face.description?.let { add(Line(it, description, true)) }
    }

    private fun DrawScope.measure(text: String, size: Float, weight: FontWeight, room: Int): TextLayoutResult =
        measurer.measure(text, style.copy(fontSize = size.toSp(), fontWeight = weight), constraints = Constraints(maxWidth = room.coerceAtLeast(1)))

    /** How much larger than asked for everything can be. Digits count as zeros, so nothing moves while the time goes on. */
    private fun DrawScope.factor(lines: List<Line>): Float {
        fun steady(text: String) = text.map { if (it.isDigit()) '0' else it }.joinToString("")
        var width = 1f
        var height = 1f
        for (line in lines) {
            val size = line.look.size.dp.toPx()
            if (line.columns != null) {
                val columns = line.columns.map { (n, unit) -> measure(steady(n), size, line.look.weight, WIDE) to measure(unit, size * UNIT, FontWeight.Medium, WIDE) }
                width = maxOf(width, columns.sumOf { maxOf(it.first.size.width, it.second.size.width) } + size * GAP * (columns.size - 1))
                height += columns.maxOf { it.first.size.height * TIGHT + it.second.size.height } + size * 0.15f
            } else measure(steady(line.text), size, line.look.weight, WIDE).let {
                width = maxOf(width, it.size.width.toFloat())
                height += it.size.height
            }
        }
        val largest = MOST.dp.toPx() * (if (size.height > 480.dp.toPx()) 2 else 1) / lines.maxOf { it.look.size.dp.toPx() }
        return min(min(size.width * 0.97f / width, size.height / height), largest)
    }

    fun DrawScope.draw(face: Clock.Face, missing: String?, unitName: (TimeUnit, Long) -> String, ink: Color, quiet: Color) {
        if (size.minDimension < 1) return
        val count = face.parts?.shown?.size ?: 1
        val (factor, lines) = (1..min(count, 3)).map { rows -> lines(face, missing, unitName, ceil(count / rows.toFloat()).toInt()).let { factor(it) to it } }.maxBy { it.first }
        // Small print stays readable next to a very large time.
        val least = 11.dp.toPx()
        class Drawn(val height: Float, val draw: (Float) -> Unit)
        val drawn = lines.map { line ->
            val px = line.look.size.dp.toPx() * factor
            val quietPx = px.coerceIn(least, 24.dp.toPx())
            if (line.columns == null) {
                val text = measure(line.text, if (line.isQuiet) quietPx else px, line.look.weight, size.width.toInt())
                Drawn(text.size.height.toFloat()) { y -> drawText(text, if (line.isQuiet) quiet else ink, Offset((size.width - text.size.width) / 2, y)) }
            } else {
                val columns = (if (layoutDirection == LayoutDirection.Rtl) line.columns.reversed() else line.columns).map { (n, unit) -> measure(n, px, line.look.weight, WIDE) to measure(unit, px * UNIT, FontWeight.Medium, WIDE) }
                val gap = px * GAP
                val numbers = columns.maxOf { it.first.size.height * TIGHT }
                Drawn(numbers + columns.maxOf { it.second.size.height } + px * 0.15f) { y ->
                    var x = (size.width - columns.sumOf { maxOf(it.first.size.width, it.second.size.width) } - gap * (columns.size - 1)) / 2
                    for ((number, unit) in columns) {
                        val width = maxOf(number.size.width, unit.size.width)
                        drawText(number, ink, Offset(x + (width - number.size.width) / 2, y - number.size.height * (1 - TIGHT) / 2))
                        drawText(unit, quiet, Offset(x + (width - unit.size.width) / 2, y + numbers))
                        x += width + gap
                    }
                }
            }
        }
        var y = (size.height - drawn.sumOf { it.height.toDouble() }.toFloat()) / 2
        for (line in drawn) {
            line.draw(y)
            y += line.height
        }
    }

    private companion object {
        const val WIDE = 20_000
        const val UNIT = 0.34f
        const val GAP = 0.35f
        /** Numbers come with room for letters that hang below the line, which they don't have. */
        const val TIGHT = 0.86f
        const val MOST = 72f
    }
}
