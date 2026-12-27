package io.github.yogevm15.grafana.dashboard.panels.content

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bookmarks
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.int
import io.github.yogevm15.grafana.assistant.engine.long
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.assistant.engine.strings
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import io.github.yogevm15.grafana.ui.components.RowIcon
import io.github.yogevm15.grafana.ui.components.joinDetails
import io.github.yogevm15.grafana.ui.components.rowColors
import io.github.yogevm15.grafana.ui.components.rowShapes
import io.github.yogevm15.grafana.ui.components.timeAgo
import io.github.yogevm15.grafana.util.GrafanaUrls
import kotlinx.coroutines.awaitCancellation
import org.json.JSONObject

internal class AnnotationItem(json: JSONObject) {
    val time: Long = json.long("time") ?: 0
    val timeEnd: Long = json.long("timeEnd")?.takeIf { it > time } ?: time
    val text: String = plainText(json.text("text").orEmpty())
    val tags: List<String> = json.arr("tags")?.strings().orEmpty()
    val user: String? = json.text("login")
    val dashboardUid: String? = json.text("dashboardUID")
    val panelId: Int? = json.int("panelId")?.takeIf { it > 0 }
    val alertName: String? = json.text("alertName")
    val newState: String? = json.text("newState")
}

/** The words of a text that may have HTML in it. */
internal fun plainText(html: String): String {
    if ('<' !in html && '&' !in html) return html.trim()
    val out = StringBuilder()
    fun add(node: Node) {
        if (node is TextNode) out.append(node.text) else if (node is Element) {
            val breaks = node.tag == "br" || node.tag in BLOCK_TAGS
            if (breaks && out.isNotEmpty() && out.last() != '\n') out.append('\n')
            node.children.forEach(::add)
            if (breaks && node.children.isNotEmpty()) out.append('\n')
        }
    }
    add(parseHtml(html))
    return out.toString().trim()
}

private val DURATION = Regex("(\\d+)(ms|[smhdwMy])")

private val UNITS = mapOf(
    "ms" to 1L, "s" to 1000L, "m" to 60_000L, "h" to 3600_000L, "d" to 86_400_000L, "w" to 604_800_000L, "M" to 2_592_000_000L, "y" to 31_536_000_000L,
)

/** "10m" in ms; five minutes for anything odd, as in Grafana. */
internal fun durationMs(text: String?): Long {
    val (amount, unit) = DURATION.matchEntire(text ?: "10m")?.destructured ?: return 5 * 60_000L
    return (amount.toLongOrNull() ?: 5) * UNITS.getValue(unit)
}

/** What people and alerts wrote down, newest first. */
@Composable
fun AnnotationListPanel(props: PanelProps, modifier: Modifier = Modifier) {
    val options = props.panel.options
    val loader = rememberLoader(
        props, options, props.interpolator,
    ) { loadAnnotations(props.host.rest ?: awaitCancellation(), options, props) }
    ListPanel(loader, Icons.Outlined.Bookmarks, stringResource(R.string.dash_content_annotations_none), modifier) { items ->
        itemsIndexed(items) { i, item -> AnnotationRow(item, options, i, items.size) { show(item, props) } }
    }
}

private suspend fun loadAnnotations(rest: GrafanaRest, options: JSONObject, props: PanelProps): List<AnnotationItem> {
    val onlyHere = options.optBoolean("onlyFromThisDashboard")
    val here = props.dashboardUid()
    if (onlyHere && here == null) return emptyList()
    val isInRange = options.optBoolean("onlyInTimeRange")
    val limit = (options.opt("limit").asDouble()?.toInt() ?: 10).coerceIn(1, 1000)
    val tags = options.arr("tags")?.strings().orEmpty().map { "tags" to props.interpolator.replace(it) }
    val path = withQuery(
        "api/annotations",
        listOf(
            "type" to "annotation", "limit" to "$limit", "dashboardUID" to here.takeIf { onlyHere },
            "from" to props.window.from.takeIf { isInRange }?.toString(), "to" to props.window.to.takeIf { isInRange }?.toString(),
        ) + tags,
    )
    return rest.getArray(path).objects().map(::AnnotationItem)
}

/** Goes to the moment, on the dashboard it belongs to. */
private fun show(item: AnnotationItem, props: PanelProps) {
    if (item.time <= 0) return
    val options = props.panel.options
    val from = item.time - durationMs(options.text("navigateBefore"))
    val to = item.timeEnd + durationMs(options.text("navigateAfter"))
    val here = props.dashboardUid()
    val panel = item.panelId?.takeIf { options.optBoolean("navigateToPanel", true) }
    val uid = item.dashboardUid ?: here
    if (uid == null || uid == here && panel == null) props.host.zoom(from, to)
    else props.host.openUrl(withQuery(
        "/" + GrafanaUrls.dashboardPath(uid), listOf("from" to "$from", "to" to "$to", "viewPanel" to panel?.let { "panel-$it" }),
    ))
}

@Composable
private fun AnnotationRow(item: AnnotationItem, options: JSONObject, index: Int, count: Int, onOpen: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val details = joinDetails(
        if (options.optBoolean("showTime", true) && item.time > 0) timeAgo(item.time) else null,
        item.user.takeIf { options.optBoolean("showUser", true) },
    )
    val hasTags = options.optBoolean("showTags", true) && item.tags.isNotEmpty()
    SegmentedListItem(
        onClick = onOpen, shapes = rowShapes(index, count), colors = rowColors(), modifier = Modifier.heightIn(min = 64.dp),
        verticalAlignment = Alignment.CenterVertically,
        leadingContent = {
            when (item.newState?.lowercase()) {
                null, "" -> RowIcon(Icons.Rounded.Bookmark)
                "ok", "normal", "resolved" -> RowIcon(
                    Icons.Rounded.CheckCircle, container = colors.tertiaryContainer, content = colors.onTertiaryContainer,
                )
                else -> RowIcon(Icons.Rounded.NotificationsActive, container = colors.errorContainer, content = colors.onErrorContainer)
            }
        },
        supportingContent = if (details.isEmpty() && !hasTags) null else ({
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (details.isNotEmpty()) Text(details, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (hasTags) Tags(item.tags)
            }
        }),
    ) { Text(
        item.text.ifEmpty { item.alertName ?: stringResource(R.string.dash_content_annotation) }, maxLines = 3,
        overflow = TextOverflow.Ellipsis,
    ) }
}

@Composable
private fun Tags(tags: List<String>) = FlowRow(
    Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp), Arrangement.spacedBy(4.dp), maxLines = 2,
) {
    tags.forEach { SmallTag(it, Modifier.widthIn(max = 180.dp)) }
}
