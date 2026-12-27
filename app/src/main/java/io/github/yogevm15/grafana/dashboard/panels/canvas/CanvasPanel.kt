package io.github.yogevm15.grafana.dashboard.panels.canvas

import android.animation.ValueAnimator
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextMotion
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.dashboard.chart.ChartTouch
import io.github.yogevm15.grafana.dashboard.chart.TooltipRow
import io.github.yogevm15.grafana.dashboard.chart.chartTouch
import io.github.yogevm15.grafana.dashboard.chart.rememberScreenEdges
import io.github.yogevm15.grafana.dashboard.chart.tabular
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import io.github.yogevm15.grafana.dashboard.panels.content.AnyPicture
import io.github.yogevm15.grafana.dashboard.panels.content.cachedAnyPicture
import io.github.yogevm15.grafana.dashboard.panels.content.fullAddress
import io.github.yogevm15.grafana.dashboard.panels.content.loadAnyPicture
import io.github.yogevm15.grafana.dashboard.panels.matrix.Picked
import io.github.yogevm15.grafana.dashboard.panels.matrix.Tip
import io.github.yogevm15.grafana.dashboard.panels.matrix.rememberReveal
import kotlin.math.abs
import kotlin.math.hypot
import kotlinx.coroutines.launch

/** A drawing made of boxes, icons and lines that show values. Laid out as on the web, and as large as fits. */
@Composable
fun CanvasPanel(props: PanelProps, modifier: Modifier = Modifier) {
    val options = props.panel.options
    val scheme = MaterialTheme.colorScheme
    val noData = stringResource(R.string.dash_shell_no_data)
    val plan = remember(options, props.columns, props.rows) { planOf(rootOf(options), props.columns, props.rows) }
    val scene = remember(plan, props.frames, props.isDark, props.interpolator, scheme.surfaceContainerLow, noData) {
        sceneOf(plan, Values(props.frames, props.interpolator, props.isDark, noData), scheme.surfaceContainerLow, scheme.onSurface)
    }
    val pictures = rememberPictures(scene, props.host.rest)
    val motion = rememberChange(scene, props.isStreaming)
    var isSeen by remember { mutableStateOf(true) }
    val clock = rememberClock(scene, isSeen)
    val reveal = rememberReveal()
    val viewport = rememberSaveable(saver = Viewport.Saver) { Viewport() }
    val picked = remember(plan) { Picked<Int>() }
    val names = remember(scene) { scene.looks.map { it.text }.filter { it.isNotBlank() }.distinct().take(40).joinToString() }
    val description = stringResource(R.string.dash_canvas_description, names)
    val current by rememberUpdatedState(scene)
    val linked = remember(scene) { plan.spots.indices.filter { plan.spots[it].node.links.isNotEmpty() }.take(20) }

    fun open(spot: Int, only: Boolean = false) {
        val links = current.values.links(plan.spots[spot].node)
        val direct = links.firstOrNull { it.oneClick }
        props.host.openLinks(current.titleOf(spot).orEmpty(), if (only && direct != null) listOf(direct) else links)
    }

    BoxWithConstraints(
        modifier.clipToBounds().onGloballyPositioned { isSeen = !it.boundsInWindow().isEmpty }.semantics {
            contentDescription = description
            customActions = linked.map { spot -> CustomAccessibilityAction(current.titleOf(spot) ?: plan.spots[spot].node.name) { open(spot); true } }
        },
    ) {
        val density = LocalDensity.current
        val size = Size(constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat())
        if (size.minDimension <= 0) return@BoxWithConstraints
        val view = pictures(scene.image).let { picture -> remember(plan, picture) { plan.view(picture?.let { Size(it.width, it.height) }, scene.imageSize) } }
        // Right here, as the texts below are laid out for its scale. It changes nothing when it has seen these before.
        viewport.measure(view, size, density.density, scene.image != null)
        val scale by remember { derivedStateOf { viewport.steadyScale } }
        val measurer = rememberTextMeasurer(0)
        val style = MaterialTheme.typography.bodyMedium.tabular.copy(textDirection = TextDirection.ContentOrLtr, letterSpacing = TextUnit.Unspecified, textMotion = TextMotion.Animated, lineHeight = 1.2.em)
        val writes = remember(scene) { plan.spots.map { style.copy(fontWeight = if (it.node.type == "metric-value" || it.node.type == "button") FontWeight.Medium else null) } }
        // Boxes drawn by hand on a page are some hundreds at most. For more, looking at all pairs would take long.
        val others = remember(plan) { if (plan.spots.size > 800) emptyList() else plan.spots.filter { !it.node.isBare }.map { it.bounds } }
        val prepared = remember(scene, scale, density, style) {
            Prepared(scene, scale, density.density, plan.spots.mapIndexed { i, spot -> measurer.write(spot, scene.looks[i], scene.looks[i].text, scale, writes[i], density, others) })
        }
        fun moment() = Moment(
            motion.progress, clock.time, clock::turns, { motion.before?.looks?.getOrNull(it) }, { motion.before?.wires?.getOrNull(it) },
            counting = { i ->
                val before = motion.before?.looks?.getOrNull(i)
                if (before == null || before.text == scene.looks[i].text) null
                else measurer.write(plan.spots[i], scene.looks[i], between(before, scene.looks[i], motion.progress), scale, writes[i], density, others)
            },
        )
        val touch = Modifier.canvasTouch(viewport, props.isExpanded, { at -> current.spotAt(viewport.toCanvas(at), with(density) { 24.dp.toPx() } / viewport.scale) }) { spot, isTap ->
            val before = picked.recent()
            when {
                spot == null -> picked.pick(null)
                isTap && current.hasDirectLink(spot) -> { picked.pick(null); open(spot, only = true) }
                isTap && before == spot -> picked.pick(null)
                options.obj("tooltip")?.text("mode") == "none" -> if (isTap && current.values.links(plan.spots[spot].node).isNotEmpty()) open(spot)
                else -> picked.pick(spot)
            }
        }
        Spacer(
            Modifier.fillMaxSize().then(touch).graphicsLayer { alpha = reveal() }.drawBehind {
                if (scene.ground.alpha > 0f) drawRect(scene.ground)
                val origin = viewport.origin
                withTransform({
                    scale(viewport.scale, viewport.scale, Offset.Zero)
                    translate(-origin.x, -origin.y)
                }) {
                    pictures(scene.image)?.let { drawPicture(it, scene.imageSize, Rect(Offset.Zero, plan.size)) }
                    drawScene(prepared, moment(), pictures, { buttonColors(it, scheme) }, scheme.primary)
                    picked.now?.let { i ->
                        val spot = plan.spots[i]
                        val room = 3.dp.toPx() / viewport.scale
                        withTransform({
                            translate(spot.corner.x, spot.corner.y)
                            if (spot.rotation != 0f) rotate(spot.rotation, Offset(spot.size.width / 2, spot.size.height / 2))
                        }) {
                            drawRoundRect(
                                scheme.primary, Offset(-room, -room), Size(spot.size.width + 2 * room, spot.size.height + 2 * room),
                                CornerRadius(prepared.corner(spot).x + room * 1.5f), Stroke(2.dp.toPx() / viewport.scale),
                            )
                        }
                    }
                }
            },
        )
        picked.now?.let { spot ->
            // Moving the canvas moves what the tooltip belongs to, so it goes.
            val opened = remember(spot) { viewport.origin to viewport.scale }
            LaunchedEffect(viewport.origin, viewport.scale) { if (opened != viewport.origin to viewport.scale) picked.pick(null) }
            val top = viewport.toScreen(plan.spots[spot].bounds.topCenter).let { Offset(it.x.coerceIn(0f, size.width), it.y.coerceIn(0f, size.height)) }
            Tooltip(scene, spot, top, picked::close) { open(spot) }
        }
    }
}

@Composable
private fun Tooltip(scene: Scene, spot: Int, at: Offset, onClose: () -> Unit, onOpen: () -> Unit) {
    val node = scene.plan.spots[spot].node
    val values = scene.values
    val fields = remember(scene, spot) { values.fields(node) }
    val rows = remember(scene, spot) {
        fields.map { f -> f.display(values.last(f)).let { TooltipRow(f.name, it.full, it.color) } }
    }
    val time = remember(scene, spot) { fields.firstNotNullOfOrNull(values::time) }
    val links = remember(scene, spot) { values.links(node) }
    val title = scene.titleOf(spot)
    // The text itself when that's all there is, large enough to be read.
    val text = scene.looks[spot].text.takeIf { fields.isEmpty() && it != title && it.isNotBlank() }
    Tip(listOfNotNull(title, text, time).joinToString("\n").ifEmpty { null }, rows, at, onClose, links, onOpen, extra = if (!node.hasAction || links.isNotEmpty()) null else ({
        Surface(
            Modifier.padding(top = 4.dp).widthIn(max = 296.dp), shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainerHighest, shadowElevation = 6.dp,
        ) { Text(stringResource(R.string.dash_canvas_action), Modifier.padding(12.dp, 8.dp), style = MaterialTheme.typography.bodySmall) }
    }))
}

/** Names nobody chose say nothing. */
private val GIVEN = Regex("(Element|Frame)( \\d+)?")

private fun Scene.titleOf(spot: Int): String? =
    plan.spots[spot].node.name.takeIf { it.isNotBlank() && !GIVEN.matches(it) } ?: looks[spot].text.takeIf { it.isNotBlank() && looks[spot].value?.numeric?.isNaN() != false }

private fun Scene.hasDirectLink(spot: Int) = plan.spots[spot].node.let { it.links.isNotEmpty() || values.fields(it).isNotEmpty() } && values.links(plan.spots[spot].node).any { it.oneClick }

/** The element at a place that has something to say, or the closest one within [reach]. */
private fun Scene.spotAt(at: Offset, reach: Float): Int? {
    var best = reach
    var found: Int? = null
    for (i in plan.spots.indices.reversed()) {
        val spot = plan.spots[i]
        val node = spot.node
        if (looks[i].text.isBlank() && node.links.isEmpty() && !node.hasAction && values.fields(node).isEmpty()) continue
        val inside = spot.inside(at)
        val dx = (abs(inside.x) - spot.size.width / 2).coerceAtLeast(0f)
        val dy = (abs(inside.y) - spot.size.height / 2).coerceAtLeast(0f)
        val away = hypot(dx, dy)
        if (away == 0f) return i
        if (away < best) { best = away; found = i }
    }
    return found
}

private fun buttonColors(variant: String?, scheme: ColorScheme): ButtonColors = when (variant) {
    "secondary" -> ButtonColors(scheme.secondaryContainer, scheme.onSecondaryContainer)
    "destructive" -> ButtonColors(scheme.error, scheme.onError)
    "success" -> ButtonColors(Color(0xFF2C7A41), Color.White)
    else -> ButtonColors(scheme.primary, scheme.onPrimary)
}

/** On a card, the page keeps what may be scrolling. On the whole screen, one finger moves the canvas. [onPick] gets the element, and whether it was a tap. */
@Composable
private fun Modifier.canvasTouch(viewport: Viewport, isExpanded: Boolean, find: (Offset) -> Int?, onPick: (Int?, isTap: Boolean) -> Unit): Modifier {
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val findNow by rememberUpdatedState(find)
    val pick by rememberUpdatedState(onPick)
    val edges = rememberScreenEdges()
    if (isExpanded) return then(edges.place).pointerInput(viewport, edges) {
        moveAround(edges, viewport::change, { pick(findNow(it), true) }) { at -> scope.launch { viewport.toggle(at) } }
    }
    val touch = remember(viewport) {
        object : ChartTouch {
            private var last = Offset.Zero
            private var lastSpot: Int? = null
            override val canZoom get() = true
            override val onDoubleTap: ((Offset) -> Unit)? get() = if (viewport.isZoomed) ({ at -> scope.launch { viewport.toggle(at) } }) else null
            override fun onTap(at: Offset) = pick(findNow(at), true)
            override fun onZoom(centroid: Offset, pan: Offset, zoom: Float) = viewport.change(centroid - pan, pan, zoom)
            override fun onScrubEnd() { lastSpot = null }
            override fun onScrub(at: Offset, isStart: Boolean) {
                if (viewport.isZoomed) {
                    if (!isStart) viewport.change(last, at - last, 1f)
                    last = at
                    return
                }
                val spot = findNow(at) ?: return
                if (spot == lastSpot) return
                lastSpot = spot
                pick(spot, false)
                haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
            }
        }
    }
    return chartTouch(touch)
}

// --- what changes ------------------------------------------------------------------------------------------------------------------------

@Composable
private fun rememberPictures(scene: Scene, rest: GrafanaRest?): Pictures {
    val loaded = remember { mutableStateMapOf<String, AnyPicture>() }
    val wanted = remember(scene) { (scene.looks.flatMap { listOf(it.image, it.icon) } + scene.image).filterNotNull().distinct() }
    LaunchedEffect(wanted, rest) {
        for (path in wanted) if (path !in loaded) launch {
            val address = fullAddress(path, rest) ?: return@launch
            (cachedAnyPicture(address) ?: loadAnyPicture(address, rest))?.let { loaded[path] = it }
        }
    }
    return remember(rest) { { path -> path?.let { loaded[it] ?: fullAddress(it, rest)?.let(::cachedAnyPicture) } } }
}

/** The way from the values before to those of now. */
@Stable
private class Change(val before: Scene?) {
    private val way = Animatable(if (before == null) 1f else 0f)
    val progress: Float get() = way.value
    suspend fun run() {
        if (before == null) return
        if (ValueAnimator.areAnimatorsEnabled()) way.animateTo(1f, tween(500, easing = FastOutSlowInEasing)) else way.snapTo(1f)
    }
}

@Composable
private fun rememberChange(scene: Scene, isStreaming: Boolean): Change {
    val last = remember { arrayOfNulls<Scene>(1) }
    val change = remember(scene) { Change(last[0]?.takeIf { it.plan === scene.plan && !isStreaming }) }
    SideEffect { last[0] = scene }
    LaunchedEffect(change) { change.run() }
    return change
}

/** The time for all that turns, blinks and flows. Turns are added up, so that another speed doesn't make a rotor jump. */
@Stable
private class Clock {
    var time by mutableFloatStateOf(0f)
        private set
    private val turned = HashMap<Int, Float>()

    // Read after [time], which changes with them.
    fun turns(spot: Int, part: Int): Float = if (time < 0) 0f else turned[spot * 8 + part] ?: (0.09f * (spot % 7))

    fun pass(seconds: Float, scene: Scene) {
        scene.looks.forEachIndexed { i, look ->
            look.speeds.forEachIndexed { part, speed -> if (speed != 0f) turned[i * 8 + part] = (turns(i, part) + speed * seconds) % 1f }
        }
        time = (time + seconds) % 3600f
    }
}

@Composable
private fun rememberClock(scene: Scene, isSeen: Boolean): Clock {
    val clock = remember(scene.plan) { Clock() }
    if (scene.isMoving && isSeen) LaunchedEffect(clock, scene) {
        if (!ValueAnimator.areAnimatorsEnabled()) return@LaunchedEffect
        var last = withInfiniteAnimationFrameMillis { it }
        while (true) withInfiniteAnimationFrameMillis {
            clock.pass(((it - last) / 1000f).coerceIn(0f, 0.1f), scene)
            last = it
        }
    }
    return clock
}
