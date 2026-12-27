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
import androidx.compose.ui.draw.CacheDrawScope
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.field.classicColor
import io.github.yogevm15.grafana.dashboard.field.numberOf
import io.github.yogevm15.grafana.dashboard.field.textOf
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import io.github.yogevm15.grafana.dashboard.panels.category.Note
import io.github.yogevm15.grafana.dashboard.panels.matrix.Picked
import io.github.yogevm15.grafana.dashboard.panels.matrix.pointing
import io.github.yogevm15.grafana.dashboard.panels.matrix.rememberPrepared
import io.github.yogevm15.grafana.dashboard.panels.matrix.rememberReveal
import io.github.yogevm15.grafana.dashboard.panels.stat.readableOn
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt
import org.json.JSONObject

private const val MOST_WORDS = 150
private val WORD = Regex("[\\p{L}\\p{N}_]+")

/** Words with how often they come up, the most common first. */
internal fun wordsOf(frame: DisplayFrame, options: JSONObject, isDark: Boolean): List<TreeNode> {
    val words = frame.field(options.text("datasource_tags_field"), FieldType.STRING) ?: return emptyList()
    val counts = frame.field(options.text("datasource_count_field"), FieldType.NUMBER) ?: return emptyList()
    val stops = options.text("stop_words")?.split(',').orEmpty().toMutableSet()
    options.text("datasource_stop_words")?.let(frame::field)?.let { f -> f.field.values.mapTo(stops, ::textOf) }
    val rows = (0 until frame.rows).map { Triple(textOf(words.field.values.getOrNull(it)), numberOf(counts.field.values.getOrNull(it)), it) }
    val isSplit = options.optBoolean("tokenization")
    val found = if (!isSplit) rows else {
        val sums = LinkedHashMap<String, Double>()
        for ((text, count) in rows) for (word in WORD.findAll(text)) sums.merge(word.value.lowercase(), count, Double::plus)
        sums.map { Triple(it.key, it.value, -1) }
    }
    return found.filter { (text, count) -> text.isNotBlank() && text !in stops && count > 0 && count.isFinite() }.sortedByDescending { it.second }.take(MOST_WORDS)
        .mapIndexed { i, (word, count, row) ->
            TreeNode(word).apply {
                value = count
                text = counts.display(count).full
                color = classicColor(i, isDark)
                if (row >= 0) links = { words.links(row) + counts.links(row) }
            }
        }
}

/** Words as large as they're common. */
@Composable
fun WordCloudPanel(props: PanelProps, modifier: Modifier = Modifier) {
    val options = props.panel.options
    val frame = props.frames.getOrNull(options.opt("series_index").asDouble()?.toInt() ?: 0) ?: props.frames.firstOrNull()
    val words = rememberPrepared((frame?.rows ?: 0) * 2, frame, options, props.isDark) { frame?.let { wordsOf(it, options, props.isDark) }.orEmpty() } ?: return
    if (words.isEmpty()) return Note(stringResource(R.string.dash_category_needs_numbers), modifier)
    val description = stringResource(R.string.dash_community_words_description, words.take(20).joinToString { "${it.name} ${it.text}" })
    val picked = remember { Picked<Pair<TreeNode, Offset>>() }
    Box(modifier.semantics { contentDescription = description }) {
        Cloud(words, options, { picked.now?.among(words)?.first }) { node, at -> picked.pick(if (node == null || picked.recent()?.first?.isLike(node) == true) null else node to at) }
        picked.now?.among(words)?.takeIf { options.obj("wordCloudOptions")?.optBoolean("enableTooltip", true) != false }?.let { (node, at) -> NodeTip(node, at, props, picked::close) }
    }
}

private class Placed(val node: TreeNode, val text: TextLayoutResult, val at: Offset) {
    val bounds: Rect get() = Rect(at.x, at.y, at.x + text.size.width, at.y + text.size.height)
}

/** Each word as near to the middle as there's room, going around in a spiral. Everything gets smaller until all of them fit. */
private fun CacheDrawScope.place(words: List<TreeNode>, options: JSONObject?, measurer: TextMeasurer, style: TextStyle): List<Placed> {
    val sizes = options?.arr("fontSizes")
    val least = (sizes?.opt(0).asDouble() ?: 15.0).coerceIn(9.0, 40.0).toFloat()
    val most = (sizes?.opt(1).asDouble() ?: 80.0).toFloat().coerceIn(least, 80f)
    val low = words.minOf { it.value }
    val high = words.maxOf { it.value }
    fun bend(v: Double) = when (options?.text("scale")) {
        "linear" -> v
        "log" -> ln(v.coerceAtLeast(1e-9))
        else -> sqrt(v)
    }
    val span = (bend(high) - bend(low)).takeIf { it > 0 }
    val middle = Offset(size.width / 2, size.height / 2)
    var factor = minOf(1f, size.height / 3 / most.dp.toPx())
    var best = emptyList<Placed>()
    repeat(9) {
        val done = mutableListOf<Placed>()
        for (word in words) {
            val part = if (span == null) 0.6f else ((bend(word.value) - bend(low)) / span).toFloat()
            val px = ((least + (most - least) * part) * factor).coerceAtLeast(9f).dp.toPx()
            val text = measurer.measure(word.name, style.copy(fontSize = px.toSp(), fontWeight = if (part > 0.5f) FontWeight.Bold else FontWeight.SemiBold), maxLines = 1, softWrap = false)
            val free = spiral(text, middle, done) ?: continue
            done += Placed(word, text, free)
        }
        if (done.size > best.size) best = done
        if (done.size == words.size) return done
        factor *= 0.82f
    }
    return best
}

private fun CacheDrawScope.spiral(text: TextLayoutResult, middle: Offset, done: List<Placed>): Offset? {
    val width = text.size.width.toFloat()
    // Lines come with room above and below that most words don't need.
    val inset = text.size.height * 0.08f
    val pad = 3.dp.toPx()
    val flat = (size.height / size.width.coerceAtLeast(1f)).coerceIn(0.3f, 3f)
    var angle = 0f
    while (true) {
        val r = angle * 1.6.dp.toPx()
        val x = middle.x + r * cos(angle) - width / 2
        val y = middle.y + r * flat * sin(angle) - text.size.height / 2f
        if (r > size.width && r * flat > size.height) return null
        val own = Rect(x - pad, y + inset, x + width + pad, y + text.size.height - inset)
        if (own.left >= 0 && own.top >= -inset && own.right <= size.width && own.bottom <= size.height + inset &&
            done.none { p -> p.bounds.let { Rect(it.left, it.top + it.height * 0.08f, it.right, it.bottom - it.height * 0.08f) }.overlaps(own) }
        ) return Offset(x, y)
        angle += (0.35f / (1 + angle * 0.05f)).coerceAtLeast(0.03f)
    }
}

@Composable
private fun Cloud(words: List<TreeNode>, options: JSONObject, touched: () -> TreeNode?, onTouch: (TreeNode?, Offset) -> Unit) {
    val measurer = rememberTextMeasurer(0)
    val style = MaterialTheme.typography.titleLarge.copy(lineHeight = TextUnit.Unspecified)
    val card = MaterialTheme.colorScheme.surfaceContainerLow
    val reveal = rememberReveal()
    val shown = remember { arrayOf(emptyList<Placed>()) }
    val touch by rememberUpdatedState(onTouch)
    fun nodeAt(at: Offset) = shown[0].firstOrNull { it.bounds.inflate(4f).contains(at) }?.node
    Spacer(
        Modifier.fillMaxSize().pointing(
            onTap = { touch(nodeAt(it), it) },
            onPoint = { at -> nodeAt(at).let { node -> (node != null && node !== touched()).also { if (it) touch(node, at) } } },
        ).drawWithCache {
            val placed = place(words, options.obj("wordCloudOptions"), measurer, style)
            shown[0] = placed
            val inks: List<Color> = placed.map { it.node.color.readableOn(card, 2.4f) }
            onDrawBehind {
                val progress = reveal()
                val mine = touched()
                placed.forEachIndexed { i, word ->
                    val own = (progress * 1.6f - 0.6f * i / placed.size).coerceIn(0f, 1f)
                    drawText(word.text, inks[i], word.at, if (mine == null || mine === word.node) own else own * 0.45f)
                }
            }
        },
    )
}
