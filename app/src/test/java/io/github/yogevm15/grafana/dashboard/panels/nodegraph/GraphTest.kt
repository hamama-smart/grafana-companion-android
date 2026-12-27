package io.github.yogevm15.grafana.dashboard.panels.nodegraph

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import io.github.yogevm15.grafana.dashboard.Graphs
import io.github.yogevm15.grafana.dashboard.field.formatNumber
import io.github.yogevm15.grafana.dashboard.field.namedColor
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.numbers
import io.github.yogevm15.grafana.dashboard.panel
import io.github.yogevm15.grafana.dashboard.props
import io.github.yogevm15.grafana.dashboard.texts
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GraphTest {
    private fun graph(frames: List<Frame>, options: String = "{}"): Graph? = panel("nodeGraph", options).let { graphOf(props(it, frames, isDark = true).frames, JSONObject(options), true) }

    @Test fun `nodes have values, rings and details`() {
        val g = graph(Graphs.shop())!!
        assertEquals(11, g.nodes.size)
        assertEquals(13, g.edges.size)
        assertEquals(listOf("Success", "Errors"), g.arcs.map { it.name })
        assertEquals(namedColor("green", true), g.arcs[0].color)
        val checkout = g.nodes[4]
        assertEquals("341 ms", checkout.main?.full)
        assertArrayEquals(floatArrayOf(0.82f, 0.18f), checkout.arcs, 0.001f)
        assertEquals(listOf("Average response time", "Requests", "Success", "Errors", "zone"), checkout.details().map { it.name })
        assertEquals("18%", checkout.details()[3].value)
        assertEquals("/d/svc?var-s=checkout-service", checkout.links().single().url)
        assertNull(g.nodes[0].main)
        assertEquals(false, g.nodes[7].isInstrumented)
    }

    @Test fun `options set units and colors`() {
        val options = """{"nodes":{"mainStatUnit":"s","arcs":[{"field":"arc__errors","color":"purple"},{"field":"share","color":"#ff0000"}]},"edges":{"mainStatUnit":"bytes"}}"""
        val frames = Graphs.shop()
        val g = graph(listOf(frames[0].copy(fields = frames[0].fields + numbers("share", *Array(11) { 0.25 })), frames[1]), options)!!
        assertEquals("12.4 s", g.nodes[3].main?.full)
        assertEquals("3 B", g.edges[0].main)
        assertEquals(namedColor("purple", true), g.arcs[1].color)
        assertEquals(ArcPart("share", Color.Red).color, g.arcs[2].color)
    }

    @Test fun `nodes are made from edges`() {
        val g = graph(Graphs.edgesOnly())!!
        assertEquals(listOf("10.0.0.1", "10.0.0.7", "10.0.0.2", "10.0.0.3", "10.0.0.9", "10.0.0.8"), g.nodes.map { it.title })
        // What arrives is added up.
        assertEquals("2.50 hours", g.nodes[1].main?.full)
        assertNull(g.nodes[0].main)
    }

    @Test fun `odd data`() {
        val g = graph(Graphs.odd())!!
        assertEquals(listOf("a", "b", "c", "d", "alone", "x", "y", "ghost"), g.nodes.map { it.id })
        assertEquals("c", g.nodes[2].title)
        assertEquals("Delta", g.nodes[3].title)
        assertNull(g.nodes[1].main)
        assertEquals(11, g.edges.size)
        assertNull(graph(listOf(Frame(fields = listOf(numbers("a", 1))))))
        assertNull(graph(emptyList()))
        assertNull(graph(listOf(Frame("nodes", fields = listOf(texts("id"))), Frame("edges"))))
        assertEquals(Offset(5f, -3f), graph(listOf(Frame(fields = listOf(texts("id", "a"), numbers("fixedX", 5), numbers("fixedY", -3)))))!!.nodes[0].fixed)
    }

    @Test fun `numbers can be ids and colors`() {
        val g = graph(Graphs.colored())!!
        assertEquals(14, g.nodes.size)
        assertEquals("13", g.nodes[13].id)
        assertTrue(g.nodes[0].color != g.nodes[13].color)
        assertEquals("0%", g.colors?.low)
        assertEquals("100%", g.colors?.high)
    }

    @Test fun `counts become parts of a ring`() {
        val g = graph(listOf(Frame(fields = listOf(texts("id", "a"), numbers("arc__ok", 30), numbers("arc__bad", 10)))))!!
        assertArrayEquals(floatArrayOf(0.75f, 0.25f), g.nodes[0].arcs, 0.001f)
        assertEquals(listOf("ok", "bad"), g.arcs.map { it.name })
    }

    @Test fun `values get shorter without changing their size`() {
        fun ways(value: Double, unit: String) = waysToWrite(formatNumber(value, unit))
        assertEquals(listOf("1.24K req/s", "1.24K", "1.2K"), ways(1244.0, "reqps"))
        assertEquals(listOf("4.70 ms", "4.70ms", "4.7ms"), ways(4.7, "ms"))
        assertEquals(listOf("2.50 hours", "2.50h", "2.5h"), ways(9e6, "ms"))
        assertEquals(listOf("48.2 r/sec", "48.2", "48"), ways(48.2, "r/sec"))
        assertEquals(listOf("12.4 ms/r", "12.4ms", "12ms"), ways(12.4, "ms/r"))
        assertEquals(listOf("1.50 MiB/s", "1.50MiB", "1.5MiB"), ways(1.5 * 1024 * 1024, "binBps"))
        assertEquals(listOf("2 mFLOPS"), ways(0.002, "flops"))
        assertEquals(listOf("0.0245"), ways(0.0245, "none"))
    }

    @Test fun `too many nodes leave the least connected ones out`() {
        val g = graph(Graphs.random(400, 2))!!
        val kept = g.most(50)
        assertEquals(50, kept.size)
        assertTrue(g.weights.indices.maxBy { g.weights[it] } in kept)
        val small = g.only(kept)
        // All of them belong together.
        assertEquals(1, partsOf(Boxes(FloatArray(50), FloatArray(50), FloatArray(50)), IntArray(small.edges.size) { small.edges[it].from }, IntArray(small.edges.size) { small.edges[it].to }).size)
        val near = kept.first { i -> g.neighbours(i).any { it !in kept } }
        assertTrue(g.most(50, setOf(g.nodes[near].id)).containsAll(g.neighbours(near)))
    }
}
