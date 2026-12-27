package io.github.yogevm15.grafana.dashboard.panels.nodegraph

import kotlin.math.abs
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LayoutTest {
    private fun boxes(n: Int, r: Float = 40f, width: Float = 120f) = Boxes(FloatArray(n) { r }, FloatArray(n) { width }, FloatArray(n) { 40f })

    private fun place(n: Int, edges: List<Pair<Int, Int>>, kind: LayoutKind = LayoutKind.LAYERED, aspect: Float = 1.2f, before: Placement? = null, boxes: Boxes = boxes(n)) =
        place(boxes, edges.map { it.first }.toIntArray(), edges.map { it.second }.toIntArray(), kind, aspect, before)

    private fun assertApart(p: Placement, boxes: Boxes) {
        for (i in p.xs.indices) {
            assertTrue("$i is at ${p.xs[i]} ${p.ys[i]}", p.xs[i].isFinite() && p.ys[i].isFinite())
            for (j in 0 until i) {
                val dx = abs(p.xs[i] - p.xs[j])
                val dy = abs(p.ys[i] - p.ys[j])
                assertTrue("$i and $j", dx > boxes.radius[i] + boxes.radius[j] - 2 || dy > boxes.radius[i] + boxes.radius[j] - 2)
            }
        }
    }

    private fun random(n: Int, extra: Int, seed: Int = 1): List<Pair<Int, Int>> =
        Random(seed).let { r -> (1 until n).map { r.nextInt(it) to it } + List(extra) { r.nextInt(n) to r.nextInt(n) } }

    @Test fun `edges go along the layers`() {
        val p = place(4, listOf(0 to 1, 0 to 2, 1 to 3, 2 to 3, 0 to 3), aspect = 3f)
        assertEquals(Flow.RIGHT, p.flow)
        assertTrue(p.xs[0] < p.xs[1] && p.xs[1] == p.xs[2] && p.xs[2] < p.xs[3])
        // The edge over a layer has a bend in it.
        assertEquals(setOf(4), p.bends.keys)
        assertEquals(p.xs[1], p.bends.getValue(4)[0])
        assertEquals(Flow.DOWN, place(5, (1..4).map { it - 1 to it }, aspect = 0.3f).flow)
    }

    @Test fun `a tree has no crossings`() {
        val edges = (1..14).map { (it - 1) / 2 to it }.shuffled(Random(3))
        val p = place(15, edges, aspect = 2f)
        val across = if (p.flow == Flow.RIGHT) p.ys else p.xs
        val along = if (p.flow == Flow.RIGHT) p.xs else p.ys
        for ((a, b) in edges) for ((c, d) in edges) if (along[a] == along[c] && across[a] < across[c]) assertTrue(across[b] <= across[d])
    }

    @Test fun `circles, loops and doubles are fine`() {
        val edges = listOf(0 to 1, 1 to 2, 2 to 0, 1 to 1, 0 to 1, 1 to 0, 3 to 4, 4 to 3, 5 to 5)
        for (kind in LayoutKind.entries) assertApart(place(8, edges, kind), boxes(8))
    }

    @Test fun `always the same, and apart`() {
        for (kind in LayoutKind.entries) for (n in listOf(1, 2, 30, 200)) {
            val edges = random(n, n / 2)
            val p = place(n, edges, kind)
            assertApart(p, boxes(n))
            assertArrayEquals(p.xs, place(n, edges, kind).xs, 0f)
            assertArrayEquals(p.ys, place(n, edges, kind).ys, 0f)
        }
    }

    @Test fun `many nodes and edges don't take long`() {
        val start = System.nanoTime()
        for (kind in LayoutKind.entries) assertApart(place(600, random(600, 4000), kind), boxes(600))
        assertApart(place(500, (1 until 500).map { it - 1 to it } + random(500, 1000)), boxes(500))
        assertTrue("${(System.nanoTime() - start) / 1e9} s", System.nanoTime() - start < 20e9)
    }

    @Test fun `a hub doesn't get one endless layer`() {
        assertEquals(Flow.NONE, place(80, (1 until 80).map { 0 to it }).flow)
        val p = place(80, (3 until 80).map { it % 3 to it } + listOf(0 to 1, 0 to 2), aspect = 1f)
        assertTrue((if (p.flow == Flow.RIGHT) p.xs else p.ys).distinct().size > 3)
        val size = maxOf(p.xs.max() - p.xs.min(), p.ys.max() - p.ys.min())
        assertTrue("$size", size < 6000)
    }

    @Test fun `parts are put beside each other`() {
        val p = place(9, listOf(0 to 1, 1 to 2, 3 to 4, 5 to 6))
        assertApart(p, boxes(9))
        assertTrue(p.xs.max() - p.xs.min() < 1500 && p.ys.max() - p.ys.min() < 1200)
    }

    @Test fun `a new node leaves the others about where they were`() {
        val edges = random(20, 4)
        for (kind in listOf(LayoutKind.LAYERED, LayoutKind.FORCE)) {
            val before = place(20, edges, kind)
            val old = Placement(before.xs + Float.NaN, before.ys + Float.NaN, flow = before.flow)
            val after = place(21, edges + (3 to 20), kind, before = old)
            assertEquals(before.flow, after.flow)
            assertApart(after, boxes(21))
        }
    }

    @Test fun `lanes keep edges of the same nodes apart`() {
        fun edge(a: Int, b: Int) = GraphEdge("", a, b)
        assertArrayEquals(floatArrayOf(-0.5f, 0f, 0.5f), lanesOf(listOf(edge(0, 1), edge(1, 2), edge(1, 0))), 0f)
    }
}
