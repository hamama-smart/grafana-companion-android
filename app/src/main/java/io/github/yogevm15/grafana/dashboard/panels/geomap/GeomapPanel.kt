package io.github.yogevm15.grafana.dashboard.panels.geomap

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.ui.chart.fullTime
import io.github.yogevm15.grafana.dashboard.chart.TooltipRow
import io.github.yogevm15.grafana.dashboard.field.ResolvedLink
import io.github.yogevm15.grafana.dashboard.field.textOf
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.geo.Bounds
import io.github.yogevm15.grafana.dashboard.geo.Location
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import io.github.yogevm15.grafana.dashboard.panels.content.cachedPicture
import io.github.yogevm15.grafana.dashboard.panels.content.loadPicture
import io.github.yogevm15.grafana.dashboard.panels.matrix.Picked
import io.github.yogevm15.grafana.dashboard.panels.matrix.Tip
import io.github.yogevm15.grafana.dashboard.panels.matrix.hides
import io.github.yogevm15.grafana.dashboard.panels.matrix.rememberReveal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** A map with layers of data on it: markers, routes, heat, areas and more. */
@Composable
fun GeomapPanel(props: PanelProps, modifier: Modifier = Modifier) {
    val options = props.panel.options
    val scheme = MaterialTheme.colorScheme
    val locale = LocalConfiguration.current.locales[0]
    val look = remember(scheme, props.isDark, locale) { MapLook(
        props.isDark, locale.toLanguageTag().substringBefore('-').let { if (it == "iw") "he" else it },
    ) { MapColors.of(scheme, it) } }
    val settings by produce(MapSettings.known(props.host.rest), props.host.rest) { MapSettings.of(props.host.rest) }
    var layers by remember { mutableStateOf<List<MapLayer>?>(null) }
    // The interpolator changes with every refresh, and so do the frames, so nothing here is asked for twice.
    LaunchedEffect(props.frames, options, settings, look) { settings?.let { s -> layers = loadLayers(LayerEnv(props, s, look)) } }

    BoxWithConstraints(modifier) {
        val most = maxHeight * if (props.isExpanded) 0.35f else 0.3f
        Column(Modifier.fillMaxSize()) {
            val base = remember(settings, options, look, props.interpolator) { settings?.let { baseMap(options.obj("basemap"), it, look, props.interpolator) } }
            Map(props, base, look, layers, Modifier.weight(1f).fillMaxWidth())
            MapLegend(layers.orEmpty().mapNotNull { it.legend }, props.isDark, most)
        }
    }
}

/** [initial] until [load] has an answer. */
@Composable
private fun <T> produce(initial: T?, key: Any?, load: suspend () -> T): State<T?> {
    val state = remember(key) { mutableStateOf(initial) }
    LaunchedEffect(key) { if (state.value == null) state.value = load() }
    return state
}

private class Picks(val hits: List<Hit>, val at: Offset)

@Composable
private fun Map(props: PanelProps, base: TileSource?, look: MapLook, layers: List<MapLayer>?, modifier: Modifier) {
    val options = props.panel.options
    val scheme = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val view = remember(options) { ViewOptions.of(options.obj("view")) }
    val viewKey = options.obj("view").toString()
    var saved by rememberSaveable(viewKey, stateSaver = listSaver<List<Double>, Double>({ it }, { it })) { mutableStateOf(emptyList()) }
    val hasZoom = options.obj("controls")?.optBoolean("showZoom", true) != false
    val covered = if (!hasZoom) 0f else if (LocalLayoutDirection.current == LayoutDirection.Rtl) -36f else 36f
    val camera = remember(viewKey, density.density, covered) { Camera(view, density.density, covered) }
    val motion = remember(camera) { CameraMotion(camera, scope) }
    val colors = remember(base, look) { (base as? PaintedTiles)?.colors ?: look.colorsOf(look.isDark) }
    val picks = remember(viewKey) { Picked<Picks>() }
    var step by remember { mutableIntStateOf(0) }
    val data = remember(layers, view) { dataBounds(layers.orEmpty(), view) }

    val store = TileStore.of(LocalContext.current)
    val tiles = remember(base, store) { base?.let { TileLayer(it, store, scope, density.density) } }
    val sources = layers?.filterIsInstance<TilesLayer>()?.map { it.source to it.opacity }
    val more = remember(sources, store) { sources.orEmpty().map { (source, opacity) -> TileLayer(source, store, scope, density.density, opacity) } }
    val allTiles = remember(tiles, more) { listOfNotNull(tiles) + more }

    val reveal = rememberReveal()
    val fontScale = density.fontScale
    val painter = remember(camera, colors, fontScale) { LayerPainter(camera, density.density, fontScale, colors) }
    val nameStyle = remember(colors, fontScale) { NameStyle(colors, density.density, fontScale) }
    val names = remember(tiles) { ShownNames() }
    /** Goes up with each frame while something fades in. */
    var frame by remember { mutableIntStateOf(0) }
    var pictures by remember { mutableIntStateOf(0) }
    val heat = remember { mutableStateOf(emptyMap<String, HeatImage>()) }

    // Where to look: where the user left it, or where the dashboard says. When it's told to show all data, new data moves it.
    LaunchedEffect(camera, layers == null, data, view) {
        snapshotFlow { camera.width > 0 && camera.height > 0 }.collect { hasSize ->
            if (!hasSize) return@collect
            if (!camera.isReady && saved.size == 3) {
                camera.moveTo(saved[0], saved[1], saved[2])
                camera.isMoved = true
            } else if (!camera.isMoved && (!view.isFit || layers != null)) {
                val (x, y, zoom) = camera.home(data)
                if (camera.isReady && view.isFit) motion.moveTo(x, y, zoom) else camera.moveTo(x, y, zoom)
            }
        }
    }
    LaunchedEffect(camera) { snapshotFlow { if (camera.isMoved) listOf(camera.x, camera.y, camera.zoom) else emptyList() }.collectLatest { delay(300); saved = it } }

    for (layer in allTiles) LaunchedEffect(layer, camera) {
        snapshotFlow { if (camera.isReady) camera.tiles(layer.level(camera.zoom), view.noRepeat).map { it.first }.distinct() else emptyList() }.collectLatest { wanted ->
            // Tiles that only pass by aren't worth a request.
            delay(40)
            layer.want(wanted)
            while (true) {
                delay(TileLayer.RETRY_MS + 100)
                if (layer.hasFailed) layer.want(wanted)
            }
        }
    }
    LaunchedEffect(allTiles, names) {
        snapshotFlow { allTiles.sumOf { it.version } + names.version }.collectLatest {
            val until = SystemClock.uptimeMillis() + TileLayer.FADE_MS.toLong() + 50
            while (SystemClock.uptimeMillis() < until) withFrameNanos { frame++ }
            frame = 0
        }
    }
    if (tiles != null && (base as? PaintedTiles)?.hasNames == true) LaunchedEffect(tiles, camera, nameStyle, layers) {
        // While it zooms, names stay as they are, until they'd be too close to each other or too far apart.
        snapshotFlow { if (camera.isReady) Triple(
            Math.round(camera.zoom * 4), camera.tiles(tiles.level(camera.zoom), view.noRepeat).map { TileStore.coarser(it.first) }.toSet(),
            tiles.version,
        ) else null }.conflate().collectLatest { now ->
            val sight = now?.second ?: return@collectLatest
            delay(60)
            val zoom = now.first / 4.0
            val known = sight.mapNotNull { tile -> tiles.names(tile)?.let { tile to it } }
            if (known.isEmpty()) return@collectLatest
            val world = camera.world
            names.show(withContext(Dispatchers.Default) { placeNames(
                known, zoom, world, density.density, nameStyle, textsOf(layers.orEmpty(), world, density.density, fontScale),
            ) })
        }
    }
    val heats = layers.orEmpty().filterIsInstance<HeatLayer>()
    if (heats.isNotEmpty()) LaunchedEffect(layers, camera) {
        snapshotFlow { if (camera.isReady) listOf(camera.x, camera.y, camera.world, camera.width, camera.height) else null }.conflate().collect { c ->
            c ?: return@collect
            val copies = camera.copies
            heat.value = withContext(Dispatchers.Default) {
                heats.mapNotNull { layer -> heatImage(layer, c[0], c[1], c[2], c[3], c[4], copies, density.density)?.let { layer.name to it } }.toMap()
            }
        }
    }
    LaunchedEffect(layers) {
        val wanted = layers.orEmpty().flatMap { l -> if (l is PhotoLayer) l.pictures.filterNotNull() else if (l is PinLayer) listOfNotNull(l.picture) else emptyList() }.distinct()
        val few = Semaphore(4)
        for (address in wanted.take(300)) if (cachedPicture(address) == null) launch { few.withPermit { if (loadPicture(address, props.host.rest) != null) pictures++ } }
    }

    val hasTooltip = options.obj("tooltip")?.text("mode") != "none"
    val places = layers.orEmpty().sumOf(::placesIn)
    val description = pluralStringResource(R.plurals.dash_geomap_description, places, places, layers.orEmpty().joinToString { it.name })
    var strays by remember { mutableIntStateOf(0) }
    Box(modifier.clipToBounds()) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val width = constraints.maxWidth.toFloat()
                val height = constraints.maxHeight.toFloat()
                remember(camera, width, height) { camera.resize(width, height); 0 }
                Spacer(
                    Modifier.fillMaxSize().semantics { contentDescription = description }.mapTouch(
                        camera, motion, props.isExpanded,
                        onTap = { at ->
                            val before = picks.recent()
                            val found = if (hasTooltip) hits(layers.orEmpty(), camera, at.x, at.y, density.density) else emptyList()
                            if (found.isEmpty() || before != null && before.hits.first().isSame(found.first())) picks.pick(null) else {
                                step = 0
                                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                val first = found.first()
                                val isArea = first.shape != null
                                picks.pick(Picks(
                                    found,
                                    if (isArea) at else Offset(
                                        nearestCopy(camera, first, at.x) + first.shiftX * density.density,
                                        camera.screenY(first.y) + (first.shiftY - first.radius) * density.density,
                                    ),
                                ))
                            }
                            found.isNotEmpty() || before != null
                        },
                        onStray = { strays++ },
                        onMove = { picks.pick(null) },
                    ).drawBehind {
                        val canvas = drawContext.canvas.nativeCanvas
                        canvas.drawColor(colors.land.toArgb())
                        if (!camera.isReady) return@drawBehind
                        // Above the end of the map there's more sea, and below it more ice.
                        if (base is PaintedTiles) camera.screenY(0.0).let { if (it > 0) drawRect(colors.water, size = size.copy(height = it)) }
                        // Reading them brings the next frame.
                        val isFading = frame > 0
                        pictures.hashCode()
                        val now = if (isFading) SystemClock.uptimeMillis() else Long.MAX_VALUE
                        tiles?.let { drawTiles(canvas, it, camera, view.noRepeat, now) }
                        for (name in names.now) for (copy in camera.copies) {
                            val x = camera.screenX(name.x + copy)
                            val y = camera.screenY(name.y)
                            if (x > -80 * density.density && x < size.width + 80 * density.density && y > -20 * density.density && y < size.height + 20 * density.density) nameStyle.draw(this, name, x, y, names.fade(name, now))
                        }
                        var next = 0
                        for (layer in layers.orEmpty()) if (layer is TilesLayer) more.getOrNull(next++)?.let { drawTiles(canvas, it, camera, view.noRepeat, now) } else painter.draw(canvas, layer, heat.value[layer.name], reveal())
                        val time = props.cursor.shownIn(props.id)
                        if (time != null) for (layer in layers.orEmpty()) if (layer is RouteLayer) painter.moment(canvas, layer, time, colors.text.toArgb())
                        picks.now?.hits?.getOrNull(step)?.let { painter.mark(canvas, it, colors.text.toArgb(), colors.land.toArgb()) }
                    },
                )
            }
        }
        val controls = options.obj("controls")
        MapButtons(
            hasZoom, camera.isMoved,
            onZoom = { by -> camera.isMoved = true; picks.pick(null); motion.zoomTo(
                Math.round(camera.zoom + by).toDouble(), Offset(camera.width.toFloat() / 2, camera.height.toFloat() / 2),
            ) },
            onHome = { camera.isMoved = false; picks.pick(null); camera.home(data).let { (x, y, zoom) -> motion.moveTo(x, y, zoom) } },
            Modifier.align(Alignment.TopEnd).padding(10.dp),
        )
        val credits = allTiles.flatMap { it.source.credits }.distinct()
        val about = stringResource(R.string.dash_geomap_credits)
        Credits(credits, colors, onOpen = {
            val links = credits.mapNotNull { c -> c.url?.let { ResolvedLink(c.text, it, opensOutside = true) } }
            if (links.size == 1) props.host.openUrl(links[0].url) else if (links.isNotEmpty()) props.host.openLinks(about, links)
        }, Modifier.align(Alignment.BottomEnd).padding(6.dp))
        val isReady by remember(camera) { derivedStateOf { camera.isReady } }
        if (controls?.optBoolean("showScale") == true && isReady) ScaleBar(
            camera, controls.text("scaleUnits"), colors, Modifier.align(Alignment.BottomStart).padding(10.dp),
        )

        var showsHint by remember { mutableStateOf(false) }
        LaunchedEffect(strays) { if (strays > 0) { showsHint = true; delay(1600); showsHint = false } }
        val isOffline = tiles?.isOffline == true
        AnimatedVisibility(
            showsHint || isOffline,
            Modifier.align(if (isOffline && !showsHint) Alignment.TopCenter else Alignment.Center).padding(top = 12.dp), enter = fadeIn(),
            exit = fadeOut(),
        ) {
            MapNote(stringResource(if (showsHint || !isOffline) R.string.dash_geomap_two_fingers else R.string.dash_geomap_offline))
        }
        picks.now?.let { p -> HitTip(p, step, props, onStep = { step = it }, onClose = picks::close) }
    }
}

/** The names of places on the map now, and since when. */
private class ShownNames {
    var version by mutableIntStateOf(0)
        private set
    var now by mutableStateOf(emptyList<PlacedName>())
        private set
    private var since = emptyMap<PlaceName, Long>()

    fun show(names: List<PlacedName>) {
        val time = SystemClock.uptimeMillis()
        since = names.associate { it.name to (since[it.name] ?: time) }
        now = names
        version++
    }

    fun fade(name: PlacedName, at: Long): Float = ((at - (since[name.name] ?: 0)) / TileLayer.FADE_MS).coerceIn(0f, 1f)
}

/** What the view has to hold when it's told to show all data. */
private fun dataBounds(layers: List<MapLayer>, view: ViewOptions): Bounds {
    val all = Bounds()
    for (layer in layers) if (view.layer == null || view.layer == layer.name) all.add(if (view.lastOnly && view.layer != null) layer.last else layer.bounds)
    return all
}

private fun placesIn(layer: MapLayer): Int = when (layer) {
    is MarkerLayer -> layer.points.size + layer.shapes.size
    is HeatLayer -> layer.points.size
    is RouteLayer -> layer.points.size
    is ShapeLayer -> layer.shapes.size + (layer.markers?.points?.size ?: 0)
    is NetworkLayer -> layer.nodes.points.size
    is PhotoLayer -> layer.points.size
    is PinLayer -> 1
    is NightLayer, is TilesLayer -> 0
}

private fun nearestCopy(camera: Camera, hit: Hit, x: Float): Float = camera.copies.map { camera.screenX(hit.x + it) }.minBy { kotlin.math.abs(it - x) }

private val tilePaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

/** Draws the tiles in sight. Where one is missing, a part of a coarser one or some finer ones stand in. */
private fun drawTiles(canvas: Canvas, layer: TileLayer, camera: Camera, noRepeat: Boolean, now: Long) {
    layer.version.hashCode()
    val level = layer.level(camera.zoom)
    val visible = camera.tiles(level, noRepeat)
    val target = Rect()
    val source = Rect()
    fun place(tile: Tile, copy: Int) {
        val count = (1 shl tile.level).toDouble()
        // Whole pixels, so there are no seams.
        target.set(
            Math.floor(camera.screenX(tile.x / count + copy).toDouble()).toInt(), Math.floor(camera.screenY(tile.y / count).toDouble()).toInt(),
            Math.floor(camera.screenX((tile.x + 1) / count + copy).toDouble()).toInt(),
            Math.floor(camera.screenY((tile.y + 1) / count).toDouble()).toInt(),
        )
    }
    for ((tile, copy) in visible) {
        val picture = layer.picture(tile)
        val fade = if (picture == null) 0f else layer.fade(tile, now)
        // Layers that let the map below through would show both.
        if (fade < 1 && layer.opacity == 1f || picture == null) {
            var up = 1
            var standIn: android.graphics.Bitmap? = null
            while (up <= minOf(level, 6) && standIn == null) { standIn = layer.picture(Tile(level - up, tile.x shr up, tile.y shr up)); if (standIn == null) up++ }
            if (standIn != null) {
                val parts = 1 shl up
                val side = standIn.width.toFloat() / parts
                source.set(
                    (tile.x % parts * side).toInt(), (tile.y % parts * side).toInt(),
                    ((tile.x % parts + 1) * side).toInt().coerceAtLeast((tile.x % parts * side).toInt() + 1),
                    ((tile.y % parts + 1) * side).toInt().coerceAtLeast((tile.y % parts * side).toInt() + 1),
                )
                place(tile, copy)
                tilePaint.alpha = (255 * layer.opacity).toInt()
                canvas.drawBitmap(standIn, source, target, tilePaint)
            } else for (dx in 0..1) for (dy in 0..1) {
                val finer = Tile(level + 1, tile.x * 2 + dx, tile.y * 2 + dy)
                val part = layer.picture(finer) ?: continue
                place(finer, copy)
                tilePaint.alpha = (255 * layer.opacity).toInt()
                canvas.drawBitmap(part, null, target, tilePaint)
            }
        }
        if (picture != null) {
            place(tile, copy)
            tilePaint.alpha = (255 * layer.opacity * fade).toInt()
            canvas.drawBitmap(picture, null, target, tilePaint)
        }
    }
}

/** What is known about a place, and the way to others beside it. */
@Composable
private fun HitTip(picks: Picks, step: Int, props: PanelProps, onStep: (Int) -> Unit, onClose: () -> Unit) {
    val hit = picks.hits.getOrNull(step) ?: return
    val most = if (props.isExpanded) 14 else 7
    val fields = hit.frame?.fields.orEmpty().filter { !it.hides("tooltip") && it.type != FieldType.FRAMES && !Location.isGeo(it.field) }
    val colorBy = hit.layer.legend?.field?.field
    val all = if (hit.feature != null) hit.feature.properties.filterValues { it != null }.map { (name, value) -> TooltipRow(name, textOf(value).take(60)) } else fields.map { f ->
        val value = if (f.type == FieldType.TIME && f.config.unit == null) (f.field.values.getOrNull(hit.row) as? Number)?.let { fullTime(it.toLong(), 0, props.zone) }.orEmpty() else f.at(hit.row).full
        val isColor = colorBy != null && f.field.name == colorBy.name && f.field.numbers.getOrNull(hit.row) == colorBy.numbers.getOrNull(hit.row)
        TooltipRow(
            f.name, value.take(60),
            if (isColor) hit.layer.legend!!.field!!.at(hit.row).color else androidx.compose.ui.graphics.Color.Unspecified,
        )
    }
    val links = remember(hit) { fields.flatMap { it.links(hit.row) }.distinct() }
    val title = hit.layer.name
    Tip(
        title, all.take(most), picks.at, onClose, links, { props.host.openLinks(title, links) }, more = (all.size - most).coerceAtLeast(0),
        extra = if (picks.hits.size > 1) ({ Stepper(step, picks.hits.size, onStep) }) else null,
    )
}
