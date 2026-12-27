package io.github.yogevm15.grafana.dashboard.panels.community

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.strings
import io.github.yogevm15.grafana.dashboard.chart.TooltipRow
import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.field.classicColor
import io.github.yogevm15.grafana.dashboard.field.numberOf
import io.github.yogevm15.grafana.dashboard.field.textOf
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import io.github.yogevm15.grafana.dashboard.panels.category.Note
import io.github.yogevm15.grafana.dashboard.panels.matrix.Picked
import io.github.yogevm15.grafana.dashboard.panels.matrix.Tip
import io.github.yogevm15.grafana.dashboard.panels.matrix.orElse
import io.github.yogevm15.grafana.dashboard.panels.matrix.pointing
import io.github.yogevm15.grafana.dashboard.panels.matrix.rememberPrepared
import io.github.yogevm15.grafana.dashboard.panels.matrix.rememberReveal
import io.github.yogevm15.grafana.dashboard.panels.stat.content
import io.github.yogevm15.grafana.dashboard.panels.stat.label
import io.github.yogevm15.grafana.dashboard.panels.stat.labelStyle
import kotlin.math.sqrt
import org.json.JSONObject

/** Shares of a whole as tiles, in groups when the data has them. */
@Composable
fun TreemapPanel(props: PanelProps, modifier: Modifier = Modifier) {
    val options = props.panel.options
    val root = rememberPrepared(props.frames.sumOf { it.rows * it.fields.size }, props.frames, options, props.isDark) { treeOf(props.frames, options, props.isDark) } ?: return
    val leaves = remember(root) { root.leaves().filter { it.size > 0 }.sortedByDescending { it.size }.toList() }
    if (leaves.isEmpty()) return Note(stringResource(R.string.dash_category_needs_numbers), modifier)
    val description = stringResource(R.string.dash_community_treemap_description, leaves.take(12).joinToString { "${it.name} ${it.text}" })
    val picked = remember { Picked<Pair<TreeNode, Offset>>() }
    Box(modifier.semantics { contentDescription = description }) {
        Tiles(root, leaves, options, { picked.now?.among(leaves)?.first }) { node, at -> picked.pick(if (node == null || picked.recent()?.first?.isLike(node) == true) null else node to at) }
        picked.now?.among(leaves)?.let { (node, at) -> NodeTip(node, at, props, picked::close) }
    }
}

/** What was picked, as it is in the data of now. Null when it's gone. */
internal fun Pair<TreeNode, Offset>.among(nodes: List<TreeNode>): Pair<TreeNode, Offset>? =
    (nodes.firstOrNull { it === first } ?: nodes.firstOrNull { it.isLike(first) })?.to(second)

/** What one tile or bubble stands for. */
@Composable
internal fun NodeTip(node: TreeNode, at: Offset, props: PanelProps, onClose: () -> Unit) {
    val links = remember(node) { node.links() }
    val rows = listOf(TooltipRow(node.name, node.text, node.color, isEmphasized = node.details.isNotEmpty())) + node.details.map { (name, text) -> TooltipRow(name, text) }
    Tip(null, rows, at, onClose, links, { props.open(node.name, links) })
}

internal fun treeOf(frames: List<DisplayFrame>, options: JSONObject, isDark: Boolean): TreeNode {
    val root = TreeNode("")
    val labels = options.arr("labelFields")?.strings().orEmpty()
    var hasAny = false
    for (frame in frames) {
        val names = frame.field(options.text("textField"), FieldType.STRING) ?: continue
        val sizes = frame.field(options.text("sizeField"), FieldType.NUMBER) ?: continue
        val colors = frame.field(options.text("colorByField"), FieldType.NUMBER) ?: continue
        val groups = options.text("groupByField")?.let(frame::field)
        val details = labels.mapNotNull(frame::field)
        val separator = names.config.custom.text("separator")
        hasAny = true
        val seen = HashSet<TreeNode>()
        for (row in 0 until frame.rows) {
            val label = textOf(names.field.values.getOrNull(row))
            val path = if (separator == null) listOf(label) else label.removeSuffix(separator).split(separator)
            val group = groups?.at(row)?.full?.ifEmpty { null }
            val leaf = root.leaf(listOf(frame.name.orEmpty()) + listOfNotNull(group) + path)
            // On the web, the first of several rows with the same name is the one that's shown.
            if (seen.add(leaf)) leaf.apply {
                value = numberOf(sizes.field.values.getOrNull(row))
                text = sizes.at(row).full
                color = colors.at(row).color
                this.details = details.map { it.name to it.at(row).full }
                links = { sizes.links(row) }
            }
        }
    }
    // Series instead of a table: the last value of each.
    if (!hasAny) frames.flatMap { it.fields }.filter { it.type == FieldType.NUMBER }.forEachIndexed { i, field ->
        val row = field.field.values.indexOfLast { it != null }
        if (row >= 0) root.leaf(listOf("", field.name)).apply {
            value = numberOf(field.field.values[row])
            text = field.at(row).full
            color = field.at(row).color.orElse(classicColor(i, isDark))
            links = { field.links(row) }
        }
    }
    return root.children.singleOrNull()?.takeUnless { it.isLeaf } ?: root
}

private class TileText(val name: TextLayoutResult?, val value: TextLayoutResult?)

@Composable
private fun Tiles(root: TreeNode, leaves: List<TreeNode>, options: JSONObject, touched: () -> TreeNode?, onTouch: (TreeNode?, Offset) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val measurer = rememberTextMeasurer(256)
    val style = labelStyle()
    val reveal = rememberReveal()
    val tint = rememberTint(leaves, { it.name }, { it.color })
    val shown = remember { arrayOf(emptyList<Tile>()) }
    val touch by rememberUpdatedState(onTouch)
    fun nodeAt(at: Offset) = shown[0].firstOrNull { it.node.isLeaf && at in it.at }?.node
    Spacer(
        Modifier.fillMaxSize().pointing(
            onTap = { touch(nodeAt(it), it) },
            onPoint = { at -> nodeAt(at).let { node -> (node != null && node !== touched()).also { if (it) touch(node, at) } } },
        ).drawWithCache {
            val titleHeight = measurer.measure("0", style).size.height + 6.dp.toPx()
            val tiles = treemap(root, Rect(0f, 0f, size.width, size.height), options.text("tiling"), 3.dp.toPx(), titleHeight, 40.dp.toPx())
            shown[0] = tiles
            val pad = 8.dp.toPx()
            val texts = tiles.map { tile ->
                val room = tile.at.width - 2 * pad
                if (tile.title != null) TileText(measurer.label(this, tile.node.name, 12.dp.toPx(), room, style.copy(fontWeight = FontWeight.SemiBold)), null)
                else if (!tile.node.isLeaf || room < 22.dp.toPx() || tile.at.height < 20.dp.toPx()) TileText(null, null)
                else {
                    // Larger tiles speak louder.
                    val most = (sqrt(tile.at.width * tile.at.height) * 0.1f).coerceIn(11.dp.toPx(), 26.dp.toPx())
                    val lines = ((tile.at.height - pad) / (most * 1.25f)).toInt()
                    val value = if (lines >= 2 && tile.node.text.isNotEmpty()) measurer.label(this, tile.node.text, (most * 0.85f).coerceAtLeast(10.dp.toPx()), room, style.copy(fontWeight = FontWeight.Normal)) else null
                    TileText(measurer.label(this, tile.node.name, most, room, style.copy(fontWeight = FontWeight.SemiBold), (lines - 1).coerceIn(1, 3)), value)
                }
            }
            val corner = CornerRadius(5.dp.toPx())
            val groupCorner = CornerRadius(8.dp.toPx())
            onDrawBehind {
                val progress = reveal()
                val mine = touched()
                tiles.forEachIndexed { i, tile ->
                    val at = tile.at
                    if (!tile.node.isLeaf) {
                        drawRoundRect(scheme.surfaceContainerHighest.copy(alpha = 0.6f), at.topLeft, at.size, groupCorner)
                        texts[i].name?.let { drawText(it, scheme.onSurfaceVariant, Offset(at.left + pad, tile.title!!.center.y - it.size.height / 2f)) }
                        return@forEachIndexed
                    }
                    val own = (progress * 1.4f - 0.4f * i / tiles.size).coerceIn(0f, 1f)
                    val color = tint(tile.node.name, tile.node.color.orElse(Color.Gray))
                    val size = Size(at.width * (0.85f + 0.15f * own), at.height * (0.85f + 0.15f * own))
                    drawRoundRect(color, Offset(at.center.x - size.width / 2, at.center.y - size.height / 2), size, corner, alpha = own)
                    if (tile.node === mine) drawRoundRect(scheme.onSurface, at.topLeft, at.size, corner, Stroke(2.5.dp.toPx()))
                    val ink = color.content()
                    val name = texts[i].name ?: return@forEachIndexed
                    val top = if (at.height < name.size.height + pad) at.center.y - name.size.height / 2f else at.top + pad * 0.7f
                    drawText(name, ink, Offset(at.left + pad, top), own)
                    texts[i].value?.takeIf { top + name.size.height + it.size.height <= at.bottom }?.let { drawText(it, ink, Offset(at.left + pad, top + name.size.height), own * 0.85f) }
                }
            }
        },
    )
}
