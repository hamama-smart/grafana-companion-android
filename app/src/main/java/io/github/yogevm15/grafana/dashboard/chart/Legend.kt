package io.github.yogevm15.grafana.dashboard.chart

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.strings
import io.github.yogevm15.grafana.dashboard.model.text
import org.json.JSONObject

/** `options.legend` of a panel. */
class LegendOptions(val isShown: Boolean, val isTable: Boolean, val isRight: Boolean, val calcs: List<String>) {
    companion object {
        fun of(options: JSONObject): LegendOptions {
            val legend = options.obj("legend")
            return LegendOptions(
                isShown = legend?.optBoolean("showLegend", true) != false && legend?.text("displayMode") != "hidden",
                isTable = legend?.text("displayMode") == "table",
                isRight = legend?.text("placement") == "right",
                calcs = legend?.arr("calcs")?.strings().orEmpty(),
            )
        }
    }
}

class LegendItem(
    /** Also what tells it apart from the others. */
    val name: String,
    val color: Color,
    /** The calculations the panel asks for, by name, with units. */
    val values: List<Pair<String, String>> = emptyList(),
    val isHidden: Boolean = false,
)

/**
 * The names and colors of a chart's series. A tap shows only that series (and all again), holding it hides that one.
 * Scrolls when there are more than fit in [maxHeight].
 */
@Composable
fun ChartLegend(
    items: List<LegendItem>,
    options: LegendOptions,
    onIsolate: (String) -> Unit,
    onToggle: (String) -> Unit,
    modifier: Modifier = Modifier,
    maxHeight: Dp = 88.dp,
) {
    FlowRow(
        modifier.heightIn(max = maxHeight).verticalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        items.forEach { item ->
            Row(
                Modifier.clip(MaterialTheme.shapes.small).combinedClickable(onLongClick = { onToggle(item.name) }) { onIsolate(item.name) }
                    .padding(horizontal = 6.dp, vertical = 5.dp).alpha(if (item.isHidden) 0.4f else 1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(Modifier.size(8.dp).background(item.color, CircleShape))
                Text(item.name, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                item.values.forEach { (_, value) -> Text(value, style = MaterialTheme.typography.labelMedium, maxLines = 1) }
            }
        }
    }
}

/** What a tap or a long press on [name] leaves hidden. */
fun isolate(name: String, all: List<String>, hidden: Set<String>): Set<String> {
    val others = all.filter { it != name }.toSet()
    return if (hidden == others) emptySet() else others
}

fun toggle(name: String, hidden: Set<String>): Set<String> = if (name in hidden) hidden - name else hidden + name
