package io.github.yogevm15.grafana.dashboard

import io.github.yogevm15.grafana.dashboard.field.DisplayField
import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.field.DisplayValue
import io.github.yogevm15.grafana.dashboard.field.classicColor
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.frame.FrameMeta
import io.github.yogevm15.grafana.dashboard.model.FieldColor
import io.github.yogevm15.grafana.dashboard.model.FieldConfig
import io.github.yogevm15.grafana.dashboard.model.MappingResult
import io.github.yogevm15.grafana.dashboard.model.ThresholdStep
import io.github.yogevm15.grafana.dashboard.model.Thresholds
import io.github.yogevm15.grafana.dashboard.model.ValueMapping
import io.github.yogevm15.grafana.dashboard.panels.matrix.Bound
import io.github.yogevm15.grafana.dashboard.panels.matrix.HeatRange
import io.github.yogevm15.grafana.dashboard.panels.matrix.NumberScale
import io.github.yogevm15.grafana.dashboard.panels.matrix.StateRow
import io.github.yogevm15.grafana.dashboard.panels.matrix.bucketNumber
import io.github.yogevm15.grafana.dashboard.panels.matrix.changes
import io.github.yogevm15.grafana.dashboard.panels.matrix.durationMs
import io.github.yogevm15.grafana.dashboard.panels.matrix.durationText
import io.github.yogevm15.grafana.dashboard.panels.matrix.heatGrid
import io.github.yogevm15.grafana.dashboard.panels.matrix.heatOptions
import io.github.yogevm15.grafana.dashboard.panels.matrix.heatPalette
import io.github.yogevm15.grafana.dashboard.panels.matrix.isMapped
import io.github.yogevm15.grafana.dashboard.panels.matrix.pointSizes
import io.github.yogevm15.grafana.dashboard.panels.matrix.samples
import io.github.yogevm15.grafana.dashboard.panels.matrix.schemeColor
import io.github.yogevm15.grafana.dashboard.panels.matrix.sharedName
import io.github.yogevm15.grafana.dashboard.panels.matrix.shortNames
import io.github.yogevm15.grafana.dashboard.panels.matrix.stepNames
import io.github.yogevm15.grafana.dashboard.panels.matrix.xySeries
import kotlin.math.abs
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What state timelines, status histories, heatmaps and scatter charts make of data and options. */
class MatrixTest {
    private fun shown(field: Field, config: FieldConfig = field.config) = DisplayField(
        field, config.displayNameFromDS ?: field.name, config, classicColor(0), { v -> DisplayValue(v?.toString().orEmpty(), v as? Double ?: Double.NaN, color = classicColor(3)) },
    )

    private fun frame(vararg fields: Field, type: String? = null, config: FieldConfig = FieldConfig()) =
        DisplayFrame(Frame(fields = fields.toList(), meta = FrameMeta(type)), fields.map { shown(it, if (it.type == FieldType.TIME) it.config else config) })

    private fun time(vararg at: Number?, name: String = "Time", interval: Double? = null) = Field(name, FieldType.TIME, at.map { it?.toLong() }, config = FieldConfig(interval = interval))
    private fun custom(json: String) = FieldConfig(custom = JSONObject(json))
    private fun StateRow.spans() = (0 until size).map { Triple(starts[it], ends[it], states[it].text) }
    private fun spans(config: FieldConfig, time: Field, values: Field, merges: Boolean = true) = changes(listOf(frame(time, values, config = config)), 0, 100, false, merges).rows.single().spans()

    // State timeline

    @Test
    fun `equal neighbours are one`() {
        val t = time(0, 10, 20, 30)
        val v = texts("v", "a", "a", "b", "a")
        assertEquals(listOf(Triple(0L, 20L, "a"), Triple(20L, 30L, "b"), Triple(30L, 100L, "a")), spans(FieldConfig(), t, v))
        assertEquals(listOf(0L, 10L, 20L, 30L), spans(FieldConfig(), t, v, merges = false).map { it.first })
    }

    @Test
    fun `missing values leave a gap unless told otherwise`() {
        val t = time(0, 10, 20, 30, 40)
        val v = texts("v", "a", null, null, "a", null)
        assertEquals(listOf(Triple(0L, 10L, "a"), Triple(30L, 40L, "a")), spans(FieldConfig(), t, v))
        assertEquals(listOf(Triple(0L, 100L, "a")), spans(custom("""{"spanNulls":true}"""), t, v))
        assertEquals(listOf(Triple(0L, 40L, "a")), spans(custom("""{"spanNulls":30}"""), t, v))
        assertEquals(listOf(Triple(0L, 10L, "a"), Triple(30L, 40L, "a")), spans(custom("""{"spanNulls":29}"""), t, v))
        val mapped = FieldConfig(mappings = listOf(ValueMapping.Special("null", MappingResult("none", "red"))))
        assertEquals("A mapped null is a state", 4, spans(mapped, t, v).size)
    }

    @Test
    fun `values far apart are disconnected`() {
        val t = time(0, 10, 50)
        val v = texts("v", "a", "a", "a")
        assertEquals(listOf(Triple(0L, 30L, "a"), Triple(50L, 100L, "a")), spans(custom("""{"insertNulls":20}"""), t, v))
        assertEquals("The query's own interval", listOf(Triple(0L, 20L, "a"), Triple(50L, 60L, "a")), spans(FieldConfig(), time(0, 10, 50, interval = 10.0), v))
    }

    @Test
    fun `a second time says when it ended`() {
        val rows = changes(listOf(frame(time(0, 40, 60), time(20, 70, null, name = "end"), texts("v", "a", "b", "c"))), 0, 100, false).rows
        assertEquals(listOf(Triple(0L, 20L, "a"), Triple(40L, 60L, "b"), Triple(60L, 100L, "c")), rows.single().spans())
    }

    @Test
    fun `a long table has a row for each series`() {
        val long = frame(time(0, 0, 10, 10), numbers("v", 1, 2, 1, 3), texts("host", "a", "b", "a", "b"), type = "timeseries-long")
        val rows = changes(listOf(long), 0, 100, false).rows
        assertEquals(listOf("a", "b"), rows.map { it.name })
        assertEquals(listOf(1, 2), rows.map { it.size })
        assertEquals("b's second value is in the last line", 3, rows[1].rows[1])
    }

    @Test
    fun `times out of order and outside the range`() {
        val v = texts("v", "c", "a", "b")
        assertEquals(listOf("a", "b", "c"), changes(listOf(frame(time(30, 10, 20), v)), 0, 100, false).rows.single().states.map { it.text })
        assertEquals(listOf("b", "c"), changes(listOf(frame(time(30, 10, 20), v)), 25, 100, false).rows.single().states.map { it.text })
        assertEquals(0, changes(listOf(frame(time(), texts("v"))), 0, 100, false).rows.size)
    }

    private val steps = Thresholds(false, listOf(ThresholdStep(Double.NEGATIVE_INFINITY, "green"), ThresholdStep(60.0, "yellow"), ThresholdStep(80.0, "red")))

    @Test
    fun `numbers with thresholds are merged by step`() {
        val config = FieldConfig(unit = "percent", thresholds = steps, color = FieldColor("thresholds"))
        assertEquals(listOf("< 60%", "60%+", "80%+"), stepNames(config))
        assertEquals(listOf(Triple(0L, 20L, "< 60%"), Triple(20L, 100L, "80%+")), spans(config, time(0, 10, 20), numbers("v", 1, 59.9, 80)))
        val timeline = changes(listOf(frame(time(0, 10), numbers("v", 1, 90), config = config)), 0, 100, false)
        assertEquals("All steps are in the legend", 3, timeline.legend.size)
    }

    @Test
    fun `words without colors get some`() {
        val rows = changes(listOf(frame(time(0, 10, 20), texts("v", "OK", "FAILED", "OK"))), 0, 100, false)
        assertNotEquals(rows.rows[0].states[0].color, rows.rows[0].states[1].color)
        assertEquals(rows.rows[0].states[0].color, rows.rows[0].states[2].color)
        assertEquals(listOf("OK", "FAILED"), rows.legend.map { it.first })
    }

    @Test
    fun `finds the stretch under the finger`() {
        val row = changes(listOf(frame(time(0, 10, 30), texts("v", "a", null, "b"))), 0, 100, false).rows.single()
        assertEquals(0, row.at(9))
        assertEquals(-1, row.at(15))
        assertEquals(0, row.near(15, 6))
        assertEquals(1, row.near(25, 6))
        assertEquals(-1, row.near(20, 6))
    }

    @Test
    fun `status history has a box for each sample`() {
        val row = samples(listOf(frame(time(0, 100, 200, 300), numbers("v", 1, null, 1, 2))), false, 0.5).rows.single()
        assertArrayEquals(longArrayOf(0, 200, 300), row.times)
        assertArrayEquals(longArrayOf(-25, 175, 275), row.starts)
        assertArrayEquals(longArrayOf(25, 225, 325), row.ends)
    }

    @Test
    fun `knows what is mapped`() {
        fun one(m: ValueMapping, v: Any?) = isMapped(FieldConfig(mappings = listOf(m)), v)
        assertTrue(one(ValueMapping.Values(mapOf("1" to MappingResult())), 1.0))
        assertFalse(one(ValueMapping.Values(mapOf("1" to MappingResult())), 1.5))
        assertTrue(one(ValueMapping.Range(0.0, null, MappingResult()), 5.0))
        assertFalse(one(ValueMapping.Range(0.0, null, MappingResult()), Double.NaN))
        assertTrue(one(ValueMapping.Regex("/^foo/", MappingResult()), "foobar"))
        assertTrue(one(ValueMapping.Special("null+nan", MappingResult()), null))
        assertFalse(one(ValueMapping.Special("nan", MappingResult()), null))
    }

    @Test
    fun durations() {
        assertEquals("1h 20m", durationText(4_800_000))
        assertEquals("3d", durationText(3 * 86_400_000L + 5000))
        assertEquals("45s", durationText(45_300))
        assertEquals("0ms", durationText(0))
        assertEquals(5_400_000.0, durationMs("1h30m")!!, 0.0)
        assertEquals(250.0, durationMs("250ms")!!, 0.0)
        assertNull(durationMs("soon"))
    }

    // Heatmap

    private fun options(json: String = "{}") = JSONObject(json)

    @Test
    fun `series as buckets, by their bound`() {
        fun bucket(le: String, vararg v: Number?) = frame(time(0, 10, 20), Field(le, FieldType.NUMBER, v.map { it?.toDouble() }, mapOf("le" to le)))
        val frames = listOf(bucket("+Inf", 9, 9, 9), bucket("0.5", 5, 6, 7), bucket("0.1", 1, 2, null))
        val grid = heatGrid(frames, options(), isCumulative = true)!!
        assertEquals(listOf("0.1", "0.5", "+Inf"), grid.names)
        assertEquals(Bound.UPPER, grid.bound)
        assertEquals("0", grid.lowest)
        assertEquals(listOf(1.0, 4.0, 4.0), (0..2).map { grid.value(0, it) })
        assertTrue(grid.value(2, 0).isNaN())
        assertEquals("A moment is the end of its column", -10.0, grid.lefts[0], 0.0)
        assertEquals(9.0, heatGrid(frames, options())!!.value(0, 2), 0.0)
        assertEquals("100 ms", heatGrid(frames, options("""{"yAxis":{"unit":"s"}}"""))!!.names!![0])
    }

    @Test
    fun `buckets on a scale of numbers`() {
        val grid = heatGrid(
            listOf(frame(time(0, 10), numbers("1", 1, 1), numbers("2", 1, 1), numbers("4", 1, 1))), options("""{"rowsFrame":{"layout":"le","yBucketScale":{"type":"log","log":2}}}"""),
        )!!
        assertArrayEquals(doubleArrayOf(0.5, 1.0, 2.0), grid.lows, 1e-9)
        assertArrayEquals(doubleArrayOf(1.0, 2.0, 4.0), grid.highs, 1e-9)
        assertEquals(2, grid.log)
    }

    @Test
    fun `cells one below the other`() {
        val dense = frame(time(0, 0, 10, 10, name = "xMax"), numbers("yMin", 0, 5, 0, 5), numbers("count", 1, 2, 3, 4), type = "heatmap-cells")
        val grid = heatGrid(listOf(dense), options())!!
        assertEquals(2 to 2, grid.columns to grid.rows)
        assertArrayEquals(doubleArrayOf(1.0, 2.0, 3.0, 4.0), grid.values, 0.0)
        assertArrayEquals(doubleArrayOf(5.0, 10.0), grid.highs, 0.0)
        val sparse = frame(time(0, 10, name = "xMax"), numbers("yMin", 1, 2), numbers("yMax", 2, 4), numbers("count", 7, 8), type = "heatmap-cells")
        heatGrid(listOf(sparse), options())!!.let {
            assertTrue(it.value(0, 1).isNaN())
            assertEquals(8.0, it.value(1, 1), 0.0)
            assertEquals(2, it.log)
        }
    }

    @Test
    fun `counts values itself`() {
        val points = frame(time(0, 1000, 60_000, 61_000), numbers("v", 1, 11, 12, 12))
        val grid = heatGrid(listOf(points), options("""{"calculate":true,"calculation":{"xBuckets":{"mode":"size","value":"1m"},"yBuckets":{"mode":"size","value":"10"}}}"""))!!
        assertEquals(2 to 2, grid.columns to grid.rows)
        assertArrayEquals(doubleArrayOf(1.0, 1.0, 0.0, 2.0), grid.values, 0.0)
        val log = heatGrid(listOf(points), options("""{"calculate":true,"calculation":{"yBuckets":{"value":"2","scale":{"type":"log","log":2}}}}"""))!!
        assertEquals(1.0, log.lows[0], 1e-9)
        assertEquals(Math.sqrt(2.0), log.highs[0], 1e-9)
        assertEquals("Everything is in there", 4.0, log.values.sum(), 0.0)
        val one = heatGrid(listOf(frame(time(5), numbers("v", 1))), options("""{"calculate":true}"""))!!
        assertEquals(1, one.columns)
    }

    @Test
    fun `nothing to show`() {
        assertNull(heatGrid(emptyList(), options()))
        assertNull(heatGrid(listOf(frame(time(), numbers("v"))), options("""{"calculate":true}""")))
        assertNull(heatGrid(listOf(frame(time(1), numbers("v", null))), options("""{"calculate":true}""")))
        assertNull(heatGrid(listOf(frame(texts("a", "x"), texts("b", "y"))), options()))
    }

    @Test
    fun `the range of the colors`() {
        val grid = heatGrid(listOf(frame(time(0, 10, 20), numbers("a", 0, 5, 25))), options())!!
        HeatRange(options(), grid).let { r ->
            assertEquals(5.0 to 25.0, r.min to r.max)
            assertFalse("Zeros aren't shown", r.isShown(0.0))
            assertEquals(listOf(0, 5, 9), listOf(5.0, 15.0, 25.0).map { r.step(it, 10) })
        }
        HeatRange(options("""{"filterValues":{"ge":20},"color":{"max":50}}"""), grid).let { r ->
            assertEquals(0.0 to 50.0, r.min to r.max)
            assertFalse(r.isShown(25.0))
        }
    }

    @Test
    fun `colors as d3 makes them`() {
        fun check(name: String, vararg colors: Int, tolerance: Int = 1) = listOf(0.0, 0.2, 0.5, 0.77, 1.0).forEachIndexed { i, t ->
            val c = schemeColor(name, t)
            for (shift in listOf(0, 8, 16)) assertTrue("$name at $t: ${c.toUInt().toString(16)}", abs((c shr shift and 255) - (colors[i] shr shift and 255)) <= tolerance)
        }
        check("Spectral", 0x9e0142, 0xf0704a, 0xfbf8b0, 0x7cc8a6, 0x5e4fa2)
        check("Oranges", 0xfff5eb, 0xfdd8b3, 0xfb8d3d, 0xce4703, 0x7f2704)
        check("Turbo", 0x23171b, 0x2f9df5, 0x95fb51, 0xff741b, 0x900c00)
        check("Cividis", 0x002051, 0x2b446e, 0x7f7c75, 0xc1b36e, 0xfdea45)
        check("Viridis", 0x440154, 0x414487, 0x21918c, 0x69cd5b, 0xfde725, tolerance = 6)
        check("Warm", 0x6e40aa, 0xbf3caf, 0xff5e63, 0xeaad2e, 0xaff05b)
        check("Cool", 0x6e40aa, 0x4c6edb, 0x1ac7c2, 0x47f56e, 0xaff05b)
        check("Cubehelix", 0x000000, 0x163d4e, 0xa07949, 0xc4bcf1, 0xffffff)
        check("Rainbow", 0x6e40aa, 0xfe4b83, 0xaff05b, 0x1cbccc, 0x6e40aa)
        check("Sinebow", 0xff4040, 0xa7d503, 0x00bfbf, 0x8f0ae5, 0xff4040)
    }

    @Test
    fun `low values are close to the background`() {
        fun light(argb: Int) = (argb shr 16 and 255) + (argb shr 8 and 255) + (argb and 255)
        for (isDark in listOf(true, false)) for (scheme in listOf("Oranges", "Viridis")) {
            val p = heatPalette(options("""{"scheme":"$scheme","steps":8}"""), isDark)
            assertEquals(8, p.size)
            assertEquals("$scheme $isDark", isDark, light(p.first()) < light(p.last()))
            assertArrayEquals(p.reversedArray(), heatPalette(options("""{"scheme":"$scheme","steps":8,"reverse":true}"""), isDark))
        }
        val opacity = heatPalette(options("""{"mode":"opacity","fill":"blue","exponent":2,"steps":3}"""), false)
        assertEquals(listOf(0, 64, 255), opacity.map { it ushr 24 })
    }

    @Test
    fun `heatmaps from before version 9`() {
        val old = heatOptions(options("""{"__angularMigration":{"autoMigrateFrom":"heatmap","originalOptions":{"color":{"mode":"spectrum","colorScheme":"interpolateGreens","min":9,"max":1},
            "yAxis":{"logBase":2,"splitFactor":2,"format":"s"},"xBucketSize":"15s","reverseYBuckets":true,"tooltip":{"show":true,"showHistogram":true}}}}"""))
        assertTrue(old.getBoolean("calculate"))
        assertEquals("15s", old.getJSONObject("calculation").getJSONObject("xBuckets").getString("value"))
        assertEquals("log", old.getJSONObject("calculation").getJSONObject("yBuckets").getJSONObject("scale").getString("type"))
        assertEquals("Greens", old.getJSONObject("color").getString("scheme"))
        assertTrue(old.getJSONObject("color").getBoolean("reverse"))
        assertEquals("s", old.getJSONObject("yAxis").getString("unit"))
        assertTrue(old.getJSONObject("tooltip").getBoolean("yHistogram"))
        val new = options("""{"calculate":true}""")
        assertTrue(heatOptions(new) === new)
    }

    @Test
    fun bounds() {
        assertEquals(Double.POSITIVE_INFINITY, bucketNumber("+Inf")!!, 0.0)
        assertEquals(0.5, bucketNumber("0.5")!!, 0.0)
        assertNull(bucketNumber("pod-1"))
    }

    // Scatter chart

    private val table = frame(numbers("x", 1, 2, 3), numbers("a", 4, 5, 6), numbers("b", 7, 8, 9), texts("name", "p", "q", "r"))

    @Test
    fun `the first number against all others`() {
        val series = xySeries(listOf(table), options())
        assertEquals(listOf("a", "b"), series.map { it.name })
        assertEquals(listOf("x", "x"), series.map { it.x.name })
        assertEquals(listOf("name"), series[0].others.map { it.name })
        assertEquals(listOf(classicColor(0), classicColor(1)), series.map { it.color })
    }

    @Test
    fun `series set by hand`() {
        fun matcher(field: String) = """{"matcher":{"id":"byName","options":"$field"}}"""
        val series = xySeries(listOf(table), options("""{"mapping":"manual","series":[{"name":{"fixed":"Mine"},"frame":{"matcher":{"id":"byIndex","options":0}},"x":${matcher("b")},"y":${matcher("a")},"size":${matcher("x")}},{"frame":{"matcher":{"id":"byIndex","options":4}},"x":${matcher("b")},"y":${matcher("a")}}]}"""))
        val s = series.single()
        assertEquals(listOf("Mine", "b", "a", "x"), listOf(s.name, s.x.name, s.y.name, s.sizeBy!!.name))
        assertArrayEquals(floatArrayOf(5f, 70.8f, 100f), pointSizes(s, 1.0, 3.0, 1f)!!, 0.01f)
        assertEquals(0, xySeries(listOf(table), options("""{"mapping":"manual","series":[{}]}""")).size)
    }

    @Test
    fun `series from before version 11`() {
        val old = xySeries(listOf(table), options("""{"seriesMapping":"manual","dims":{"frame":0},"series":[{"x":"x","y":"b","pointColor":{"field":"a"},"pointSize":{"fixed":9}}]}"""))
        assertEquals(listOf("b", "a"), old.single().let { listOf(it.y.name, it.colorBy!!.name) })
        assertEquals(9f, old.single().pointSize)
        assertEquals(2, xySeries(listOf(table), options("""{"seriesMapping":"auto","series":[{"x":"nothing","y":"nothing"}]}""")).size)
    }

    @Test
    fun names() {
        assertEquals(listOf("USA", "Japan"), shortNames(listOf("Miles USA now", "Miles Japan now")))
        assertEquals(listOf("a", "a"), shortNames(listOf("a", "a")))
        assertEquals(listOf("only one"), shortNames(listOf("only one")))
        assertEquals("Miles now", sharedName(listOf("Miles USA now", "Miles Japan now")))
        assertEquals("", sharedName(listOf("a", "b")))
    }

    // Axes

    @Test
    fun `numbers on a scale`() {
        val scale = NumberScale(0.0, 100.0)
        assertEquals(0.25f, scale.at(25.0))
        assertEquals(25.0, scale.valueAt(0.25f), 1e-6)
        assertEquals(listOf(0.0, 50.0, 100.0), scale.ticks(3, null))
        val log = NumberScale(1.0, 1000.0, 10)
        assertEquals(0.333f, log.at(10.0), 0.001f)
        assertEquals(10.0, log.valueAt(log.at(10.0)), 1e-3)
        assertEquals(listOf(1.0, 10.0, 100.0, 1000.0), log.ticks(5, null).map { Math.round(it * 1000) / 1000.0 })
        assertEquals(0.5f, NumberScale(-100.0, 100.0, 10, 1.0).at(0.0), 0.001f)
    }

    @Test
    fun `scales around data`() {
        fun of(low: Double, high: Double, json: String = "{}", min: Double? = null) = NumberScale.of(low, high, FieldConfig(min = min, custom = JSONObject(json))).let { it.min to it.max }
        assertEquals("Nothing below zero without reason", 0.0, of(0.0, 10.0).first, 0.0)
        assertTrue(of(5.0, 5.0).let { it.first < 5 && it.second > 5 })
        assertEquals(-20.0, of(0.0, 10.0, min = -20.0).first, 0.0)
        assertEquals(1.0 to 100.0, of(2.0, 60.0, """{"scaleDistribution":{"type":"log","log":10}}""").let { Math.round(it.first).toDouble() to Math.round(it.second).toDouble() })
        assertTrue(of(Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY).let { it.first < it.second })
        assertEquals(50.0 * 1.06, of(0.0, 10.0, """{"axisSoftMax":50}""").second, 1e-9)
    }
}
