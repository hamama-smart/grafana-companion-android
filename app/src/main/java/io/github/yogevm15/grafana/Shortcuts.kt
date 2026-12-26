package io.github.yogevm15.grafana

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import io.github.yogevm15.grafana.data.DashboardSummary

/** What a long press on the app icon offers, and dashboards put on the home screen. */
object Shortcuts {
    const val ACTION_ASSISTANT = "io.github.yogevm15.grafana.action.ASSISTANT"
    const val ACTION_DASHBOARD = "io.github.yogevm15.grafana.action.DASHBOARD"
    const val EXTRA_UID = "uid"
    const val EXTRA_TITLE = "title"
    private const val MAX_DASHBOARDS = 3

    fun update(context: Context, starred: List<DashboardSummary>, offersAssistant: Boolean) {
        val assistant = ShortcutInfoCompat.Builder(context, "assistant")
            .setShortLabel(context.getString(R.string.shortcut_assistant))
            .setLongLabel(context.getString(R.string.shortcut_assistant_long))
            .setIcon(IconCompat.createWithResource(context, R.mipmap.ic_shortcut_assistant))
            .setIntent(Intent(ACTION_ASSISTANT).setClass(context, MainActivity::class.java))
            .build()
        val dashboards = starred.take(MAX_DASHBOARDS).map { dashboard(context, it.uid, it.title) }
        try {
            ShortcutManagerCompat.setDynamicShortcuts(context, listOfNotNull(assistant.takeIf { offersAssistant }) + dashboards)
        } catch (_: IllegalStateException) {
            // Android limits how often this may change. The next update catches up.
        }
    }

    /** Asks the launcher to put the dashboard on the home screen. Returns false when it can't. */
    fun pin(context: Context, uid: String, title: String): Boolean =
        ShortcutManagerCompat.isRequestPinShortcutSupported(context) &&
            ShortcutManagerCompat.requestPinShortcut(context, dashboard(context, uid, title), null)

    private fun dashboard(context: Context, uid: String, title: String) =
        ShortcutInfoCompat.Builder(context, "dashboard-$uid")
            .setShortLabel(title)
            .setLongLabel(title)
            .setIcon(IconCompat.createWithResource(context, R.mipmap.ic_shortcut_dashboard))
            .setIntent(
                Intent(ACTION_DASHBOARD).setClass(context, MainActivity::class.java)
                    .putExtra(EXTRA_UID, uid).putExtra(EXTRA_TITLE, title),
            )
            .build()
}
