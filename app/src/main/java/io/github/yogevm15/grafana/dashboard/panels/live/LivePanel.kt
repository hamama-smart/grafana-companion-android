package io.github.yogevm15.grafana.dashboard.panels.live

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.ui.markdown.highlight
import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.field.FieldEnv
import io.github.yogevm15.grafana.dashboard.field.processFields
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.frame.LiveBuffer
import io.github.yogevm15.grafana.dashboard.model.FieldConfigSource
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import io.github.yogevm15.grafana.dashboard.panels.content.fadingEdge
import io.github.yogevm15.grafana.dashboard.panels.content.finiteHeight
import io.github.yogevm15.grafana.dashboard.panels.table.TablePanel
import io.github.yogevm15.grafana.dashboard.query.LiveClient
import io.github.yogevm15.grafana.dashboard.query.LiveEvent
import io.github.yogevm15.grafana.dashboard.query.LiveMessage
import io.github.yogevm15.grafana.dashboard.query.QueryProblem
import io.github.yogevm15.grafana.data.UnauthorizedException
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

/** What a panel knows of its channel. */
private class Received(
    val isConnected: Boolean = false, val problem: QueryProblem? = null,
    /** The last message, as text, and when it came. */
    val message: String? = null, val at: Long = 0,
    /** The newest rows, when the messages are data; the last one first. */
    val rows: List<DisplayFrame> = emptyList(),
)

private enum class Display { TABLE, JSON, RAW, NONE }

private const val PACE_MS = 250L
private const val MOST_ROWS = 100
private const val MOST_TEXT = 20_000

/** Shows what is sent over a channel of Grafana Live. The web's form to send something isn't here. */
@Composable
fun LivePanel(props: PanelProps, modifier: Modifier = Modifier) {
    val options = props.panel.options
    val channel = remember(options, props.interpolator) { channelOf(options.obj("channel"))?.let { props.interpolator.replace(it) } }
    val publishes = options.text("publish").let { it == "json" || it == "influx" }
    val display = when (options.text("display")) {
        "json" -> Display.JSON
        "raw" -> Display.RAW
        // With only a form on the web, the messages are the best that is left.
        "none" -> if (publishes) Display.TABLE else Display.NONE
        else -> Display.TABLE
    }
    if (channel == null) return Words(stringResource(R.string.dash_live_no_channel), modifier)

    var received by remember(channel) { mutableStateOf(Received()) }
    val live = props.host.live
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(live, channel, display, props.zone, props.isDark, owner) {
        live ?: return@LaunchedEffect
        val env = FieldEnv(props.isDark, props.zone)
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            listen(live, channel, display, received) { frame ->
                processFields(listOf(frame.copy(fields = frame.fields.map { it.copy(values = it.values.asReversed()) })), FieldConfigSource(), env)
            }.collect {
                received = it
                delay(PACE_MS)
            }
        }
    }
    // Under the title, as if it were a part of it.
    val aside = Modifier.padding(horizontal = 4.dp)
    Column(modifier, Arrangement.spacedBy(8.dp)) {
        Status(channel, received, props, aside)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            val message = received.message
            when {
                display == Display.NONE -> Words(stringResource(R.string.dash_live_quiet), Modifier.fillMaxSize())
                // Then there's nothing to wait for.
                message == null && received.problem != null -> Unit
                message == null -> Words(stringResource(R.string.dash_live_waiting), Modifier.fillMaxSize())
                received.rows.isNotEmpty() -> TablePanel(remember(received.rows, props) { props.showing(received.rows) }, Modifier.fillMaxSize())
                else -> Code(message, if (display == Display.RAW) "text" else "json", props.isExpanded, aside.fillMaxSize())
            }
        }
        if (publishes) Text(
            stringResource(R.string.dash_live_publish), aside, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** "scope/stream/path". The middle part had another name until Grafana 12. */
internal fun channelOf(address: JSONObject?): String? {
    val parts = listOf(address?.text("scope"), address?.text("stream") ?: address?.text("namespace"), address?.text("path"))
    return if (parts.any { it == null }) null else parts.joinToString("/")
}

private fun listen(client: LiveClient, channel: String, display: Display, last: Received, prepare: (Frame) -> List<DisplayFrame>): Flow<Received> {
    val buffer = LiveBuffer().apply { keep(MOST_ROWS, null) }
    var now = last
    fun got(message: LiveMessage, isFirst: Boolean): Received {
        val data = message.data
        if (display == Display.TABLE && data != null && (data.has("schema") || data.obj("data")?.has("values") == true)) {
            if (isFirst) buffer.begin(data) else buffer.push(data)
        }
        val frame = buffer.frame(null, MOST_ROWS, null)?.takeIf { display == Display.TABLE && it.rows > 0 }
        // The names of the fields alone are no message yet.
        if (isFirst && data?.has("schema") == true && data.obj("data") == null) return Received(true, null, now.message, now.at, now.rows)
        return Received(true, null, message.written(display), System.currentTimeMillis(), frame?.let(prepare) ?: emptyList())
    }
    return client.listen(channel).map { event ->
        now = when (event) {
            is LiveEvent.Joined -> event.first?.let { got(it, isFirst = true) } ?: Received(true, null, now.message, now.at, now.rows)
            is LiveEvent.Message -> got(event.message, isFirst = false)
            is LiveEvent.Lost -> Received(false, event.problem, now.message, now.at, now.rows)
        }
        now
    }.catch { e -> if (e is UnauthorizedException) emit(Received(false, QueryProblem.Offline, now.message, now.at, now.rows)) else throw e }
        .flowOn(Dispatchers.Default).conflate()
}

private fun LiveMessage.written(display: Display): String = when (val v = value) {
    is JSONObject -> if (display == Display.RAW) v.toString() else v.toString(2)
    is JSONArray -> if (display == Display.RAW) v.toString() else v.toString(2)
    else -> v.toString()
}.take(MOST_TEXT)

private fun PanelProps.showing(rows: List<DisplayFrame>) =
    PanelProps(id, panel, rows, window, zone, isDark, interpolator, cursor = cursor, isExpanded = isExpanded, host = host, isStreaming = true)

@Composable
private fun Status(channel: String, received: Received, props: PanelProps, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val problem = received.problem
    val color = when {
        problem != null -> colors.error
        received.isConnected -> Color(if (props.isDark) 0xFF7FD693 else 0xFF2C7A41)
        else -> colors.outline
    }
    val words = when {
        problem is QueryProblem.Failed && problem.message.isNotBlank() -> problem.message
        problem is QueryProblem.NotAllowed -> stringResource(R.string.dash_shell_not_allowed)
        problem != null -> stringResource(R.string.offline_title)
        received.isConnected -> stringResource(R.string.dash_live_connected)
        else -> stringResource(R.string.dash_live_connecting)
    }
    val time = remember(props.zone) { DateTimeFormatter.ofLocalizedTime(FormatStyle.MEDIUM).withZone(props.zone) }
    Row(modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).background(color, CircleShape))
        Column(Modifier.weight(1f)) {
            Text(
                channel, style = MaterialTheme.typography.labelLarge.copy(textDirection = TextDirection.Ltr), maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis,
            )
            Text(
                words, style = MaterialTheme.typography.bodySmall, color = if (problem != null) colors.error else colors.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        if (received.at > 0) Text(
            time.format(Instant.ofEpochMilli(received.at)), color = colors.onSurfaceVariant,
            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
        )
    }
}

@Composable
internal fun Words(text: String, modifier: Modifier) = Box(modifier.padding(16.dp), Alignment.Center) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
}

/** Text of a machine, left to right in any language. */
@Composable
internal fun Code(text: String, language: String, isExpanded: Boolean, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val shown: AnnotatedString = remember(text, language, colors) { highlight(text, language, colors) }
    val scroll = rememberScrollState()
    val style = MaterialTheme.typography.bodySmall.copy(
        fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr, textAlign = TextAlign.Left,
    )
    Box(modifier.finiteHeight().fadingEdge { scroll.canScrollForward }.verticalScroll(scroll)) {
        if (isExpanded) SelectionContainer { Text(shown, Modifier.fillMaxWidth(), style = style) }
        else Text(shown, Modifier.fillMaxWidth(), style = style)
    }
}
