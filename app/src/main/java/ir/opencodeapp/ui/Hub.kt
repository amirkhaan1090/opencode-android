package ir.opencodeapp.ui

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.app.Notification
import ir.opencodeapp.MainActivity
import ir.opencodeapp.R
import ir.opencodeapp.api.EventParser
import ir.opencodeapp.api.OpenCodeClient
import ir.opencodeapp.api.ProjectState
import ir.opencodeapp.api.Reducer
import ir.opencodeapp.api.ServerEvent
import ir.opencodeapp.engine.ServerHost
import ir.opencodeapp.engine.ServerState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Live state of every opened project, fed by one `/global/event` stream. After each (re)connect the REST snapshots of
 * open projects are fetched again, so nothing is lost while the stream was down.
 */
class Hub(private val ctx: Context, private val engine: ServerHost) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val states = ConcurrentHashMap<String, MutableStateFlow<ProjectState>>()
    private var streamJob: Job? = null
    @Volatile var foreground = false
    val client: OpenCodeClient? get() = (engine.state.value as? ServerState.Running)?.client

    init {
        scope.launch {
            engine.state.collect { s ->
                streamJob?.cancel()
                if (s is ServerState.Running) streamJob = scope.launch { stream(s.client) }
            }
        }
    }

    fun state(dir: String): StateFlow<ProjectState> = flow(dir)
    private fun flow(dir: String) = states.getOrPut(dir) { MutableStateFlow(ProjectState()) }

    private suspend fun stream(c: OpenCodeClient) {
        c.events().collect { env ->
            if (env.event is ServerEvent.Connected) { states.keys.forEach { refresh(it) }; return@collect }
            val dir = env.directory ?: return@collect
            val f = states[dir] ?: return@collect
            f.update { Reducer.reduce(it, env.event) }
            if (env.event is ServerEvent.PermissionAsked && !foreground) notify("OpenCode", "درخواست مجوز: ${env.event.request.permission}")
            if (env.event is ServerEvent.QuestionAsked && !foreground) notify("OpenCode", "OpenCode از تو سؤالی دارد")
        }
    }

    /** Loads sessions, statuses and pending requests of a project; reloads messages of sessions already open. */
    fun refresh(dir: String) {
        val c = client ?: return
        flow(dir)
        scope.launch {
            runCatching {
                val sessions = c.sessions(dir)
                val st = runCatching { c.statuses(dir) }.getOrDefault(emptyMap())
                val perms = runCatching { c.permissions(dir) }.getOrDefault(emptyList())
                val qs = runCatching { c.questions(dir) }.getOrDefault(emptyList())
                flow(dir).update { Reducer.withSessions(it, sessions).copy(status = st, permissions = perms, questions = qs) }
                flow(dir).value.messages.keys.forEach { loadMessages(dir, it) }
            }
        }
    }

    fun loadMessages(dir: String, sessionID: String) {
        val c = client ?: return
        scope.launch {
            runCatching {
                val msgs = c.messages(dir, sessionID)
                val todos = runCatching { c.todos(dir, sessionID) }.getOrDefault(emptyList())
                flow(dir).update { Reducer.withMessages(it, sessionID, msgs).let { s -> s.copy(todos = s.todos + (sessionID to todos)) } }
            }
        }
    }

    /** Runs an API call off the main thread; failures go to [onError] (shown as a snackbar). */
    fun run(onError: (Throwable) -> Unit = {}, block: suspend (OpenCodeClient) -> Unit) {
        val c = client ?: return onError(IllegalStateException("server not running"))
        scope.launch { runCatching { block(c) }.onFailure { engine.log("✖ $it"); onError(it) } }
    }

    private fun notify(title: String, text: String) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("ask", "Requests", NotificationManager.IMPORTANCE_HIGH))
        val pi = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        runCatching { nm.notify(2, Notification.Builder(ctx, "ask").setSmallIcon(R.drawable.ic_notification).setContentTitle(title)
            .setContentText(text).setContentIntent(pi).setAutoCancel(true).build()) }
    }

    @Suppress("unused") private fun sessionOf(e: ServerEvent) = EventParser.sessionOf(e)
}
