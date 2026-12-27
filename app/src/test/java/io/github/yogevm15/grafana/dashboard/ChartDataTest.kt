package io.github.yogevm15.grafana.dashboard

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import io.github.yogevm15.grafana.dashboard.chart.LegendOptions
import io.github.yogevm15.grafana.dashboard.chart.MarkOptions
import io.github.yogevm15.grafana.dashboard.chart.ScaleKind
import io.github.yogevm15.grafana.dashboard.chart.ScaleOptions
import io.github.yogevm15.grafana.dashboard.chart.chartTimeTicks
import io.github.yogevm15.grafana.dashboard.chart.decimate
import io.github.yogevm15.grafana.dashboard.chart.fitIntoLines
import io.github.yogevm15.grafana.dashboard.chart.isolate
import io.github.yogevm15.grafana.dashboard.chart.marksOf
import io.github.yogevm15.grafana.dashboard.chart.toggle
import io.github.yogevm15.grafana.dashboard.chart.valueScale
import io.github.yogevm15.grafana.dashboard.field.FieldEnv
import io.github.yogevm15.grafana.dashboard.field.processFields
import io.github.yogevm15.grafana.dashboard.field.thresholdLines
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.frame.earlier
import io.github.yogevm15.grafana.dashboard.frame.parseFrame
import io.github.yogevm15.grafana.dashboard.model.FieldConfig
import io.github.yogevm15.grafana.dashboard.model.parseFieldConfigSource
import io.github.yogevm15.grafana.dashboard.panels.timeseries.ChartProblem
import io.github.yogevm15.grafana.dashboard.panels.timeseries.ChartSource
import io.github.yogevm15.grafana.dashboard.panels.timeseries.Curve
import io.github.yogevm15.grafana.dashboard.panels.timeseries.DrawStyle
import io.github.yogevm15.grafana.dashboard.panels.timeseries.Gradient
import io.github.yogevm15.grafana.dashboard.panels.timeseries.Hit
import io.github.yogevm15.grafana.dashboard.panels.timeseries.PlacedSeries
import io.github.yogevm15.grafana.dashboard.panels.timeseries.SeriesStyle
import io.github.yogevm15.grafana.dashboard.panels.timeseries.TooltipOptions
import io.github.yogevm15.grafana.dashboard.panels.timeseries.candleSource
import io.github.yogevm15.grafana.dashboard.panels.timeseries.place
import io.github.yogevm15.grafana.dashboard.panels.timeseries.pointsOf
import io.github.yogevm15.grafana.dashboard.panels.timeseries.tangents
import io.github.yogevm15.grafana.dashboard.panels.timeseries.timeSource
import io.github.yogevm15.grafana.dashboard.panels.timeseries.tooltipFor
import io.github.yogevm15.grafana.dashboard.panels.timeseries.trendSource
import io.github.yogevm15.grafana.dashboard.query.Annotation
import io.github.yogevm15.grafana.dashboard.transform.bestWindow
import io.github.yogevm15.grafana.dashboard.transform.smoothed
import io.github.yogevm15.grafana.dashboard.transform.smoothing
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the charts draw, before any of it is a picture. */
class ChartDataTest {
    private fun show(frames: List<Frame>, config: String = "{}") = processFields(frames, parseFieldConfigSource(JSONObject(config)), FieldEnv(false, UTC, panelType = "timeseries"))
    private fun source(frames: List<Frame>, custom: String = "") = timeSource(show(frames, """{"defaults":{"custom":{$custom}}}"""))
    private fun at(x: List<Number>, name: String, vararg y: Number?) =
        Frame(fields = listOf(Field("Time", FieldType.TIME, x.map { it.toLong() }), numbers(name, *y)))

    private fun drawn(s: PlacedSeries) = s.points.x.toList().zip(s.points.y.toList())

    @Test fun `scales end on round values or leave some air`() {
        val s = valueScale(3.0, 97.0)
        assertEquals(0.0, s.min, 0.0)
        assertEquals(100.0, s.max, 0.0)
        assertEquals(listOf(0.0, 25.0, 50.0, 75.0, 100.0), s.ticks)
        val high = valueScale(1000.0, 1010.0)
        assertTrue(high.min in 999.0..1000.0 && high.max in 1010.0..1011.0)
        assertEquals(0.5f, valueScale(42.0, 42.0).position(42.0))
        assertEquals(listOf(0.0, 256.0, 512.0, 768.0, 1024.0), valueScale(0.0, 1000.0, ScaleOptions(unit = "bytes")).ticks)
        assertEquals(listOf(0.0, 30.0, 60.0, 90.0, 120.0), valueScale(0.0, 110.0, ScaleOptions(unit = "s")).ticks)
    }

    @Test fun `scales follow the settings of the axis`() {
        assertEquals(20.0 to 50.0, valueScale(30.0, 45.0, ScaleOptions(min = 20.0, max = 50.0)).let { it.min to it.max })
        // Soft ends give way to the data.
        assertEquals(0.0 to 100.0, valueScale(30.0, 45.0, ScaleOptions(softMin = 0.0, softMax = 100.0)).let { it.min to it.max })
        assertTrue(valueScale(-30.0, 145.0, ScaleOptions(softMin = 0.0, softMax = 100.0)).let { it.min <= -30 && it.max >= 145 })
        valueScale(-3.0, 9.0, ScaleOptions(isCentered = true)).let { assertEquals(it.max, -it.min, 1e-9) }
        assertEquals(0.0, valueScale(50.0, 60.0, ScaleOptions(hasZero = true)).min, 0.0)
        // One below the other is nonsense, but shouldn't break anything.
        valueScale(1.0, 2.0, ScaleOptions(min = 10.0, max = 5.0)).let { assertTrue(it.max > it.min) }
        valueScale(1.0, 2.0, ScaleOptions(min = 10.0)).let { assertTrue(it.max > it.min) }
        valueScale(1.0, 2.0, ScaleOptions(max = -10.0)).let { assertTrue(it.max > it.min) }
    }

    @Test fun `odd values still make a scale`() {
        for ((low, high) in listOf(Double.NaN to Double.NaN, -1e300 to 1e300, -Double.MAX_VALUE to Double.MAX_VALUE, 1e-300 to 2e-300, 0.0 to 0.0, -5.0 to -5.0, 1.0 to 1.0 + 1e-15)) {
            for (kind in ScaleKind.entries) valueScale(low, high, ScaleOptions(kind)).let {
                assertTrue("$low $high $kind", it.max > it.min && it.ticks.isNotEmpty() && it.ticks.size < 1200)
                if (!low.isNaN()) assertTrue(it.position(low).isFinite() && it.position(high).isFinite())
            }
        }
    }

    @Test fun `logarithmic scales are even between powers`() {
        val s = valueScale(1.0, 9000.0, ScaleOptions(ScaleKind.LOG), 6)
        assertEquals(listOf(1.0, 10.0, 100.0, 1000.0, 10000.0), s.ticks.map { Math.round(it).toDouble() })
        assertEquals(0.5f, s.position(100.0), 1e-3f)
        assertEquals(0f, s.position(-4.0))
        assertEquals(100.0, s.valueAt(0.5f), 1.0)
        // A lowest value that makes no sense for logarithms is left out.
        assertTrue(valueScale(5.0, 100.0, ScaleOptions(ScaleKind.LOG, min = -10.0)).min > 0)
        val sym = valueScale(-90.0, 100.0, ScaleOptions(ScaleKind.SYMLOG, base = 2.0))
        assertTrue(0.0 in sym.ticks && 128.0 in sym.ticks && -128.0 in sym.ticks)
        assertEquals(0.5f, sym.position(0.0), 1e-3f)
        assertEquals(12.0, sym.valueAt(sym.position(12.0)), 1e-3)
    }

    @Test fun `time ticks go down to milliseconds`() {
        assertEquals(listOf("12:00:00.000", "12:00:00.050", "12:00:00.100"), chartTimeTicks(NOW, NOW + 100, 3, UTC).map { it.label })
        assertEquals("06:00", chartTimeTicks(NOW - 6 * HOUR, NOW, 6, UTC).first().label)
        assertEquals(1, chartTimeTicks(NOW, NOW, 6, UTC).size)
    }

    @Test fun `thinning out keeps peaks and gaps`() {
        val n = 10_000
        val x = FloatArray(n) { it / 100f }
        val y = FloatArray(n) { if (it == 5050) 99f else if (it == 7070) -99f else (it % 7).toFloat() }
        val starts = BooleanArray(n) { it == 0 || it == 3003 }
        val kept = decimate(x, y, starts).toList()
        assertTrue(kept.size <= 100 * 4 + 4)
        assertTrue(listOf(0, 5050, 7070, 3002, 3003, n - 1).all { it in kept })
        assertEquals(kept.sorted().distinct(), kept)
        assertEquals(0, decimate(FloatArray(0), FloatArray(0), BooleanArray(0)).size)
    }

    @Test fun `lines break where something is missing`() {
        val x = doubleArrayOf(0.0, 10.0, 20.0, 30.0, 100.0)
        val y = doubleArrayOf(1.0, Double.NaN, 3.0, Double.POSITIVE_INFINITY, 5.0)
        fun starts(style: SeriesStyle, interval: Double? = null) = pointsOf(x, y, style, interval).starts.toList()
        assertEquals(listOf(true, true, true), starts(SeriesStyle()))
        assertEquals(listOf(true, false, false), starts(SeriesStyle(spanNulls = Double.POSITIVE_INFINITY)))
        assertEquals(listOf(true, false, true), starts(SeriesStyle(spanNulls = 20.0)))
        assertEquals(listOf(0, 2, 4), pointsOf(x, y, SeriesStyle(), null).rows.toList())

        val all = doubleArrayOf(1.0, 2.0, 3.0, 4.0, 5.0)
        assertEquals(listOf(true, false, false, false, false), pointsOf(x, all, SeriesStyle(), null).starts.toList())
        assertEquals(listOf(true, false, false, false, true), pointsOf(x, all, SeriesStyle(insertNulls = 50.0), null).starts.toList())
        // Prometheus leaves out times without a value, but says how far apart they should be.
        assertEquals(listOf(true, false, false, false, true), pointsOf(x, all, SeriesStyle(), 10.0).starts.toList())
    }

    @Test fun `times are sorted`() {
        val p = pointsOf(doubleArrayOf(30.0, 10.0, Double.NaN, 20.0), doubleArrayOf(3.0, 1.0, 9.0, 2.0), SeriesStyle(), null)
        assertArrayEquals(doubleArrayOf(10.0, 20.0, 30.0), p.x, 0.0)
        assertArrayEquals(doubleArrayOf(1.0, 2.0, 3.0), p.y, 0.0)
        assertEquals(listOf(1, 3, 0), p.rows.toList())
        assertEquals(1, p.nearest(24.0))
        assertEquals(2, p.nearest(99.0))
        assertEquals(-1, pointsOf(DoubleArray(0), DoubleArray(0), SeriesStyle(), null).nearest(1.0))
    }

    @Test fun `stacks add up, negative values downwards`() {
        val x = listOf(0, 10, 20)
        val chart = place(source(listOf(at(x, "a", 1, 2, 3), at(x, "b", 10, null, 30), at(x, "c", -1, -1, -1), at(x, "d", -5, -5, -5)), """"stacking":{"mode":"normal"}"""), emptySet())
        // A missing value adds nothing.
        assertEquals(listOf(11.0, 2.0, 33.0), chart[1].points.y.toList())
        assertEquals(listOf(1.0, 2.0, 3.0), chart[1].base!!.toList())
        assertEquals(listOf(true, false, false), chart[1].points.starts.toList())
        assertEquals(listOf(-6.0, -6.0, -6.0), chart[3].points.y.toList())
        // But where all are missing, there is nothing.
        val gap = place(source(listOf(at(listOf(0, 10, 20, 30, 40), "a", 1, 1, null, 1, 1), at(listOf(0, 10, 20, 30, 40), "b", 1, 1, null, null, 1)), """"stacking":{"mode":"normal"}"""), emptySet())
        assertEquals(listOf(0.0 to 2.0, 10.0 to 2.0, 30.0 to 1.0, 40.0 to 2.0), drawn(gap[1]))
        assertEquals(listOf(true, false, true, false), gap[1].points.starts.toList())
        // Hiding one lets those above it down.
        val less = place(source(listOf(at(x, "a", 1, 2, 3), at(x, "b", 10, 20, 30)), """"stacking":{"mode":"normal"}"""), setOf("a"))
        assertEquals(listOf(10.0, 20.0, 30.0), less.single().points.y.toList())
    }

    @Test fun `stacks meet between the points of others`() {
        val chart = place(source(listOf(at(listOf(0, 10, 20), "a", 0, 10, 20), at(listOf(5, 15), "b", 100, 100)), """"stacking":{"mode":"normal"}"""), emptySet())
        assertEquals(listOf(0.0 to 0.0, 5.0 to 5.0, 10.0 to 10.0, 15.0 to 15.0, 20.0 to 20.0), drawn(chart[0]))
        assertEquals(listOf(5.0 to 105.0, 10.0 to 110.0, 15.0 to 115.0), drawn(chart[1]))
        // Bars have no values in between.
        val bars = place(source(listOf(at(listOf(0, 10, 20), "a", 0, 10, 20), at(listOf(5, 15), "b", 100, 100)), """"drawStyle":"bars","stacking":{"mode":"normal"}"""), emptySet())
        assertEquals(listOf(5.0 to 100.0, 15.0 to 100.0), drawn(bars[1]))
    }

    @Test fun `stacks in percent fill the chart`() {
        val x = listOf(0, 10)
        val chart = place(source(listOf(at(x, "a", 1, 0), at(x, "b", 3, 0)), """"stacking":{"mode":"percent"}"""), emptySet())
        assertEquals(listOf(0.25, 0.0), chart[0].points.y.toList())
        assertEquals(listOf(1.0, 0.0), chart[1].points.y.toList())
        assertEquals(listOf(0.25, 0.0), chart[1].base!!.toList())
        val down = place(source(listOf(at(x, "a", -1, -1), at(x, "b", -3, -1)), """"stacking":{"mode":"percent"}"""), emptySet())
        assertEquals(-1.0, down[1].points.y[0], 1e-9)
    }

    @Test fun `many series on different clocks don't take all memory`() {
        val frames = List(300) { s -> at(List(200) { it * 1000 + s }, "s$s", *Array(200) { 1 }) }
        val chart = place(source(frames, """"stacking":{"mode":"normal"}"""), emptySet())
        assertEquals(300, chart.size)
        assertTrue(chart.sumOf { it.points.size.toLong() } < 300L * 6001)
        assertEquals(300.0, chart.last().points.y.max(), 1.0)
    }

    @Test fun `values can be turned around or kept constant`() {
        val x = listOf(0, 10)
        assertEquals(listOf(-1.0, 2.0), place(source(listOf(at(x, "a", 1, -2)), """"transform":"negative-Y""""), emptySet())[0].points.y.toList())
        assertEquals(listOf(1.0, 1.0), place(source(listOf(at(x, "a", 1, -2)), """"transform":"constant""""), emptySet())[0].points.y.toList())
        assertEquals(0, place(source(listOf(at(x, "a", null, null)), """"transform":"constant""""), emptySet())[0].points.size)
    }

    @Test fun `only fields that can be drawn become series`() {
        assertEquals(ChartProblem.NoTime, source(listOf(Frame(fields = listOf(numbers("a", 1))))).problem)
        assertEquals(ChartProblem.NoNumbers, source(listOf(Frame(fields = listOf(times(1))))).problem)
        assertNull(source(emptyList()).problem)
        val mixed = source(listOf(Frame(fields = listOf(times(2), texts("host", "a", "b"), numbers("v", 1, 2), Field("up", FieldType.BOOLEAN, listOf(true, null))))))
        assertEquals(listOf("v", "up"), mixed.series.map { it.name })
        assertEquals(Curve.STEP_AFTER, mixed.series[1].style.curve)
        assertEquals(listOf(1.0), mixed.series[1].points.y.toList())
        val states = source(listOf(Frame(fields = listOf(times(4), texts("phase", "on", "off", null, "on"))))).series.single()
        assertEquals(listOf("on", "off"), states.states)
        assertEquals(listOf(0.0, 1.0, 0.0), states.points.y.toList())
        // Hidden everywhere is gone; hidden in the chart only can be brought back in the legend.
        assertTrue(source(listOf(Frame(fields = listOf(times(2), numbers("v", 1, 2)))), """"hideFrom":{"viz":true,"legend":true,"tooltip":true}""").series.isEmpty())
        assertEquals(setOf("v"), source(listOf(Frame(fields = listOf(times(2), numbers("v", 1, 2)))), """"hideFrom":{"viz":true,"legend":false}""").initiallyHidden)
    }

    @Test fun `enums are lines of named states`() {
        val frame = parseFrame(
            JSONObject("""{"schema":{"fields":[{"name":"t","type":"time"},{"name":"v","type":"number"},{"name":"s","type":"enum","config":{"type":{"enum":{"text":["ON","OFF","STANDBY"]}}}}]},"data":{"values":[[1,2,3],[5,6,7],[1,0,1]]}}"""),
        )!!
        assertEquals(listOf("ON", "OFF", "STANDBY"), frame.fields[2].states)
        val series = source(listOf(frame)).series
        assertEquals(listOf("v", "s"), series.map { it.name })
        assertEquals(listOf(1.0, 0.0, 1.0), series[1].points.y.toList())
        assertEquals(listOf("ON", "OFF", "STANDBY"), series[1].states)
        assertEquals(Curve.STEP_AFTER, series[1].style.curve)
    }

    @Test fun `true and false in a number field stay what they are`() {
        fun typeOf(values: String) = parseFrame(JSONObject("""{"schema":{"fields":[{"name":"v","type":"number"}]},"data":{"values":[$values]}}"""))!!.fields[0].type
        assertEquals(FieldType.BOOLEAN, typeOf("[null,true,false]"))
        assertEquals(FieldType.NUMBER, typeOf("[1,2]"))
        assertEquals(FieldType.NUMBER, typeOf("[null]"))
    }

    @Test fun `earlier data moves onto the panel's time and goes with its series`() {
        val now = listOf(at(listOf(100, 110), "a", 1, 2), at(listOf(100, 110), "b", 3, 4)).map { it.copy(refId = "A") }
        val then = at(listOf(0, 10), "b", 5, 6).copy(refId = "A").earlier(100)
        val series = timeSource(show(now + then), "1 d earlier").series
        assertEquals("b (1 d earlier)", series[2].title)
        assertEquals(listOf(100.0, 110.0), series[2].points.x.toList())
        assertEquals(series[1].color.copy(alpha = 1f), series[2].color.copy(alpha = 1f))
        assertTrue(series[2].style.dashes.isNotEmpty())
        // A tooltip for one series shows what it's compared with too.
        val hits = place(ChartSource(series), emptySet()).mapIndexed { i, s -> Hit(s, 0, 100.0, i.toDouble(), Offset(0f, i * 10f), null) }
        assertEquals(listOf("b", "b (1 d earlier)"), tooltipFor(hits, 11f, TooltipOptions(true, false, null, false)).rows.map { it.name })
        assertEquals(listOf("a"), tooltipFor(hits, 1f, TooltipOptions(true, false, null, false)).rows.map { it.name })
    }

    @Test fun `each query's annotations get a line when the panel says so`() {
        val all = listOf("x" to 1L, "y" to 2L, "x" to 3L).map { (source, time) -> Annotation(time, time, null, "", emptyList(), "red", source) }
        assertEquals(listOf(0, 1, 0), marksOf(all, 0.0, 9.0, false, hasLanes = true).map { it.lane })
        assertEquals(listOf(0, 0), marksOf(all, 2.0, 9.0, false).map { it.lane })
        assertFalse(MarkOptions.of(JSONObject("""{"annotations":{"multiLane":true}}""")).hasLines)
        assertEquals(0.2f, MarkOptions.of(JSONObject("""{"annotations":{"multiLane":true,"regions":{"opacity":0.2}}}""")).regionOpacity)
        assertTrue(MarkOptions.of(JSONObject()).run { hasLines && regionOpacity > 0 })
    }

    @Test fun `series share an axis only when their units agree`() {
        val config = """{"defaults":{"unit":"s"},"overrides":[{"matcher":{"id":"byName","options":"b"},"properties":[{"id":"unit","value":"bytes"}]}]}"""
        val series = timeSource(show(listOf(at(listOf(1), "a", 1), at(listOf(1), "b", 1), at(listOf(1), "c", 1)), config)).series
        assertEquals(series[0].axis, series[2].axis)
        assertTrue(series[0].axis != series[1].axis)
    }

    @Test fun `styles fall back to Grafana's defaults`() {
        val plain = SeriesStyle.of(JSONObject())
        assertEquals(SeriesStyle(), plain)
        assertEquals(SeriesStyle(), SeriesStyle.of(JSONObject("""{"drawStyle":7,"lineWidth":"x","lineStyle":null,"spanNulls":false,"stacking":{},"gradientMode":"?","thresholdsStyle":{"mode":"off"}}""")))
        val s = SeriesStyle.of(JSONObject("""{"drawStyle":"bars","lineInterpolation":"smooth","fillOpacity":50,"gradientMode":"scheme","lineStyle":{"fill":"dash","dash":[30,3,3]},"spanNulls":60000,"insertNulls":5,"scaleDistribution":{"type":"log","log":2},"thresholdsStyle":{"mode":"dashed+area"}}"""))
        assertEquals(DrawStyle.BARS, s.drawStyle)
        assertEquals(Curve.SMOOTH, s.curve)
        assertEquals(Gradient.SCHEME, s.gradient)
        assertEquals(0.5f, s.fillOpacity)
        // Android wants an even number of dashes.
        assertEquals(6, s.dashes.size)
        assertEquals(60000.0, s.spanNulls, 0.0)
        assertEquals(2.0, s.logBase, 0.0)
        assertTrue(s.thresholds.isDashed && s.thresholds.hasAreas)
        assertTrue(SeriesStyle.of(JSONObject("""{"spanNulls":true}""")).spanNulls.isInfinite())
    }

    @Test fun `smoothing takes out the noise and leaves what stands out`() {
        val random = kotlin.random.Random(1)
        val wave = DoubleArray(1000) { kotlin.math.sin(it / 80.0) * 10 + random.nextDouble() * 6 }
        val times = LongArray(1000) { it * 1000L }
        val smooth = smoothed(times, wave, 100)!!
        fun roughness(v: List<Double>) = v.zipWithNext { a, b -> kotlin.math.abs(b - a) }.average()
        assertEquals(1000, smooth.size)
        assertTrue(roughness(smooth) < roughness(wave.toList()) / 10)
        assertTrue(smooth.max() - smooth.min() > 12)
        // One spike in a quiet series would drown in any average.
        assertEquals(1, bestWindow(DoubleArray(200) { if (it == 100) 50.0 else (it % 2).toDouble() * 0.01 }))
        assertEquals(1, bestWindow(DoubleArray(5) { it.toDouble() }))
        assertNull(smoothed(times, DoubleArray(1000) { Double.NaN }, 100))
        assertEquals(listOf(7.0, 7.0), smoothed(longArrayOf(1, 2), doubleArrayOf(Double.NaN, 7.0), 100))
        val frames = smoothing(listOf(at(listOf(1, 2, 3), "a", 1, null, 3), Frame(fields = listOf(numbers("x", 1)))), JSONObject())
        assertEquals(listOf(null, null, "Smoothed"), frames.map { it.name })
        assertEquals(listOf(1.0, 2.0, 3.0), frames[2].fields[1].values)
    }

    @Test fun `smooth curves never overshoot`() {
        val m = tangents(floatArrayOf(0f, 1f, 2f, 3f), floatArrayOf(0f, 5f, 5f, 0f), booleanArrayOf(true, false, false, false))
        assertEquals(0f, m[1])
        assertEquals(0f, m[2])
        assertEquals(5f, m[0])
        assertEquals(0f, tangents(floatArrayOf(1f, 1f), floatArrayOf(0f, 5f), booleanArrayOf(true, false))[0])
    }

    private fun hits(vararg values: Double): List<Hit> {
        val chart = place(source(values.mapIndexed { i, v -> at(listOf(0), "s$i", v) }), emptySet())
        return chart.mapIndexed { i, s -> Hit(s, 0, 0.0, values[i], Offset(0f, 100f - values[i].toFloat()), null) }
    }

    @Test fun `tooltips show what the panel asks for, but not too much`() {
        val all = hits(5.0, 0.0, 9.0, 1.0)
        fun rows(options: String, y: Float = 92f) = tooltipFor(all, y, TooltipOptions.of(JSONObject("""{"tooltip":$options}""")))
        assertEquals(listOf("s2"), rows("""{"mode":"single"}""").rows.map { it.name })
        assertEquals(listOf("s0", "s1", "s2", "s3"), rows("""{"mode":"multi"}""").rows.map { it.name })
        assertEquals(listOf("s2", "s0", "s3"), rows("""{"mode":"multi","sort":"desc","hideZeros":true}""").rows.map { it.name })
        assertEquals("s2", rows("""{"mode":"multi","sort":"asc"}""").rows.single { it.isEmphasized }.name)
        assertFalse(TooltipOptions.of(JSONObject("""{"tooltip":{"mode":"none"}}""")).isShown)

        val many = tooltipFor(hits(*DoubleArray(50) { it.toDouble() }), 100f - 25, TooltipOptions.of(JSONObject("""{"tooltip":{"mode":"multi","sort":"desc"}}""")))
        assertEquals(8, many.rows.size)
        assertEquals(42, many.more)
        assertTrue(many.rows.any { it.name == "s25" && it.isEmphasized })
        assertEquals(0, tooltipFor(emptyList(), 0f, TooltipOptions(true, true, null, false)).rows.size)
    }

    @Test fun `legends fit into lines`() {
        assertEquals(listOf(0..2, 3..4), fitIntoLines(5, 2, 100f, 0f, 20f) { 30f })
        // The last line gives up an entry for the button.
        assertEquals(listOf(0..2, 3..4), fitIntoLines(9, 2, 100f, 0f, 20f) { 30f })
        assertEquals(listOf(0..1), fitIntoLines(9, 1, 100f, 0f, 40f) { 30f })
        assertEquals(listOf(0..0, 1..1), fitIntoLines(3, 2, 100f, 0f, 20f) { 300f })
        assertEquals(emptyList<IntRange>(), fitIntoLines(0, 2, 100f, 0f, 20f) { 30f })
        assertEquals(setOf("a", "c"), isolate("b", listOf("a", "b", "c"), emptySet()))
        assertEquals(emptySet<String>(), isolate("b", listOf("a", "b", "c"), setOf("a", "c")))
        assertEquals(setOf("a"), toggle("a", emptySet()))
        // Since then one series has gone, or a new one has come.
        assertEquals(emptySet<String>(), isolate("b", listOf("a", "b"), setOf("a", "c")))
        assertEquals(setOf("a", "c"), isolate("b", listOf("a", "b", "c"), setOf("a", "b", "c")))
        val options = LegendOptions.of(JSONObject("""{"legend":{"displayMode":"table","placement":"right","calcs":["max"],"sortBy":"Max","width":300}}"""))
        assertTrue(options.isShown && options.isTable && options.isRight && options.width != null)
        assertFalse(LegendOptions.of(JSONObject("""{"legend":{"showLegend":false}}""")).isShown)
        assertTrue(LegendOptions.of(JSONObject()).isShown)
    }

    @Test fun `thresholds for less than a value have the color of what is below`() {
        val clear = Color.Transparent
        // "Red below 20, orange below 40, fine below 80, then red."
        assertEquals(
            listOf(20.0 to Color.Red, 40.0 to Color.Yellow, 80.0 to Color.Red),
            thresholdLines(listOf(Double.NEGATIVE_INFINITY to Color.Red, 20.0 to Color.Yellow, 40.0 to clear, 80.0 to Color.Red)),
        )
        assertEquals(listOf(50.0 to Color.Red), thresholdLines(listOf(Double.NEGATIVE_INFINITY to clear, 50.0 to Color.Red)))
        assertEquals(listOf(50.0 to Color.Red), thresholdLines(listOf(Double.NEGATIVE_INFINITY to Color.Green, 50.0 to Color.Red)))
        assertEquals(emptyList<Pair<Double, Color>>(), thresholdLines(emptyList<Pair<Double, Color>>()))
    }

    @Test fun `an axis with soft and hard limits only grows as far as it has to`() {
        val options = ScaleOptions(min = 1.5, max = 6.0, softMin = 2.5, softMax = 5.0)
        fun ends(low: Double, high: Double, o: ScaleOptions = options) = valueScale(low, high, o).let { it.min to it.max }
        assertEquals(2.5 to 5.0, ends(3.4, 3.5))
        assertEquals(1.5 to 6.0, ends(0.0, 10.0))
        assertEquals(1.5 to 5.0, ends(0.0, 4.0))
        ends(2.0, 5.5).let { (low, high) -> assertTrue("$low $high", low in 1.5..2.0 && high in 5.5..6.0) }
        assertEquals(1.5 to 6.0, ends(3.4, 3.5, ScaleOptions(min = 1.5, max = 6.0)))
        assertEquals("a soft limit beyond the hard ones", 5.0 to 10.0, ends(50.0, 60.0, ScaleOptions(min = 5.0, max = 10.0, softMin = 40.0)))
        assertEquals(5.0 to 10.0, ends(1.0, 2.0, ScaleOptions(min = 5.0, max = 10.0, softMax = 3.0)))
        val log = ScaleOptions(ScaleKind.LOG, min = 0.01, max = 1e6, softMin = 1.0, softMax = 100.0)
        assertEquals(1.0, ends(3.0, 30.0, log).first, 1e-9)
        assertEquals(100.0, ends(3.0, 30.0, log).second, 1e-6)
        assertEquals(0.01, ends(0.0001, 1e9, log).first, 1e-9)
        assertEquals(1e6, ends(0.0001, 1e9, log).second, 1e-3)
    }

    @Test fun `trends need one table with ascending numbers`() {
        val rising = Frame(fields = listOf(numbers("x", 1, 2, 2, null, 5), numbers("y", 1, 2, 3, 4, 5)))
        assertEquals(listOf(1.0, 2.0, 2.0, 5.0), trendSource(show(listOf(rising)), null).series.single().points.x.toList())
        assertEquals(ChartProblem.SeveralFrames, trendSource(show(listOf(rising, rising)), null).problem)
        assertTrue(trendSource(show(listOf(Frame(fields = listOf(numbers("x", 2, 1), numbers("y", 1, 2))))), null).problem is ChartProblem.Unsorted)
        assertEquals(ChartProblem.NoNumbers, trendSource(show(listOf(rising)), "missing").problem)
        assertEquals(listOf("x"), trendSource(show(listOf(Frame(fields = listOf(numbers("x", 2, 1), numbers("y", 1, 2))))), "y").series.map { it.name })
    }

    private fun candles(options: String, vararg fields: Field): ChartSource = candleSource(show(listOf(Frame(fields = listOf(times(3)) + fields))), JSONObject(options), false)

    @Test fun `candles find their prices`() {
        val all = arrayOf(numbers("Open", 1, 2, 3), numbers("h", 4, 5, 6), numbers("min", 0, 1, 2), numbers("close", 2, 1, 3), numbers("volume", 10, 20, 30), numbers("other", 1, 1, 1))
        val c = candles("{}", *all).candles!!
        assertArrayEquals(doubleArrayOf(1.0, 2.0, 3.0), c.open, 0.0)
        assertArrayEquals(doubleArrayOf(4.0, 5.0, 6.0), c.high!!, 0.0)
        assertArrayEquals(doubleArrayOf(0.0, 1.0, 2.0), c.low!!, 0.0)
        assertArrayEquals(doubleArrayOf(10.0, 20.0, 30.0), c.volume!!, 0.0)
        assertTrue(c.color(0) == c.up && c.color(1) == c.down && c.color(2) == c.up)
        assertEquals(5, candles("{}", *all).series.size)
        assertTrue(candles("""{"includeAllFields":true}""", *all).series.any { it.name == "other" && it.isDrawn })
        assertNull(candles("""{"mode":"candles"}""", *all).candles!!.volume)
        assertFalse(candles("""{"mode":"volume"}""", *all).candles!!.hasPrice)
        assertArrayEquals(doubleArrayOf(1.0, 1.0, 1.0), candles("""{"fields":{"close":"other"}}""", *all).candles!!.close, 0.0)
        val byLast = candles("""{"colorStrategy":"close-close"}""", *all).candles!!
        assertTrue(byLast.color(0) == byLast.flat && byLast.color(1) == byLast.down && byLast.color(2) == byLast.up)
    }

    @Test fun `one price makes candles too`() {
        val c = candles("{}", numbers("price", 5, 6, 4)).candles!!
        assertArrayEquals(doubleArrayOf(6.0, 4.0, 4.0), c.close, 0.0)
        val close = candles("{}", numbers("close", 5, 6, 4)).candles!!
        assertArrayEquals(doubleArrayOf(5.0, 5.0, 6.0), close.open, 0.0)
        assertEquals(ChartProblem.NoNumbers, candles("{}", texts("a", "b", "c", "d")).problem)
        assertEquals(ChartProblem.NoTime, candleSource(show(listOf(Frame(fields = listOf(numbers("open", 1))))), JSONObject(), false).problem)
    }

    @Test fun `the look of empty configs is Grafana's`() {
        assertEquals(FieldConfig().custom.length(), 0)
        assertTrue(source(listOf(at(listOf(1), "a", 1))).series.single().color != Color.Unspecified)
    }
}
