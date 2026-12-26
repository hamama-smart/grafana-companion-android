package io.github.yogevm15.grafana.assistant.background

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import io.github.yogevm15.grafana.assistant.AssistantSessions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Keeps the process alive while an answer is finished after the user left the
 * app. Android allows a few minutes; an answer cut short after that is saved
 * and can be continued.
 */
class AnswerService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Always first, also when there's nothing left to wait for: Android demands it.
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE else 0
        ServiceCompat.startForeground(this, AnswerNotifications.RUNNING_ID, AnswerNotifications.running(this), type)
        scope.launch {
            val state = AssistantSessions.controller?.state
            if (state != null) combine(state, AssistantSessions.foreground) { s, shown -> s.live == null || shown }.first { it }
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int) = stopSelf()

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, AnswerService::class.java))
            } catch (e: IllegalStateException) {
                // Not allowed right now. The answer goes on for as long as Android lets the process live.
                Log.w("Assistant", "Can't keep the answer running in the background", e)
            }
        }
    }
}
