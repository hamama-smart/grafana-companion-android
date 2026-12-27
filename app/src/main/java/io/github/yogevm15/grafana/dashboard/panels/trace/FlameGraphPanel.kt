package io.github.yogevm15.grafana.dashboard.panels.trace

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Highlight
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.TableRows
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material.icons.rounded.WaterfallChart
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.ui.LocalContentActions
import io.github.yogevm15.grafana.dashboard.chart.TooltipRow
import io.github.yogevm15.grafana.dashboard.chart.tabular
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import io.github.yogevm15.grafana.dashboard.panels.content.ListHint
import io.github.yogevm15.grafana.dashboard.panels.content.fadingEdge
import io.github.yogevm15.grafana.dashboard.panels.content.finiteHeight
import io.github.yogevm15.grafana.dashboard.panels.matrix.Picked
import io.github.yogevm15.grafana.dashboard.panels.matrix.Tip
import io.github.yogevm15.grafana.dashboard.panels.matrix.rememberPrepared
import kotlinx.coroutines.launch

/** A profile and the blocks to draw, which belong together. */
private class FlameDrawing(val profile: Profile, val flame: Flame, /** The function it's about, when not all is shown. */ val around: String?)

private data class TouchedBlock(val block: Int, val at: Offset)

/** Where a program spends its time or memory, as blocks as wide as their part of it, and as a table. */
@Composable
fun FlameGraphPanel(props: PanelProps, modifier: Modifier = Modifier) {
    val onlyGraph = props.panel.options.optBoolean("showFlameGraphOnly")
    var around by rememberSaveable { mutableStateOf<String?>(null) }
    var hidesChains by rememberSaveable { mutableStateOf(true) }
    val frame = props.frames.firstOrNull()
    val prepared = rememberPrepared(frame?.rows ?: 0, frame, around, hidesChains) {
        val profile = frame?.let(Profile::of)?.takeIf { it.sum > 0 }
        val label = around?.let { profile?.names?.indexOf(it) }?.takeIf { it >= 0 }
        // The table is worked out here too, for this may be away from the main thread.
        profile?.functions
        listOfNotNull(profile?.let { FlameDrawing(it, if (label != null) flameAround(it, label) else flameOf(it, hidesChains), around.takeIf { label != null }) })
    } ?: return
    val drawing = prepared.firstOrNull()
    if (drawing == null) {
        ListHint(Icons.Rounded.LocalFireDepartment, stringResource(R.string.dash_trace_no_profile), modifier)
        return
    }
    val profile = drawing.profile
    val flame = drawing.flame

    var isTable by rememberSaveable { mutableStateOf(false) }
    var scheme by rememberSaveable(profile.isDiff) { mutableStateOf(if (profile.isDiff) FlameScheme.DIFF else FlameScheme.PACKAGE) }
    val colors = remember(profile, scheme, props.isDark) { FlameColors(profile, scheme, props.isDark) }
    val query = rememberTextFieldState()
    var highlighted by rememberSaveable { mutableStateOf<String?>(null) }
    val words = if (props.isExpanded) query.text.toString() else ""
    val found = remember(profile, highlighted, words) {
        highlighted?.let { name -> BooleanArray(profile.names.size) { profile.names[it] == name } } ?: search(profile.names, words)
    }
    var path by rememberSaveable { mutableStateOf<List<Int>>(emptyList()) }
    val focus = remember(flame, path) { flame.find(path, profile.names) }
    val view = remember { FlameView(flame).also { it.jumpTo(focus) } }
    val shown = remember { arrayOf(drawing) }
    if (shown[0] !== drawing) {
        view.replace(flame, focus, isSame = shown[0].around == drawing.around)
        shown[0] = drawing
    }
    val picked = remember(flame) { Picked<TouchedBlock>() }
    val scope = rememberCoroutineScope()
    val focusOn = { block: Int? ->
        picked.pick(null)
        path = block?.let { flame.pathOf(it, profile.names) }.orEmpty()
        scope.launch { view.moveTo(block) }
        Unit
    }
    val showAround = { name: String? ->
        picked.pick(null)
        path = emptyList()
        around = name
    }

    BoxWithConstraints(modifier.finiteHeight()) {
        val isWide = maxWidth >= 720.dp && !onlyGraph
        Column(Modifier.fillMaxSize()) {
            if (props.isExpanded && !onlyGraph) {
                SearchField(query, stringResource(R.string.dash_trace_search_functions)) { highlighted = null }
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), Arrangement.spacedBy(8.dp),
                    Alignment.CenterVertically,
                ) {
                    if (!isWide) FilterChip(
                        isTable, { isTable = !isTable }, { Text(stringResource(R.string.dash_trace_table)) },
                        leadingIcon = { Icon(Icons.Rounded.TableRows, null, Modifier.size(18.dp)) },
                    )
                    SchemeChip(scheme, profile.isDiff, colors) { scheme = it }
                    if (drawing.around == null) FilterChip(hidesChains, { hidesChains = !hidesChains }, { Text(stringResource(R.string.dash_trace_hide_chains)) })
                }
            }
            val hasPlace = focus != null || drawing.around != null || found != null
            if (!onlyGraph || hasPlace) Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                val steps = rememberScrollState()
                // The last step is where we are.
                LaunchedEffect(focus, steps.maxValue) { steps.animateScrollTo(if (focus == null) 0 else steps.maxValue) }
                Row(
                    Modifier.weight(1f).heightIn(min = 44.dp).horizontalScroll(steps), Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
                ) {
                    Text(
                        if (profile.isDiff) "${profile.text(profile.sum - profile.sumRight)} → ${profile.text(profile.sumRight)}" else profile.text(profile.sum),
                        style = MaterialTheme.typography.titleSmall.tabular.copy(textDirection = TextDirection.Ltr),
                    )
                    if (!hasPlace) Text(
                        pluralStringResource(R.plurals.dash_trace_functions, profile.names.size, profile.names.size),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    drawing.around?.let { Pill(Icons.Rounded.UnfoldMore, shortName(it), null) { showAround(null) } }
                    focus?.let { block ->
                        // Steps back up, from the outermost.
                        if (props.isExpanded) generateSequence(flame.parent[block]) { flame.parent[it] }.takeWhile { it >= 0 }.take(3).toList().asReversed().forEach {
                            Pill(null, shortName(profile.names[flame.label[it]]), null, onClick = { focusOn(it) })
                        }
                        val share = percentText(flame.total[block] / flame.sum * 100)
                        Pill(Icons.Rounded.CenterFocusStrong, shortName(profile.names[flame.label[block]]), share) { focusOn(null) }
                    }
                    if (found != null) {
                        val share = remember(profile, found) { percentText(valueOf(profile, found) / profile.sum * 100) }
                        highlighted.let { name ->
                            if (name != null) Pill(Icons.Rounded.Highlight, shortName(name), share) { highlighted = null }
                            else Text(
                                stringResource(R.string.dash_trace_found, share), style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
                if (!props.isExpanded && !isWide && !onlyGraph) IconButton({ isTable = !isTable; picked.pick(null) }) {
                    Icon(
                        if (isTable) Icons.Rounded.WaterfallChart else Icons.Rounded.TableRows,
                        stringResource(if (isTable) R.string.dash_trace_graph else R.string.dash_trace_table), tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Row(Modifier.weight(1f).fillMaxWidth()) {
                if (isWide || isTable && !onlyGraph) FlameTable(
                    profile, colors, found, { label -> highlighted = profile.names[label]; isTable = false }, Modifier.weight(1f),
                )
                if (isWide || !isTable || onlyGraph) Box(Modifier.weight(1.3f).fillMaxSize()) {
                    val most = remember(profile) { profile.functions.maxByOrNull { it.self } }
                    val description = stringResource(
                        R.string.dash_trace_flame_description, profile.text(profile.sum), most?.let { profile.names[it.label] }.orEmpty(),
                        percentText(profile.share(most?.self ?: 0.0).first),
                    )
                    FlameChart(
                        view, profile.names, colors, found, picked.now?.block, props.isExpanded,
                        { block, at -> picked.pick(if (block == null || block == picked.recent()?.block) null else TouchedBlock(block, at)) },
                        Modifier.fillMaxSize().padding(horizontal = 8.dp).padding(bottom = if (props.isExpanded) 0.dp else 8.dp)
                            .fadingEdge { view.hasMore }.semantics { contentDescription = description },
                    )
                    picked.now?.let { now ->
                        BlockTip(profile, flame, now, isAround = drawing.around, { picked.close() }, focusOn, showAround) { highlighted = it; picked.pick(null) }
                    }
                }
            }
        }
    }
}

@Composable
private fun BlockTip(
    profile: Profile, flame: Flame, touched: TouchedBlock, isAround: String?, onClose: () -> Unit, onFocus: (Int) -> Unit, onAround: (String) -> Unit,
    onHighlight: (String) -> Unit,
) {
    val block = touched.block
    val name = profile.names[flame.label[block]]
    val copy = LocalContentActions.current.copy
    val total = flame.total[block]
    val right = flame.right(block)
    val (share, shareRight) = profile.share(total, right)
    fun part(value: Double) = "${profile.text(value)} · ${percentText(profile.share(value).first)}"
    val rows = buildList {
        if (profile.isDiff) {
            add(TooltipRow(stringResource(R.string.dash_trace_baseline), "${profile.text(total - right)} · ${percentText(share)}"))
            add(TooltipRow(stringResource(R.string.dash_trace_comparison), "${profile.text(right)} · ${percentText(shareRight)}"))
            add(TooltipRow(stringResource(R.string.dash_trace_difference), changeText(change(profile, total, right)), isEmphasized = true))
        } else {
            add(TooltipRow(stringResource(R.string.dash_trace_total), part(total), isEmphasized = true))
            // Callers have no time of their own here.
            if (block >= flame.rows[flame.middle]) add(TooltipRow(stringResource(R.string.dash_trace_self), part(flame.self[block])))
        }
        flame.hidden[block]?.let { hidden ->
            hidden.take(3).forEach { add(TooltipRow("↳ " + shortName(profile.names[it]), "")) }
            if (hidden.size > 3) add(TooltipRow("↳ " + pluralStringResource(R.plurals.dash_trace_more_calls, hidden.size - 3, hidden.size - 3), ""))
        }
    }
    Tip(name, rows, touched.at, onClose) {
        Surface(
            Modifier.padding(top = 4.dp), shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHighest, shadowElevation = 6.dp,
        ) {
            Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                FilledTonalButton({ onFocus(block) }, contentPadding = ButtonDefaults.ButtonWithIconContentPadding) {
                    Icon(Icons.Rounded.CenterFocusStrong, null, Modifier.padding(end = 8.dp).size(18.dp))
                    Text(stringResource(R.string.dash_trace_focus))
                }
                if (name != isAround) IconButton({ onAround(name) }) { Icon(Icons.Rounded.UnfoldMore, stringResource(R.string.dash_trace_around)) }
                IconButton({ onHighlight(name) }) { Icon(Icons.Rounded.Highlight, stringResource(R.string.dash_trace_highlight)) }
                IconButton({ copy(name); onClose() }) { Icon(Icons.Outlined.ContentCopy, stringResource(R.string.dash_trace_copy_name), Modifier.size(20.dp)) }
            }
        }
    }
}

/** Something that is picked out, and how to let go of it; or with [onClick], a step to go to. */
@Composable
private fun Pill(icon: ImageVector?, text: String, share: String?, onClick: (() -> Unit)? = null, onClose: () -> Unit = {}) {
    val colors = MaterialTheme.colorScheme
    val label = if (onClick == null) stringResource(R.string.dash_trace_remove, text) else text
    Surface(
        onClick ?: onClose, Modifier.minimumInteractiveComponentSize().semantics { contentDescription = label }, shape = CircleShape,
        color = if (onClick == null) colors.secondaryContainer else colors.surfaceContainerHighest,
    ) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
            if (icon != null) Icon(icon, null, Modifier.size(16.dp))
            Text(
                text, Modifier.widthIn(max = 150.dp), style = MaterialTheme.typography.labelLarge.copy(textDirection = TextDirection.Ltr), maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis,
            )
            if (share != null) Text(share, style = MaterialTheme.typography.labelMedium.tabular)
            if (onClick == null) Icon(Icons.Rounded.Close, null, Modifier.size(16.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SchemeChip(scheme: FlameScheme, isDiff: Boolean, colors: FlameColors, onChange: (FlameScheme) -> Unit) {
    var isOpen by remember { mutableStateOf(false) }
    val choices = if (isDiff) listOf(FlameScheme.DIFF, FlameScheme.DIFF_BLIND) else listOf(FlameScheme.PACKAGE, FlameScheme.VALUE)
    @Composable
    fun label(it: FlameScheme) = stringResource(
        when (it) {
            FlameScheme.PACKAGE -> R.string.dash_trace_by_package
            FlameScheme.VALUE -> R.string.dash_trace_by_value
            FlameScheme.DIFF -> R.string.dash_trace_diff_usual
            FlameScheme.DIFF_BLIND -> R.string.dash_trace_diff_blind
        },
    )
    Box {
        FilterChip(false, { isOpen = true }, { Text(label(scheme)) }, leadingIcon = {
            Spacer(Modifier.size(18.dp).drawBehind { drawCircle(Brush.linearGradient(colors.ends)) })
        })
        DropdownMenuPopup(isOpen, { isOpen = false }) {
            DropdownMenuGroup(MenuDefaults.groupShape(0, 1)) {
                choices.forEachIndexed { i, choice ->
                    val mark = if (choice == scheme) Icons.Rounded.Check else null
                    DropdownMenuItem(
                        onClick = {
                            onChange(choice)
                            isOpen = false
                        },
                        text = { Text(label(choice)) }, shape = MenuDefaults.itemShape(i, choices.size).shape,
                        leadingIcon = { if (mark != null) Icon(mark, null) else Spacer(Modifier.size(24.dp)) },
                    )
                }
            }
        }
    }
}
