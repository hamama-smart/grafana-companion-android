package io.github.yogevm15.grafana.dashboard.panels.nodegraph

import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.FitScreen
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import androidx.core.content.getSystemService
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.dashboard.chart.ChartLegend
import io.github.yogevm15.grafana.dashboard.chart.ChartTouch
import io.github.yogevm15.grafana.dashboard.chart.LegendItem
import io.github.yogevm15.grafana.dashboard.chart.LegendOptions
import io.github.yogevm15.grafana.dashboard.chart.chartTouch
import io.github.yogevm15.grafana.dashboard.chart.tabular
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import io.github.yogevm15.grafana.dashboard.panels.matrix.ColorBar
import io.github.yogevm15.grafana.dashboard.panels.matrix.PanelWithLegend
import io.github.yogevm15.grafana.dashboard.panels.matrix.Picked
import io.github.yogevm15.grafana.dashboard.panels.matrix.Tip
import io.github.yogevm15.grafana.dashboard.panels.matrix.rememberReveal
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** As many as Grafana shows at first. */
private const val MAX_NODES = 200
private const val MORE_NODES = 100
/** More than this can't be laid out while someone waits. */
private const val MOST_NODES = 600

/** A node or an edge, by its number in the scene, and where to point at it. */
internal class Spot(val scene: Scene, val node: Int?, val edge: Int?)

/** Things and how they're connected, such as services and the requests between them. */
@Composable
fun NodeGraphPanel(props: PanelProps, modifier: Modifier = Modifier) {
    val options = props.panel.options
    var chosen by rememberSaveable { mutableStateOf<String?>(null) }
    val kind = LayoutKind.of(chosen ?: options.text("layoutAlgorithm"))
    var limit by rememberSaveable { mutableIntStateOf(MAX_NODES) }
    var open by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var isolated by rememberSaveable { mutableStateOf<String?>(null) }
    var view by remember { mutableStateOf(IntSize.Zero) }
    var scene by remember { mutableStateOf<Scene?>(null) }
    var isNothing by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    val measurer = rememberMeasurer()
    val styles = textStyles()
    // Small changes of the size, as from a legend, don't need another layout.
    val shape = if (view.width == 0 || view.height == 0) null else (ln(view.width.toFloat() / view.height) * 4).roundToInt()
    LaunchedEffect(props.frames, options, props.isDark, kind, limit, open, measurer, styles, shape) {
        if (shape == null) return@LaunchedEffect
        val before = scene
        val aspect = view.width.toFloat() / view.height
        val next = withContext(Dispatchers.Default) {
            graphOf(props.frames, options, props.isDark)?.let { sceneOf(it, Selection(limit, open.toSet()), kind, aspect, measurer, styles, unitOf(density), before) }
        }
        isNothing = next == null
        scene = next
    }

    val legend = remember(options) { LegendOptions.of(options) }
    val graph = scene?.graph
    PanelWithLegend(modifier) { most ->
        Box(Modifier.weight(1f).fillMaxWidth().onSizeChanged { view = it }) {
            val now = scene
            when {
                now != null -> Stage(
                    now, props, isolated, Size(view.width.toFloat(), view.height.toFloat()), onOpen = { open = open + it },
                    onMore = if (limit < MOST_NODES) ({ limit += MORE_NODES }) else null, onLayout = { chosen = it.id },
                )
                isNothing -> Text(
                    stringResource(R.string.dash_nodegraph_nothing), Modifier.align(Alignment.Center).padding(horizontal = 24.dp), textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                else -> Waiting(Modifier.align(Alignment.Center))
            }
        }
        val below = Modifier.padding(start = 10.dp, end = 10.dp, bottom = 8.dp)
        if (graph != null && legend.isShown && graph.arcs.isNotEmpty()) {
            fun isolate(name: String) { isolated = name.takeIf { it != isolated } }
            ChartLegend(
                graph.arcs.map { LegendItem(it.name, it.color, isHidden = isolated != null && it.name != isolated) }, legend, { isolate(it) }, { isolate(it) }, below,
                if (props.isExpanded) most else most.coerceAtMost(60.dp * density.fontScale), props.isExpanded,
            )
        }
        if (legend.isShown) graph?.colors?.let { ColorBar(it.colors, it.low, it.high, below.align(Alignment.CenterHorizontally)) }
    }
}

/** Pixels per dp in the graph. With a large font, circles are larger too, so that the values still fit in there. */
private fun unitOf(density: Density): Float = density.density * sqrt(density.fontScale).coerceIn(1f, 1.4f)

@Composable
private fun textStyles(): TextStyles {
    val type = MaterialTheme.typography
    return remember(type) {
        val title = type.labelMedium.copy(textAlign = TextAlign.Center, textDirection = TextDirection.ContentOrLtr, fontWeight = FontWeight.Medium)
        TextStyles(
            title, type.labelSmall.copy(textAlign = TextAlign.Center, textDirection = TextDirection.ContentOrLtr, fontWeight = FontWeight.Normal),
            type.labelMedium.tabular.copy(textDirection = TextDirection.Ltr, fontWeight = FontWeight.SemiBold),
            type.labelSmall.tabular.copy(textDirection = TextDirection.Ltr, fontWeight = FontWeight.Normal),
        )
    }
}

/** Only when it takes long enough to wonder. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Waiting(modifier: Modifier) {
    var isLong by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(300); isLong = true }
    if (isLong) LoadingIndicator(modifier.size(48.dp))
}

@Composable
private fun BoxScope.Stage(
    scene: Scene, props: PanelProps, isolated: String?, view: Size, onOpen: (String) -> Unit, onMore: (() -> Unit)?, onLayout: (LayoutKind) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val unit = unitOf(density)
    val glide = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    val camera = rememberSaveable(saver = Camera.Saver) { Camera() }
    val picked = remember { Picked<Spot>() }
    val spot = remember(picked.now, scene) { picked.now?.let { follow(it, scene) } }
    LaunchedEffect(scene, view, density) {
        camera.view = view
        camera.density = unit
        camera.open(scene, scope, glide)
    }

    fun show(next: Spot?) {
        val before = picked.recent()?.let { follow(it, scene) }
        // A second tap takes it back.
        val isSame = next != null && before != null && before.node == next.node && before.edge == next.edge
        if (next != null && !isSame) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
        picked.pick(next.takeUnless { isSame })
    }
    fun tap(at: Offset) = show(find(scene, camera, at, 24 * density.density))

    val reveal = rememberReveal()
    val move = remember(scene) { Animatable(if (scene.past == null) 1f else 0f) }
    LaunchedEffect(move) { move.animateTo(1f, tween(520)) }
    val focus = remember(scene, spot, isolated) { spot?.let { focusOn(scene, it.node, it.edge) } ?: isolated?.let { focusOnArc(scene, it) } }
    val last = remember(scene) { arrayOfNulls<Focus>(1) }
    if (focus != null) last[0] = focus
    val dim by animateFloatAsState(if (focus != null) 1f else 0f, tween(220), label = "dim")

    val colors = MaterialTheme.colorScheme
    val picture = rememberPicture(scene, if (props.panel.isTransparent && !props.isExpanded) colors.surface else colors.surfaceContainerLow)
    val measurer = rememberMeasurer()
    val label = textStyles()
    val words = remember(scene, focus, measurer) { focus?.edges.orEmpty().let { edges -> if (edges.size > 60) emptyList() else wordsOf(scene, edges, measurer, label) } }
    val title = remember(scene, spot, measurer) {
        spot?.node?.let { measurer.measure(scene.graph.nodes[it].title, label.title, constraints = Constraints(maxWidth = (220 * density.density).toInt()), maxLines = 3) }
    }
    val description = descriptionOf(scene.graph)
    // Not a reference to the function: that would count as the same one, whatever it captured.
    val touch = if (props.isExpanded) Modifier.movingFreely(camera, scope, onTap = { tap(it) }, onDoubleTap = { camera.zoomIn(it, scope, glide) })
    else Modifier.chartTouch(object : ChartTouch {
        override val canZoom = true
        override fun onTap(at: Offset) = tap(at)
        override fun onScrubEnd() = Unit
        override fun onScrub(at: Offset, isStart: Boolean) {
            val next = find(scene, camera, at, 40 * density.density) ?: return
            val now = picked.now
            if (now == null || now.node != next.node || now.edge != next.edge) show(next)
        }
        override fun onZoom(centroid: Offset, pan: Offset, zoom: Float) {
            picked.pick(null)
            camera.stop()
            camera.zoom(zoom, centroid, pan)
        }
    })
    Canvas(Modifier.fillMaxSize().clipToBounds().then(touch).semantics { contentDescription = description }) {
        with(picture) { draw(camera, reveal(), move.value, dim, focus ?: last[0], words, title) }
    }
    SpokenNodes(scene, camera) { show(Spot(scene, it, null)) }

    val button = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
    val hiddenCount = scene.total - scene.size
    if (hiddenCount > 0) MoreChip(hiddenCount, onMore, button.align(Alignment.BottomStart))
    if (props.isExpanded) Column(Modifier.align(Alignment.TopEnd).padding(end = 8.dp), horizontalAlignment = Alignment.End) {
        FitButton { camera.fit(scene, scope, glide) }
        if (!scene.graph.hasFixedPlaces) LayoutButton(scene.kind, onLayout)
    } else {
        val isMoved by remember(camera) { derivedStateOf { camera.isMoved } }
        AnimatedVisibility(isMoved, button.align(Alignment.BottomEnd), fadeIn() + scaleIn(), fadeOut() + scaleOut()) { FitButton { camera.fit(scene, scope, glide) } }
    }

    val now = spot ?: return
    val detail = remember(now) { detailOf(now) }
    val neighbours = now.node?.let { scene.hidden[it] } ?: 0
    val expand: (() -> Unit)? = if (neighbours == 0) null else ({ onOpen(scene.graph.nodes[now.node!!].id) })
    if (props.isExpanded) {
        var covered by remember { mutableIntStateOf(0) }
        DetailCard(
            detail, neighbours, onNeighbours = expand, onLinks = { props.host.openLinks(detail.title, detail.links) }, onClose = { picked.pick(null) },
            Modifier.align(Alignment.BottomCenter).onSizeChanged { covered = it.height },
        )
        LaunchedEffect(now, covered) {
            if (covered == 0) return@LaunchedEffect
            // With everything next to it, if there's room.
            val nodes = scene.graph.nodes.indices.filter { focus?.hasNode?.get(it) == true }
            val (xs, ys) = scene.placement.let { p -> nodes.map { p.xs[it] } to nodes.map { p.ys[it] } }
            val area = Rect(xs.min(), ys.min(), xs.max(), ys.max())
            val edge = 40 * unit
            camera.reveal(area, placeOf(now), Rect(edge, edge, view.width - edge, maxOf(view.height - covered - edge * 1.4f, edge)), scope, glide)
        }
    } else {
        val at = camera.toView(placeOf(now)) - Offset(0f, now.node?.let { scene.graph.nodes[it].radius * camera.scale } ?: 0f)
        Tip(
            detail.title, detail.rows.take(6), Offset(at.x.coerceIn(0f, view.width), at.y.coerceIn(0f, view.height)), { picked.close() }, detail.links,
            { props.host.openLinks(detail.title, detail.links) }, more = (detail.rows.size - 6).coerceAtLeast(0),
            extra = expand?.let { { Neighbours(neighbours, it) } },
        )
    }
}

@Composable
private fun rememberMeasurer(): TextMeasurer {
    val density = LocalDensity.current
    val fonts = LocalFontFamilyResolver.current
    return remember(density, fonts) { TextMeasurer(fonts, density, LayoutDirection.Ltr, 0) }
}

@Composable
private fun rememberPicture(scene: Scene, back: Color): Picture {
    val names = remember(scene) { scene.graph.nodes.mapNotNullTo(LinkedHashSet()) { it.icon }.toList() }
    val icons = HashMap<String, Painter>()
    for (name in names) nodeIcon(name)?.let { image -> key(name) { icons[name] = rememberVectorPainter(image) } }
    val scheme = MaterialTheme.colorScheme
    val measurer = rememberMeasurer()
    val style = MaterialTheme.typography.labelSmall.tabular
    return remember(scene, scheme, back, style, measurer) {
        Picture(scene, scheme, back, icons, scene.hidden.map { if (it == 0) null else measurer.measure("+$it", style) })
    }
}

private fun wordsOf(scene: Scene, edges: List<Int>, measurer: TextMeasurer, styles: TextStyles): List<EdgeWords> = edges.mapNotNull { i ->
    val e = scene.graph.edges[i]
    val text = listOf(e.main, e.secondary).filter { it.isNotEmpty() }.joinToString("  ·  ")
    if (text.isEmpty()) null else EdgeWords(i, measurer.measure(text, styles.main, maxLines = 1))
}

/** The same node or edge in newer data; null when it's gone. */
private fun follow(spot: Spot, scene: Scene): Spot? {
    if (spot.scene === scene) return spot
    if (spot.node != null) return scene.places[spot.scene.graph.nodes[spot.node].id]?.let { Spot(scene, it, null) }
    val old = spot.scene.graph.edges[spot.edge ?: return null]
    fun name(s: Scene, i: Int) = s.graph.nodes[i].id
    val found = scene.graph.edges.indexOfFirst { it.id == old.id && name(scene, it.from) == name(spot.scene, old.from) && name(scene, it.to) == name(spot.scene, old.to) }
    return if (found < 0) null else Spot(scene, null, found)
}

/** The node under the finger, or close to it, else the edge. */
private fun find(scene: Scene, camera: Camera, at: Offset, reach: Float): Spot? {
    val p = camera.toGraph(at)
    val scale = camera.scale
    if (scale <= 0f || scene.size == 0) return null
    val away = FloatArray(scene.size) { ((scene.at(it) - p).getDistance() - scene.graph.nodes[it].radius) * scale }
    val nearest = away.indices.minBy { away[it] }
    if (away[nearest] <= 0) return Spot(scene, nearest, null)
    if (scene.showsEdges) {
        val lines = scene.curves.indices.minByOrNull { scene.curves[it].distanceTo(p) }
        // A small circle still gets a whole fingertip, but not the line right below that.
        if (lines != null && scene.curves[lines].distanceTo(p) * scale < minOf(reach * 0.7f, away[nearest])) return Spot(scene, null, lines)
    }
    return if (away[nearest] < reach) Spot(scene, nearest, null) else null
}

private fun placeOf(spot: Spot): Offset = spot.node?.let { spot.scene.at(it) } ?: spot.scene.curves[spot.edge!!].middle

@Composable
private fun descriptionOf(graph: Graph): String {
    val names = remember(graph) { graph.nodes.indices.sortedByDescending { graph.weights[it] }.take(5).joinToString { graph.nodes[it].title } }
    return stringResource(
        R.string.dash_nodegraph_description, pluralStringResource(R.plurals.dash_nodegraph_nodes, graph.nodes.size, graph.nodes.size),
        pluralStringResource(R.plurals.dash_nodegraph_connections, graph.edges.size, graph.edges.size), names,
    )
}

/** The nodes for screen readers, where they are, the most connected ones first. All of them only when a screen reader is on. */
@Composable
private fun SpokenNodes(scene: Scene, camera: Camera, onPick: (Int) -> Unit) {
    val context = LocalContext.current
    val most = remember(scene) { if (context.getSystemService<AccessibilityManager>()?.isTouchExplorationEnabled == true) MOST_NODES else 24 }
    val nodes = remember(scene, most) { scene.graph.nodes.indices.sortedByDescending { scene.graph.weights[it] }.take(most) }
    Box(Modifier.fillMaxSize().semantics { isTraversalGroup = true }) {
        for (i in nodes) {
            val node = scene.graph.nodes[i]
            val count = scene.graph.edgesOf[i].size
            val connections = pluralStringResource(R.plurals.dash_nodegraph_connections, count, count)
            val words = remember(scene, connections) {
                (listOf(node.title, node.subtitle) + node.details().map { "${it.name} ${it.value}" } + connections).filter { it.isNotEmpty() }.joinToString()
            }
            Box(
                Modifier.absoluteOffset { (camera.toView(scene.at(i)) - Offset(24.dp.toPx(), 24.dp.toPx())).round() }.size(48.dp)
                    .semantics { contentDescription = words; onClick { onPick(i); true } },
            )
        }
    }
}

@Composable
private fun FitButton(onClick: () -> Unit) = FilledTonalIconButton(onClick) { Icon(Icons.Rounded.FitScreen, stringResource(R.string.dash_nodegraph_fit)) }

@Composable
private fun LayoutButton(kind: LayoutKind, onLayout: (LayoutKind) -> Unit) = Box {
    var isOpen by remember { mutableStateOf(false) }
    FilledTonalIconButton({ isOpen = true }) { Icon(iconOf(kind), stringResource(R.string.dash_nodegraph_layout)) }
    DropdownMenu(isOpen, { isOpen = false }) {
        LayoutKind.entries.forEach { k ->
            DropdownMenuItem(
                { Text(stringResource(nameOf(k))) }, { isOpen = false; onLayout(k) }, leadingIcon = { Icon(iconOf(k), null) },
                trailingIcon = if (k == kind) ({ Icon(Icons.Rounded.Check, null) }) else null,
            )
        }
    }
}

private fun iconOf(kind: LayoutKind): ImageVector = when (kind) {
    LayoutKind.LAYERED -> Icons.Rounded.AccountTree
    LayoutKind.FORCE -> Icons.Rounded.Hub
    LayoutKind.GRID -> Icons.Rounded.GridView
}

private fun nameOf(kind: LayoutKind): Int = when (kind) {
    LayoutKind.LAYERED -> R.string.dash_nodegraph_layered
    LayoutKind.FORCE -> R.string.dash_nodegraph_force
    LayoutKind.GRID -> R.string.dash_nodegraph_grid
}

@Composable
private fun MoreChip(count: Int, onMore: (() -> Unit)?, modifier: Modifier) = Surface(
    { onMore?.invoke() }, modifier.minimumInteractiveComponentSize(), enabled = onMore != null, shape = MaterialTheme.shapes.extraLarge,
    color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
) {
    Text(
        pluralStringResource(R.plurals.dash_nodegraph_more, count, count), Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        style = MaterialTheme.typography.labelMedium,
    )
}

@Composable
internal fun Neighbours(count: Int, onClick: () -> Unit) = FilledTonalButton(onClick) {
    Icon(Icons.Rounded.Add, null, Modifier.size(18.dp))
    Text(pluralStringResource(R.plurals.dash_nodegraph_neighbours, count, count), Modifier.padding(start = 8.dp))
}
