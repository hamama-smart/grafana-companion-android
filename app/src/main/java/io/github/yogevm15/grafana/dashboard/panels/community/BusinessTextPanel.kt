package io.github.yogevm15.grafana.dashboard.panels.community

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.dashboard.field.DatePattern
import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.field.parseTime
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import io.github.yogevm15.grafana.dashboard.panels.category.Note
import io.github.yogevm15.grafana.dashboard.panels.content.Element
import io.github.yogevm15.grafana.dashboard.panels.content.HtmlContent
import io.github.yogevm15.grafana.dashboard.panels.content.fadingEdge
import io.github.yogevm15.grafana.dashboard.panels.content.fetchOutside
import io.github.yogevm15.grafana.dashboard.panels.content.finiteHeight
import io.github.yogevm15.grafana.dashboard.panels.content.fullAddress
import io.github.yogevm15.grafana.dashboard.panels.content.markdownToHtml
import io.github.yogevm15.grafana.dashboard.panels.content.parseHtml
import io.github.yogevm15.grafana.dashboard.panels.matrix.rememberPrepared
import io.github.yogevm15.grafana.dashboard.query.TimeWindow
import io.github.yogevm15.grafana.dashboard.vars.Interpolator
import io.github.yogevm15.grafana.dashboard.vars.toList
import io.github.yogevm15.grafana.dashboard.vars.toMap
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject

private const val NOTHING_FOUND = "The query didn't return any results."

/** What a new panel says until someone writes a text. */
private const val UNWRITTEN = "```json\n{{{json @root}}}\n```"

/** A template that is filled with the data, once or for every row, and read as Markdown with HTML in it. */
@Composable
fun BusinessTextPanel(props: PanelProps, modifier: Modifier = Modifier) {
    val options = props.panel.options
    val writer = remember(options, props.interpolator, props.zone, props.window) { TextWriter(options, props.interpolator, props.zone, props.window) }
    var chosen by rememberSaveable(props.id) { mutableIntStateOf(0) }
    val partials by produceState<Map<String, String>?>(if (writer.partials.isEmpty()) emptyMap() else null, writer.partials, props.host.rest) {
        value = writer.partials.mapNotNull { (name, url) ->
            val address = fullAddress(url, props.host.rest) ?: return@mapNotNull null
            try { name to fetchOutside(address, props.host.rest).decodeToString() } catch (_: IOException) { null }
        }.toMap()
    }
    // While the first data is on its way there's nothing to say yet.
    var hasWaited by remember { mutableStateOf(!writer.needsData) }
    LaunchedEffect(Unit) { delay(1500); hasWaited = true }
    val parts = partials?.takeIf { props.frames.isNotEmpty() || hasWaited }
    val page = if (parts == null) null else rememberPrepared(props.frames.sumOf { it.rows * it.fields.size } * 40, writer, props.frames, chosen, parts) {
        runCatching { writer.write(props.frames, chosen, parts) }
    }
    // Where it may be as tall as it likes, what has a weight would get no height at all.
    Column(modifier.finiteHeight()) {
        val names = remember(props.frames) { props.frames.mapIndexed { i, f -> f.name ?: f.frame.refId ?: "${i + 1}" } }
        if (names.size > 1 && !writer.takesAll) LazyRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(names.size) { i -> FilterChip(i == chosen.coerceIn(names.indices), { chosen = i }, { Text(names[i], maxLines = 1) }) }
        }
        val scroll = rememberScrollState()
        page?.onSuccess { html ->
            HtmlContent(html, props, Modifier.weight(1f, fill = false).fadingEdge { scroll.canScrollForward }.verticalScroll(scroll))
        }?.onFailure { Note(it.message.orEmpty(), Modifier.padding(16.dp)) }
    }
}

private const val MOST_ROWS = 1000

/** Works out what stands in a Business Text panel. */
internal class TextWriter(private val options: JSONObject, private val interpolator: Interpolator, private val zone: ZoneId, private val window: TimeWindow) {
    private val mode = options.text("renderMode") ?: if (options.has("everyRow") && !options.optBoolean("everyRow")) "allRows" else "everyRow"
    private val content = if (options.has("content")) options.text("content").orEmpty() else UNWRITTEN
    private val statusField = options.text("status")
    private val styles = options.text("styles")?.let { Stylesheet.parse(interpolator.replace(it)) }

    /** The template sees all frames, not only the one that is picked. */
    val takesAll: Boolean = mode == "data"
    val needsData: Boolean = "{{" in content || mode != "data"
    val partials: List<Pair<String, String>> = options.arr("contentPartials")?.objects().orEmpty()
        .mapNotNull { p -> (p.text("name") ?: return@mapNotNull null) to interpolator.replace(p.text("url") ?: return@mapNotNull null) }

    /** @throws TemplateException when the template can't be filled in */
    fun write(frames: List<DisplayFrame>, chosen: Int, partials: Map<String, String>): Element {
        val frame = if (takesAll) frames.firstOrNull { it.fields.isNotEmpty() } else frames.getOrNull(chosen) ?: frames.lastOrNull()
        val parts = partials.mapValues { Template.parse(it.value) }
        fun fill(template: Template, data: Any?) = toHtml(template.render(data, helpers(frame), parts))
        val html = when {
            frame == null || frame.rows == 0 -> fill(Template.parse(options.text("defaultContent") ?: NOTHING_FOUND), emptyMap<String, Any?>())
            mode == "everyRow" -> Template.parse(content).let { template -> rows(frame).joinToString("\n") { fill(template, it) } }
            mode == "data" -> fill(Template.parse(content), mapOf("data" to frames.map(::rows)))
            else -> fill(Template.parse(content), mapOf("data" to rows(frame)))
        }
        return parseHtml(html).let { styles?.applyTo(it) ?: it }
    }

    private fun toHtml(markdown: String) = markdownToHtml(markdown).let { if (options.optBoolean("wrap", true)) it else it.removePrefix("<p>").removeSuffix("</p>") }

    /** Each row by the names of the fields. Values with a unit come as they're shown, all others as they are. */
    private fun rows(frame: DisplayFrame): List<Map<String, Any?>> = List(minOf(frame.rows, MOST_ROWS)) { row ->
        buildMap {
            for (f in frame.fields) {
                val value = f.field.values.getOrNull(row)
                put(f.config.displayName ?: f.field.name, if (f.config.unit != null && value != null) f.display(value).full else plain(value))
                if (statusField != null && f.field.name == statusField) put("statusColor", css(f.display(value).color))
            }
        }
    }

    private fun plain(value: Any?): Any? = when (value) {
        is JSONObject -> value.toMap()
        is JSONArray -> value.toList()
        is List<*> -> value.map { if (it is Frame) it.toString() else it }
        else -> value
    }

    private fun helpers(frame: DisplayFrame?): Map<String, Helper> = TEXT_HELPERS + mapOf(
        "date" to { c -> date(c) },
        "variable" to { c -> variable(c.text(0)) },
        "variableValue" to { c -> interpolator.replace(c.text(0)) },
        "fieldStatusColor" to { c ->
            val field = frame?.fields?.firstOrNull { it.field.name == c.text(0) }
            if (field == null || takesAll) "" else css(field.at((c[1] as? Number)?.toInt() ?: 0).color)
        },
    )

    private fun date(call: HelperCall): String {
        val ms = when (val v = call[0]) {
            null -> System.currentTimeMillis().toDouble()
            is Number -> v.toDouble()
            else -> templateText(v).let { text -> text.toDoubleOrNull() ?: parseTime(text) }
        }
        return DatePattern(if (call.arguments.size > 1) call.text(1) else "MMMM DD, YYYY").format(ms, zone)
    }

    /** All values that are picked. The ends of the time range can have a format of their own. */
    private fun variable(name: String): Any {
        val (time, pattern) = TIME.matchEntire(name)?.destructured ?: run {
            val asked = "\${$name:pipe}"
            return interpolator.replace(asked).let { if (it == asked) emptyList() else it.split('|') }
        }
        val ms = if (time == "__from") window.from else window.to
        return listOf(
            when (pattern) {
                "" -> ms.toString()
                ":date", ":date:iso" -> Instant.ofEpochMilli(ms).toString()
                ":date:seconds" -> (ms / 1000).toString()
                else -> DatePattern(pattern.removePrefix(":date:")).format(ms.toDouble(), zone)
            },
        )
    }

    companion object {
        private val TIME = Regex("(__from|__to)(.*)")
        private val PRESENT = TEXT_HELPERS.keys + setOf("date", "variable", "variableValue", "fieldStatusColor")
        private val COMMENTS = Regex("/\\*.*?\\*/|(?<!:)//[^\\n]*", RegexOption.DOT_MATCHES_ALL)
        private val DRAWS = Regex("innerHTML|innerText|textContent|appendChild|insertAdjacent|echarts|new Chart|\\.html\\(|\\.text\\(|d3\\.")

        /** Whether the panel shows something only its own JavaScript knows, which isn't run here. */
        fun needsScript(options: JSONObject): Boolean {
            val scripts = listOf("helpers", "afterRender").joinToString("\n") { options.text(it).orEmpty() }
            if (DRAWS.containsMatchIn(COMMENTS.replace(scripts, ""))) return true
            return try {
                Template.parse(options.text("content").orEmpty()).unknownHelpers(PRESENT).isNotEmpty()
            } catch (_: TemplateException) {
                false
            }
        }
    }
}

private fun css(color: Color): String = if (color == Color.Unspecified) "" else "#%06x".format(color.toArgb() and 0xFFFFFF)
