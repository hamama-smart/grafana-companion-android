package io.github.yogevm15.grafana.dashboard

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import androidx.test.core.app.ApplicationProvider
import io.github.yogevm15.grafana.dashboard.field.FieldEnv
import io.github.yogevm15.grafana.dashboard.field.processFields
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.model.parseFieldConfigSource
import io.github.yogevm15.grafana.dashboard.panels.category.BarOptions
import io.github.yogevm15.grafana.dashboard.panels.category.LabelStyles
import io.github.yogevm15.grafana.dashboard.panels.category.barData
import io.github.yogevm15.grafana.dashboard.panels.category.categoryNames
import io.github.yogevm15.grafana.dashboard.panels.category.planBars
import io.github.yogevm15.grafana.dashboard.panels.timeseries.ChartLayout
import io.github.yogevm15.grafana.dashboard.panels.timeseries.ChartText
import io.github.yogevm15.grafana.dashboard.panels.timeseries.Horizontal
import io.github.yogevm15.grafana.dashboard.panels.timeseries.layOut
import io.github.yogevm15.grafana.dashboard.panels.timeseries.place
import io.github.yogevm15.grafana.dashboard.panels.timeseries.shapesOf
import io.github.yogevm15.grafana.dashboard.panels.timeseries.timeLabels
import io.github.yogevm15.grafana.dashboard.panels.timeseries.timeSource
import java.util.Locale
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Where things go in charts of odd sizes, with texts as wide as they really are. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ChartLayoutTest {
    private val density = Density(2f)
    private val style = TextStyle(fontSize = 11.sp, lineHeight = 16.sp)

    private fun measurer(density: Density) = TextMeasurer(createFontFamilyResolver(ApplicationProvider.getApplicationContext<android.content.Context>()), density, LayoutDirection.Ltr)
    private fun show(frames: List<Frame>, config: String, type: String) =
        processFields(frames, parseFieldConfigSource(JSONObject(config)), FieldEnv(false, UTC, panelType = type))

    private fun layout(frames: List<Frame>, width: Int, height: Int = 160, config: String = "{}", from: Long = NOW - 6 * HOUR, to: Long = NOW, density: Density = this.density): ChartLayout {
        val chart = place(timeSource(show(frames, config, "timeseries")), emptySet())
        val size = Size(width * density.density, height * density.density)
        return layOut(chart, null, Horizontal(from.toDouble(), to.toDouble(), UTC), from.toDouble(), to.toDouble(), size, ChartText(measurer(density), style, Color.Black, Color.Black), density)
    }

    private fun ChartLayout.values() = axes.single().labels.map { it.layoutInput.text.text }.filter { it.isNotEmpty() }

    @Test fun `half of a number is never on an axis`() {
        val counter = series("requests" to List(30) { it * 1_000_000.0 })
        assertEquals("30000000", layout(counter, 400).values().last())
        assertEquals("30 Mil", layout(counter, 150).values().last())
        for (width in 60..400 step 20) for (unit in listOf("none", "bytes", "reqps", "s")) {
            val layout = layout(counter, width, config = """{"defaults":{"unit":"$unit"}}""")
            assertTrue("$width $unit ${layout.values()}", layout.axes.single().labels.none { it.hasVisualOverflow })
        }
    }

    @Test fun `large text leaves an axis more than its zero`() {
        val layout = layout(series("a" to List(30) { it.toDouble() }), 366, 80, density = Density(2f, 2f))
        assertTrue("${layout.values()}", layout.values().size > 1)
    }

    @Test fun `times are evenly spaced`() {
        for (hours in listOf(1, 3, 5, 6, 12, 24, 50, 96, 200)) for (width in 120..400 step 20) for (scale in listOf(1f, 1.5f, 2f)) {
            val from = NOW - hours * HOUR
            val layout = layout(listOf(Frame(fields = listOf(times(30, from), Field("a", FieldType.NUMBER, List(30) { it.toDouble() })))), width, from = from, density = Density(2f, scale))
            val shown = layout.timeLabels(0, 24f).map { it.first }
            val at = layout.rows[0].ticks.filter { (_, text) -> shown.any { it === text } }.map { it.first }
            val gaps = at.zipWithNext { a, b -> b - a }.distinct()
            assertTrue("$hours h, $width dp, $scale: ${shown.map { it.layoutInput.text }}", gaps.size <= 1)
        }
    }

    @Test fun `times stay while the chart slides`() {
        val from = NOW - 48 * HOUR
        for (width in 220..400 step 15) for (minutes in 0..42 step 7) {
            val start = from + minutes * 60_000L
            val layout = layout(listOf(Frame(fields = listOf(times(30, start), Field("a", FieldType.NUMBER, List(30) { it.toDouble() })))), width, from = start, to = NOW + minutes * 60_000L)
            val still = layout.timeLabels(0, 24f)
            // Only at the edges one may come or go.
            for (shift in 0..100 step 5) {
                val inside = still.count { (text, at) -> at.x + shift + text.size.width <= layout.size.width }
                val shown = layout.timeLabels(0, 24f) { layout.x(it) + shift }.size
                assertTrue("$width dp, $minutes min, $shift px: $shown of $inside", shown >= inside)
            }
        }
    }

    @Test fun `bars far apart can be seen`() {
        val events = listOf(Frame(fields = listOf(Field("Time", FieldType.TIME, listOf(NOW - 5 * HOUR, NOW - 5 * HOUR + 1000, NOW - HOUR)), numbers("a", 1, 3, 4))))
        val config = """{"defaults":{"custom":{"drawStyle":"bars"}}}"""
        val chart = place(timeSource(show(events, config, "timeseries")), emptySet())
        val layout = layout(events, 400, config = config)
        val bars = shapesOf(chart, layout, density, false).single().area!!.getBounds()
        assertTrue("$bars", bars.right - layout.x((NOW - HOUR).toDouble()) >= 0.99f)
    }

    @Test fun `bars after the end don't peek in`() {
        val hourly = listOf(Frame(fields = listOf(Field("Time", FieldType.TIME, List(8) { NOW + (it - 6) * HOUR }), numbers("a", 1, 1, 1, 1, 1, 1, 1, 9))))
        val config = """{"defaults":{"custom":{"drawStyle":"bars","fillOpacity":50}}}"""
        val chart = place(timeSource(show(hourly, config, "timeseries")), emptySet())
        val layout = layout(hourly, 400, config = config)
        // Half a bar more than the time range, as the charts have it.
        val shown = ChartLayout(layout.size, layout.plot, layout.from - 0.3 * HOUR, layout.to + 0.3 * HOUR, layout.scales, layout.axes, layout.rows, 0f)
        assertEquals(layout.plot.right, shapesOf(chart, shown, density, false).single().area!!.getBounds().right, 1f)
    }

    @Test fun `values above bars aren't cut off`() {
        val styles = LabelStyles(style, style.copy(fontSize = 12.sp))
        val options = BarOptions(JSONObject("""{"showValue":"always"}"""))
        for (width in 100..400 step 20) for (height in listOf(36, 80, 200)) for (count in 1..5) {
            val table = Frame(fields = listOf(Field("name", FieldType.STRING, List(count) { "n$it" }), Field("v", FieldType.NUMBER, List(count) { 1e13 / (it + 1) })))
            val data = barData(show(listOf(table), "{}", "barchart"), options)
            val plan = density.planBars(
                data, listOf(0), options, categoryNames(data.category!!, UTC, Locale.US), width * 2f, height * 2f, false, measurer(density), styles, Color.Red,
            ) ?: continue
            val what = "$count bars, $width x $height"
            assertTrue(what, plan.plot.height > 0)
            for (bar in plan.bars) if (plan.isVertical) bar.label?.let { assertTrue(what, it.size.width <= plan.plot.width + 6) }
        }
    }
}
