package io.github.yogevm15.grafana.dashboard.panels.nodegraph

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.sqrt

private const val SWEEPS = 16
private const val MAX_BENDS = 12_000

/**
 * Nodes in layers, so that edges go from one to a later one: Sugiyama's way. Edges against the flow are turned around first, those over
 * several layers get a point in each one between, then the order in each layer is changed until few edges cross, and at last everything
 * moves to where its neighbours are. Twice: with the layers from left to right, and from top to bottom.
 */
internal fun layered(part: Part, before: Placement?): List<Placement> {
    val layers = Layers(part, before)
    return listOf(layers.place(Flow.RIGHT), layers.place(Flow.DOWN))
}

private class Layers(private val part: Part, before: Placement?) {
    private val n = part.nodes.size
    /** Each pair of nodes once, in the direction of the flow. */
    private val from: IntArray
    private val to: IntArray
    /** For each edge of the part the pair it belongs to, -1 for a loop. */
    private val pairOf = IntArray(part.from.size) { -1 }
    private val rank: IntArray
    /** The nodes and bends of each pair, from its first to its last end. */
    private val chains: List<IntArray>
    /** The layer of each node and, behind them, of each bend. */
    private val level: IntArray
    private var order: List<IntArray>
    private val place: IntArray
    private val above: Array<IntArray>
    private val below: Array<IntArray>

    init {
        val isTurned = turned()
        val pairs = LinkedHashMap<Long, Int>()
        for (e in part.from.indices) {
            val a = if (isTurned[e]) part.to[e] else part.from[e]
            val b = if (isTurned[e]) part.from[e] else part.to[e]
            if (a != b) pairOf[e] = pairs.getOrPut(a.toLong() * n + b) { pairs.size }
        }
        from = IntArray(pairs.size)
        to = IntArray(pairs.size)
        pairs.forEach { (key, i) -> from[i] = (key / n).toInt(); to[i] = (key % n).toInt() }
        rank = ranks()

        val levels = ArrayList<Int>(n * 2)
        rank.forEach { levels += it }
        // The shortest ones first, if there are too many bends for all.
        var room = MAX_BENDS
        val hasBends = BooleanArray(from.size)
        for (p in from.indices.sortedBy { rank[to[it]] - rank[from[it]] }) {
            room -= rank[to[p]] - rank[from[p]] - 1
            if (room >= 0) hasBends[p] = true
        }
        chains = from.indices.map { p ->
            val a = rank[from[p]]
            val b = rank[to[p]]
            if (!hasBends[p]) return@map intArrayOf(from[p], to[p])
            IntArray(b - a + 1) { i -> if (i == 0) from[p] else if (i == b - a) to[p] else (levels.size).also { levels += a + i } }
        }
        level = levels.toIntArray()
        val up = Array(level.size) { ArrayList<Int>(2) }
        val down = Array(level.size) { ArrayList<Int>(2) }
        for (chain in chains) for (i in 1 until chain.size) if (level[chain[i]] == level[chain[i - 1]] + 1) {
            up[chain[i]] += chain[i - 1]
            down[chain[i - 1]] += chain[i]
        }
        above = Array(level.size) { up[it].toIntArray() }
        below = Array(level.size) { down[it].toIntArray() }
        place = IntArray(level.size)
        order = firstOrder(before)
        number()
        uncross()
    }

    /** Edges that would close a circle. */
    private fun turned(): BooleanArray {
        val out = Array(n) { ArrayList<Int>() }
        val arriving = IntArray(n)
        for (e in part.from.indices) if (part.from[e] != part.to[e]) { out[part.from[e]] += e; arriving[part.to[e]]++ }
        val result = BooleanArray(part.from.size)
        val state = ByteArray(n)
        val at = IntArray(n)
        val stack = IntArray(n)
        for (start in (0 until n).sortedWith(compareBy({ arriving[it] > 0 }, { arriving[it] - out[it].size }))) {
            if (state[start] != 0.toByte()) continue
            var depth = 0
            stack[0] = start
            state[start] = 1
            while (depth >= 0) {
                val node = stack[depth]
                if (at[node] == out[node].size) { state[node] = 2; depth--; continue }
                val e = out[node][at[node]++]
                val next = part.to[e]
                if (state[next] == 1.toByte()) result[e] = true
                else if (state[next] == 0.toByte()) { state[next] = 1; stack[++depth] = next }
            }
        }
        return result
    }

    private fun ranks(): IntArray {
        val out = Array(n) { ArrayList<Int>() }
        val into = Array(n) { ArrayList<Int>() }
        for (p in from.indices) { out[from[p]] += to[p]; into[to[p]] += from[p] }
        val result = IntArray(n)
        val open = IntArray(n) { into[it].size }
        val sorted = ArrayList<Int>(n)
        (0 until n).filterTo(sorted) { open[it] == 0 }
        var i = 0
        while (i < sorted.size) {
            val node = sorted[i++]
            for (next in out[node]) { result[next] = max(result[next], result[node] + 1); if (--open[next] == 0) sorted += next }
        }
        // Closer to where most of its edges go.
        for (node in sorted.asReversed()) if (out[node].size > into[node].size) result[node] = out[node].minOf { result[it] } - 1
        val first = result.min()
        for (node in 0 until n) result[node] -= first
        return split(result, out)
    }

    /** Dozens of nodes in one layer, such as all that one calls, become several layers. */
    private fun split(ranks: IntArray, out: Array<ArrayList<Int>>): IntArray {
        val most = max(8, ceil(2 * sqrt(n.toDouble())).toInt())
        val result = IntArray(n)
        var next = 0
        (0 until n).groupBy { ranks[it] }.toSortedMap().values.forEach { nodes ->
            val count = (nodes.size + most - 1) / most
            // Those that lead on are last, closest to what comes next.
            val sorted = if (count == 1) nodes else nodes.sortedBy { out[it].isNotEmpty() }
            sorted.forEachIndexed { i, node -> result[node] = next + i * count / nodes.size }
            next += count
        }
        return result
    }

    private fun firstOrder(before: Placement?): List<IntArray> {
        val lines = List(level.max() + 1) { ArrayList<Int>() }
        val seen = BooleanArray(level.size)
        val stack = ArrayDeque<Int>()
        for (start in (0 until n).sortedBy { rank[it] }) {
            stack.addLast(start)
            while (stack.isNotEmpty()) {
                val v = stack.removeLast()
                if (seen[v]) continue
                seen[v] = true
                lines[level[v]] += v
                for (i in below[v].indices.reversed()) if (!seen[below[v][i]]) stack.addLast(below[v][i])
            }
        }
        if (before != null && before.flow != Flow.NONE) {
            // Bends are where they were between their ends.
            val across = if (before.flow == Flow.RIGHT) before.ys else before.xs
            val at = FloatArray(level.size) { if (it < n) across[it] else Float.NaN }
            for (chain in chains) for (i in 1 until chain.size - 1) at[chain[i]] = across[chain[0]] + (across[chain.last()] - across[chain[0]]) * i / (chain.size - 1)
            for (line in lines) {
                // New ones stay behind the one they came after.
                for (i in line.indices) if (at[line[i]].isNaN()) at[line[i]] = if (i == 0) Float.NEGATIVE_INFINITY else at[line[i - 1]]
                line.sortBy { at[it] }
            }
        }
        return lines.map { it.toIntArray() }
    }

    private fun number() = order.forEach { line -> line.forEachIndexed { i, v -> place[v] = i } }

    private fun uncross() {
        var fewest = crossings()
        var best = order.map { it.copyOf() }
        var idle = 0
        for (sweep in 0 until SWEEPS) {
            if (fewest == 0L || idle == 4) break
            val isDown = sweep % 2 == 0
            for (l in if (isDown) 1 until order.size else order.size - 2 downTo 0) {
                val line = order[l]
                val middle = DoubleArray(line.size) { i ->
                    val near = if (isDown) above[line[i]] else below[line[i]]
                    if (near.isEmpty()) i.toDouble() else near.sumOf { place[it] }.toDouble() / near.size
                }
                val sorted = line.indices.sortedBy { middle[it] }
                order[l].let { old -> val copy = old.copyOf(); sorted.forEachIndexed { i, from -> old[i] = copy[from] } }
                line.forEachIndexed { i, v -> place[v] = i }
            }
            if (level.size < 2000) swap()
            val now = crossings()
            if (now < fewest) { fewest = now; best = order.map { it.copyOf() }; idle = 0 } else idle++
        }
        order = best
        number()
    }

    /** Swaps those next to each other where that helps. */
    private fun swap() {
        for (line in order) for (i in 1 until line.size) {
            val a = line[i - 1]
            val b = line[i]
            if (crossed(above[a], above[b]) + crossed(below[a], below[b]) <= crossed(above[b], above[a]) + crossed(below[b], below[a])) continue
            line[i - 1] = b
            line[i] = a
            place[a] = i
            place[b] = i - 1
        }
    }

    /** How often edges to [a] and [b] cross when a is before b. */
    private fun crossed(a: IntArray, b: IntArray): Int {
        var count = 0
        for (x in a) for (y in b) if (place[x] > place[y]) count++
        return count
    }

    private fun crossings(): Long {
        var count = 0L
        for (l in 1 until order.size) {
            val size = order[l].size
            val tree = IntArray(size + 1)
            var total = 0
            for (v in order[l - 1]) {
                for (w in below[v]) { var i = place[w] + 1; var smaller = 0; while (i > 0) { smaller += tree[i]; i -= i and -i }; count += total - smaller }
                for (w in below[v]) { var i = place[w] + 1; while (i <= size) { tree[i]++; i += i and -i }; total++ }
            }
        }
        return count
    }

    fun place(flow: Flow): Placement {
        val boxes = part.boxes
        val isRight = flow == Flow.RIGHT
        /** The room something needs before and behind its middle, in its layer. */
        fun before(v: Int) = if (v >= n) GAP / 3 else if (isRight) boxes.radius[v] else boxes.side(v)
        fun behind(v: Int) = if (v >= n) GAP / 3 else if (isRight) boxes.below(v) else boxes.side(v)
        val across = DoubleArray(level.size)
        /** How far each is at least from the first of its layer. */
        val from = DoubleArray(level.size)
        for (line in order) {
            for (i in 1 until line.size) from[line[i]] = from[line[i - 1]] + behind(line[i - 1]) + before(line[i]) + if (line[i] >= n && line[i - 1] >= n) 0f else GAP
            val middle = from[line.last()] / 2
            for (v in line) across[v] = from[v] - middle
        }
        val rounds = if (level.size > 4000) 8 else 24
        repeat(rounds) { round ->
            val isLate = round >= rounds - 6
            val isDown = round % 2 == 0
            for (l in if (isDown) order.indices else order.indices.reversed()) {
                settle(order[l], from, across, if (isDown || isLate) above else null, if (!isDown || isLate) below else null)
            }
        }

        val along = FloatArray(order.size)
        val spread = across.max() - across.min()
        // Steep edges need a longer way.
        val gap = (60 + spread * 0.06).coerceAtMost(170.0).toFloat()
        for (l in 1 until order.size) {
            val last = order[l - 1].filter { it < n }
            val here = order[l].filter { it < n }
            along[l] = along[l - 1] + gap + if (isRight) max(
                (last.maxOfOrNull { boxes.radius[it] } ?: 0f) + (here.maxOfOrNull { boxes.radius[it] } ?: 0f),
                (last.maxOfOrNull { boxes.side(it) } ?: 0f) + (here.maxOfOrNull { boxes.side(it) } ?: 0f) - gap * 0.6f,
            ) else (last.maxOfOrNull { boxes.below(it) } ?: 0f) + (here.maxOfOrNull { boxes.radius[it] } ?: 0f)
        }
        val a = FloatArray(n) { along[level[it]] }
        val b = FloatArray(n) { across[it].toFloat() }
        val bends = HashMap<Int, FloatArray>()
        for (e in pairOf.indices) {
            val chain = chains[pairOf[e].takeIf { it >= 0 } ?: continue]
            if (chain.size < 3) continue
            val isAgainst = chain[0] != part.from[e]
            bends[e] = FloatArray((chain.size - 2) * 2) { i ->
                val v = chain[if (isAgainst) chain.size - 2 - i / 2 else i / 2 + 1]
                if ((i % 2 == 0) == isRight) along[level[v]] else across[v].toFloat()
            }
        }
        return if (isRight) Placement(a, b, bends, flow) else Placement(b, a, bends, flow)
    }

    /**
     * Moves everything in a layer as close as possible to the middle of its neighbours, without changing the order or getting too close.
     * Long edges count more, so that they become straight.
     */
    private fun settle(line: IntArray, from: DoubleArray, across: DoubleArray, one: Array<IntArray>?, other: Array<IntArray>?) {
        // Those that would be in each other's way move together, to where that's best for all of them.
        val start = IntArray(line.size)
        val sum = DoubleArray(line.size)
        val weight = DoubleArray(line.size)
        var groups = 0
        for (i in line.indices) {
            val v = line[i]
            var s = 0.0
            var w = 0.0
            for (side in arrayOf(one, other)) for (u in side?.get(v) ?: continue) {
                val by = if (u >= n && v >= n) 8.0 else if (u >= n || v >= n) 2.0 else 1.0
                s += across[u] * by
                w += by
            }
            if (w == 0.0) { w = 0.05; s = across[v] * w }
            start[groups] = i
            sum[groups] = s - from[v] * w
            weight[groups] = w
            groups++
            while (groups > 1 && sum[groups - 2] / weight[groups - 2] >= sum[groups - 1] / weight[groups - 1]) {
                groups--
                sum[groups - 1] += sum[groups]
                weight[groups - 1] += weight[groups]
            }
        }
        for (g in 0 until groups) for (i in start[g] until if (g + 1 < groups) start[g + 1] else line.size) across[line[i]] = from[line[i]] + sum[g] / weight[g]
    }
}
