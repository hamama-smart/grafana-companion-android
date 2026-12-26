package io.github.yogevm15.grafana.assistant

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import io.github.yogevm15.grafana.assistant.background.AnswerNotifications
import io.github.yogevm15.grafana.assistant.background.AnswerService
import io.github.yogevm15.grafana.assistant.data.ConversationStore
import io.github.yogevm15.grafana.assistant.state.AssistantController
import io.github.yogevm15.grafana.assistant.state.AssistantEvent
import io.github.yogevm15.grafana.data.GrafanaSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Keeps the assistant of the signed-in user for as long as the process lives,
 * so an answer goes on across tabs, rotation and short trips to other apps.
 * There is one at a time: opening the assistant for another server or user
 * ends the previous one. For the main thread.
 */
object AssistantSessions {
    private data class Key(val baseUrl: String, val orgId: Long, val login: String)

    private var key: Key? = null
    private var watch: Job? = null
    private val _foreground = MutableStateFlow(true)

    internal var controller: AssistantController? = null
        private set

    /** The app is on screen. */
    internal val foreground: StateFlow<Boolean> = _foreground

    fun get(context: Context, session: GrafanaSession): AssistantController {
        val app = context.applicationContext
        val wanted = Key(session.baseUrl.toString(), session.user.orgId, session.user.login)
        controller?.takeIf { key == wanted }?.let {
            it.useSession(session)
            return it
        }
        clear(app)
        watchForeground(app as? Application)
        val store = ConversationStore(ConversationStore.folder(app.noBackupFilesDir, wanted.baseUrl, wanted.orgId, wanted.login))
        val next = AssistantController(session, store)
        key = wanted
        controller = next
        watch = CoroutineScope(Dispatchers.Main.immediate).launch {
            next.events.collect { e ->
                if (e is AssistantEvent.Finished && !_foreground.value) AnswerNotifications.showFinished(app, e)
            }
        }
        return next
    }

    /**
     * Ends the assistant, e.g. when the user signs out: stops a running answer,
     * keeping what is written so far. Saved conversations stay on the phone.
     * Can be called at any time and more than once.
     */
    fun clear(context: Context) {
        // Its notification has the title of a conversation.
        AnswerNotifications.clearFinished(context.applicationContext)
        watch?.cancel()
        controller?.let { closing = it.close() }
        controller = null
        key = null
    }

    /**
     * Ends the assistant and deletes the conversations, drafts and copies of
     * rules of every server and user from this phone. The rules in Grafana stay.
     */
    suspend fun deleteAll(context: Context) {
        val app = context.applicationContext
        clear(app)
        // An answer that was running writes once more as it ends.
        closing?.join()
        withContext(Dispatchers.IO) { ConversationStore.deleteAll(app.noBackupFilesDir) }
    }

    /** The end of the last assistant that was closed. */
    private var closing: Job? = null

    private var watching = false

    private fun watchForeground(app: Application?) {
        if (app == null || watching) return
        watching = true
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            // The first activity started before this was registered.
            private var started = 1

            override fun onActivityStarted(activity: Activity) {
                started++
                _foreground.value = true
            }

            override fun onActivityStopped(activity: Activity) {
                started = (started - 1).coerceAtLeast(0)
                if (started > 0 || activity.isChangingConfigurations) return
                _foreground.value = false
                if (controller?.state?.value?.live != null) AnswerService.start(app)
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }
}
