package io.github.yogevm15.grafana.dashboard.panels

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.field.ResolvedLink
import io.github.yogevm15.grafana.dashboard.model.Panel
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import io.github.yogevm15.grafana.dashboard.query.Annotation
import io.github.yogevm15.grafana.dashboard.query.LiveClient
import io.github.yogevm15.grafana.dashboard.query.TimeWindow
import io.github.yogevm15.grafana.dashboard.state.ChartCursor
import io.github.yogevm15.grafana.dashboard.vars.Interpolator
import java.time.ZoneId

/** What a panel is drawn from. A new one is made when any of it changes. */
@Immutable
class PanelProps(
    /** [io.github.yogevm15.grafana.dashboard.load.PlacedPanel.id] */
    val id: String,
    val panel: Panel,
    val frames: List<DisplayFrame>,
    val window: TimeWindow,
    val zone: ZoneId,
    val isDark: Boolean,
    /** Fills in variables, also those of a repeated panel. */
    val interpolator: Interpolator = Interpolator.None,
    /** Those meant for this panel, by time. */
    val annotations: List<Annotation> = emptyList(),
    /** Single requests behind the numbers, for charts to show as points: those with an [Annotation.exemplar]. */
    val exemplars: List<Annotation> = emptyList(),
    val cursor: ChartCursor = ChartCursor(),
    /** It has the whole screen, with room for details, and may take gestures in both directions. */
    val isExpanded: Boolean = false,
    val host: PanelHost = PanelHost.None,
    /** How large it is on the web, in units of the dashboard's grid. For panels that are made for a certain size. */
    val columns: Int = 24,
    val rows: Int = 8,
    /** New data comes in several times a second, too often to move from one to the next. */
    val isStreaming: Boolean = false,
) {
    /** For a panel that is drawn by another one: the same place and moment with other settings and data. */
    fun showing(panel: Panel = this.panel, frames: List<DisplayFrame> = this.frames, isStreaming: Boolean = this.isStreaming) = PanelProps(
        id, panel, frames, window, zone, isDark, interpolator, annotations, exemplars, cursor, isExpanded, host, columns, rows, isStreaming,
    )
}

/** What a panel can ask of the screen around it. */
interface PanelHost {
    /** Null in previews and tests. */
    val rest: GrafanaRest?
    /** Null without a connection. */
    val live: LiveClient? get() = null
    /** Opens one link, or lets the user choose. [title] says what they belong to. */
    fun openLinks(title: String, links: List<ResolvedLink>)
    /** Opens an address below the server, or anywhere else. */
    fun openUrl(url: String)
    fun openDashboard(uid: String, title: String?)
    fun zoom(from: Long, to: Long)

    object None : PanelHost {
        override val rest: GrafanaRest? = null
        override fun openLinks(title: String, links: List<ResolvedLink>) = Unit
        override fun openUrl(url: String) = Unit
        override fun openDashboard(uid: String, title: String?) = Unit
        override fun zoom(from: Long, to: Long) = Unit
    }
}

/** One of the panel types this app draws, and how much room it wants on a phone. */
class PanelType(
    /** Small enough to stand next to another one on a phone when it's narrow on the web. */
    val canShareRow: Boolean = false,
    /** On a phone, whatever the dashboard says. */
    val minHeight: Dp = 220.dp,
    val maxHeight: Dp = 480.dp,
    /** Has something to show without any data, such as a text. */
    val needsNoData: Boolean = false,
    /** Has something to show when an answer turns out to be empty, such as a map without markers. */
    val drawsEmpty: Boolean = false,
    /** Fills the card up to its edges instead of keeping a distance. */
    val isFullBleed: Boolean = false,
    /** Is offered up to [maxHeight] on a phone, but only takes what it needs. Infinite for what doesn't scroll by itself there. */
    val hugsContent: Boolean = false,
    /**
     * The width for a height of 1 that a panel looks best at, by its options and its size on the web's grid. A card on a phone then takes that form, and
     * neither [minHeight] nor its height on the web counts.
     */
    val ratio: ((panel: Panel, columns: Int, rows: Int) -> Float)? = null,
    /** Fills the space it's given. Never scrolls sideways unless it's [PanelProps.isExpanded], except for tables. */
    val view: @Composable (PanelProps, Modifier) -> Unit,
)
