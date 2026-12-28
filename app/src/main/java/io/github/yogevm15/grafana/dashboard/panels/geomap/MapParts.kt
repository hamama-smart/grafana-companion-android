package io.github.yogevm15.grafana.dashboard.panels.geomap

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.FilterCenterFocus
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.dashboard.chart.tabular
import io.github.yogevm15.grafana.dashboard.field.DisplayField
import io.github.yogevm15.grafana.dashboard.field.colorScale
import io.github.yogevm15.grafana.dashboard.field.namedColor
import io.github.yogevm15.grafana.dashboard.field.thresholdColors
import io.github.yogevm15.grafana.dashboard.geo.latOf
import io.github.yogevm15.grafana.dashboard.model.ValueMapping
import io.github.yogevm15.grafana.dashboard.panels.matrix.ColorBar
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/** The buttons that lie on the map. */
@Composable
internal fun MapButtons(hasZoom: Boolean, isMoved: Boolean, onZoom: (Int) -> Unit, onHome: () -> Unit, modifier: Modifier = Modifier) {
    if (!hasZoom && !isMoved) return
    val scheme = MaterialTheme.colorScheme
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        @Composable
        fun Button(icon: ImageVector, label: Int, onClick: () -> Unit) = IconButton(onClick, Modifier.size(40.dp)) { Icon(icon, stringResource(label), Modifier.size(20.dp)) }
        if (hasZoom) Surface(
            shape = MaterialTheme.shapes.large, color = scheme.surfaceContainerHigh.copy(alpha = 0.94f),
            contentColor = scheme.onSurfaceVariant, shadowElevation = 2.dp,
        ) {
            Column {
                Button(Icons.Rounded.Add, R.string.dash_geomap_zoom_in) { onZoom(1) }
                Button(Icons.Rounded.Remove, R.string.dash_geomap_zoom_out) { onZoom(-1) }
            }
        }
        if (isMoved) Surface(
            shape = MaterialTheme.shapes.large, color = scheme.surfaceContainerHigh.copy(alpha = 0.94f), contentColor = scheme.primary,
            shadowElevation = 2.dp,
        ) {
            Button(Icons.Rounded.FilterCenterFocus, R.string.dash_geomap_home, onHome)
        }
    }
}

/** Who made the map. Has to be there at all times, and leads to more about it. */
@Composable
internal fun Credits(credits: List<Credit>, colors: MapColors, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    if (credits.isEmpty()) return
    Box(
        modifier.heightIn(min = 32.dp).widthIn(max = 260.dp).clickable(
            onClickLabel = stringResource(R.string.dash_geomap_credits), onClick = onOpen,
        ),
        contentAlignment = Alignment.BottomEnd,
    ) {
        Text(
            credits.map { it.text }.distinct().joinToString(", "),
            Modifier.background(colors.land.copy(alpha = 0.88f), MaterialTheme.shapes.extraSmall).padding(horizontal = 6.dp, vertical = 2.dp),
            // Always there, so it mustn't take much of the map from those with large text.
            style = MaterialTheme.typography.labelSmall.let { it.copy(
                fontSize = it.fontSize / LocalDensity.current.fontScale.coerceAtLeast(1f) * LocalDensity.current.fontScale.coerceIn(1f, 1.25f),
                textDirection = TextDirection.Ltr,
            ) },
            color = colors.text, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

/** A short text in the middle of the map. */
@Composable
internal fun MapNote(text: String, modifier: Modifier = Modifier) {
    Surface(
        modifier.padding(horizontal = 24.dp), shape = CircleShape, color = MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.9f),
        contentColor = MaterialTheme.colorScheme.inverseOnSurface,
    ) {
        Text(text, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.labelLarge)
    }
}

/** How long a distance is in the middle of the map. */
@Composable
internal fun ScaleBar(camera: Camera, units: String?, colors: MapColors, modifier: Modifier = Modifier) {
    val density = LocalDensity.current
    val isMiles = units == "imperial" || units == "us"
    // Ground gets larger on the map the further it is from the equator.
    val meters = 40_075_017 * cos(latOf(camera.y) * PI / 180) / camera.world * with(density) { 96.dp.toPx() }
    val (unit, name) = when {
        units == "nautical" -> 1852.0 to "NM"
        isMiles && meters < 1609 -> 0.3048 to "ft"
        isMiles -> 1609.344 to "mi"
        meters < 1000 -> 1.0 to "m"
        else -> 1000.0 to "km"
    }
    val most = meters / unit
    if (!(most > 0) || most.isInfinite()) return
    val round = 10.0.pow(floor(log10(most)))
    val shown = round * when { most >= 5 * round -> 5; most >= 2 * round -> 2; else -> 1 }
    val width = with(density) { (shown * unit / meters * 96.dp.toPx()).toFloat().toDp() }
    Text(
        (if (shown >= 1) "%,d".format(shown.toLong()) else shown.toString()) + " " + name,
        modifier.width(width).background(colors.land.copy(alpha = 0.6f)).drawBehind {
            val w = 1.5f.dp.toPx()
            drawLine(colors.text, Offset(0f, size.height), Offset(size.width, size.height), w)
            for (x in listOf(w / 2, size.width - w / 2)) drawLine(colors.text, Offset(x, size.height), Offset(x, size.height - 5.dp.toPx()), w)
        }.padding(start = 6.dp, bottom = 2.dp),
        style = MaterialTheme.typography.labelSmall.tabular.copy(textDirection = TextDirection.Ltr), color = colors.text, maxLines = 1,
        softWrap = false,
    )
}

/** Steps through several things at the same place. */
@Composable
internal fun Stepper(at: Int, count: Int, onStep: (Int) -> Unit) {
    Surface(
        Modifier.padding(top = 4.dp), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHighest,
        shadowElevation = 6.dp,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton({ onStep((at + count - 1) % count) }) { Icon(
                Icons.AutoMirrored.Rounded.KeyboardArrowLeft, stringResource(R.string.dash_geomap_previous),
            ) }
            Text(stringResource(R.string.dash_geomap_position, at + 1, count), style = MaterialTheme.typography.labelLarge.tabular)
            IconButton({ onStep((at + 1) % count) }) { Icon(
                Icons.AutoMirrored.Rounded.KeyboardArrowRight, stringResource(R.string.dash_geomap_next),
            ) }
        }
    }
}

/** What the colors of the layers mean. Nothing when all it could say is that a dot is a dot. */
@Composable
internal fun MapLegend(layers: List<LayerLegend>, isDark: Boolean, maxHeight: Dp, modifier: Modifier = Modifier) {
    val entries = remember(layers, isDark) { layers.mapNotNull { legendOf(it, isDark, isAlone = layers.size == 1) } }
    if (entries.isEmpty()) return
    Column(
        modifier.heightIn(max = maxHeight).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val plain = entries.filter { it.steps.isEmpty() && it.scale.isEmpty() }
        entries.filter { it !in plain }.forEach { entry ->
            if (entries.size > 1) Text(
                entry.name, style = MaterialTheme.typography.labelMedium.copy(textDirection = TextDirection.ContentOrLtr),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (entry.scale.isNotEmpty()) ColorBar(entry.scale, entry.low, entry.high) else Items(entry.steps)
        }
        if (plain.isNotEmpty()) Items(plain.map { LegendStep(it.name, it.color, it.symbol) })
    }
}

@Composable
private fun Items(items: List<LegendStep>) = FlowRow(
    horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
) {
    for (item in items) Row(verticalAlignment = Alignment.CenterVertically) {
        val outline = MaterialTheme.colorScheme.outlineVariant
        Spacer(Modifier.size(12.dp).drawBehind {
            val symbol = item.symbol
            if (symbol is Symbol.Outline || symbol is Symbol.Icon) {
                val path = if (symbol is Symbol.Outline) symbol.path else (symbol as Symbol.Icon).path
                val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    color = item.color.toArgb()
                    if ((symbol as? Symbol.Outline)?.isOpen == true) { style = android.graphics.Paint.Style.STROKE; strokeWidth = 0.3f }
                }
                val canvas = drawContext.canvas.nativeCanvas
                canvas.save()
                canvas.translate(size.width / 2, size.height / 2)
                canvas.scale(size.width / 2, size.width / 2)
                canvas.drawPath(path, paint)
                canvas.restore()
            } else {
                drawCircle(item.color, size.width / 2 - 1.dp.toPx())
                drawCircle(outline, size.width / 2 - 1.dp.toPx(), style = Stroke(1f))
            }
        })
        Text(
            item.text, Modifier.padding(start = 6.dp),
            style = MaterialTheme.typography.labelMedium.tabular.copy(textDirection = TextDirection.ContentOrLtr),
            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

internal class LegendStep(val text: String, val color: Color, val symbol: Symbol? = null)

private class LegendEntry(
    val name: String, val color: Color, val symbol: Symbol?, val steps: List<LegendStep> = emptyList(),
    val scale: List<Color> = emptyList(), val low: String = "", val high: String = "",
)

private val NO_NAME = Regex("Layer \\d+")

private fun legendOf(layer: LayerLegend, isDark: Boolean, isAlone: Boolean): LegendEntry? {
    val field = layer.field
    if (field == null) return if (isAlone || NO_NAME.matches(layer.name)) null else LegendEntry(layer.name, layer.color, layer.symbol)
    val color = field.config.color
    colorScale(color?.mode.orEmpty(), isDark)?.let { scale ->
        return LegendEntry(
            layer.name, layer.color, null, scale = if (color?.reverse == true) scale.asReversed() else scale,
            low = field.display(field.min).full, high = field.display(field.max).full,
        )
    }
    val steps = legendSteps(field, isDark)
    return if (steps.isEmpty()) null else LegendEntry(layer.name, layer.color, null, steps)
}

/** One entry for each mapped color, or for each threshold: "< 10", "10+", "80+". */
internal fun legendSteps(field: DisplayField, isDark: Boolean): List<LegendStep> {
    val mapped = field.config.mappings.flatMap { m ->
        fun step(text: String?, color: String?) = color?.let { c -> LegendStep(text.orEmpty(), namedColor(c, isDark)) }
        when (m) {
            is ValueMapping.Values -> m.results.map { (value, r) -> step(r.text ?: value, r.color) }
            is ValueMapping.Range -> listOf(step(
                m.result.text ?: "${m.from?.let { field.display(it).full } ?: "−∞"} – ${m.to?.let { field.display(it).full } ?: "∞"}",
                m.result.color,
            ))
            is ValueMapping.Regex -> listOf(step(m.result.text ?: m.pattern, m.result.color))
            is ValueMapping.Special -> listOf(step(m.result.text ?: m.match, m.result.color))
        }
    }.filterNotNull().filter { it.color != Color.Unspecified && it.text.isNotEmpty() }
    if (mapped.isNotEmpty()) return mapped.take(MOST_STEPS)
    if ((field.config.color?.mode ?: "thresholds") != "thresholds") return emptyList()
    val steps = thresholdColors(field.config, isDark, field.min, field.max)
    if (steps.size < 2) return emptyList()
    // Without its mappings, for a step isn't a value.
    fun text(v: Double) = field.tick(v)
    return steps.mapIndexed { i, (from, color) -> LegendStep(if (i == 0) "< ${text(steps[1].first)}" else "${text(from)}+", color) }.take(MOST_STEPS)
}

private const val MOST_STEPS = 12
