package io.github.yogevm15.grafana.ui.components

import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.viewinterop.AndroidView
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.web.PageFailure
import io.github.yogevm15.grafana.web.WebPane

/**
 * Shows a [WebPane], with progress while it loads and a native message when it can't.
 * The pane outlives this composable and is attached again the next time.
 */
@Composable
fun WebContent(pane: WebPane, modifier: Modifier = Modifier, secondAction: StateAction? = null) {
    Box(modifier) {
        val webView = pane.webView
        if (webView != null) {
            AndroidView(
                factory = { FrameLayout(it) },
                update = { frame ->
                    if (webView.parent !== frame) {
                        (webView.parent as? ViewGroup)?.removeView(webView)
                        frame.removeAllViews()
                        frame.addView(webView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
                    }
                },
                onRelease = { it.removeAllViews() },
                modifier = Modifier.fillMaxSize(),
            )
        }
        pane.failure?.let { PageProblem(it, pane::reload, Modifier.fillMaxSize(), secondAction) }
        PageProgress(pane.progress, pane.isLoading, Modifier.align(Alignment.TopCenter))
    }
}

@Composable
fun PageProgress(progress: Int, isLoading: Boolean, modifier: Modifier = Modifier) {
    val label = stringResource(R.string.page_loading)
    AnimatedVisibility(isLoading, modifier.fillMaxWidth(), enter = fadeIn(), exit = fadeOut()) {
        // Starts a little in, so that a slow server shows that something is going on.
        LinearProgressIndicator(
            progress = { progress.coerceAtLeast(8) / 100f },
            drawStopIndicator = {},
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
        )
    }
}

@Composable
fun PageProblem(failure: PageFailure, onRetry: () -> Unit, modifier: Modifier = Modifier, secondAction: StateAction? = null) {
    Box(modifier.background(MaterialTheme.colorScheme.surface), contentAlignment = Alignment.Center) {
        // The box around it centers what is shorter than the screen.
        Box(Modifier.verticalScroll(rememberScrollState())) { StateMessage(
            icon = if (failure is PageFailure.Crashed) Icons.Rounded.Memory else Icons.Rounded.CloudOff,
            title = stringResource(if (failure is PageFailure.Crashed) R.string.problem_crashed_title else R.string.problem_page_title),
            text = when (failure) {
                is PageFailure.Unreachable -> problemText(failure.problem)
                is PageFailure.LeadsElsewhere -> stringResource(R.string.problem_leads_elsewhere, failure.host)
                PageFailure.Crashed -> stringResource(R.string.problem_crashed)
                PageFailure.NoWebView -> stringResource(R.string.problem_no_webview)
            },
            isError = true,
            action = StateAction(stringResource(R.string.action_retry), onRetry),
            secondAction = secondAction,
        ) }
    }
}
