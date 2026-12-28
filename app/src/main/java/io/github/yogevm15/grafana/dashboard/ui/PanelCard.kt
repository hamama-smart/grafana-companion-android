package io.github.yogevm15.grafana.dashboard.ui

import android.text.BidiFormatter
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.HourglassTop
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.dashboard.load.PlacedPanel
import io.github.yogevm15.grafana.dashboard.model.QueryOptions
import io.github.yogevm15.grafana.dashboard.panels.PANEL_TYPES
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import io.github.yogevm15.grafana.dashboard.panels.PanelType
import io.github.yogevm15.grafana.dashboard.panels.timeseries.earlierLabel
import io.github.yogevm15.grafana.dashboard.query.QueryProblem
import io.github.yogevm15.grafana.dashboard.state.PanelState
import io.github.yogevm15.grafana.data.TOO_MUCH_DATA
import io.github.yogevm15.grafana.ui.components.intervalLabel
import io.github.yogevm15.grafana.ui.components.timeRangeLabel
import io.github.yogevm15.grafana.util.TimeRange
import kotlinx.coroutines.delay

/** What the space below the title shows. */
internal enum class Content { LOADING, DATA, NOTHING, PROBLEM, /** Only Grafana's own page can show it. */ ELSEWHERE }

internal fun contentOf(type: PanelType?, state: PanelState, picture: Picture?): Content = when {
    type == null -> Content.ELSEWHERE
    type.needsNoData || picture?.hasData == true && !(picture.isMissing && state.problem != null) -> Content.DATA
    state.problem is QueryProblem.NeedsBrowser -> Content.ELSEWHERE
    state.problem != null -> Content.PROBLEM
    picture != null -> if (type.drawsEmpty) Content.DATA else Content.NOTHING
    else -> Content.LOADING
}

/** More rows than this always fill what a table is offered. */
private const val FEW_ROWS = 12

/** Whether a panel takes only the height it needs, when it has the choice. */
private fun Content.isLow(type: PanelType?, picture: Picture?): Boolean = when (this) {
    Content.LOADING -> false
    Content.DATA -> type?.hugsContent == true && (type.growsFreely || picture?.frames.orEmpty().all { it.rows <= FEW_ROWS })
    Content.NOTHING, Content.PROBLEM, Content.ELSEWHERE -> true
}

/**
 * One panel among the others. A tap on its title fills the screen with it, holding it offers more. With [most] it may be lower than
 * that, else [modifier] says how high it is.
 */
@Composable
internal fun PanelCard(
    placed: PlacedPanel, env: PanelEnv, isSmall: Boolean, modifier: Modifier = Modifier, inside: Modifier = Modifier, most: Dp? = null,
) {
    val panel = placed.panel
    val type = PANEL_TYPES[panel.type]
    val state = panelState(placed, env)
    val picture = pictureOf(placed, state, env)
    val content = contentOf(type, state, picture)
    val title = remember(env.interpolator, placed) { env.title(placed) }
    val haptics = LocalHapticFeedback.current
    val open = { env.controller.openPanel(placed.id) }
    val menu = {
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        env.show(Sheet.PanelMenu(placed))
    }
    // Charts react to taps themselves. What is small, or has no title to tap, is one large button.
    val isButton = isSmall || title.isEmpty() && type?.hugsContent == true
    val shape = MaterialTheme.shapes.large
    val isTransparent = panel.isTransparent && content == Content.DATA
    val isMessage = content == Content.PROBLEM || content == Content.ELSEWHERE
    // A message with its buttons needs more than some bars would.
    val height = if (most == null) Modifier else Modifier.heightIn(max = if (isMessage) maxOf(most, 280.dp) else most)
    Surface(
        modifier.then(height).semantics { isTraversalGroup = true }.clip(shape).then(if (isButton) Modifier.openOrMenu(open, menu) else Modifier),
        shape = shape,
        color = if (isTransparent) Color.Transparent else MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Box(inside) {
            Column {
                if (isSmall) SmallTitle(title, panel.queryOptions, state, content)
                else if (!isButton) PanelTitle(title, placed, state, content, env, Modifier.openOrMenu(open, menu), onMenu = menu)
                PanelContent(placed, env, type, state, picture, content, isSmall, canBeLow = most != null)
            }
            LoadingLine(state.isLoading && content != Content.LOADING && type?.needsNoData != true, Modifier.align(Alignment.TopCenter))
        }
    }
}

/** "N/A" or "I/O", which would otherwise break after the slash. */
private val SHORT_PAIR = Regex("(?<!\\S)([\\p{L}\\p{N}]{1,3})/([\\p{L}\\p{N}]{1,3})(?!\\S)")

/** Names come from the dashboard, in whatever language they are: "1. Traffic" keeps its number in front on a Hebrew phone. */
internal fun String.isolated(): String =
    // Marks around nothing would make it look like there is a name.
    if (isEmpty()) this else BidiFormatter.getInstance().unicodeWrap(replace(SHORT_PAIR, "$1\u2060/\u2060$2"))

/** What to call a panel, also one without a title. */
@Composable
internal fun panelName(placed: PlacedPanel, env: PanelEnv): String =
    env.title(placed).ifEmpty { placed.panel.fieldConfig.defaults.displayName?.let { env.scoped(placed).replace(it) }.orEmpty() }
        .ifEmpty { stringResource(R.string.dash_shell_panel_untitled) }

/** What is known of a panel. A text doesn't care about queries that were left behind in it. */
@Composable
internal fun panelState(placed: PlacedPanel, env: PanelEnv): PanelState {
    val state by remember(env.controller, placed.id) { env.controller.panel(placed.id) }.collectAsStateWithLifecycle()
    return if (state.problem != null && PANEL_TYPES[placed.panel.type]?.needsNoData == true) state.copy(problem = null) else state
}

@Composable
private fun Modifier.openOrMenu(open: () -> Unit, menu: () -> Unit) = combinedClickable(
    onClickLabel = stringResource(R.string.dash_shell_view), onClick = open,
    onLongClickLabel = stringResource(R.string.action_more), onLongClick = menu,
)

/** Everything below the title. */
@Composable
internal fun ColumnScope.PanelContent(
    placed: PlacedPanel, env: PanelEnv, type: PanelType?, state: PanelState, picture: Picture?, content: Content,
    isSmall: Boolean, isExpanded: Boolean = false, canBeLow: Boolean = false,
) {
    fun isLow(content: Content) = canBeLow && content.isLow(type, picture)
    val fades = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    val sizes = MaterialTheme.motionScheme.defaultSpatialSpec<IntSize>()
    val fill = if (canBeLow && type?.growsFreely == true) Modifier else Modifier.weight(1f, fill = !isLow(content))
    // The number of points to ask for depends on the width.
    val measured = fill.fillMaxWidth().onSizeChanged { if (it.width > 0) env.controller.setPanelWidth(placed.id, it.width) }
    AnimatedContent(
        content, measured, transitionSpec = {
            fadeIn(fades) togetherWith fadeOut(fades) using SizeTransform(clip = false) { _, _ -> sizes }
        }, label = "panel",
    ) { shown ->
        val space = if (isLow(shown)) Modifier.fillMaxWidth() else Modifier.fillMaxSize()
        when (shown) {
            Content.DATA -> if (type != null) {
                val padding = when {
                    type.isFullBleed -> Modifier
                    isExpanded || panelHasNoTitle(placed, env) -> Modifier.padding(if (placed.panel.isTransparent) 4.dp else 12.dp)
                    type.hugsContent -> Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)
                    else -> Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp)
                }
                val props = remember(placed, env, picture, isExpanded, state.annotations, state.isStreaming) {
                    propsOf(placed, env, picture, isExpanded, state)
                }
                type.view(props, space.then(padding))
            }
            Content.LOADING -> {
                val padding = if (type?.isFullBleed == true) Modifier else Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp)
                PanelSkeleton(placed.panel.type, space.then(padding))
            }
            Content.NOTHING -> {
                val text = missingText(placed.panel.fieldConfig.defaults) ?: stringResource(R.string.dash_shell_no_data)
                Box(
                    space.padding(horizontal = 12.dp).padding(top = if (isLow(shown)) 12.dp else 0.dp, bottom = if (isLow(shown)) 28.dp else 12.dp),
                    Alignment.Center,
                ) {
                    Text(
                        text, style = if (isSmall) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Content.PROBLEM -> state.problem?.let { problem ->
                PanelMessage(
                    problemIcon(problem), problemTitle(problem), problemWords(problem), isSmall, space,
                    isError = problem !is QueryProblem.Offline,
                ) {
                    TextButton(onClick = { env.show(Sheet.PanelInfo(placed)) }) { Text(stringResource(R.string.dash_shell_details)) }
                    FilledTonalButton(onClick = { env.controller.refreshPanel(placed.id) }) { Text(stringResource(R.string.action_retry)) }
                }
            }
            Content.ELSEWHERE -> {
                val problem = state.problem as? QueryProblem.NeedsBrowser
                val text = when {
                    placed.panel.type == "library-panel" -> stringResource(R.string.dash_shell_library_missing)
                    type != null && problem != null -> problemTitle(problem)
                    else -> stringResource(R.string.dash_shell_type_missing, placed.panel.type)
                }
                PanelMessage(Icons.Rounded.Language, text, null, isSmall, space) {
                    FilledTonalButton(onClick = { env.actions.onOpenWebPage(placed) }) { Text(stringResource(R.string.dash_shell_open_in_grafana)) }
                }
            }
        }
    }
}

private fun panelHasNoTitle(placed: PlacedPanel, env: PanelEnv) = env.title(placed).isEmpty()

private fun propsOf(placed: PlacedPanel, env: PanelEnv, picture: Picture?, isExpanded: Boolean, state: PanelState) = PanelProps(
    id = placed.id, panel = placed.panel, frames = picture?.frames.orEmpty(),
    window = picture?.source?.window ?: env.controller.state.value.window,
    zone = env.zone, isDark = env.isDark,
    interpolator = env.scoped(placed),
    annotations = annotationsFor(placed.panel, env.dashboard, env.annotations).let { all ->
        state.annotations.filter { it.exemplar == null }.let { if (it.isEmpty()) all else (all + it).sortedBy { a -> a.time } }
    },
    exemplars = state.annotations.filter { it.exemplar != null },
    cursor = env.cursor, isExpanded = isExpanded, host = env.host, isStreaming = state.isStreaming,
    columns = placed.w, rows = placed.h,
)

/** A state of a panel in a few words, with what to do about it when there's room. */
@Composable
private fun PanelMessage(
    icon: ImageVector, title: String, text: String?, isSmall: Boolean, modifier: Modifier, isError: Boolean = false,
    actions: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(modifier.padding(horizontal = if (isSmall) 8.dp else 24.dp).padding(bottom = if (isSmall) 8.dp else 12.dp), Alignment.Center) {
        // The words and buttons say it all when there's no room for more.
        val isTight = !isSmall && maxHeight < 132.dp * LocalDensity.current.fontScale
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (!isTight) Icon(
                icon, null, Modifier.padding(bottom = 6.dp).size(if (isSmall) 20.dp else 24.dp), tint = if (isError) colors.error else colors.onSurfaceVariant,
            )
            Text(
                title, Modifier.widthIn(max = 420.dp), textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
                style = if (isSmall) MaterialTheme.typography.labelMedium else MaterialTheme.typography.titleSmall,
            )
            if (text != null && !isSmall && !isTight) Text(
                text, Modifier.padding(top = 2.dp).widthIn(max = 420.dp).weight(1f, fill = false), textAlign = TextAlign.Center, maxLines = 2,
                overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
            )
            if (!isSmall) Row(Modifier.padding(top = 8.dp), Arrangement.spacedBy(8.dp)) { actions() }
        }
    }
}

@Composable
internal fun problemTitle(problem: QueryProblem): String = when (problem) {
    is QueryProblem.Failed -> stringResource(knownFailure(problem.message) ?: R.string.dash_shell_failed)
    is QueryProblem.DataSourceMissing -> stringResource(R.string.dash_shell_no_data_source, problem.name)
    is QueryProblem.NeedsBrowser -> stringResource(R.string.dash_shell_needs_browser, problem.dataSource.trim(' ', '-'))
    is QueryProblem.NotAllowed -> stringResource(R.string.dash_shell_not_allowed)
    QueryProblem.Offline -> stringResource(R.string.offline_title)
}

private val TIMED_OUT = Regex("time[d ]*out|deadline exceeded", RegexOption.IGNORE_CASE)
private val BAD_STATUS = Regex("HTTP 5\\d\\d|bad gateway|service unavailable|connection refused|no such host", RegexOption.IGNORE_CASE)

/** Our own words for what servers only name with a technical term. */
private fun knownFailure(message: String): Int? = when {
    message == TOO_MUCH_DATA -> R.string.dash_shell_too_much
    TIMED_OUT.containsMatchIn(message) -> R.string.dash_shell_timed_out
    BAD_STATUS.containsMatchIn(message) -> R.string.dash_shell_unreachable
    else -> null
}

/** What the data source said, if that tells more than [problemTitle]. */
private fun problemWords(problem: QueryProblem): String? = (problem as? QueryProblem.Failed)?.message?.takeIf {
    knownFailure(it) == null && it.isNotBlank()
}

private fun problemIcon(problem: QueryProblem) = when (problem) {
    QueryProblem.Offline -> Icons.Rounded.CloudOff
    is QueryProblem.NotAllowed -> Icons.Rounded.Lock
    else -> Icons.Rounded.ErrorOutline
}

/** Says that newer data is on its way, but only when that takes a while: not every refresh should make the page blink. */
@Composable
private fun LoadingLine(isLoading: Boolean, modifier: Modifier = Modifier) {
    var isLong by remember { mutableStateOf(false) }
    LaunchedEffect(isLoading) {
        if (isLoading) delay(500)
        isLong = isLoading
    }
    AnimatedVisibility(isLong, modifier, enter = fadeIn(), exit = fadeOut(tween(300))) {
        LinearProgressIndicator(
            Modifier.fillMaxWidth().height(2.dp).clearAndSetSemantics {}, color = MaterialTheme.colorScheme.primary.copy(alpha = 0.7f),
            trackColor = Color.Transparent, gapSize = 0.dp,
        )
    }
}

/** The line above a panel: what it is, what is special about it, and its menu. */
@Composable
internal fun PanelTitle(
    title: String, placed: PlacedPanel, state: PanelState, content: Content, env: PanelEnv, modifier: Modifier = Modifier,
    onMenu: () -> Unit,
) {
    val panel = placed.panel
    Row(modifier.fillMaxWidth().heightIn(min = 44.dp).padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
            if (title.isNotEmpty()) {
                Text(
                    title.isolated(), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall, maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            OwnTime(panel.queryOptions)
        }
        PanelMarks(placed, state, content, env)
        IconButton(onClick = onMenu, Modifier.size(44.dp)) {
            Icon(
                Icons.Rounded.MoreVert, stringResource(R.string.dash_shell_panel_menu, title), Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** All signs of a panel are one button, which explains them. */
@Composable
internal fun PanelMarks(placed: PlacedPanel, state: PanelState, content: Content, env: PanelEnv) {
    val marks = marksOf(state, content, hasDescription = placed.panel.description != null || placed.panel.links.isNotEmpty())
    if (marks.isEmpty()) return
    IconButton(onClick = { env.show(Sheet.PanelInfo(placed)) }, Modifier.size(width = (24 + 20 * marks.size).dp, height = 44.dp)) { Marks(marks, 18) }
}

/** The title of a card that has no room for buttons. */
@Composable
private fun SmallTitle(title: String, options: QueryOptions, state: PanelState, content: Content) {
    val marks = marksOf(state, content, hasDescription = false)
    if (title.isEmpty() && marks.isEmpty()) return
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 10.dp, bottom = 2.dp), Arrangement.spacedBy(4.dp)) {
        Column(Modifier.weight(1f)) {
            Text(
                title.isolated(), style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OwnTime(options)
        }
        Marks(marks, 16)
    }
}

/** What sets a panel apart from the others, from most to least urgent. */
internal enum class Mark { FIRING, FAILED, PENDING, NOTICE, DESCRIPTION, OK }

internal fun marksOf(state: PanelState, content: Content, hasDescription: Boolean): List<Mark> = buildList {
    when (state.alertState) {
        "alerting" -> add(Mark.FIRING)
        "pending" -> add(Mark.PENDING)
        "ok" -> add(Mark.OK)
    }
    // Without data, the panel itself says what's wrong.
    if (state.problem != null && content == Content.DATA) add(Mark.FAILED)
    if (state.missingTransformations.isNotEmpty() || state.notices.any { it.severity != "info" }) add(Mark.NOTICE)
    if (hasDescription || state.notices.any { it.severity == "info" }) add(Mark.DESCRIPTION)
}.sorted()

/** Orange that can be read on the card. No scheme has a color for warnings. */
@Composable
internal fun warningColor(): Color = if (MaterialTheme.colorScheme.surface.isDark()) Color(0xFFFFB870) else Color(0xFF9A5200)

@Composable
internal fun okColor(): Color = if (MaterialTheme.colorScheme.surface.isDark()) Color(0xFF7FD693) else Color(0xFF2C7A41)

private fun Color.isDark() = red * 0.3f + green * 0.59f + blue * 0.11f < 0.5f

@Composable
private fun Marks(marks: List<Mark>, size: Int) {
    val colors = MaterialTheme.colorScheme
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        marks.forEach { mark ->
            val (icon, label, color) = when (mark) {
                Mark.FIRING -> Triple(Icons.Rounded.NotificationsActive, R.string.dash_shell_alert_firing, colors.error)
                Mark.FAILED -> Triple(Icons.Rounded.ErrorOutline, R.string.dash_shell_not_updated, colors.error)
                Mark.PENDING -> Triple(Icons.Rounded.HourglassTop, R.string.dash_shell_alert_pending, warningColor())
                Mark.NOTICE -> Triple(Icons.Rounded.WarningAmber, R.string.dash_shell_notices, warningColor())
                Mark.DESCRIPTION -> Triple(Icons.Outlined.Info, R.string.dash_shell_about_panel, colors.onSurfaceVariant)
                Mark.OK -> Triple(Icons.Rounded.CheckCircle, R.string.dash_shell_alert_ok, okColor())
            }
            val text = stringResource(label)
            Icon(icon, null, Modifier.size(size.dp).semantics { contentDescription = text }, tint = color)
        }
    }
}

/** "Last 1 h · 1 d earlier" for a panel that doesn't follow the dashboard's time. */
@Composable
private fun OwnTime(options: QueryOptions) {
    val label = ownTimeLabel(options) ?: return
    Row(Modifier.padding(top = 1.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
        Icon(Icons.Rounded.Schedule, null, Modifier.size(12.dp), tint = MaterialTheme.colorScheme.primary)
        Text(
            label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun ownTimeLabel(options: QueryOptions): String? {
    if (options.hideTimeOverride) return null
    val from = options.timeFrom?.let { timeRangeLabel(if (it.startsWith("now")) TimeRange(it, "now") else TimeRange("now-$it", "now")) }
    val shift = options.timeShift?.let { stringResource(R.string.dash_shell_time_shift, intervalLabel(it)) }
    val compared = options.timeCompare?.let { stringResource(R.string.dash_timeseries_compared, earlierLabel(it)) }
    return listOfNotNull(from, shift, compared).takeIf { it.isNotEmpty() }?.joinToString(" · ")
}
