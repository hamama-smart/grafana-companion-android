package io.github.yogevm15.grafana.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.ui.RefreshProblem

data class StateAction(val label: String, val run: () -> Unit)

/** What to show in place of content that is missing, and what to do about it. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun StateMessage(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    text: String? = null,
    action: StateAction? = null,
    secondAction: StateAction? = null,
    isError: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(96.dp).clip(MaterialShapes.Cookie9Sided.toShape())
                .background(if (isError) colors.errorContainer else colors.secondaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                icon, contentDescription = null, modifier = Modifier.size(40.dp),
                tint = if (isError) colors.onErrorContainer else colors.onSecondaryContainer,
            )
        }
        Spacer(Modifier.height(24.dp))
        Text(
            title, style = MaterialTheme.typography.titleLargeEmphasized, textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() },
        )
        if (text != null) {
            Spacer(Modifier.height(8.dp))
            Text(
                text, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
                textAlign = TextAlign.Center, modifier = Modifier.widthIn(max = 420.dp),
            )
        }
        if (action != null) {
            Spacer(Modifier.height(24.dp))
            Button(onClick = action.run) { Text(action.label) }
        }
        if (secondAction != null) {
            Spacer(Modifier.height(if (action == null) 24.dp else 4.dp))
            TextButton(onClick = secondAction.run) { Text(secondAction.label) }
        }
    }
}

/** Whether large letters on a small screen leave no room for a text and something else side by side. */
@Composable
fun hasLittleRoom(): Boolean = LocalWindowInfo.current.containerDpSize.width / LocalDensity.current.fontScale < 260.dp

/** A text and a button: next to each other, or below each other when there's little room. */
@Composable
fun WithButton(modifier: Modifier = Modifier, button: @Composable () -> Unit, content: @Composable RowScope.() -> Unit) {
    val row = @Composable { more: Modifier, end: @Composable () -> Unit ->
        Row(more, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            content()
            end()
        }
    }
    if (hasLittleRoom()) Column(modifier) {
        row(Modifier.padding(end = 12.dp)) {}
        Box(Modifier.align(Alignment.End)) { button() }
    } else row(modifier, button)
}

/** Says that the lists are not current. */
@Composable
fun StaleBanner(problem: RefreshProblem, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        WithButton(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), {
            TextButton(onClick = onRetry) {
                Text(stringResource(R.string.action_retry), color = MaterialTheme.colorScheme.onSecondaryContainer)
            }
        }) {
            Icon(Icons.Rounded.CloudOff, contentDescription = null, modifier = Modifier.size(20.dp))
            Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                Text(
                    stringResource(if (problem is RefreshProblem.Offline) R.string.offline_banner else R.string.problem_banner),
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(problemText(problem), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun Loading(modifier: Modifier = Modifier, label: String = stringResource(R.string.page_loading)) {
    Box(modifier, contentAlignment = Alignment.Center) {
        LoadingIndicator(Modifier.size(56.dp).semantics { contentDescription = label })
    }
}
