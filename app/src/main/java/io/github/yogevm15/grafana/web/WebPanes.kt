package io.github.yogevm15.grafana.web

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.webkit.WebChromeClient
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.ui.Notice
import io.github.yogevm15.grafana.util.GrafanaUrls
import kotlinx.coroutines.delay

/**
 * Keeps the web pages alive while other screens are in front: switching tabs or
 * looking at a dashboard must not cut off a running answer or lose a draft.
 */
class WebPanes internal constructor(
    override val activity: Activity,
    override val downloads: Downloads,
    private val notify: (Notice) -> Unit,
    private val checkSession: ((SessionCheck) -> Unit) -> Unit,
) : WebPaneHost {
    private val panes = mutableMapOf<String, WebPane>()
    internal var fileLauncher: ActivityResultLauncher<Intent>? = null
    private var onFiles: ((Array<Uri>?) -> Unit)? = null

    /** The page with this [key], created on first use. */
    fun get(key: String, urls: GrafanaUrls, kind: WebPane.Kind, dark: Boolean, startUrl: () -> String): WebPane =
        panes.getOrPut(key) {
            WebPane(this, urls, kind, startUrl(), dark).also { it.setTextZoom(activity.resources.configuration.fontScale) }
        }

    /** Ends the pages that can't be reached any more. */
    fun retain(keys: Set<String>) {
        (panes.keys - keys).forEach { panes.remove(it)?.destroy() }
    }

    /** The user is signed in. Loads those of the pages that were waiting for it. */
    internal fun resumeAfterSignIn(keys: Set<String>) = keys.forEach { panes[it]?.resumeAfterSignIn() }

    fun setDark(value: Boolean) = panes.values.forEach { it.setDark(value) }

    fun setFontScale(value: Float) = panes.values.forEach { it.setTextZoom(value) }

    override fun checkSession(onResult: (SessionCheck) -> Unit) = checkSession.invoke(onResult)

    override fun chooseFiles(intent: Intent, onResult: (Array<Uri>?) -> Unit) {
        onFiles?.invoke(null)
        onFiles = onResult
        try {
            fileLauncher?.launch(intent) ?: onChosen(null)
        } catch (_: ActivityNotFoundException) {
            onChosen(null)
            notify(Notice(R.string.notice_no_app))
        }
    }

    /** The page can't ask again until it got an answer, so there always is one. */
    internal fun onChosen(files: Array<Uri>?) {
        onFiles?.invoke(files)
        onFiles = null
    }
}

/** Null where there is no WebView, as in previews and tests. */
val LocalWebPanes = compositionLocalOf<WebPanes?> { null }

@Composable
fun ProvideWebPanes(
    createDownloads: (Activity) -> Downloads,
    notify: (Notice) -> Unit,
    checkSession: ((SessionCheck) -> Unit) -> Unit,
    urls: GrafanaUrls?,
    liveKeys: Set<String>,
    dark: Boolean,
    content: @Composable () -> Unit,
) {
    val activity = LocalActivity.current ?: return content()
    // Another server means other pages, even at the same path.
    val panes = remember(activity, urls?.base) { WebPanes(activity, createDownloads(activity), notify, checkSession) }
    panes.fileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        val several = data?.clipData?.let { clip -> Array(clip.itemCount) { clip.getItemAt(it).uri } }
        panes.onChosen(several ?: WebChromeClient.FileChooserParams.parseResult(result.resultCode, data))
    }
    DisposableEffect(panes) { onDispose { panes.retain(emptySet()) } }
    LaunchedEffect(panes, liveKeys) {
        // The set of the pages in use changes with every sign-in.
        panes.resumeAfterSignIn(liveKeys)
        delay(EXIT_MS)
        // Only now, so that the exit animation of a page still had something to show.
        panes.retain(liveKeys)
    }
    LaunchedEffect(panes, dark) { panes.setDark(dark) }
    val fontScale = LocalConfiguration.current.fontScale
    LaunchedEffect(panes, fontScale) { panes.setFontScale(fontScale) }
    CompositionLocalProvider(LocalWebPanes provides panes, content = content)
}

private const val EXIT_MS = 600L
