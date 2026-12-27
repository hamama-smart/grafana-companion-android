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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.strings
import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.field.classicColor
import io.github.yogevm15.grafana.dashboard.field.formatNumber
import io.github.yogevm15.grafana.dashboard.field.namedColor
import io.github.yogevm15.grafana.dashboard.field.numberOf
import io.github.yogevm15.grafana.dashboard.field.reduce
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import io.github.yogevm15.grafana.dashboard.panels.category.Note
import io.github.yogevm15.grafana.dashboard.panels.matrix.Picked
import io.github.yogevm15.grafana.dashboard.panels.matrix.orElse
import io.github.yogevm15.grafana.dashboard.panels.matrix.pointing
import io.github.yogevm15.grafana.dashboard.panels.matrix.rememberPrepared
import io.github.yogevm15.grafana.dashboard.panels.matrix.rememberReveal
import io.github.yogevm15.grafana.dashboard.panels.stat.content
import io.github.yogevm15.grafana.dashboard.panels.stat.label
import io.github.yogevm15.grafana.dashboard.panels.stat.labelStyle
import kotlin.math.hypot
import kotlin.math.min
import org.json.JSONObject

/** One bubble for each series, as large as its value, in groups by the parts of the names. */
@Composable
fun BubbleChartPanel(props: PanelProps, modifier: Modifier = Modifier) {
    val options = props.panel.options
    val bubbles = rememberPrepared(props.frames.sumOf { it.rows * it.fields.size }, props.frames, options, props.isDark) { pack(bubbleTree(props.frames, options, props.isDark)) } ?: return
    if (bubbles.isEmpty()) return Note(stringResource(R.string.dash_category_needs_numbers), modifier)
    val leaves = remember(bubbles) { bubbles.filter { it.node.isLeaf } }
    val description = stringResource(R.string.dash_community_bubbles_description, leaves.sortedByDescending { it.r }.take(12).joinToString { "${it.node.name} ${it.node.text}" })
    val nodes = remember(leaves) { leaves.map { it.node } }
    val picked = remember { Picked<Pair<TreeNode, Offset>>() }
    Box(modifier.semantics { contentDescription = description }) {
        Bubbles(bubbles, options, props.isDark, { picked.now?.among(nodes)?.first }) { node, at -> picked.pick(if (node == null || picked.recent()?.first?.isLike(node) == true) null else node to at) }
        picked.now?.among(nodes)?.let { (node, at) -> NodeTip(node, at, props, picked::close) }
    }
}

internal fun bubbleTree(frames: List<DisplayFrame>, options: JSONObject, isDark: Boolean): TreeNode {
    val calc = when (options.text("stat")) {
        "min" -> "min"
        "max" -> "max"
        "avg" -> "mean"
        "total" -> "sum"
        else -> "last"
    }
    val separator = options.text("groupSeparator") ?: ","
    val labels = options.arr("groupLabels")?.strings().orEmpty()
    val root = TreeNode("")
    frames.flatMap { frame -> frame.fields.filter { it.type == FieldType.NUMBER } }.forEach { field ->
        val path = if (options.text("groupBy") == "Label" && labels.isNotEmpty()) labels.map { field.field.labels[it].orEmpty() } else field.name.split(separator).map(String::trim)
        root.leaf(path).apply {
            value = numberOf(reduce(field.field, calc))
            text = if (value.isNaN()) "–" else formatNumber(value, options.text("unit") ?: "short", options.opt("decimals").asDouble()?.toInt()).full
        }
    }
    val colors = options.obj("colorSchemeParams")
    fun list(key: String, vararg otherwise: String) = (colors?.arr(key)?.strings()?.ifEmpty { null } ?: otherwise.toList()).map { namedColor(it, isDark).orElse(BLUE) }
    fun numbers(key: String, otherwise: String) = (colors?.text(key) ?: otherwise).split(',').mapNotNull { it.trim().toDoubleOrNull() }
    val depthColors = list("groupDepthColors", "hsl(152,80%,80%)", "hsl(228,30%,40%)")
    val steps = numbers("thresholds", "50,80")
    val stepColors = list("thresholdColors", "green", "yellow", "red")
    val ends = numbers("gradientThresholds", "0,100")
    val endColors = list("gradientColors", "red", "green")
    fun paint(node: TreeNode, depth: Int) {
        node.color = when (colors?.text("colorScheme") ?: "Group") {
            "Threshold" -> if (!node.isLeaf) Color.Unspecified else stepColors.getOrElse(steps.count { node.value >= it }) { stepColors.last() }
            "Gradient" -> if (!node.isLeaf || ends.size < 2) Color.Unspecified else lerp(endColors.first(), endColors.last(), ((node.value - ends[0]) / (ends[1] - ends[0])).toFloat().let { if (it.isNaN()) 0f else it.coerceIn(0f, 1f) })
            "Unique" -> Color.Unspecified
            else -> lerp(depthColors.first(), depthColors.last(), ((depth + 1) / 6f).coerceIn(0f, 1f))
        }
        node.children.forEach { paint(it, depth + 1) }
    }
    paint(root, 0)
    if (colors?.text("colorScheme") == "Unique") root.leaves().forEachIndexed { i, leaf -> leaf.color = classicColor(i, isDark) }
    return root
}

@Composable
private fun Bubbles(bubbles: List<Bubble>, options: JSONObject, isDark: Boolean, touched: () -> TreeNode?, onTouch: (TreeNode?, Offset) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val measurer = rememberTextMeasurer(256)
    val style = labelStyle()
    val reveal = rememberReveal()
    val names = options.arr("displayLabels")?.strings() ?: listOf("name")
    val current by rememberUpdatedState(bubbles)
    val touch by rememberUpdatedState(onTouch)
    // Middle and radius of the whole, written while drawing.
    val shown = remember { floatArrayOf(0f, 0f, 1f) }
    fun nodeAt(at: Offset) = current.lastOrNull { b -> b.node.isLeaf && hypot(shown[0] + b.x * shown[2] - at.x, shown[1] + b.y * shown[2] - at.y) <= b.r * shown[2] }?.node
    Spacer(
        Modifier.fillMaxSize().pointing(
            onTap = { touch(nodeAt(it), it) },
            onPoint = { at -> nodeAt(at).let { node -> (node != null && node !== touched()).also { if (it) touch(node, at) } } },
        ).drawWithCache {
            // The outermost circle isn't seen, so only what's in it has to fit.
            val top = bubbles.filter { it.depth == 1 }
            val left = top.minOf { it.x - it.r }
            val right = top.maxOf { it.x + it.r }
            val high = top.minOf { it.y - it.r }
            val low = top.maxOf { it.y + it.r }
            val scale = min(size.width / (right - left), size.height / (low - high)).toFloat()
            val middleX = size.width / 2 - ((left + right) / 2 * scale).toFloat()
            val middleY = size.height / 2 - ((high + low) / 2 * scale).toFloat()
            shown[0] = middleX
            shown[1] = middleY
            shown[2] = scale
            val texts = bubbles.map { b ->
                val r = (b.r * scale).toFloat()
                if (!b.node.isLeaf || r < 13.dp.toPx()) emptyList() else {
                    val most = (r * 0.3f).coerceIn(10.dp.toPx(), 24.dp.toPx())
                    val lines = if (r > 26.dp.toPx()) 2 else 1
                    listOfNotNull(
                        if ("name" in names || names.isEmpty()) measurer.label(this, b.node.name, most, r * 1.6f, style.copy(fontWeight = FontWeight.SemiBold), lines, TextAlign.Center) else null,
                        if ("value" in names && (r > 20.dp.toPx() || "name" !in names)) measurer.label(this, b.node.text, most * 0.9f, r * 1.5f, style.copy(fontWeight = FontWeight.Normal), align = TextAlign.Center) else null,
                    )
                }
            }
            onDrawBehind {
                val progress = reveal()
                val mine = touched()
                bubbles.forEachIndexed { i, b ->
                    val own = (progress * 1.4f - 0.4f * i / bubbles.size).coerceIn(0f, 1f)
                    val middle = Offset(middleX + (b.x * scale).toFloat(), middleY + (b.y * scale).toFloat())
                    val r = (b.r * scale).toFloat() * (0.6f + 0.4f * own)
                    val color = b.node.color.orElse(if (b.node.isLeaf) BLUE else scheme.surfaceContainerHighest)
                    drawCircle(color, r, middle, if (b.node.isLeaf || b.node.color != Color.Unspecified) own else own * 0.7f)
                    if (b.node === mine) drawCircle(scheme.onSurface, r, middle, style = Stroke(2.5.dp.toPx()))
                    var y = middle.y - texts[i].sumOf { it.size.height } / 2f
                    for (line in texts[i]) {
                        drawText(line, color.content(), Offset(middle.x - line.size.width / 2f, y), own)
                        y += line.size.height
                    }
                }
            }
        },
    )
}
