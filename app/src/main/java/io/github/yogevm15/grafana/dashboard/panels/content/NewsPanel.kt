package io.github.yogevm15.grafana.dashboard.panels.content

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.RssFeed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.alerts.data.epoch
import io.github.yogevm15.grafana.dashboard.chart.foreignXml
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import io.github.yogevm15.grafana.ui.components.RowIcon
import io.github.yogevm15.grafana.ui.components.joinDetails
import io.github.yogevm15.grafana.ui.components.rowColors
import io.github.yogevm15.grafana.ui.components.rowShapes
import io.github.yogevm15.grafana.ui.components.timeAgo
import java.io.IOException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException

private const val DEFAULT_FEED = "https://grafana.com/blog/news.xml"
private const val MAX_NEWS = 100

internal class NewsItem(val title: String, val link: String, val time: Long?, val image: String?)

/** The site can't be reached, or has something else at that address. */
internal class FeedException : Exception()

/** Reads RSS and Atom. */
internal fun parseFeed(bytes: ByteArray): List<NewsItem> {
    val out = mutableListOf<NewsItem>()
    val xml = foreignXml()
    xml.setInput(bytes.inputStream(), null)
    var values: MutableMap<String, String>? = null
    var name = ""
    while (out.size < MAX_NEWS) {
        when (xml.next()) {
            XmlPullParser.END_DOCUMENT -> return out
            XmlPullParser.START_TAG -> {
                val tag = xml.name.lowercase()
                if (xml.depth == 1 && tag !in setOf("rss", "feed", "rdf:rdf")) throw FeedException()
                name = tag
                if (tag == "item" || tag == "entry") values = mutableMapOf()
                fun keep(attribute: String, key: String) = xml.getAttributeValue(null, attribute)?.let { values?.putIfAbsent(key, it) }
                when (tag) {
                    "link" -> if (xml.getAttributeValue(null, "rel").let { it == null || it == "alternate" }) keep("href", "link")
                    "media:thumbnail", "media:content", "enclosure" -> keep("url", "image")
                    "meta" -> if (xml.getAttributeValue(null, "property") == "og:image") keep("content", "image")
                }
            }
            XmlPullParser.TEXT -> values?.let { if (!xml.text.isNullOrBlank()) it[name] = it[name].orEmpty() + xml.text }
            XmlPullParser.END_TAG -> {
                name = ""
                val v = values ?: continue
                if (!xml.name.equals("item", true) && !xml.name.equals("entry", true)) continue
                values = null
                val title = plainText(v["title"].orEmpty())
                if (title.isNotEmpty()) out += NewsItem(
                    title, v["link"].orEmpty().trim(), feedTime(v["pubdate"] ?: v["published"] ?: v["updated"] ?: v["dc:date"]),
                    v["image"],
                )
            }
        }
    }
    return out
}

private fun feedTime(text: String?): Long? = epoch(text?.trim()) ?: runCatching {
    ZonedDateTime.parse(text!!.trim(), DateTimeFormatter.RFC_1123_DATE_TIME.withLocale(Locale.US)).toInstant().toEpochMilli()
}.getOrNull()

/** A feed of any site. It's asked without the session: it isn't Grafana's business who reads it. */
@Composable
fun NewsPanel(props: PanelProps, modifier: Modifier = Modifier) {
    val feed = props.panel.options.text("feedUrl")?.let { props.interpolator.replace(it) } ?: DEFAULT_FEED
    val showImage = props.panel.options.optBoolean("showImage", true)
    val loader = rememberLoader(props, feed) { loadFeed(feed, props.host.rest ?: awaitCancellation()) }
    ListPanel(loader, Icons.Rounded.RssFeed, stringResource(R.string.dash_content_news_none), modifier) { items ->
        itemsIndexed(items) { i, item ->
            SegmentedListItem(
                onClick = { if (item.link.isNotEmpty()) props.host.openUrl(item.link) }, shapes = rowShapes(i, items.size),
                colors = rowColors(),
                modifier = Modifier.heightIn(min = 72.dp), verticalAlignment = Alignment.CenterVertically,
                leadingContent = { RowIcon(Icons.Rounded.RssFeed) },
                supportingContent = item.time?.let { { Text(joinDetails(timeAgo(it)), maxLines = 1) } },
                trailingContent = item.image?.takeIf { showImage }?.let { { Thumbnail(it, props.host.rest) } },
            ) { Text(item.title, maxLines = 3, overflow = TextOverflow.Ellipsis) }
        }
    }
}

private suspend fun loadFeed(feed: String, rest: GrafanaRest): List<NewsItem> {
    try {
        val bytes = fetchOutside(feed, rest)
        return withContext(Dispatchers.Default) { parseFeed(bytes) }
    } catch (_: IOException) {
        throw FeedException()
    } catch (_: XmlPullParserException) {
        throw FeedException()
    }
}

@Composable
private fun Thumbnail(src: String, rest: GrafanaRest?) {
    val image by produceState(cachedPicture(src), src) { if (value == null) value = loadPicture(src, rest) }
    image?.let { Image(it, null, Modifier.size(64.dp).clip(MaterialTheme.shapes.medium), contentScale = ContentScale.Crop) }
}
