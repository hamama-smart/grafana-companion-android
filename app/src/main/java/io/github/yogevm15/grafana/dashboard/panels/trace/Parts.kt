package io.github.yogevm15.grafana.dashboard.panels.trace

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import kotlinx.coroutines.flow.drop

/** The part of the width that is on the screen, out of [all]. */
@Stable
internal open class Zoom(all: Double) {
    protected var all by mutableDoubleStateOf(all)
    var from by mutableDoubleStateOf(0.0)
        private set
    var to by mutableDoubleStateOf(all)
        private set
    val span: Double get() = to - from
    val isZoomed: Boolean get() = span < all * 0.9999

    fun show(from: Double, to: Double) {
        val span = (to - from).coerceIn(all * 1e-7, all)
        this.from = from.coerceIn(0.0, all - span)
        this.to = this.from + span
    }

    /** Two fingers around [x] moved by [pan] and apart by [zoom], on something as wide as [width]. All in pixels. */
    fun zoom(x: Float, pan: Float, zoom: Float, width: Float) {
        if (width <= 0) return
        val next = span / zoom.coerceIn(0.2f, 5f)
        val start = from + (x - pan) / width * span - x / width * next.coerceAtMost(all)
        show(start, start + next)
    }

    /** By a part of what is on the screen. */
    fun panBy(part: Float) = (part * span).let { show(from + it, to + it) }
}

@Composable
internal fun SearchField(query: TextFieldState, hint: String, onChange: () -> Unit = {}) {
    LaunchedEffect(query) { snapshotFlow { query.text.toString() }.drop(1).collect { onChange() } }
    TextField(
        query, Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        placeholder = { Text(hint, maxLines = 1) },
        leadingIcon = { Icon(Icons.Rounded.Search, null) },
        trailingIcon = if (query.text.isEmpty()) null else ({ IconButton({ query.clearText() }) { Icon(Icons.Rounded.Close, stringResource(R.string.browse_clear)) } }),
        lineLimits = TextFieldLineLimits.SingleLine, shape = MaterialTheme.shapes.extraLarge,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest, unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
        ),
    )
}
