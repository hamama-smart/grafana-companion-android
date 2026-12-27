package io.github.yogevm15.grafana.dashboard.panels.community

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.github.yogevm15.grafana.dashboard.field.DisplayField
import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.field.ResolvedLink
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.model.Panel
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import kotlinx.coroutines.delay

/** Does [work] again and again while the app is on the screen, each time after a pause of [everyMs]. */
@Composable
internal fun WhileSeen(everyMs: () -> Long, work: suspend () -> Unit) {
    val current by rememberUpdatedState(work)
    val pause by rememberUpdatedState(everyMs)
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                delay(pause().coerceAtLeast(20))
                current()
            }
        }
    }
}

private class Tint(val from: Map<String, Color>) {
    val progress = Animatable(if (from.isEmpty()) 1f else 0f)
}

/** Lets marks go over to their new color when the data changes. The result is asked for one by its key and color, while drawing. */
@Composable
internal fun <T> rememberTint(marks: List<T>, key: (T) -> String, color: (T) -> Color): (String, Color) -> Color {
    val last = remember { arrayOf(emptyMap<String, Color>()) }
    val tint = remember(marks) { Tint(last[0]).also { last[0] = marks.associate { key(it) to color(it) } } }
    LaunchedEffect(tint) { tint.progress.animateTo(1f, tween(450)) }
    return { name, to -> tint.progress.value.let { if (it >= 1f) to else lerp(tint.from[name] ?: to, to, it) } }
}

/** The field with a name from the settings, or the first of [type] when there's no such setting. Null when it isn't there. */
internal fun DisplayFrame.field(name: String?, type: FieldType? = null): DisplayField? =
    if (name != null) fields.firstOrNull { it.field.name == name } ?: fields.firstOrNull { it.title == name } else fields.firstOrNull { it.type == type }

/** Opens [links] when there are any; for what is touched without a window with values. */
internal fun PanelProps.open(title: String, links: List<ResolvedLink>) { if (links.isNotEmpty()) host.openLinks(title, links) }

/** The same place on the screen with another panel and data, for one that is drawn as [panel]. */
internal fun PanelProps.with(panel: Panel, frames: List<DisplayFrame>) = PanelProps(
    id, panel, frames, window, zone, isDark, interpolator, annotations, exemplars, cursor, isExpanded, host, columns, rows, isStreaming,
)
