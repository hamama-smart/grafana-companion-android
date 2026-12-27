package io.github.yogevm15.grafana.dashboard.panels.geomap

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class HeatImageTest {
    /** How hot a single place is in its middle, from 0 to 1. */
    private fun heat(radius: Float, blur: Float, weight: Float = 1f): Float {
        val points = Points(doubleArrayOf(0.5), doubleArrayOf(0.5), intArrayOf(0))
        val layer = HeatLayer("", 1f, points, floatArrayOf(weight), radius, blur, IntArray(256) { it }, null)
        val bitmap = heatImage(layer, 0.5, 0.5, 1000.0, 300.0, 300.0, 0..0, 1f)!!.bitmap
        return (0 until bitmap.width).maxOf { x -> (0 until bitmap.height).maxOf { y -> bitmap.getPixel(x, y) and 255 } } / 255f
    }

    /** Measured on a map in Grafana 13.4. */
    @Test fun `a place is as hot as on the web`() {
        assertEquals(0.24f, heat(5f, 15f), 0.05f)
        assertEquals(0.15f, heat(10f, 40f), 0.03f)
        assertEquals(1f, heat(30f, 10f), 0.02f)
        assertEquals(0.5f, heat(30f, 10f, weight = 0.5f), 0.02f)
    }
}
