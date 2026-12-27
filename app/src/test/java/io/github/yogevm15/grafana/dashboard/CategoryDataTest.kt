package io.github.yogevm15.grafana.dashboard

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import io.github.yogevm15.grafana.dashboard.chart.ScaleKind
import io.github.yogevm15.grafana.dashboard.chart.ScaleOptions
import io.github.yogevm15.grafana.dashboard.field.FieldEnv
import io.github.yogevm15.grafana.dashboard.field.classicColor
import io.github.yogevm15.grafana.dashboard.field.processFields
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.frame.FrameMeta
import io.github.yogevm15.grafana.dashboard.model.FieldConfigSource
import io.github.yogevm15.grafana.dashboard.model.parseFieldConfigSource
import io.github.yogevm15.grafana.dashboard.panels.category.BarOptions
import io.github.yogevm15.grafana.dashboard.panels.category.BucketScale
import io.github.yogevm15.grafana.dashboard.panels.category.HistogramOptions
import io.github.yogevm15.grafana.dashboard.panels.category.PieOptions
import io.github.yogevm15.grafana.dashboard.panels.category.Stacking
import io.github.yogevm15.grafana.dashboard.panels.category.angleOf
import io.github.yogevm15.grafana.dashboard.panels.category.angles
import io.github.yogevm15.grafana.dashboard.panels.category.barData
import io.github.yogevm15.grafana.dashboard.panels.category.at
import io.github.yogevm15.grafana.dashboard.panels.category.barScale
import io.github.yogevm15.grafana.dashboard.panels.category.bucketSize
import io.github.yogevm15.grafana.dashboard.panels.category.labels
import io.github.yogevm15.grafana.dashboard.panels.category.scaleOptions
import io.github.yogevm15.grafana.dashboard.panels.category.tickText
import io.github.yogevm15.grafana.dashboard.panels.category.wholeTicks
import io.github.yogevm15.grafana.dashboard.panels.category.zero
import io.github.yogevm15.grafana.dashboard.panels.category.clearOf
import io.github.yogevm15.grafana.dashboard.panels.category.edgeStep
import io.github.yogevm15.grafana.dashboard.panels.category.histogram
import io.github.yogevm15.grafana.dashboard.panels.category.insideSlice
import io.github.yogevm15.grafana.dashboard.panels.category.percentText
import io.github.yogevm15.grafana.dashboard.panels.category.settle
import io.github.yogevm15.grafana.dashboard.panels.category.sharedStart
import io.github.yogevm15.grafana.dashboard.panels.category.slices
import io.github.yogevm15.grafana.dashboard.panels.category.stack
import io.github.yogevm15.grafana.dashboard.panels.category.thinned
import io.github.yogevm15.grafana.dashboard.panels.category.timeName
import io.github.yogevm15.grafana.dashboard.panels.category.totalText
import java.util.Locale
import kotlin.math.PI
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What bar charts, pies and histograms make of data. */
class CategoryDataTest {
    private fun shown(vararg frames: Frame, config: FieldConfigSource = FieldConfigSource()) = processFields(frames.toList(), config, FieldEnv(false, UTC))
    private fun frame(vararg fields: Field, type: String? = null) = Frame("f", "A", fields.toList(), FrameMeta(type = type))
    private fun options(json: String = "{}") = BarOptions(JSONObject(json))

    @Test fun barsTakeTheirNamesFromTheRightField() {
        val table = shown(frame(times(2), texts("host", "a", "b"), texts("zone", "x", "y"), numbers("cpu", 1, 2), numbers("mem", 3, 4)))
        barData(table, options()).let { data ->
            assertEquals("host", data.category!!.name)
            assertEquals(listOf("cpu", "mem"), data.series.map { it.name })
            assertEquals(listOf("Time", "zone"), data.rest.map { it.field.name })
        }
        assertEquals("zone", barData(table, options("""{"xField":"zone"}""")).category!!.name)
        assertEquals("host", barData(table, options("""{"xField":"gone"}""")).category!!.name)
        barData(table, options("""{"xField":"cpu","colorByField":"mem"}""")).let { data ->
            assertEquals(listOf("mem"), data.series.map { it.name })
            assertEquals("mem", data.colors!!.name)
        }
        assertNull(barData(shown(frame(numbers("only", 1))), options()).category)
        assertNull(barData(emptyList(), options()).category)
    }

    @Test fun seriesAreJoinedByTime() {
        val a = frame(Field("Time", FieldType.TIME, listOf(1000L, 3000L)), numbers("a", 1, 3))
        val b = frame(Field("Time", FieldType.TIME, listOf(2000L, null, 3000L)), numbers("b", 20, 0, 30))
        val data = barData(shown(a, b), options())
        assertEquals(listOf(1000L, 2000L, 3000L), data.category!!.field.values)
        assertEquals(listOf(listOf(1.0, null, 3.0), listOf(null, 20.0, 30.0)), data.series.map { it.field.values })
        assertEquals("30", data.series[1].at(2).full)
        assertTrue(data.series[1].links(0).isEmpty())
    }

    @Test fun stacksGoUpAndDown() {
        assertArrayEquals(doubleArrayOf(0.0, 2.0, 0.0, -3.0, Double.NaN, Double.NaN, 2.0, 6.0), stack(doubleArrayOf(2.0, -3.0, Double.NaN, 4.0), Stacking.NORMAL), 0.0)
        assertArrayEquals(doubleArrayOf(0.0, 0.25, 0.25, 1.0), stack(doubleArrayOf(1.0, 3.0), Stacking.PERCENT), 0.0)
        assertArrayEquals(doubleArrayOf(0.0, 0.0, 0.0, 0.0), stack(doubleArrayOf(0.0, 0.0), Stacking.PERCENT), 0.0)
        assertArrayEquals(doubleArrayOf(0.0, 1.0, 0.0, 3.0), stack(doubleArrayOf(1.0, 3.0), Stacking.NONE), 0.0)
    }

    @Test fun tooManyRowsKeepTheHighest() {
        val heights = DoubleArray(1000) { if (it == 777) 9.0 else 1.0 }
        val rows = thinned(1000, 10) { heights[it] }
        assertEquals(10, rows.size)
        assertTrue(777 in rows)
        assertEquals(listOf(0, 1, 2), thinned(3, 10) { 0.0 }.toList())
    }

    @Test fun axesOfBars() {
        val json = """{"defaults":{"min":4,"custom":{"axisSoftMax":50,"axisCenteredZero":true,"scaleDistribution":{"type":"log","log":2}}}}"""
        val options = scaleOptions(listOf(parseFieldConfigSource(JSONObject(json)).defaults))
        assertEquals(listOf(4.0, 50.0, 2.0), listOf(options.min, options.softMax, options.base))
        assertTrue(options.isCentered && options.kind == ScaleKind.LOG)

        val plain = ScaleOptions(hasZero = true)
        barScale(5.0, 19.0, 5.0, plain, 4).let {
            assertEquals(0.0, it.min, 0.0)
            assertEquals(listOf("0", "5", "10", "15", "20"), it.labels(null) { v, d -> tickText(v, null, d) })
        }
        barScale(-5.0, -1.0, Double.POSITIVE_INFINITY, plain, 4).let { assertEquals(1f, it.at(it.zero), 0f) }
        assertEquals(listOf(0.0, 1.0, 2.0), barScale(0.0, 2.0, 1.0, plain, 8).wholeTicks().ticks)
        assertEquals(listOf("0%", "50%", "100%"), barScale(0.0, 1.0, 1.0, plain.copy(max = 1.0), 2).labels(null) { v, d -> tickText(v, "percentunit", d) })
        assertTrue(barScale(Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY, plain, 4).let { it.max > it.min })
        // The smallest bar can still be seen.
        barScale(10.0, 5000.0, 10.0, ScaleOptions(ScaleKind.LOG), 6).let { assertTrue(it.at(10.0) > 0f); assertEquals(0f, it.at(-3.0), 0f) }
        assertTrue(barScale(-5.0, 0.0, Double.POSITIVE_INFINITY, ScaleOptions(ScaleKind.LOG, hasZero = true), 4).kind == ScaleKind.LINEAR)
    }

    @Test fun namesLoseWhatTheyShare() {
        assertEquals(11, sharedStart(listOf("production/checkout", "production/catalog")))
        assertEquals(0, sharedStart(listOf("abcdef", "abcdeg")))
        assertEquals(0, sharedStart(listOf("one/two")))
        assertEquals(0, sharedStart(listOf("prod/", "prod/x")))
    }

    @Test fun timesShowWhatDiffers() {
        val day = 24 * HOUR
        assertEquals("12:00", timeName(NOW, HOUR, 6 * HOUR, UTC, Locale.ENGLISH))
        assertEquals("Sun 27", timeName(NOW, day, 6 * day, UTC, Locale.ENGLISH))
        assertEquals("27 Dec", timeName(NOW, day, 30 * day, UTC, Locale.ENGLISH))
        assertEquals("Dec", timeName(NOW, 28 * day, 300 * day, UTC, Locale.ENGLISH))
        assertEquals("2026", timeName(NOW, 365 * day, 3000 * day, UTC, Locale.ENGLISH))
    }

    private fun hist(json: String, vararg frames: Frame) = histogram(shown(*frames), HistogramOptions(JSONObject(json)), "Count")

    @Test fun `the ends of buckets use up no colors`() {
        val ready = hist("{}", frame(numbers("xMin", 1, 2), numbers("xMax", 2, 3), numbers("a", 5, 6), numbers("b", 7, 8)))!!
        assertEquals(listOf(classicColor(0, false), classicColor(1, false)), ready.series.map { it.field.color })
    }

    @Test fun valuesAreCounted() {
        val h = hist("""{"bucketSize":2}""", frame(times(5), numbers("v", 1, 3, 3.5, null, 9)))!!
        assertEquals(listOf(0.0, 2.0, 8.0), h.mins.toList())
        assertEquals(listOf(2.0, 4.0, 10.0), h.maxs.toList())
        assertEquals(listOf(1.0, 2.0, 1.0), h.series.single().values.toList())
        assertEquals("2 – 4", h.range(1))
        assertEquals(listOf(-1.0, 1.0), hist("""{"bucketSize":2,"bucketOffset":1}""", frame(numbers("v", 0, 1)))!!.mins.toList())
        val both = arrayOf(frame(numbers("a", 1, 1)), frame(numbers("b", 1, 7)))
        hist("""{"bucketSize":5}""", *both)!!.let { assertEquals(listOf(listOf(2.0, 0.0), listOf(1.0, 1.0)), it.series.map { s -> s.values.toList() }) }
        hist("""{"bucketSize":5,"combine":true}""", *both)!!.let { assertEquals(listOf("Count" to listOf(3.0, 1.0)), it.series.map { s -> s.name to s.values.toList() }) }
        assertNull(hist("{}", frame(numbers("v", null, Double.NaN))))
        assertNull(hist("{}"))
    }

    @Test fun bucketsGetRoundSizes() {
        assertEquals(4.0, bucketSize(listOf(DoubleArray(101) { it.toDouble() }), 30), 0.0)
        assertEquals(1.0, bucketSize(listOf(doubleArrayOf(4.0)), 30), 0.0)
        assertEquals(1.0, bucketSize(listOf(doubleArrayOf(4.0, 4.0)), 30), 0.0)
        assertEquals(10.0, bucketSize(listOf(doubleArrayOf(0.0, 9.0)), 30), 0.0)
        assertEquals(0.025, bucketSize(listOf(DoubleArray(700) { it / 1000.0 }), 30), 0.0)
        assertEquals(1, edgeStep(5, 8))
        assertEquals(5, edgeStep(30, 7))
        assertEquals(20, edgeStep(100, 6))
    }

    @Test fun readyBucketsAreTaken() {
        hist("{}", frame(numbers("xMin", 0, 5), numbers("xMax", 5, 10), numbers("n", 3, 4)))!!.let {
            assertEquals(BucketScale.LINEAR, it.scale)
            assertEquals(listOf(3.0, 4.0), it.series.single().values.toList())
        }
        hist("{}", frame(numbers("xMax", 5, 10), numbers("n", 3, 4)))!!.let { assertEquals(listOf(0.0, 5.0), it.mins.toList()) }
        hist("{}", frame(times(4), numbers("yMin", 1, 2, 1, 4), numbers("yMax", 2, 4, 2, 8), numbers("count", 1, 2, 3, 4), type = "heatmap-cells"))!!.let {
            assertEquals(BucketScale.LOG, it.scale)
            assertEquals(listOf(4.0, 2.0, 4.0), it.series.single().values.toList())
        }
        hist("{}", frame(times(2), numbers("0.1", 1, 2), numbers("+Inf", 3, null), type = "heatmap-rows"))!!.let {
            assertEquals(BucketScale.ORDINAL, it.scale)
            assertEquals(listOf("0 – 0.1", "0.1 – +Inf"), listOf(it.range(0), it.range(1)))
            assertEquals(listOf(3.0, 3.0), it.series.single().values.toList())
        }
    }

    @Test fun slicesAreSorted() {
        val frames = shown(frame(numbers("a", 1), numbers("b", 3), numbers("c", null), numbers("d", -2)), config = parseFieldConfigSource(JSONObject("""{"defaults":{"unit":"bytes"}}""")))
        fun titles(json: String) = slices(frames, PieOptions(JSONObject(json))).map { it.title }
        assertEquals(listOf("b", "a", "d"), titles("{}"))
        assertEquals(listOf("d", "a", "b"), titles("""{"sort":"asc"}"""))
        assertEquals(listOf("a", "b", "d"), titles("""{"sort":"none"}"""))
        assertEquals("4 B", totalText(slices(frames, PieOptions(JSONObject()))))
    }

    @Test fun sharesReadWell() {
        assertEquals(listOf("23%", "3.4%", "1%", "<0.1%", "0%", "100%"), listOf(0.228, 0.034, 0.01, 0.0003, 0.0, 1.0).map { percentText(it, null) })
        assertEquals("22.80%", percentText(0.228, 2))
    }

    @Test fun slicesFillTheCircle() {
        val a = angles(listOf(1.0, 0.0, 3.0))
        assertEquals(0f to (PI / 2).toFloat(), a[0])
        assertEquals(0f, a[1].second, 0f)
        assertEquals((2 * PI).toFloat(), a[2].first + a[2].second, 1e-5f)
        assertTrue(angles(listOf(0.0, 0.0)).all { it.second == 0f })
        assertEquals((PI / 2).toFloat(), angleOf(Offset(5f, 0f)), 1e-6f)
        assertEquals((1.5 * PI).toFloat(), angleOf(Offset(-5f, 0f)), 1e-6f)
    }

    @Test fun labelsFindTheirPlace() {
        assertNotNull(insideSlice(0f, (PI / 2).toFloat(), IntSize(40, 20), 0f, 100f, 4f))
        assertNull(insideSlice(0f, 0.2f, IntSize(40, 20), 0f, 100f, 4f))
        assertNull(insideSlice(0f, (PI / 2).toFloat(), IntSize(40, 20), 80f, 100f, 4f))
        assertArrayEquals(floatArrayOf(0f, 10f, 40f), settle(listOf(4f, 6f, 40f), listOf(10f, 10f, 10f), 0f, 100f), 1e-4f)
        assertArrayEquals(floatArrayOf(80f, 90f), settle(listOf(95f, 99f), listOf(10f, 10f), 0f, 100f), 1e-4f)
        assertTrue(settle(emptyList(), emptyList(), 0f, 1f).isEmpty())
    }

    @Test fun tooltipsStayClear() {
        val room = IntSize(300, 200)
        assertEquals(110, clearOf(Rect(50f, 0f, 100f, 200f), true, IntSize(100, 50), room, 10).x)
        assertEquals(90, clearOf(Rect(200f, 0f, 250f, 200f), true, IntSize(100, 50), room, 10).x)
        assertEquals(60, clearOf(Rect(0f, 20f, 300f, 50f), false, IntSize(100, 50), room, 10).y)
        assertEquals(90, clearOf(Rect(0f, 150f, 300f, 170f), false, IntSize(100, 50), room, 10).y)
    }
}
