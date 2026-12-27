package io.github.yogevm15.grafana.dashboard.panels.community

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BrokenImage
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.dashboard.chart.SvgPainter
import io.github.yogevm15.grafana.dashboard.chart.tabular
import io.github.yogevm15.grafana.dashboard.field.DisplayField
import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.field.namedColor
import io.github.yogevm15.grafana.dashboard.field.textOf
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import io.github.yogevm15.grafana.dashboard.panels.category.Note
import io.github.yogevm15.grafana.dashboard.panels.content.AnyPicture
import io.github.yogevm15.grafana.dashboard.panels.content.cachedAnyPicture
import io.github.yogevm15.grafana.dashboard.panels.content.fullAddress
import io.github.yogevm15.grafana.dashboard.panels.content.loadAnyPicture
import io.github.yogevm15.grafana.dashboard.panels.stat.content
import org.json.JSONObject

/** A picture whose address, or all of it, is in the data. */
internal class ShownPicture(
    val source: String, val name: String, val link: String? = null, val caption: String? = null,
    /** A small mark on its corner. */
    val markColor: Color = Color.Unspecified, val mark: String? = null,
)

private const val MOST_PICTURES = 500

/** The rows of the "Dynamic image" panel: an address each, made of a fixed start and end with a value between them. */
internal fun dynamicImages(frame: DisplayFrame, options: JSONObject, isDark: Boolean, fill: (String) -> String): List<ShownPicture> {
    fun field(name: String?): DisplayField? = name?.let { frame.field(it) }
    val icons = field(options.text("icon_field")) ?: frame.fields.firstOrNull { it.type != FieldType.TIME } ?: return emptyList()
    val names = field(options.text("alt_field")) ?: icons
    val before = fill(options.text("baseUrl").orEmpty())
    val after = fill(options.text("suffix").orEmpty())
    val open = options.obj("open_url")?.takeIf { it.optBoolean("enable") }
    val linkField = field(open?.text("metric_field"))
    val overlay = options.obj("overlay")
    val marks = field(overlay?.text("field"))
    val captions = field(options.obj("underline")?.text("field"))
    return List(minOf(frame.rows, MOST_PICTURES)) { row ->
        fun value(f: DisplayField?) = f?.field?.values?.getOrNull(row)?.let(::textOf)?.ifEmpty { null }
        val mark = value(marks)
        val icon = value(icons)
        ShownPicture(
            if (icon == null) fill(options.text("fallback").orEmpty()) else before + icon + after, value(names).orEmpty(),
            link = open?.let { fill(it.text("base_url").orEmpty()) + value(linkField).orEmpty() + fill(it.text("suffix").orEmpty()) }?.ifBlank { null },
            caption = captions?.at(row)?.full,
            markColor = overlay?.obj("bindings")?.let { b ->
                // Numbers go from one bound to the next, texts have to be the same.
                val all = b.arr("bindings")?.objects().orEmpty()
                val number = mark?.toDoubleOrNull()
                val color = all.lastOrNull { o -> o.text("value").let { v -> v == mark || number != null && v?.toDoubleOrNull()?.let { it <= number } == true } }?.text("color")
                mark?.let { namedColor(color ?: b.text("unbounded"), isDark) }
            } ?: Color.Unspecified,
            mark = mark.takeIf { overlay?.obj("bindings")?.optBoolean("has_text") == true },
        )
    }
}

/** What the "Business Media" panel shows: base64 or addresses in one field. Films and documents aren't pictures. */
internal fun mediaPictures(frames: List<DisplayFrame>, options: JSONObject): List<ShownPicture> {
    val wanted = options.arr("mediaSources")?.objects().orEmpty().filter { it.text("type") ?: "image" == "image" }
        .map { it.text("refId") to it.text("field") } + listOfNotNull(options.text("name")?.let { null to it })
    val fields = if (wanted.isEmpty()) listOfNotNull(frames.firstNotNullOfOrNull { it.field(null, FieldType.STRING) })
    else wanted.mapNotNull { (refId, name) -> frames.firstNotNullOfOrNull { f -> if (refId == null || f.frame.refId == refId) f.field(name, FieldType.STRING) else null } }
    val names = options.text("description")?.let { name -> frames.firstNotNullOfOrNull { it.field(name) } }
    return fields.flatMap { field ->
        field.field.values.take(MOST_PICTURES).mapIndexedNotNull { row, v ->
            val text = (v as? String)?.trim()?.ifEmpty { null } ?: return@mapIndexedNotNull null
            ShownPicture(if (text.startsWith("data:") || "://" in text || text.startsWith("/public") || text.startsWith("/api")) text else "data:image;base64,$text", names?.at(row)?.full ?: field.name)
        }
    }.distinctBy { it.source }
}

/** Icons in a grid, or a single one as large as it goes. */
@Composable
fun DynamicImagePanel(props: PanelProps, modifier: Modifier = Modifier) {
    val options = props.panel.options
    val frame = props.frames.firstOrNull { it.rows > 0 } ?: return
    val pictures = remember(frame, options, props.interpolator, props.isDark) { dynamicImages(frame, options, props.isDark) { props.interpolator.replace(it) } }
    if (pictures.isEmpty()) return Note(stringResource(R.string.dash_community_picture_missing), modifier)
    val fallback = options.text("fallback")?.let { props.interpolator.replace(it) }
    fun size(key: String) = options.text(key)?.let { props.interpolator.replace(it).toFloatOrNull() }?.coerceIn(24f, 600f)?.dp ?: 75.dp
    if (pictures.size == 1 && options.optBoolean("singleFill", true)) return Picture(pictures[0], props, fallback, modifier.fillMaxSize())
    LazyVerticalGrid(
        GridCells.Adaptive(maxOf(size("width"), 64.dp)), modifier.fillMaxSize(), contentPadding = PaddingValues(4.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(pictures.size) { i ->
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Picture(pictures[i], props, fallback, Modifier.fillMaxWidth().height(size("height")))
                val text = pictures[i].caption ?: pictures[i].name.takeIf { options.optBoolean("tooltip") }
                if (!text.isNullOrEmpty()) Text(text, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Pictures that are in the data themselves, one at a time. */
@Composable
fun MediaPanel(props: PanelProps, modifier: Modifier = Modifier) {
    val pictures = remember(props.frames, props.panel) { mediaPictures(props.frames, props.panel.options) }
    if (pictures.isEmpty()) return Note(props.panel.options.text("noResultsMessage") ?: stringResource(R.string.dash_community_picture_missing), modifier)
    if (pictures.size == 1) return Picture(pictures[0], props, null, modifier.fillMaxSize())
    val pager = rememberPagerState { pictures.size }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth(), pageSpacing = 12.dp) { Picture(pictures[it], props, null, Modifier.fillMaxSize()) }
        Text(
            stringResource(R.string.dash_community_picture_position, pager.currentPage + 1, pictures.size), Modifier.padding(top = 6.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium.tabular,
        )
    }
}

private sealed interface Loaded {
    data object Waiting : Loaded
    data object Failed : Loaded
    class Done(val picture: AnyPicture) : Loaded
}

private suspend fun load(source: String, fallback: String?, rest: GrafanaRest?): Loaded {
    for (one in listOfNotNull(source, fallback)) {
        val address = fullAddress(one, rest) ?: continue
        loadAnyPicture(address, rest)?.let { return Loaded.Done(it) }
    }
    return Loaded.Failed
}

@Composable
private fun Picture(picture: ShownPicture, props: PanelProps, fallback: String?, modifier: Modifier) {
    val rest = props.host.rest
    val start = remember(picture.source) { fullAddress(picture.source, rest)?.let(::cachedAnyPicture)?.let { Loaded.Done(it) } ?: Loaded.Waiting }
    val loaded by produceState(start, picture.source, fallback, rest) { if (value !is Loaded.Done) value = load(picture.source, fallback, rest) }
    val scheme = MaterialTheme.colorScheme
    Box(
        modifier.clip(MaterialTheme.shapes.small).then(if (picture.link == null) Modifier else Modifier.clickable(onClickLabel = picture.name) { props.host.openUrl(picture.link) }),
        Alignment.Center,
    ) {
        when (val now = loaded) {
            is Loaded.Done -> {
                val painter = remember(now) {
                    when (val shown = now.picture) {
                        is AnyPicture.Pixels -> BitmapPainter(shown.image)
                        is AnyPicture.Shapes -> SvgPainter(shown.drawing)
                    }
                }
                Image(painter, picture.name, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            }
            Loaded.Waiting -> Box(Modifier.fillMaxSize().background(scheme.surfaceContainerHigh))
            Loaded.Failed -> Icon(Icons.Rounded.BrokenImage, picture.name.ifEmpty { stringResource(R.string.dash_community_picture_missing) }, Modifier.size(28.dp), tint = scheme.outline)
        }
        if (picture.markColor != Color.Unspecified) Box(
            Modifier.align(Alignment.TopEnd).background(picture.markColor, MaterialTheme.shapes.extraSmall).then(if (picture.mark == null) Modifier.size(14.dp) else Modifier.padding(horizontal = 5.dp, vertical = 1.dp)),
        ) { picture.mark?.let { Text(it, color = picture.markColor.content(), style = MaterialTheme.typography.labelSmall.tabular, maxLines = 1) } }
    }
}
