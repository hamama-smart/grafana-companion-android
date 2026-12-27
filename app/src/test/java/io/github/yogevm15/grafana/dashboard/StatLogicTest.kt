package io.github.yogevm15.grafana.dashboard

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.dashboard.panels.stat.bestGrid
import io.github.yogevm15.grafana.dashboard.panels.stat.changeText
import io.github.yogevm15.grafana.dashboard.panels.stat.colorAt
import io.github.yogevm15.grafana.dashboard.panels.stat.countBetween
import io.github.yogevm15.grafana.dashboard.panels.stat.gridShape
import io.github.yogevm15.grafana.dashboard.panels.stat.sparkline
import io.github.yogevm15.grafana.dashboard.panels.stat.thinned
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StatLogicTest {
    private fun times(count: Int, step: Long = 10) = LongArray(count) { it * step }

    @Test fun sparklineReachesBothEdges() {
        val run = sparkline(doubleArrayOf(1.0, 3.0, 2.0), times(3), -1, 21, 100).single()
        assertEquals(listOf(0f, 0.5f, 1f), run.x.toList())
        assertEquals(listOf(0f, 1f, 0.5f), run.y.toList())
    }

    @Test fun sparklineKeepsItsPlaceWhenDataStartsLate() {
        val run = sparkline(doubleArrayOf(1.0, 2.0), longArrayOf(500, 1000), 0, 1000, 100).single()
        assertEquals(listOf(0.5f, 1f), run.x.toList())
    }

    @Test fun sparklineHasGapsWhereValuesAreMissing() {
        val nan = Double.NaN
        assertEquals(2, sparkline(doubleArrayOf(1.0, 2.0, 3.0, 4.0, nan, 1.0, 2.0, 3.0), times(8), 0, 70, 100).size)
        // Every other value missing: queries with different steps, not gaps.
        assertEquals(1, sparkline(doubleArrayOf(1.0, nan, 2.0, nan, 3.0, nan, 4.0), times(7), 0, 60, 100).size)
    }

    @Test fun sparklineNeedsTwoPoints() {
        assertTrue(sparkline(doubleArrayOf(), null, 0, 0, 100).isEmpty())
        assertTrue(sparkline(doubleArrayOf(Double.NaN, 1.0, Double.POSITIVE_INFINITY), null, 0, 0, 100).isEmpty())
        assertTrue(sparkline(doubleArrayOf(1.0, 2.0), longArrayOf(5, 5), 0, 0, 100).isEmpty())
        assertEquals(listOf(0.5f, 0.5f), sparkline(doubleArrayOf(7.0, 7.0), null, 0, 0, 100).single().y.toList())
    }

    @Test fun peaksSurviveThinning() {
        val values = DoubleArray(100_000) { sin(it / 900.0) }.also { it[43_210] = 50.0 }
        val run = sparkline(values, times(values.size), 0, 1_000_000, 150).single()
        assertTrue(run.x.size <= 150)
        assertEquals(1f, run.y.max(), 0f)
        assertEquals(1f, listOf(run).thinned(20).single().y.max(), 0f)
        assertTrue(run.x.toList().zipWithNext().all { (a, b) -> a < b })
    }

    @Test fun numbersCount() {
        assertEquals("15.0", countBetween("10", "20.0", 0.5f))
        assertEquals("20.0", countBetween("10", "20.0", 1f))
        assertEquals("1,500", countBetween("1,000", "2,000", 0.5f))
        assertEquals("-5", countBetween("0", "-10", 0.5f))
        // Nothing to count.
        assertEquals("OK", countBetween("12", "OK", 0.5f))
        assertEquals("12", countBetween("–", "12", 0.5f))
        assertEquals("1:20", countBetween("1:10", "1:20", 0.5f))
        assertEquals("∞", countBetween("4", "∞", 0.5f))
    }

    @Test fun changes() {
        assertEquals("12.3%", changeText(-0.123))
        assertEquals("∞%", changeText(Double.POSITIVE_INFINITY))
        assertNull(changeText(Double.NaN))
    }

    @Test fun colorsAlongAScale() {
        val stops = listOf(0f to Color.Black, 0.5f to Color.Red, 1f to Color.Red)
        assertEquals(Color.Black, stops.colorAt(-1f))
        assertEquals(Color.Red, stops.colorAt(0.7f))
        assertEquals(Color.Red, stops.colorAt(2f))
    }

    @Test fun gridsScrollOnlyWhenTheyMust() {
        assertFalse(gridShape(4, 2, 200.dp, 200.dp, 6.dp, 60.dp).scrolls)
        val many = gridShape(25, 2, 200.dp, 200.dp, 6.dp, 60.dp)
        assertTrue(many.scrolls)
        // Rows get a bit higher, so that half of one shows at the bottom.
        assertTrue(many.height >= 60.dp)
        assertEquals(0.55f, (200.dp - (many.height + 6.dp) * 2) / many.height, 0.01f)
        assertEquals(13, many.rows)
        // Two rows of two rather than three and a hole.
        assertEquals(2, bestGrid(4, 400.dp, 200.dp, 6.dp, 120.dp, { 40.dp }) { 1f }.columns.coerceAtLeast(2))
        assertEquals(1, bestGrid(3, 40.dp, 200.dp, 6.dp, 80.dp, { 40.dp }) { 1f }.columns)
    }
}
