package io.github.yogevm15.grafana.dashboard.panels.trace

import io.github.yogevm15.grafana.dashboard.field.DisplayField
import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.field.DisplayValue
import io.github.yogevm15.grafana.dashboard.field.textOf
import io.github.yogevm15.grafana.dashboard.frame.FieldType

/**
 * What a program spent its time or memory on: a tree of calls, written as Grafana's nested sets, where each row is followed by those
 * one level deeper that it called. Values of a second run, to compare with, are part of [total] and [self].
 */
internal class Profile(
    /** The functions, each once. [label] is an index into them. */
    val names: List<String>,
    val label: IntArray, val level: IntArray, val total: DoubleArray, val self: DoubleArray,
    /** Those of the second run alone. */
    val totalRight: DoubleArray?, val selfRight: DoubleArray?,
    val unit: String?,
    private val display: (Any?) -> DisplayValue,
) {
    val size: Int get() = label.size
    val isDiff: Boolean get() = totalRight != null
    /** The row that called each row, or -1. */
    val parent = IntArray(size)
    /** The whole profile. */
    val sum: Double
    val sumRight: Double
    val functions: List<Function> by lazy(LazyThreadSafetyMode.PUBLICATION) { functionsOf(this) }

    init {
        val open = IntArray(size + 1)
        var depth = 0
        var all = 0.0
        var right = 0.0
        for (i in 0 until size) {
            while (depth > 0 && level[open[depth - 1]] >= level[i]) depth--
            parent[i] = if (depth == 0) -1 else open[depth - 1]
            if (depth == 0) {
                all += total[i]
                right += totalRight?.get(i) ?: 0.0
            }
            open[depth++] = i
        }
        sum = all
        sumRight = right
    }

    fun text(value: Double): String = display(value).full

    /** The part of [value] in all of the run it's from, in percent. */
    fun share(value: Double, right: Double = 0.0): Pair<Double, Double> =
        percent(value - right, sum - sumRight) to percent(right, sumRight)

    private fun percent(value: Double, of: Double) = if (of > 0) value / of * 100 else 0.0

    companion object {
        /** Null when it isn't a profile. */
        fun of(frame: DisplayFrame): Profile? {
            fun column(name: String): DisplayField? = frame.fields.firstOrNull { it.field.name == name }
            fun numbers(name: String) = column(name)?.takeIf { it.type == FieldType.NUMBER }?.field?.numbers
            val labels = column("label")?.field ?: return null
            val levels = numbers("level") ?: return null
            val value = column("value") ?: return null
            val totals = numbers("value") ?: return null
            val selves = numbers("self") ?: return null
            val totalsRight = numbers("valueRight")
            val selvesRight = numbers("selfRight").takeIf { totalsRight != null }
            val ids = HashMap<String, Int>()
            val names = ArrayList<String>()
            val label = IntArray(frame.rows) { i -> textOf(labels.values.getOrNull(i)).let { name -> ids.getOrPut(name) { names += name; names.lastIndex } } }
            fun DoubleArray?.at(i: Int) = this?.getOrNull(i)?.takeIf { it.isFinite() && it > 0 } ?: 0.0
            val rows = label.size
            return Profile(
                names, label, IntArray(rows) { levels.at(it).toInt() },
                DoubleArray(rows) { totals.at(it) + totalsRight.at(it) }, DoubleArray(rows) { selves.at(it) + selvesRight.at(it) },
                totalsRight?.let { right -> DoubleArray(rows) { right.at(it) } }, totalsRight?.let { DoubleArray(rows) { selvesRight.at(it) } },
                value.config.unit, value.display,
            )
        }
    }
}

/**
 * Blocks to draw, row by row and from the left to the right in each: those of row r are at [rows]`[r]` until `[r + 1]`. All numbers are
 * in the unit of the profile, and the widest row starts at 0.
 */
internal class Flame(
    val rows: IntArray, val label: IntArray, val start: DoubleArray, val total: DoubleArray, val self: DoubleArray,
    val totalRight: DoubleArray?, val selfRight: DoubleArray?,
    /** The block it hangs on: the caller, or in the upper half of [around] the one that is called. */
    val parent: IntArray,
    /** Calls that only pass on what they get, left out below a block. */
    val hidden: Array<IntArray?>,
    val sum: Double,
    /** The row of the function that [around] is about. */
    val middle: Int = 0,
) {
    val size: Int get() = label.size
    val height: Int get() = rows.size - 1
    fun rowOf(block: Int): Int = rows.binarySearch(block).let { if (it < 0) -it - 2 else it }
    fun right(block: Int) = totalRight?.get(block) ?: 0.0
    fun end(block: Int) = start[block] + total[block]

    /** The first block of a row that ends behind [at]. */
    fun firstBehind(row: Int, at: Double): Int {
        var low = rows[row]
        var high = rows[row + 1]
        while (low < high) {
            val middle = (low + high) ushr 1
            if (end(middle) > at) high = middle else low = middle + 1
        }
        return low
    }

    /** The block at a place, or null where there's nothing. */
    fun blockAt(row: Int, at: Double): Int? {
        if (row !in 0 until height) return null
        return firstBehind(row, at).takeIf { it < rows[row + 1] && start[it] <= at }
    }

    /** Whether a block, or a call that is left out below it, is one of the [functions]. */
    fun isOneOf(block: Int, functions: BooleanArray): Boolean = functions[label[block]] || hidden[block]?.any { functions[it] } == true

    /** How to find a block again in another [Flame] made from newer data. */
    fun pathOf(block: Int, names: List<String>): List<Int> = generateSequence(block) { parent[it].takeIf { p -> p >= 0 } }
        .map { names[label[it]].hashCode() }.toList().asReversed()

    fun find(path: List<Int>, names: List<String>): Int? {
        if (path.isEmpty() || size == 0) return null
        val wanted = path.toIntArray()
        return (0 until size).firstOrNull { block ->
            names[label[block]].hashCode() == wanted.last() && pathOf(block, names).toIntArray().contentEquals(wanted)
        }
    }
}

/** A chain of calls is one block when what is called takes at least this part of its caller. */
private const val SAME = 0.99

/** The profile from its start to the last call. Calls of the same function from the same place are one block. */
internal fun flameOf(profile: Profile, hidesChains: Boolean): Flame {
    val tree = Tree(profile)
    val of = IntArray(profile.size)
    for (i in 0 until profile.size) {
        val parent = profile.parent[i]
        of[i] = tree.add(if (parent < 0) -1 else of[parent], profile.label[i], i)
    }
    return if (hidesChains) tree.withoutChains().toFlame() else tree.toFlame()
}

/** What called a function, above it, and what it called, below. */
internal fun flameAround(profile: Profile, label: Int): Flame {
    val callees = Tree(profile)
    val callers = Tree(profile)
    val of = IntArray(profile.size) { -1 }
    for (i in 0 until profile.size) {
        val parent = profile.parent[i]
        val above = if (parent < 0) -1 else of[parent]
        if (above >= 0) {
            of[i] = callees.add(above, profile.label[i], i)
        } else if (profile.label[i] == label) {
            // Those it calls itself are part of this.
            of[i] = callees.add(-1, label, i)
            var at = callers.add(-1, label, i)
            var caller = parent
            while (caller >= 0) {
                at = callers.add(at, profile.label[caller], i)
                caller = profile.parent[caller]
            }
        }
    }
    val below = callees.toFlame()
    val above = callers.toFlame()
    if (above.height <= 1) return below
    // The callers are upside down: the one that is furthest away comes first.
    val upper = (above.height - 1 downTo 1).flatMap { row -> above.rows[row] until above.rows[row + 1] }.toIntArray()
    val place = IntArray(above.size).also { place -> upper.forEachIndexed { i, block -> place[block] = i } }
    place[0] = upper.size
    val rows = IntArray(above.height + below.height)
    for (row in 1 until above.height) rows[row] = rows[row - 1] + above.rows[above.height - row + 1] - above.rows[above.height - row]
    for (row in 1..below.height) rows[above.height - 1 + row] = upper.size + below.rows[row]
    fun join(a: DoubleArray, b: DoubleArray) = DoubleArray(upper.size + b.size) { if (it < upper.size) a[upper[it]] else b[it - upper.size] }
    return Flame(
        rows, IntArray(upper.size + below.size) { if (it < upper.size) above.label[upper[it]] else below.label[it - upper.size] },
        join(above.start, below.start), join(above.total, below.total), join(DoubleArray(above.size), below.self),
        below.totalRight?.let { join(above.totalRight!!, it) }, below.selfRight?.let { join(DoubleArray(above.size), it) },
        IntArray(upper.size + below.size) { i ->
            if (i < upper.size) place[above.parent[upper[i]]] else below.parent[i - upper.size].let { if (it < 0) -1 else it + upper.size }
        },
        arrayOfNulls(upper.size + below.size), below.sum, middle = above.height - 1,
    )
}

/** Adds rows of a [profile] up to a tree in which a function is called only once from the same place. */
private class Tree(private val profile: Profile) {
    private val places = HashMap<Long, Int>()
    private val parent = Ints()
    private val label = Ints()
    private val total = Doubles()
    private val self = Doubles()
    private val totalRight = Doubles()
    private val selfRight = Doubles()
    private var hidden: Array<IntArray?>? = null

    /** Adds the values of a [row] to the block of [label] below [parent]. */
    fun add(parent: Int, label: Int, row: Int): Int {
        val at = places.getOrPut((parent + 1L) shl 32 or label.toLong()) { new(parent, label) }
        total[at] += profile.total[row]
        self[at] += profile.self[row]
        totalRight[at] += profile.totalRight?.get(row) ?: 0.0
        selfRight[at] += profile.selfRight?.get(row) ?: 0.0
        return at
    }

    private fun new(parent: Int, label: Int): Int {
        this.parent.add(parent)
        total.add(0.0)
        self.add(0.0)
        totalRight.add(0.0)
        selfRight.add(0.0)
        return this.label.add(label)
    }

    fun withoutChains(): Tree {
        val children = IntArray(label.size)
        for (i in 0 until label.size) if (parent[i] >= 0) children[parent[i]]++
        val short = Tree(profile)
        val of = IntArray(label.size)
        val chains = HashMap<Int, ArrayList<Int>>()
        for (i in 0 until label.size) {
            val p = parent[i]
            if (p >= 0 && children[p] == 1 && total[i] > total[p] * SAME) {
                of[i] = of[p]
                chains.getOrPut(of[p]) { ArrayList() } += label[i]
                // What it takes itself is that of all of them.
                short.self[of[p]] += self[i]
                short.selfRight[of[p]] += selfRight[i]
            } else {
                of[i] = short.new(if (p < 0) -1 else of[p], label[i])
                short.total[of[i]] = total[i]
                short.totalRight[of[i]] = totalRight[i]
                short.self[of[i]] = self[i]
                short.selfRight[of[i]] = selfRight[i]
            }
        }
        short.hidden = Array(short.label.size) { chains[it]?.toIntArray() }
        return short
    }

    /** Puts the blocks into rows, in the order in which they first came up. */
    fun toFlame(): Flame {
        val size = label.size
        val level = IntArray(size)
        for (i in 0 until size) level[i] = if (parent[i] < 0) 0 else level[parent[i]] + 1
        val rows = IntArray((level.maxOrNull() ?: -1) + 2)
        for (l in level) rows[l + 1]++
        for (row in 1 until rows.size) rows[row] += rows[row - 1]

        // Within a row, blocks stand in the order of those above them. Children keep the order they were added in.
        val first = IntArray(size + 1) { -1 }
        val next = IntArray(size) { -1 }
        for (i in size - 1 downTo 0) {
            next[i] = first[parent[i] + 1]
            first[parent[i] + 1] = i
        }
        val order = IntArray(size)
        val place = IntArray(size)
        val start = DoubleArray(size)
        var filled = 0
        fun line(parent: Int, from: Double) {
            var at = from
            var child = first[parent + 1]
            while (child >= 0) {
                place[child] = filled
                order[filled] = child
                start[filled++] = at
                at += total[child]
                child = next[child]
            }
        }
        line(-1, 0.0)
        var done = 0
        while (done < filled) line(order[done], start[done++])
        fun sorted(values: Doubles) = DoubleArray(size) { values[order[it]] }
        val isDiff = profile.isDiff
        return Flame(
            rows, IntArray(size) { label[order[it]] }, start, sorted(total), sorted(self), if (isDiff) sorted(totalRight) else null,
            if (isDiff) sorted(selfRight) else null, IntArray(size) { i -> parent[order[i]].let { if (it < 0) -1 else place[it] } },
            Array(size) { hidden?.get(order[it]) }, (0 until size).sumOf { if (parent[it] < 0) total[it] else 0.0 },
        )
    }
}

private class Ints {
    private var values = IntArray(256)
    var size = 0
        private set

    operator fun get(at: Int) = values[at]
    fun add(value: Int): Int {
        if (size == values.size) values = values.copyOf(size * 2)
        values[size] = value
        return size++
    }
}

private class Doubles {
    private var values = DoubleArray(256)
    private var size = 0

    operator fun get(at: Int) = values[at]
    operator fun set(at: Int, value: Double) { values[at] = value }
    fun add(value: Double) {
        if (size == values.size) values = values.copyOf(size * 2)
        values[size++] = value
    }
}

/** A function, wherever it's called from. */
internal class Function(val label: Int, val self: Double, val total: Double, val totalRight: Double)

/** All functions. What it takes when it calls itself isn't counted twice. */
private fun functionsOf(profile: Profile): List<Function> {
    val count = profile.names.size
    val self = DoubleArray(count)
    val total = DoubleArray(count)
    val right = DoubleArray(count)
    val open = IntArray(count)
    val stack = IntArray(profile.size)
    var depth = 0
    for (i in 0 until profile.size) {
        while (depth > 0 && stack[depth - 1] != profile.parent[i]) open[profile.label[stack[--depth]]]--
        val label = profile.label[i]
        self[label] += profile.self[i]
        if (open[label]++ == 0) {
            total[label] += profile.total[i]
            right[label] += profile.totalRight?.get(i) ?: 0.0
        }
        stack[depth++] = i
    }
    return List(count) { Function(it, self[it], total[it], right[it]) }
}

/** Which functions a search finds: words that all have to be there, and with commas, one or the other. */
internal fun search(names: List<String>, query: String): BooleanArray? {
    val terms = query.split(',').map { term -> term.trim().split(' ').filter { it.isNotEmpty() } }.filter { it.isNotEmpty() }
    if (terms.isEmpty()) return null
    return BooleanArray(names.size) { i -> terms.any { words -> words.all { names[i].contains(it, ignoreCase = true) } } }
}

/** How much of the profile goes into the [found] functions and all they call. */
internal fun valueOf(profile: Profile, found: BooleanArray): Double {
    val inside = BooleanArray(profile.size)
    var sum = 0.0
    for (i in 0 until profile.size) {
        val parent = profile.parent[i]
        val isBelow = parent >= 0 && inside[parent]
        inside[i] = isBelow || found[profile.label[i]]
        if (inside[i] && !isBelow) sum += profile.total[i]
    }
    return sum
}
