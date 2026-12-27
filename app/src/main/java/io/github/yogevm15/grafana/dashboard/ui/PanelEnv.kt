package io.github.yogevm15.grafana.dashboard.ui

import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.field.FieldEnv
import io.github.yogevm15.grafana.dashboard.field.processFields
import io.github.yogevm15.grafana.dashboard.field.reduceValues
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.load.PlacedPanel
import io.github.yogevm15.grafana.dashboard.model.Dashboard
import io.github.yogevm15.grafana.dashboard.model.FieldConfig
import io.github.yogevm15.grafana.dashboard.model.Panel
import io.github.yogevm15.grafana.dashboard.model.ValueMapping
import io.github.yogevm15.grafana.dashboard.panels.PanelHost
import io.github.yogevm15.grafana.dashboard.query.Annotation
import io.github.yogevm15.grafana.dashboard.query.TimeWindow
import io.github.yogevm15.grafana.dashboard.state.ChartCursor
import io.github.yogevm15.grafana.dashboard.state.DashboardController
import io.github.yogevm15.grafana.dashboard.state.PanelState
import io.github.yogevm15.grafana.dashboard.vars.Interpolator
import io.github.yogevm15.grafana.dashboard.vars.ScopedVar
import io.github.yogevm15.grafana.dashboard.vars.parametersOf
import io.github.yogevm15.grafana.dashboard.vars.with
import java.time.ZoneId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Where values get their units and colors, which takes a while for much data. */
internal val LocalFieldWork = staticCompositionLocalOf<CoroutineDispatcher> { Dispatchers.Default }

/** What all panels of the dashboard share. A new one is made when any of it changes. */
@Stable
internal class PanelEnv(
    val dashboard: Dashboard,
    val controller: DashboardController,
    val actions: DashboardActions,
    val host: PanelHost,
    val pictures: Pictures,
    val cursor: ChartCursor,
    val isDark: Boolean,
    val zone: ZoneId,
    val interpolator: Interpolator,
    /** What the variables stand for now. */
    val picked: List<Any>,
    val annotations: List<Annotation>,
    val show: (Sheet) -> Unit,
) {
    /** Also knows the variables of a repeated panel. */
    fun scoped(placed: PlacedPanel): Interpolator = interpolator.with(placed.scoped)

    /** The variables as they stand in an address. */
    fun parameters(): List<Pair<String, String>> = controller.state.value.variables.flatMap(::parametersOf)

    fun title(placed: PlacedPanel): String = scoped(placed).replace(placed.panel.title).trim()
}

/**
 * What a [Picture] is made from. Equal ones lead to the same picture, so what stands for the variables here is what is picked. The
 * [Interpolator] is another one after each refresh, and charts would prepare the same data again.
 */
internal data class Source(
    val frames: List<Frame>, val window: TimeWindow, val panel: Panel, val isDark: Boolean, val zone: ZoneId, val picked: List<Any>,
    val scoped: Map<String, ScopedVar>,
)

/** The data of a panel, ready to be drawn. */
internal class Picture(
    val source: Source, val frames: List<DisplayFrame>,
    /** Drawn from a missing value, because there was none. */
    val isMissing: Boolean = false,
    /** How many numbers a stat or gauge shows; 1 for all others. */
    val values: Int = 1,
) {
    val hasData: Boolean = frames.any { it.rows > 0 }
}

/** What the settings of a field say in place of a missing value. */
internal fun missingText(config: FieldConfig): String? =
    config.mappings.filterIsInstance<ValueMapping.Special>().firstOrNull {
        it.match == "null" || it.match == "null+nan"
    }?.result?.text?.ifBlank { null } ?: config.noValue

/** These still draw themselves without any data when there's a text for it, such as an empty gauge with "N/A". */
private val SHOWS_NUMBERS = setOf("stat", "gauge", "bargauge")
private val MISSING = listOf(Frame(fields = listOf(Field("", FieldType.NUMBER, listOf(null)))))

/** The last picture of each panel, so that one that comes back into view is there at once. */
internal class Pictures {
    private val last = object : LinkedHashMap<String, Picture>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Picture>?) = size > 80
    }

    private val values = mutableStateMapOf<String, Int>()

    /** How many numbers a stat or gauge showed last. */
    fun values(id: String): Int = values[id] ?: 1

    operator fun get(id: String): Picture? = last[id]
    operator fun set(id: String, picture: Picture) {
        last[id] = picture
        if (values(id) != picture.values) values[id] = picture.values
    }
}

/** The newest picture of a panel. While the next one is made, the previous one stays. */
@Composable
internal fun pictureOf(placed: PlacedPanel, state: PanelState, env: PanelEnv): Picture? {
    val work = LocalFieldWork.current
    var picture by remember(placed.id, env.pictures) { mutableStateOf(env.pictures[placed.id]) }
    val interpolator = remember(env.interpolator, placed.scoped) { env.interpolator.with(placed.scoped) }
    val source = state.frames?.let { Source(it, state.window, placed.panel, env.isDark, env.zone, env.picked, placed.scoped) }
    LaunchedEffect(source, env.pictures) {
        if (source == null || picture?.source == source) return@LaunchedEffect
        val isMissing = source.panel.type in SHOWS_NUMBERS && source.frames.none { it.rows > 0 } && missingText(source.panel.fieldConfig.defaults) != null
        val made = withContext(work) {
            val fields = FieldEnv(source.isDark, source.zone, interpolator, source.window.from, source.window.to, source.panel.type)
            val panel = source.panel
            try {
                val frames = processFields(if (isMissing) MISSING else source.frames, panel.fieldConfig, fields)
                val values = if (panel.type in SHOWS_NUMBERS) reduceValues(frames, panel.options.obj("reduceOptions")).size else 1
                Picture(source, frames, isMissing, values)
            } catch (e: RuntimeException) {
                // Data and settings come from outside: one odd panel must not take the others down.
                Log.w("Dashboard", "Can't show ${panel.key}", e)
                Picture(source, emptyList())
            }
        }
        picture = made
        env.pictures[placed.id] = made
    }
    return picture
}

/** The annotations meant for a panel. */
internal fun annotationsFor(panel: Panel, dashboard: Dashboard, all: List<Annotation>): List<Annotation> {
    if (all.isEmpty()) return all
    val queries = dashboard.annotations.associateBy { it.name }
    return all.filter { a ->
        val query = queries[a.source]
        val ids = query?.panelIds
        // Those made on one panel belong to it alone.
        if (query?.isBuiltIn == true && (a.panelId ?: 0) > 0 && a.panelId != panel.id) false
        else ids.isNullOrEmpty() || (panel.id in ids) != query.excludePanels
    }
}
