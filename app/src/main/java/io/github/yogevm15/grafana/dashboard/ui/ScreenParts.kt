package io.github.yogevm15.grafana.dashboard.ui

import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.dashboard.state.DashboardController
import io.github.yogevm15.grafana.dashboard.state.DashboardProblem
import io.github.yogevm15.grafana.dashboard.state.DashboardState
import io.github.yogevm15.grafana.ui.components.StateAction
import io.github.yogevm15.grafana.ui.components.StateMessage
import io.github.yogevm15.grafana.ui.components.problemText
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** What is kept free at the sides of the panels. */
internal fun sidePadding(width: Dp): Dp = if (width < 600.dp) 12.dp else if (width < 1000.dp) 16.dp else 24.dp

/** The bar leaves with the page when scrolling down and is back at once when scrolling up. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun rememberBarBehavior(): TopAppBarScrollBehavior {
    val accessibility = LocalContext.current.getSystemService(AccessibilityManager::class.java)
    // Someone who listens to the screen has no use for a bar that is gone.
    return TopAppBarDefaults.enterAlwaysScrollBehavior(
        rememberTopAppBarState(), canScroll = remember(accessibility) { { accessibility?.isTouchExplorationEnabled != true } },
    )
}

/**
 * The page below its bar. [bar] goes out of sight while scrolling, [pinned] stays. The page only moves then and isn't
 * measured again, so its lower end is below the screen while the bar is there. What must not be goes into [floating].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CollapsingBar(
    behavior: TopAppBarScrollBehavior, isHidden: Boolean, isLifted: Boolean,
    bar: @Composable () -> Unit, pinned: @Composable () -> Unit, floating: @Composable BoxScope.() -> Unit, modifier: Modifier = Modifier, page: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val color by animateColorAsState(
        if (isLifted) colors.surfaceContainer else colors.surface, MaterialTheme.motionScheme.defaultEffectsSpec(), label = "bar",
    )
    Layout(
        contents = listOf(
            { Box(Modifier.semantics { isTraversalGroup = true }) { page() } },
            { if (!isHidden) Surface(Modifier.semantics { isTraversalGroup = true; traversalIndex = -2f }, color = color) { Column { bar() } } },
            {
                if (!isHidden) Surface(
                    Modifier.semantics { isTraversalGroup = true; traversalIndex = -1f }, color = color,
                ) { Column(Modifier.fillMaxWidth()) { pinned() } }
            },
            { if (!isHidden) Surface(color = color) { Spacer(Modifier.fillMaxWidth().windowInsetsTopHeight(WindowInsets.safeDrawing)) } },
            { Box(Modifier.fillMaxSize(), content = floating) },
        ),
        modifier = modifier.fillMaxSize().then(if (isHidden) Modifier else Modifier.nestedScroll(behavior.nestedScrollConnection)),
    ) { (pages, bars, pins, strips, floats), constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val strip = strips.map { it.measure(loose) }
        val barLine = bars.map { it.measure(loose) }
        val pin = pins.map { it.measure(loose) }
        val top = strip.sumOf { it.height }
        val height = barLine.sumOf { it.height }
        val fixed = pin.sumOf { it.height }
        if (behavior.state.heightOffsetLimit != -height.toFloat()) behavior.state.heightOffsetLimit = -height.toFloat()
        val body = pages.map { it.measure(constraints.copy(minHeight = 0, maxHeight = (constraints.maxHeight - top - fixed).coerceAtLeast(0))) }
        val above = floats.map { it.measure(constraints) }
        layout(constraints.maxWidth, constraints.maxHeight) {
            val y = top + if (isHidden) 0 else behavior.state.heightOffset.roundToInt()
            body.forEach { it.place(0, y + height + fixed) }
            pin.forEach { it.place(0, y + height) }
            barLine.forEach { it.place(0, y) }
            strip.forEach { it.place(0, 0) }
            above.forEach { it.place(0, 0) }
        }
    }
}

/** Whether something is open. A back gesture already shows, as far as the finger went, what closing it leads to. */
@Composable
internal fun rememberBackTransition(isOpen: Boolean, onBack: () -> Unit): Transition<Boolean> {
    val state = remember { SeekableTransitionState(isOpen) }
    val transition = rememberTransition(state, label = "open")
    var progress by remember { mutableFloatStateOf(0f) }
    var isGoingBack by remember { mutableStateOf(false) }
    PredictiveBackHandler(isOpen) { events ->
        progress = 0f
        try {
            events.collect {
                isGoingBack = true
                progress = it.progress
            }
            isGoingBack = false
            onBack()
        } catch (e: CancellationException) {
            isGoingBack = false
            throw e
        }
    }
    if (isGoingBack) {
        // Shrinks only a little until the finger lets go.
        LaunchedEffect(progress) { state.seekTo(progress * 0.4f, false) }
    } else {
        LaunchedEffect(isOpen) {
            if (state.currentState != isOpen) {
                state.animateTo(isOpen)
            } else if (state.fraction > 0f) {
                // The gesture was taken back.
                animate(state.fraction, 0f, animationSpec = tween(200)) { value, _ ->
                    launch { if (value > 0f) state.seekTo(value) else state.snapTo(isOpen) }
                }
            }
        }
    }
    return transition
}

@Composable
internal fun HideSystemBars() {
    val window = LocalActivity.current?.window ?: return
    DisposableEffect(window) {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { controller.show(WindowInsetsCompat.Type.systemBars()) }
    }
}

/** The way back after zooming into a chart, within reach of the thumb. It makes room while scrolling down. */
@Composable
internal fun ZoomBack(state: DashboardState, list: LazyListState?, onZoomBack: () -> Unit, modifier: Modifier = Modifier) {
    var isWanted by remember { mutableStateOf(true) }
    LaunchedEffect(state.range) { isWanted = true }
    LaunchedEffect(list) {
        if (list != null) snapshotFlow {
            list.isScrollInProgress to list.lastScrolledForward
        }.collect { (moves, forward) -> if (moves) isWanted = !forward }
    }
    val fades = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    val moves = MaterialTheme.motionScheme.defaultSpatialSpec<IntOffset>()
    AnimatedVisibility(
        state.canZoomBack && isWanted, modifier,
        enter = fadeIn(fades) + slideInVertically(moves) { it }, exit = fadeOut(fades) + slideOutVertically(moves) { it },
    ) {
        Surface(
            onClick = onZoomBack, Modifier.padding(16.dp), shape = CircleShape, shadowElevation = 3.dp,
            color = MaterialTheme.colorScheme.tertiaryContainer, contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        ) {
            Row(Modifier.height(48.dp).padding(start = 16.dp, end = 20.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                Icon(Icons.AutoMirrored.Rounded.Undo, null, Modifier.size(20.dp))
                Text(stringResource(R.string.dash_shell_zoom_back), style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

/** A message in place of the panels. It scrolls, for small screens and to pull it down. */
@Composable
internal fun Scrolling(padding: PaddingValues, content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(padding).padding(top = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) { content() }
}

@Composable
internal fun DashboardProblemMessage(problem: DashboardProblem, controller: DashboardController, actions: DashboardActions) {
    val retry = StateAction(stringResource(R.string.action_retry), controller::reload)
    val web = StateAction(stringResource(R.string.dash_shell_open_web)) { actions.onOpenWebPage(null) }
    when (problem) {
        DashboardProblem.NotFound -> StateMessage(
            Icons.Rounded.SearchOff, stringResource(R.string.dash_shell_not_found_title), text = stringResource(R.string.dash_shell_not_found_text),
            action = StateAction(stringResource(R.string.action_back), actions.onClose), secondAction = retry,
        )
        DashboardProblem.NoPermission -> StateMessage(
            Icons.Rounded.Lock, stringResource(R.string.dash_shell_no_permission_title), text = stringResource(R.string.dash_shell_no_permission_text),
            action = StateAction(stringResource(R.string.action_back), actions.onClose), secondAction = retry,
        )
        is DashboardProblem.Offline -> StateMessage(
            Icons.Rounded.CloudOff, stringResource(R.string.offline_title), text = problemText(problem.cause), action = retry, isError = true,
        )
        is DashboardProblem.Unreadable -> StateMessage(
            Icons.Rounded.Language, stringResource(R.string.dash_shell_unreadable_title), text = problem.message, action = web, secondAction = retry,
        )
    }
}

/** Says that the dashboard could not be loaded again. The one from before is still there. */
@Composable
internal fun ProblemBanner(problem: DashboardProblem, onRetry: () -> Unit) {
    val text = when (problem) {
        is DashboardProblem.Offline -> stringResource(R.string.offline_title)
        DashboardProblem.NotFound -> stringResource(R.string.dash_shell_not_found_title)
        DashboardProblem.NoPermission -> stringResource(R.string.dash_shell_no_permission_title)
        is DashboardProblem.Unreadable -> stringResource(R.string.dash_shell_unreadable_title)
    }
    Surface(
        Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }, shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer,
    ) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Icon(Icons.Rounded.CloudOff, null, Modifier.size(20.dp))
            Text(text, Modifier.weight(1f).padding(vertical = 8.dp), style = MaterialTheme.typography.titleSmall)
            TextButton(onClick = onRetry) { Text(stringResource(R.string.action_retry), color = MaterialTheme.colorScheme.onErrorContainer) }
        }
    }
}
