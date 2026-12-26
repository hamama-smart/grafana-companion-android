package io.github.yogevm15.grafana.ui.components

import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Whether there is little height to spare, as on a phone held sideways. */
@Composable
fun isLowWindow(): Boolean = LocalWindowInfo.current.containerDpSize.height < 480.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun screenBarBehavior(): TopAppBarScrollBehavior =
    if (isLowWindow()) TopAppBarDefaults.pinnedScrollBehavior() else TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

/** The top of a tab: a large title that shrinks while scrolling. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScreenBar(
    title: String,
    scrollBehavior: TopAppBarScrollBehavior,
    subtitle: String? = null,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
) {
    val insets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
    val titleText = @Composable { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    val subtitleText: (@Composable () -> Unit)? = subtitle?.let { { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis) } }
    if (isLowWindow()) {
        TopAppBar(
            title = titleText, subtitle = subtitleText ?: {}, navigationIcon = navigationIcon, actions = actions,
            windowInsets = insets, scrollBehavior = scrollBehavior,
        )
    } else {
        LargeFlexibleTopAppBar(
            title = titleText, subtitle = subtitleText, navigationIcon = navigationIcon, actions = actions,
            windowInsets = insets, scrollBehavior = scrollBehavior,
        )
    }
}
