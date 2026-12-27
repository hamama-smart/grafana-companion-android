package io.github.yogevm15.grafana.dashboard.panels.stat

import android.animation.ValueAnimator
import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import io.github.yogevm15.grafana.dashboard.field.ReducedValue
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.model.ValueMapping
import java.util.Locale

/**
 * The way from the last values to the new ones: numbers count, bars and arcs move. Read it while drawing only,
 * so nothing is built again for a frame.
 */
@Stable
internal class ValueMotion(private val values: List<ReducedValue>, private val ends: FloatArray, last: ValueMotion?, grow: Boolean) {
    private val progress = Animatable(0f)
    private val previous = values.mapIndexed { i, v -> last?.takeIf { it.values.getOrNull(i)?.title == v.title } }
    private val starts = FloatArray(ends.size) { i -> previous[i]?.fraction(i) ?: if (grow) 0f else ends[i] }
    private val texts = values.mapIndexed { i, v ->
        // Counting from 999 KB to 1.1 MB would go backwards.
        previous[i]?.takeIf { it.values[i].value.let { p -> p.prefix == v.value.prefix && p.suffix == v.value.suffix } }?.text(i) ?: v.text
    }
    private val isFirst = grow && last == null

    fun fraction(i: Int): Float = starts[i] + (ends[i] - starts[i]) * progress.value
    fun text(i: Int): String = countBetween(texts[i], values[i].text, progress.value)

    /** Goes from 0 to 1 once, when the panel is first seen. */
    val reveal: Float get() = if (isFirst) progress.value else 1f

    suspend fun run(isRapid: Boolean) {
        if (ValueAnimator.areAnimatorsEnabled() && !isRapid) progress.animateTo(1f, tween(700, easing = Decelerate)) else progress.snapTo(1f)
    }
}

private const val RAPID_MS = 2000L
private val Decelerate = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)

/** The text to show. A missing value is a dash, unless a mapping says to show nothing. */
internal val ReducedValue.text: String get() = value.text.ifBlank { if (isMissing) "–" else "" }

private val ReducedValue.isMissing: Boolean
    get() = value.text.isBlank() && value.icon == null && value.numeric.isNaN() && field.config.mappings.isEmpty()

/**
 * Whether there's no value and nobody chose a color for that. The color of the lowest threshold, which Grafana takes, would say
 * that all is well.
 */
internal val ReducedValue.isNeutral: Boolean
    get() = value.numeric.isNaN() && field.type == FieldType.NUMBER &&
        field.config.mappings.none { it is ValueMapping.Special && it.result.color != null }

@Composable
internal fun rememberMotion(values: List<ReducedValue>, fraction: (ReducedValue) -> Float = { 0f }): ValueMotion {
    // Saved, so that scrolling back to a panel doesn't start it all over.
    var hasAppeared by rememberSaveable { mutableStateOf(false) }
    val last = remember { arrayOfNulls<ValueMotion>(1) }
    val motion = remember(values) {
        Snapshot.withoutReadObservation { ValueMotion(values, FloatArray(values.size) { fraction(values[it]) }, last[0], !hasAppeared) }
    }
    SideEffect { last[0] = motion }
    val changedAt = remember { longArrayOf(0) }
    LaunchedEffect(motion) {
        val now = SystemClock.uptimeMillis()
        // Values that stream in would keep the panel moving, and the phone busy, all the time.
        val isRapid = changedAt[0] != 0L && now - changedAt[0] < RAPID_MS
        changedAt[0] = now
        hasAppeared = true
        motion.run(isRapid)
    }
    return motion
}

/** Between the numbers [from] and [to], written like [to]. Anything that isn't a plain number changes at once. */
internal fun countBetween(from: String, to: String, progress: Float): String {
    if (progress >= 1f || from == to) return to
    val a = from.replace(",", "").toDoubleOrNull()?.takeIf { it.isFinite() } ?: return to
    val b = to.replace(",", "").toDoubleOrNull()?.takeIf { it.isFinite() } ?: return to
    val decimals = if ('e' in to || 'E' in to) return to else to.substringAfter('.', "").length
    return String.format(Locale.US, if (',' in to) "%,.${decimals}f" else "%.${decimals}f", a + (b - a) * progress)
}
