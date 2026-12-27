package io.github.yogevm15.grafana.dashboard.panels.content

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.ui.markdown.highlight
import io.github.yogevm15.grafana.assistant.ui.markdown.isRtl
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.panels.PanelProps

/** What a new text panel says until someone writes something. */
private const val UNWRITTEN = "# Title\n\nFor markdown syntax help: [commonmark.org/help](https://commonmark.org/help/)"

/** Markdown, HTML or code, drawn without a web page. As tall as its content when the height is up to it, else it scrolls. */
@Composable
fun TextPanel(props: PanelProps, modifier: Modifier = Modifier) {
    val options = props.panel.options
    val language = options.obj("code")?.text("language")
    val colors = MaterialTheme.colorScheme
    val content = remember(options, props.interpolator, colors, props.isDark) {
        val written = if (options.has("content")) options.text("content").orEmpty() else UNWRITTEN
        fillTheme(props.interpolator.replace(written, format = if (language == "json") "json" else "html"), colors, props.isDark)
    }
    val scroll = rememberScrollState()
    val inside = modifier.finiteHeight().fadingEdge { scroll.canScrollForward }.verticalScroll(scroll)
    if (options.text("mode") == "code") {
        CodeContent(content, language.orEmpty(), options.obj("code")?.optBoolean("showLineNumbers") == true, props.isExpanded, inside)
        return
    }
    val html = remember(content, options) { parseHtml(if (options.text("mode") == "html") content else markdownToHtml(content)) }
    HtmlContent(html, props, inside)
}

/** Draws HTML in the direction it's written in. */
@Composable
internal fun HtmlContent(html: Element, props: PanelProps, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val palette = HtmlPalette(
        colors.onSurface, colors.onSurfaceVariant, colors.primary, colors.surfaceContainerLow, colors.surfaceContainerHighest,
        colors.outlineVariant,
    )
    val page = remember(html, palette) { layOut(html, palette) }
    val actions = remember(props.host) { HtmlActions(props.host.rest, props.host::openUrl) }
    val direction = remember(page) { isRtl(page.words) }?.let { if (it) LayoutDirection.Rtl else LayoutDirection.Ltr } ?: LocalLayoutDirection.current
    Box(modifier, if (page.isCentered) Alignment.Center else Alignment.TopStart) {
        CompositionLocalProvider(LocalLayoutDirection provides direction) {
            if (props.isExpanded) SelectionContainer { Flows(page.flows, actions, Modifier.fillMaxWidth()) } else Flows(
                page.flows, actions, Modifier.fillMaxWidth(),
            )
        }
    }
}

private const val MAX_NUMBERED = 2000

@Composable
private fun CodeContent(code: String, language: String, hasNumbers: Boolean, isExpanded: Boolean, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val text = remember(code, language, colors) { highlight(code.trimEnd(), language, colors) }
    val style = MaterialTheme.typography.bodySmall.copy(
        fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr, textAlign = TextAlign.Left,
    )
    val across = if (isExpanded) Modifier.horizontalScroll(rememberScrollState()) else Modifier
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        val lines = remember(text, hasNumbers) { if (hasNumbers) text.lines() else emptyList() }
        if (lines.isEmpty() || lines.size > MAX_NUMBERED) {
            Box(modifier) { SelectableIf(isExpanded) { Text(text, across, style = style, softWrap = !isExpanded) } }
            return@CompositionLocalProvider
        }
        val digits = "${lines.size}".length
        Column(modifier) {
            SelectableIf(isExpanded) {
                Column(across) {
                    lines.forEachIndexed { i, line ->
                        Row {
                            Text("${i + 1}".padStart(digits), Modifier.padding(end = 12.dp), style = style, color = colors.outline)
                            Text(line, style = style, softWrap = !isExpanded)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SelectableIf(
    isSelectable: Boolean, content: @Composable () -> Unit,
) = if (isSelectable) SelectionContainer { content() } else content()

private fun AnnotatedString.lines(): List<AnnotatedString> {
    var from = 0
    return text.split('\n').map { line -> subSequence(from, from + line.length).also { from += line.length + 1 } }
}

/** Lets something that scrolls also stand where it may be as tall as it likes, up to [most]. */
internal fun Modifier.finiteHeight(most: Dp = TALLEST) = layout { measurable, constraints ->
    val limited = if (constraints.hasBoundedHeight) constraints else Constraints(
        constraints.minWidth, constraints.maxWidth, constraints.minHeight.coerceAtMost(most.roundToPx()), most.roundToPx(),
    )
    measurable.measure(limited).run { layout(width, height) { place(0, 0) } }
}

private val TALLEST = 15_000.dp

/** Fades out at the bottom while there is more to see. */
internal fun Modifier.fadingEdge(hasMore: () -> Boolean) =
    graphicsLayer { compositingStrategy = if (hasMore()) CompositingStrategy.Offscreen else CompositingStrategy.Auto }.drawWithContent {
        drawContent()
        if (hasMore()) {
            val height = 24.dp.toPx().coerceAtMost(size.height)
            drawRect(
                Brush.verticalGradient(listOf(Color.Black, Color.Transparent), size.height - height, size.height),
                blendMode = BlendMode.DstIn,
            )
        }
    }
