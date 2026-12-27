package io.github.yogevm15.grafana.dashboard.panels.category

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot

private const val STAGGER = 0.35f
private const val MAX_MOVING = 1500

/**
 * Numbers on their way from what was drawn before to what is now, some for each mark. Marks are told apart by their key,
 * so one that stays moves, wherever it is in the new data. Read [at] only while drawing.
 */
internal class Motion(private val keys: List<Any>, private val from: FloatArray, private val to: FloatArray, private val isFirst: Boolean) {
    private val stride = if (keys.isEmpty()) 1 else to.size / keys.size
    private val isStill = keys.size > MAX_MOVING || from.contentEquals(to)
    private val progress = Animatable(if (isStill) 1f else 0f)

    /** How far it is, for things that fade in. */
    val done: Float get() = progress.value

    fun at(mark: Int, part: Int): Float {
        val i = mark * stride + part
        val p = progress.value
        if (p >= 1f) return to[i]
        // The first time they start one after the other.
        val own = if (isFirst) ((p * (1 + STAGGER) - STAGGER * mark / keys.size).coerceIn(0f, 1f)) else p
        return from[i] + (to[i] - from[i]) * FastOutSlowInEasing.transform(own)
    }

    suspend fun run() {
        if (!isStill) progress.animateTo(1f, tween(if (isFirst) 650 else 400, easing = LinearEasing))
    }

    /** From here to [next]. A mark that's new comes from [start]. */
    fun to(keys: List<Any>, start: FloatArray, next: FloatArray): Motion {
        if (keys.size > MAX_MOVING || this.keys.size > MAX_MOVING) return Motion(keys, next, next, false)
        val known = HashMap<Any, Int>(this.keys.size * 2)
        this.keys.forEachIndexed { i, key -> known[key] = i }
        val from = start.copyOf()
        keys.forEachIndexed { i, key -> known[key]?.let { old -> for (part in 0 until stride) from[i * stride + part] = at(old, part) } }
        return Motion(keys, from, next, false)
    }
}

/** [keys], [start] and [to] have to be the same objects as long as nothing changes. */
@Composable
internal fun rememberMotion(keys: List<Any>, start: FloatArray, to: FloatArray): Motion {
    // Saved, so that coming back to a panel doesn't start it all over.
    var hasAppeared by rememberSaveable { mutableStateOf(false) }
    val last = remember { arrayOfNulls<Motion>(1) }
    val motion = remember(keys, to) {
        Snapshot.withoutReadObservation { last[0]?.to(keys, start, to) ?: Motion(keys, if (hasAppeared) to else start, to, true) }.also { last[0] = it }
    }
    LaunchedEffect(motion) {
        hasAppeared = true
        motion.run()
    }
    return motion
}
