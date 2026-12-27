package io.github.yogevm15.grafana.dashboard

import androidx.compose.ui.graphics.Color
import io.github.yogevm15.grafana.dashboard.field.classicColor
import io.github.yogevm15.grafana.dashboard.field.colorScale
import io.github.yogevm15.grafana.dashboard.field.contrastText
import io.github.yogevm15.grafana.dashboard.field.namedColor
import io.github.yogevm15.grafana.dashboard.field.palette
import io.github.yogevm15.grafana.dashboard.field.scaleColor
import io.github.yogevm15.grafana.dashboard.field.shades
import io.github.yogevm15.grafana.dashboard.field.thresholdColors
import io.github.yogevm15.grafana.dashboard.model.FieldConfig
import io.github.yogevm15.grafana.dashboard.model.parseThresholds
import kotlin.math.abs
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ColorsTest {
    private fun near(expected: Color, actual: Color, steps: Int = 1) = assertTrue(
        "$expected but was $actual",
        listOf(expected.red - actual.red, expected.green - actual.green, expected.blue - actual.blue, expected.alpha - actual.alpha).all { abs(it) <= (steps + 0.1f) / 255 },
    )

    @Test
    fun `reads colors in every way of writing them`() {
        val cases = mapOf(
            "green" to 0xFF73BF69, "semi-dark-red" to 0xFFE02F44, "super-light-yellow" to 0xFFFFF899, "dark-purple" to 0xFF8F3BB8, "text" to 0xFFCCCCDC,
            "#fff" to 0xFFFFFFFF, "#f008" to 0x88FF0000, "#1a2B3c" to 0xFF1A2B3C, "#1a2b3c80" to 0x801A2B3C, "rgb(1, 2, 3)" to 0xFF010203,
            "rgba(255 128 0 / 50%)" to 0x80FF8000, "hsl(120, 100%, 50%)" to 0xFF00FF00, "hsla(-120deg, 100%, 50%, 0.5)" to 0x800000FF, "teal" to 0xFF008080,
            "Green" to 0xFF008000, "rebeccapurple" to 0xFF663399,
        )
        cases.forEach { (name, color) -> near(Color(color), namedColor(name, true)) }
        listOf(null, "", "#", "#12", "#xyzxyz", "nonsense", "rgb(", "rgb()", "rgb(a, b, c)", "var(--x)").forEach { assertEquals("$it", Color.Unspecified, namedColor(it, true)) }
        assertEquals(Color(0xFF56A64B), namedColor("green", false))
        assertEquals(Color(0xFFAD0317), namedColor("dark-red", false))
        assertEquals(0f, namedColor("transparent", true).alpha)
    }

    @Test
    fun `hands out the classic palette`() {
        assertEquals(namedColor("green", true), classicColor(0))
        assertEquals(namedColor("semi-dark-yellow", false), classicColor(1, isDark = false))
        assertEquals(Color(0xFF447EBC), classicColor(18))
        assertEquals(Color(0xFFDEDAF7), classicColor(63))
        assertEquals(classicColor(0), classicColor(64))
        // By name, only what can be seen on the background.
        assertTrue(palette("palette-classic-by-name", true)!!.size < 64)
        assertNull(palette("thresholds", true))
    }

    @Test
    fun `makes shades of a color`() {
        val shades = shades(Color(0xFF3274D9))
        assertEquals(11, shades.size)
        near(Color(0xFF417FE8), shades[1], 2)
        near(Color(0xFF256CD0), shades[2], 14)
        assertTrue(shades[9].red > shades[1].red && shades[10].blue < shades[2].blue)
    }

    @Test
    fun `goes along a continuous scale`() {
        val scale = colorScale("continuous-GrYlRd", true)!!
        assertEquals(3, scale.size)
        near(scale[0], scaleColor(scale, 0.0))
        near(scale[2], scaleColor(scale, 1.0))
        near(scale[2], scaleColor(scale, 7.0))
        near(scale[0], scaleColor(scale, Double.NaN))
        val viridis = colorScale("continuous-viridis", true)!!
        near(Color(0xFF21908C), scaleColor(viridis, 0.5), 3)
        near(Color(0xFF2C738E), scaleColor(viridis, 0.375), 3)
        assertEquals(namedColor("panel-bg", false), colorScale("continuous-blues", false)!![0])
        listOf("RdYlGr", "BlYlRd", "YlRd", "BlPu", "YlBl", "reds", "greens", "purples", "magma", "plasma", "inferno", "cividis").forEach {
            assertTrue(it, colorScale("continuous-$it", true)!!.size > 1)
        }
        listOf("continuous-", "continuous-nonsense", "GrYlRd", "fixed", "").forEach { assertNull(it, colorScale(it, true)) }
        assertEquals(Color.Red, scaleColor(listOf(Color.Red), 0.3))
    }

    @Test
    fun `places thresholds`() {
        fun config(mode: String, min: Double? = null, max: Double? = null) = FieldConfig(
            min = min, max = max,
            thresholds = parseThresholds(JSONObject("""{"mode":"$mode","steps":[{"color":"green","value":null},{"color":"nonsense","value":20},{"color":"red","value":80}]}""")),
        )
        fun places(config: FieldConfig) = thresholdColors(config, true).map { it.first }
        val start = Double.NEGATIVE_INFINITY
        assertEquals(listOf(start, 20.0, 80.0), places(config("absolute", 0.0, 10.0)))
        assertEquals(listOf(start, 20.0, 80.0), places(config("percentage")))
        assertEquals(listOf(start, 12.0, 18.0), places(config("percentage", 10.0, 20.0)))
        assertEquals(listOf(namedColor("green", true), Color(0xFF808080), namedColor("red", true)), thresholdColors(config("absolute"), true).map { it.second })
        assertEquals(emptyList<Any>(), thresholdColors(FieldConfig(), true))
    }

    @Test
    fun `writes on colors in black or white`() {
        assertEquals(Color.White, contrastText(namedColor("dark-red", true)))
        assertEquals(Color.White, contrastText(Color.Black))
        assertTrue(contrastText(namedColor("yellow", true)).red < 0.1f)
        assertTrue(contrastText(namedColor("green", true)).red < 0.1f)
    }
}
