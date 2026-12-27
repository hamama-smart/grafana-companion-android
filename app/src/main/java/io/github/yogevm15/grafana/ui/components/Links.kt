package io.github.yogevm15.grafana.ui.components

import android.content.ClipData
import android.content.Context
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.ui.Notice
import io.github.yogevm15.grafana.util.ExternalLinks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** What can be done with the link to a page. */
@Stable
class LinkActions(
    private val context: Context,
    private val clipboard: Clipboard,
    private val scope: CoroutineScope,
    private val onNotice: (Notice) -> Unit,
) {
    fun share(title: String?, link: String) = ExternalLinks.share(context, title, link)

    fun copy(title: String?, link: String) {
        scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(title, link))) }
        // Android 13 shows its own message.
        if (Build.VERSION.SDK_INT < 33) onNotice(Notice(R.string.notice_link_copied))
    }

    fun open(link: String) {
        if (!ExternalLinks.open(context, link)) onNotice(Notice(R.string.notice_no_app))
    }
}

@Composable
fun rememberLinkActions(onNotice: (Notice) -> Unit): LinkActions {
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    return remember(context, clipboard, scope, onNotice) { LinkActions(context, clipboard, scope, onNotice) }
}
