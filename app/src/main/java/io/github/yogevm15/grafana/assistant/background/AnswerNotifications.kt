package io.github.yogevm15.grafana.assistant.background

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.data.FailureKind
import io.github.yogevm15.grafana.assistant.state.AssistantEvent

object AnswerNotifications {
    /** The action of the app's own shortcut to the assistant. */
    const val ACTION_ASSISTANT = "io.github.yogevm15.grafana.action.ASSISTANT"

    /** The conversation to open with [ACTION_ASSISTANT]. */
    const val EXTRA_CONVERSATION = "conversation"

    const val RUNNING_ID = 4101
    private const val FINISHED_ID = 4102
    private const val RUNNING = "assistant_running"
    private const val FINISHED = "assistant_finished"

    fun allowed(context: Context): Boolean = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun channel(context: Context, id: String, importance: Int, name: Int) = NotificationManagerCompat.from(context)
        .createNotificationChannel(NotificationChannelCompat.Builder(id, importance).setName(context.getString(name)).build())

    private fun builder(context: Context, channel: String, conversation: String? = null): NotificationCompat.Builder {
        val open = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            ?.setAction(ACTION_ASSISTANT)
            ?.putExtra(EXTRA_CONVERSATION, conversation)
        // Intents that differ only in their extras would share one.
        val code = if (conversation == null) 0 else 1
        return NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.assistant_notification)
            .setContentIntent(open?.let { PendingIntent.getActivity(context, code, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) })
    }

    fun running(context: Context): Notification {
        channel(context, RUNNING, NotificationManagerCompat.IMPORTANCE_LOW, R.string.assistant_channel_running)
        return builder(context, RUNNING)
            .setContentTitle(context.getString(R.string.assistant_answering))
            .setOngoing(true)
            .setProgress(0, 0, true)
            .build()
    }

    @SuppressLint("MissingPermission")
    fun showFinished(context: Context, e: AssistantEvent.Finished) {
        if (!allowed(context) || e.exchange.failure?.kind == FailureKind.Stopped) return
        channel(context, FINISHED, NotificationManagerCompat.IMPORTANCE_DEFAULT, R.string.assistant_channel_finished)
        val title = context.getString(if (e.exchange.failure == null) R.string.assistant_answer_ready else R.string.assistant_answer_failed)
        // The conversation's title is left out on a locked screen.
        val public = builder(context, FINISHED, e.conversationId).setContentTitle(title).build()
        NotificationManagerCompat.from(context).notify(
            FINISHED_ID,
            builder(context, FINISHED, e.conversationId).setContentTitle(title).setContentText(e.title).setAutoCancel(true)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setPublicVersion(public).build(),
        )
    }

    fun clearFinished(context: Context) = NotificationManagerCompat.from(context).cancel(FINISHED_ID)
}
