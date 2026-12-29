package ir.opencodeapp.engine

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import ir.opencodeapp.App
import ir.opencodeapp.MainActivity
import ir.opencodeapp.R
import ir.opencodeapp.api.OpenCodeClient
import ir.opencodeapp.linux.LinuxEnvironment
import ir.opencodeapp.linux.ProcessRunner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.net.ServerSocket
import java.security.SecureRandom

class Engine(private val ctx: Context, val linux: LinuxEnvironment, private val keys: ir.opencodeapp.data.SecureKeys) : ServerHost {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<ServerState>(ServerState.Stopped)
    override val state: StateFlow<ServerState> = _state
    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs
    @Volatile private var proc: Process? = null
    private var job: Job? = null

    override fun log(line: String) {
        val l = _logs.value
        _logs.value = (if (l.size > 1500) l.drop(300) else l) + line
    }

    /** Starts the server (no-op while it is starting or running). Called by [ServerService]. */
    fun start() {
        if (job?.isActive == true || _state.value is ServerState.Running) return
        job = scope.launch { runServer() }
    }

    fun stop() {
        job?.cancel(); job = null
        proc?.let { ProcessRunner.kill(it) }; proc = null
        _state.value = ServerState.Stopped
    }

    fun restart() { stop(); start() }
    override fun restartServer() = restart()

    /** Merges into /root/.config/opencode/opencode.json (and config.json if present); a JSONC/unparsable file is left alone. */
    override fun editGlobalConfig(edit: (kotlinx.serialization.json.JsonObject) -> kotlinx.serialization.json.JsonObject): Boolean {
        val dir = java.io.File(linux.rootfs, "root/.config/opencode")
        val files = listOf("opencode.json", "config.json").map { java.io.File(dir, it) }.filter { it.isFile }
            .ifEmpty { listOf(java.io.File(dir, "opencode.json")) }
        var ok = false
        for (f in files) runCatching {
            val cur = if (f.isFile) ir.opencodeapp.api.OcJson.parseToJsonElement(f.readText()) as kotlinx.serialization.json.JsonObject
                else kotlinx.serialization.json.JsonObject(mapOf("\$schema" to kotlinx.serialization.json.JsonPrimitive("https://opencode.ai/config.json")))
            dir.mkdirs()
            val tmp = java.io.File(dir, f.name + ".tmp")
            tmp.writeText(ir.opencodeapp.api.CustomProviders.pretty.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), edit(cur)))
            if (!tmp.renameTo(f)) error("rename failed")
            ok = true
        }.onFailure { log("✖ config ${f.name}: $it") }
        return ok
    }

    private suspend fun runServer() {
        _state.value = ServerState.Starting
        val port = ServerSocket(0).use { it.localPort }
        val pw = ByteArray(18).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        log("▶ opencode serve --port $port")
        val p = try {
            linux.spawn("exec opencode serve --hostname 127.0.0.1 --port $port --print-logs --log-level INFO", cwd = LinuxEnvironment.GUEST_PROJECTS,
                guestEnv = mapOf("OPENCODE_SERVER_PASSWORD" to pw, "OPENCODE_DISABLE_AUTOUPDATE" to "1", "OPENCODE_DISABLE_LSP_DOWNLOAD" to "true"))
        } catch (e: Throwable) {
            _state.value = ServerState.Failed("اجرای سرور OpenCode ممکن نشد.", e.toString()); return
        }
        proc = p
        Thread({ runCatching { p.inputStream.bufferedReader().forEachLine { log(it.take(2000)) } } }, "oc-log").apply { isDaemon = true; start() }
        val client = OpenCodeClient("http://127.0.0.1:$port", password = pw)
        val deadline = System.currentTimeMillis() + 120_000
        while (System.currentTimeMillis() < deadline) {
            if (!p.isAlive) break
            val h = runCatching { client.health() }.getOrNull()
            if (h?.healthy == true) {
                log("✔ server ready ${h.version}")
                // keys the user saved in the app are pushed again on every start (survive an engine reinstall)
                keys.providerKeys().forEach { (id, k) -> runCatching { client.setApiKey(id, k) } }
                _state.value = ServerState.Running(client, h.version, port)
                break
            }
            delay(700)
        }
        if (_state.value !is ServerState.Running) {
            val tail = _logs.value.takeLast(25).joinToString("\n")
            proc?.let { ProcessRunner.kill(it) }
            _state.value = ServerState.Failed("سرور OpenCode بالا نیامد. «اجرای دوباره» را بزن؛ گزارش فنی در بخش لاگ‌ها است.", tail)
            return
        }
        val code = runCatching { p.waitFor() }.getOrDefault(-1)
        if (_state.value is ServerState.Running) {
            log("✖ server exited ($code)")
            _state.value = ServerState.Failed("سرور OpenCode متوقف شد (کد $code).", _logs.value.takeLast(25).joinToString("\n"))
        }
    }
}

/** Keeps the server alive while the app is in the background, with an ongoing notification. */
class ServerService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val engine = (application as App).engine
        if (intent?.action == ACTION_STOP) { engine.stop(); stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return START_NOT_STICKY }
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(CHANNEL, "OpenCode", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, ServerService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val n: Notification = Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("OpenCode").setContentText("موتور OpenCode در حال اجراست")
            .setContentIntent(open).setOngoing(true)
            .addAction(Notification.Action.Builder(null, "توقف", stop).build()).build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(1, n)
        engine.start()
        return START_STICKY
    }

    companion object {
        const val CHANNEL = "server"
        const val ACTION_STOP = "stop"
        fun start(ctx: Context) {
            val i = Intent(ctx, ServerService::class.java)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }
    }
}
