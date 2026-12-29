package ir.opencodeapp.api

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import java.util.concurrent.TimeUnit

/** A non-2xx answer. [body] is the server's error JSON ({"name":..., "data":{"message":...}}) when it sent one. */
class ApiException(val code: Int, val body: String, val path: String) : IOException("HTTP $code $path: ${body.take(300)}") {
    val serverMessage: String? get() = runCatching {
        val o = OcJson.parseToJsonElement(body) as JsonObject
        (o["data"] as? JsonObject).str("message") ?: o.str("message") ?: o.str("name") ?: o.str("_tag")
    }.getOrNull()
}

/**
 * Native client for the OpenCode server's v1 HTTP API (`opencode serve`). Every path used here is checked against the
 * server's own OpenAPI document by OpenCodeClientTest, so a renamed endpoint fails CI instead of failing on a phone.
 *
 * [directory] selects the project: the server keeps one instance per working directory and every route takes it as a
 * `?directory=` query parameter.
 */
class OpenCodeClient(
    baseUrl: String,
    private val password: String? = null,
    private val username: String = "opencode",
    http: OkHttpClient? = null,
) {
    val base: HttpUrl = baseUrl.trimEnd('/').toHttpUrl()
    private val auth: String? = password?.let { Credentials.basic(username, it) }

    val http: OkHttpClient = (http ?: OkHttpClient.Builder().build()).newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)      // prompts and SSE can be silent for minutes
        .writeTimeout(60, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            val r = chain.request().newBuilder().apply { auth?.let { header("Authorization", it) } }.build()
            chain.proceed(r)
        }.build()
    /** Short timeouts for calls that must answer quickly (health, lists). */
    private val quick = this.http.newBuilder().readTimeout(30, TimeUnit.SECONDS).build()

    private val jsonType = "application/json".toMediaType()

    fun url(path: String, directory: String?, vararg query: Pair<String, String?>): HttpUrl {
        val b = base.newBuilder()
        path.trim('/').split('/').filter { it.isNotEmpty() }.forEach { b.addPathSegment(it) }
        directory?.let { b.addQueryParameter("directory", it) }
        query.forEach { (k, v) -> if (v != null) b.addQueryParameter(k, v) }
        return b.build()
    }

    private suspend fun <T> call(method: String, path: String, directory: String?, body: RequestBody?, ser: KSerializer<T>?,
                                 long: Boolean = false, vararg query: Pair<String, String?>): T? = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(url(path, directory, *query)).method(method, body ?: if (method in setOf("POST", "PUT", "PATCH")) "{}".toRequestBody(jsonType) else null)
            .header("Accept", "application/json").build()
        (if (long) http else quick).newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw ApiException(r.code, text, path)
            if (ser == null || text.isBlank()) null else OcJson.decodeFromString(ser, text)
        }
    }

    private fun <B> json(ser: KSerializer<B>, v: B): RequestBody = OcJson.encodeToString(ser, v).toRequestBody(jsonType)

    private suspend fun <T> get(path: String, dir: String?, ser: KSerializer<T>, vararg q: Pair<String, String?>): T =
        call("GET", path, dir, null, ser, false, *q)!!

    // ------------------------------------------------------------------ server

    suspend fun health(): Health = get("/global/health", null, Health.serializer())
    suspend fun path(dir: String): PathInfo = get("/path", dir, PathInfo.serializer())
    suspend fun currentProject(dir: String): Project = get("/project/current", dir, Project.serializer())
    suspend fun projects(): List<Project> = get("/project", null, ListSerializer(Project.serializer()))
    suspend fun vcs(dir: String): VcsInfo = get("/vcs", dir, VcsInfo.serializer())
    /** Drops the project's server instance so it re-reads config, agents and commands on the next request. */
    suspend fun disposeInstance(dir: String) { call("POST", "/instance/dispose", dir, null, null as KSerializer<Unit>?) }
    suspend fun disposeAll() { call("POST", "/global/dispose", null, null, null as KSerializer<Unit>?) }

    // ------------------------------------------------------------------ sessions

    suspend fun sessions(dir: String): List<Session> = get("/session", dir, ListSerializer(Session.serializer()))
    suspend fun statuses(dir: String): Map<String, SessionStatus> =
        get("/session/status", dir, MapSerializer(String.serializer(), SessionStatus.serializer()))
    suspend fun session(dir: String, id: String): Session = get("/session/$id", dir, Session.serializer())
    suspend fun createSession(dir: String, title: String? = null, parentID: String? = null): Session =
        call("POST", "/session", dir, json(CreateSessionBody.serializer(), CreateSessionBody(title, parentID)), Session.serializer())!!
    suspend fun renameSession(dir: String, id: String, title: String): Session =
        call("PATCH", "/session/$id", dir, json(UpdateSessionBody.serializer(), UpdateSessionBody(title)), Session.serializer())!!
    suspend fun deleteSession(dir: String, id: String) { call("DELETE", "/session/$id", dir, null, Boolean.serializer()) }
    suspend fun children(dir: String, id: String): List<Session> = get("/session/$id/children", dir, ListSerializer(Session.serializer()))
    suspend fun messages(dir: String, id: String, limit: Int? = null): List<MessageWithParts> =
        get("/session/$id/message", dir, ListSerializer(MessageWithParts.serializer()), "limit" to limit?.toString())
    suspend fun todos(dir: String, id: String): List<Todo> = get("/session/$id/todo", dir, ListSerializer(Todo.serializer()))
    suspend fun sessionDiff(dir: String, id: String, messageID: String? = null): List<FileDiff> =
        get("/session/$id/diff", dir, ListSerializer(FileDiff.serializer()), "messageID" to messageID)

    /** Starts a prompt and returns at once (204); the answer streams in through the event bus. */
    suspend fun promptAsync(dir: String, id: String, body: PromptBody) {
        call("POST", "/session/$id/prompt_async", dir, json(PromptBody.serializer(), body), null as KSerializer<Unit>?)
    }
    /** Runs a slash command (`/init`, a custom command, an MCP prompt or a skill). Blocks until the reply is done. */
    suspend fun command(dir: String, id: String, body: CommandBody): MessageWithParts? =
        call("POST", "/session/$id/command", dir, json(CommandBody.serializer(), body), MessageWithParts.serializer(), long = true)
    /** Runs a shell command in the session (the `!` prefix of the TUI). */
    suspend fun shell(dir: String, id: String, body: ShellBody): JsonElement? =
        call("POST", "/session/$id/shell", dir, json(ShellBody.serializer(), body), JsonElement.serializer(), long = true)
    suspend fun abort(dir: String, id: String) { call("POST", "/session/$id/abort", dir, null, Boolean.serializer()) }
    suspend fun fork(dir: String, id: String, messageID: String? = null): Session =
        call("POST", "/session/$id/fork", dir, json(ForkBody.serializer(), ForkBody(messageID)), Session.serializer())!!
    suspend fun share(dir: String, id: String): Session = call("POST", "/session/$id/share", dir, null, Session.serializer(), long = true)!!
    suspend fun unshare(dir: String, id: String): Session = call("DELETE", "/session/$id/share", dir, null, Session.serializer())!!
    /** Compacts the conversation into a summary with the given model ("summarize" in the API, "/compact" in the TUI). */
    suspend fun summarize(dir: String, id: String, providerID: String, modelID: String) {
        call("POST", "/session/$id/summarize", dir, json(SummarizeBody.serializer(), SummarizeBody(providerID, modelID)), Boolean.serializer(), long = true)
    }
    suspend fun revert(dir: String, id: String, messageID: String, partID: String? = null): Session =
        call("POST", "/session/$id/revert", dir, json(RevertBody.serializer(), RevertBody(messageID, partID)), Session.serializer())!!
    suspend fun unrevert(dir: String, id: String): Session = call("POST", "/session/$id/unrevert", dir, null, Session.serializer())!!

    // ------------------------------------------------------------------ permissions & questions

    suspend fun permissions(dir: String): List<PermissionRequest> = get("/permission", dir, ListSerializer(PermissionRequest.serializer()))
    /** [reply] is "once", "always" or "reject". */
    suspend fun replyPermission(dir: String, requestID: String, reply: String, message: String? = null) {
        call("POST", "/permission/$requestID/reply", dir, json(PermissionReplyBody.serializer(), PermissionReplyBody(reply, message)), Boolean.serializer())
    }
    suspend fun questions(dir: String): List<QuestionRequest> = get("/question", dir, ListSerializer(QuestionRequest.serializer()))
    suspend fun replyQuestion(dir: String, requestID: String, answers: List<List<String>>) {
        call("POST", "/question/$requestID/reply", dir, json(QuestionReplyBody.serializer(), QuestionReplyBody(answers)), Boolean.serializer())
    }
    suspend fun rejectQuestion(dir: String, requestID: String) { call("POST", "/question/$requestID/reject", dir, null, Boolean.serializer()) }

    // ------------------------------------------------------------------ files & search

    suspend fun listFiles(dir: String, path: String): List<FileNode> = get("/file", dir, ListSerializer(FileNode.serializer()), "path" to path)
    suspend fun readFile(dir: String, path: String): FileContent = get("/file/content", dir, FileContent.serializer(), "path" to path)
    suspend fun fileStatus(dir: String): List<FileStatus> = get("/file/status", dir, ListSerializer(FileStatus.serializer()))
    suspend fun findText(dir: String, pattern: String): List<TextMatch> = get("/find", dir, ListSerializer(TextMatch.serializer()), "pattern" to pattern)
    suspend fun findFiles(dir: String, query: String, dirs: Boolean = false, limit: Int = 50): List<String> =
        get("/find/file", dir, ListSerializer(String.serializer()), "query" to query, "dirs" to dirs.toString(), "limit" to limit.toString())
    suspend fun findSymbols(dir: String, query: String): List<Symbol> = get("/find/symbol", dir, ListSerializer(Symbol.serializer()), "query" to query)

    // ------------------------------------------------------------------ agents, commands, config, providers

    suspend fun agents(dir: String): List<Agent> = get("/agent", dir, ListSerializer(Agent.serializer()))
    suspend fun commands(dir: String): List<Command> = get("/command", dir, ListSerializer(Command.serializer()))
    suspend fun config(dir: String): JsonObject = get("/config", dir, JsonObject.serializer())
    suspend fun updateConfig(dir: String, patch: JsonObject): JsonObject =
        call("PATCH", "/config", dir, json(JsonObject.serializer(), patch), JsonObject.serializer())!!
    /** Global config (~/.config/opencode on the server): persists for every project. */
    suspend fun globalConfig(): JsonObject = get("/global/config", null, JsonObject.serializer())
    suspend fun updateGlobalConfig(patch: JsonObject): JsonElement? =
        call("PATCH", "/global/config", null, json(JsonObject.serializer(), patch), JsonElement.serializer())
    suspend fun configProviders(dir: String): ConfigProviders = get("/config/providers", dir, ConfigProviders.serializer())
    /** The whole models.dev catalogue: several MB, so it is fetched with the long client and only on demand. */
    suspend fun providerCatalog(dir: String): ProviderCatalog = call("GET", "/provider", dir, null, ProviderCatalog.serializer(), long = true)!!
    suspend fun providerAuthMethods(dir: String): Map<String, List<AuthMethod>> =
        get("/provider/auth", dir, MapSerializer(String.serializer(), ListSerializer(AuthMethod.serializer())))
    suspend fun setApiKey(providerID: String, key: String) {
        call("PUT", "/auth/$providerID", null, json(ApiAuthBody.serializer(), ApiAuthBody(key = key)), Boolean.serializer())
    }
    suspend fun removeAuth(providerID: String) { call("DELETE", "/auth/$providerID", null, null, Boolean.serializer()) }

    // ------------------------------------------------------------------ MCP & LSP

    suspend fun mcpStatus(dir: String): Map<String, McpStatus> = get("/mcp", dir, MapSerializer(String.serializer(), McpStatus.serializer()))
    suspend fun mcpAdd(dir: String, name: String, config: JsonObject) {
        val body = JsonObject(mapOf("name" to kotlinx.serialization.json.JsonPrimitive(name), "config" to config))
        call("POST", "/mcp", dir, json(JsonObject.serializer(), body), JsonElement.serializer(), long = true)
    }
    suspend fun mcpConnect(dir: String, name: String) { call("POST", "/mcp/$name/connect", dir, null, JsonElement.serializer(), long = true) }
    suspend fun mcpDisconnect(dir: String, name: String) { call("POST", "/mcp/$name/disconnect", dir, null, JsonElement.serializer()) }
    suspend fun lsp(dir: String): List<LspStatus> = get("/lsp", dir, ListSerializer(LspStatus.serializer()))

    // ------------------------------------------------------------------ PTY (terminal)

    suspend fun ptyCreate(dir: String, body: PtyCreateBody): Pty = call("POST", "/pty", dir, json(PtyCreateBody.serializer(), body), Pty.serializer())!!
    suspend fun ptyResize(dir: String, id: String, rows: Int, cols: Int) {
        call("PUT", "/pty/$id", dir, json(PtyUpdateBody.serializer(), PtyUpdateBody(PtySize(rows, cols))), JsonElement.serializer())
    }
    suspend fun ptyRemove(dir: String, id: String) { call("DELETE", "/pty/$id", dir, null, JsonElement.serializer()) }

    /**
     * Opens the PTY's WebSocket. Text frames are terminal output; binary frames that start with 0x00 carry JSON control
     * data (e.g. {"cursor":51}) and are ignored. Input is sent as text.
     */
    fun ptyConnect(dir: String, id: String, listener: WebSocketListener): WebSocket {
        val u = url("/pty/$id/connect", dir).toString().replaceFirst("http", "ws")
        return http.newWebSocket(Request.Builder().url(u).build(), listener)
    }

    // ------------------------------------------------------------------ events

    enum class Link { Connecting, Connected, Reconnecting }
    private val _link = MutableStateFlow(Link.Connecting)
    val link: StateFlow<Link> = _link

    /**
     * `GET /global/event` as a cold flow that never ends by itself: it reconnects with backoff (0.5 s … 10 s) and emits
     * [ServerEvent.Connected] after every (re)connect, which is the caller's cue to resync its REST snapshots.
     */
    fun events(): Flow<Envelope> = channelFlow {
        var backoff = 500L
        while (isActive) {
            try {
                val req = Request.Builder().url(url("/global/event", null)).header("Accept", "text/event-stream").build()
                http.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) throw ApiException(r.code, r.body?.string().orEmpty(), "/global/event")
                    _link.value = Link.Connected
                    backoff = 500L
                    val src = r.body!!.source()
                    val dec = SseDecoder { data -> EventParser.parse(data)?.let { trySend(it) } }
                    while (isActive) {
                        val line = src.readUtf8Line() ?: break
                        dec.line(line)
                    }
                }
            } catch (e: CancellationException) { throw e
            } catch (_: Throwable) { }
            if (!isActive) break
            _link.value = Link.Reconnecting
            delay(backoff)
            backoff = (backoff * 2).coerceAtMost(10_000L)
        }
        awaitClose { }
    }.flowOn(Dispatchers.IO)

    companion object {
        /** Every (method, path template) this client calls; OpenCodeClientTest checks each one against the OpenAPI spec. */
        val ENDPOINTS = listOf(
            "get /global/health", "get /path", "get /project/current", "get /project", "get /vcs", "post /instance/dispose", "post /global/dispose",
            "get /session", "get /session/status", "get /session/{sessionID}", "post /session", "patch /session/{sessionID}",
            "delete /session/{sessionID}", "get /session/{sessionID}/children", "get /session/{sessionID}/message",
            "get /session/{sessionID}/todo", "get /session/{sessionID}/diff", "post /session/{sessionID}/prompt_async",
            "post /session/{sessionID}/command", "post /session/{sessionID}/shell", "post /session/{sessionID}/abort",
            "post /session/{sessionID}/fork", "post /session/{sessionID}/share", "delete /session/{sessionID}/share",
            "post /session/{sessionID}/summarize", "post /session/{sessionID}/revert", "post /session/{sessionID}/unrevert",
            "get /permission", "post /permission/{requestID}/reply", "get /question", "post /question/{requestID}/reply",
            "post /question/{requestID}/reject", "get /file", "get /file/content", "get /file/status", "get /find", "get /find/file",
            "get /find/symbol", "get /agent", "get /command", "get /config", "patch /config", "get /config/providers", "get /provider",
            "get /provider/auth", "put /auth/{providerID}", "delete /auth/{providerID}", "get /mcp", "post /mcp", "post /mcp/{name}/connect",
            "post /mcp/{name}/disconnect", "get /lsp", "post /pty", "put /pty/{ptyID}", "delete /pty/{ptyID}", "get /pty/{ptyID}/connect",
            "get /global/event", "get /global/config", "patch /global/config", "post /global/dispose", "post /instance/dispose",
        )
    }
}

