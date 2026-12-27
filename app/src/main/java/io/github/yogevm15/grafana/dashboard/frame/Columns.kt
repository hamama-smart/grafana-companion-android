package io.github.yogevm15.grafana.dashboard.frame

import java.util.BitSet

// Answers can hold hundreds of thousands of values. These keep them without an object for each.

/** Doubles, or null where [missing] says so. */
internal class NumberColumn(val array: DoubleArray, private val missing: BitSet? = null) : AbstractList<Any?>(), RandomAccess {
    override val size: Int get() = array.size
    override fun get(index: Int): Any? = if (missing?.get(index) == true) null else array[index]

    fun withNaN(): DoubleArray = if (missing == null || missing.isEmpty) array else DoubleArray(size) { if (missing.get(it)) Double.NaN else array[it] }

    fun toTimes() = TimeColumn(LongArray(size) { array[it].toLong() }, missing)

    /** A copy of [rows] values, with [special] ones put in: JSON has no way to write NaN and infinity. */
    fun with(rows: Int, special: List<Pair<Double, IntArray>>): NumberColumn {
        if (rows == size && special.isEmpty()) return this
        val values = array.copyOf(rows)
        val gaps = (missing?.clone() as? BitSet) ?: BitSet()
        if (rows > size) gaps.set(size, rows)
        for ((value, at) in special) for (i in at) if (i in 0 until rows) {
            values[i] = value
            gaps.clear(i)
        }
        return NumberColumn(values, gaps.takeUnless { it.isEmpty })
    }

    companion object {
        inline fun of(size: Int, value: (Int) -> Double?): NumberColumn {
            val gaps = BitSet()
            val array = DoubleArray(size) { i -> value(i) ?: 0.0.also { gaps.set(i) } }
            return NumberColumn(array, gaps.takeUnless { it.isEmpty })
        }
    }
}

/** Times in ms, or null where [missing] says so. */
internal class TimeColumn(val array: LongArray, private val missing: BitSet? = null) : AbstractList<Any?>(), RandomAccess {
    override val size: Int get() = array.size
    override fun get(index: Int): Any? = if (missing?.get(index) == true) null else array[index]

    fun withZeros(): LongArray = if (missing == null || missing.isEmpty) array else LongArray(size) { if (missing.get(it)) 0 else array[it] }
}
