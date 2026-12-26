package io.github.yogevm15.grafana.util

import android.content.Context
import android.content.Intent
import androidx.core.net.toUri

/** Opens links that don't belong in the app. */
object ExternalLinks {
    private val BLOCKED = setOf("javascript", "file", "content", "data", "about", "blob", "android-app")

    /** @return false when no app can open it */
    fun open(context: Context, link: String): Boolean {
        return start(context, intentFor(link) ?: return false)
    }

    fun start(context: Context, intent: Intent): Boolean = try {
        context.startActivity(intent)
        true
    } catch (_: RuntimeException) {
        // No app for it, one that isn't open to others, or a link too long to pass on. Pages choose
        // these links, so none of them may end the app.
        false
    }

    /** The same rules as a browser: a page may start only what other apps offer to web pages. */
    internal fun intentFor(link: String): Intent? {
        val scheme = link.toUri().scheme?.lowercase() ?: return null
        if (scheme in BLOCKED) return null
        if (scheme != "intent") return Intent(Intent.ACTION_VIEW, link.toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
        val intent = try {
            Intent.parseUri(link, Intent.URI_INTENT_SCHEME)
        } catch (_: java.net.URISyntaxException) {
            return null
        } catch (_: IllegalArgumentException) {
            // An extra that isn't the number it claims to be.
            return null
        }
        if (intent.data?.scheme?.lowercase() in BLOCKED) return null
        return intent.apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
            component = null
            selector = null
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
    }

    fun share(context: Context, title: String?, link: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link)
        if (title != null) send.putExtra(Intent.EXTRA_SUBJECT, title).putExtra(Intent.EXTRA_TITLE, title)
        context.startActivity(Intent.createChooser(send, null))
    }
}
