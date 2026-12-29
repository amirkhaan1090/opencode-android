package ir.opencodeapp.api

/** A message with its parts in server order (part and message ids are time-ordered, so sorting by id is creation order). */
data class MessageView(val info: MessageInfo, val parts: List<Part>)

/**
 * Everything the client knows about one project (one working directory on the server), rebuilt by [reduce] from
 * REST snapshots plus the live event stream. Pure and immutable, so Compose can observe it and tests can replay
 * recorded streams through it.
 */
data class ProjectState(
    val sessions: Map<String, Session> = emptyMap(),
    val status: Map<String, SessionStatus> = emptyMap(),
    val messages: Map<String, List<MessageView>> = emptyMap(),
    val todos: Map<String, List<Todo>> = emptyMap(),
    val diffs: Map<String, List<FileDiff>> = emptyMap(),
    val permissions: List<PermissionRequest> = emptyList(),
    val questions: List<QuestionRequest> = emptyList(),
    val errors: Map<String, NamedError> = emptyMap(),
    val editedFiles: Set<String> = emptySet(),
) {
    fun busy(sessionID: String) = status[sessionID]?.type.let { it == "busy" || it == "retry" }
    val sortedSessions: List<Session> get() = sessions.values.sortedByDescending { it.updatedAt }

    /** Total cost and tokens of a session, from its assistant messages (falls back to the session's own totals). */
    fun usage(sessionID: String): Usage {
        val msgs = messages[sessionID].orEmpty().filter { !it.info.isUser }
        if (msgs.isEmpty()) {
            val s = sessions[sessionID] ?: return Usage()
            return Usage(s.cost, s.tokens?.input ?: 0.0, s.tokens?.output ?: 0.0, s.tokens?.reasoning ?: 0.0, s.tokens?.cache?.read ?: 0.0, 0.0)
        }
        val last = msgs.lastOrNull { (it.info.tokens?.sum ?: 0.0) > 0 }?.info?.tokens
        return Usage(
            cost = msgs.sumOf { it.info.cost ?: 0.0 },
            input = msgs.sumOf { it.info.tokens?.input ?: 0.0 },
            output = msgs.sumOf { it.info.tokens?.output ?: 0.0 },
            reasoning = msgs.sumOf { it.info.tokens?.reasoning ?: 0.0 },
            cacheRead = msgs.sumOf { it.info.tokens?.cache?.read ?: 0.0 },
            // what the model saw on its last call ≈ current context size
            context = last?.let { it.input + it.cache.read + it.cache.write + it.output + it.reasoning } ?: 0.0,
        )
    }
}

data class Usage(val cost: Double = 0.0, val input: Double = 0.0, val output: Double = 0.0, val reasoning: Double = 0.0,
                 val cacheRead: Double = 0.0, val context: Double = 0.0)

object Reducer {
    fun withSessions(s: ProjectState, list: List<Session>) = s.copy(sessions = list.associateBy { it.id })

    fun withMessages(s: ProjectState, sessionID: String, list: List<MessageWithParts>) =
        s.copy(messages = s.messages + (sessionID to list.map { MessageView(it.info, it.parts.sortedBy { p -> p.id }) }.sortedBy { it.info.id }))

    fun reduce(s: ProjectState, e: ServerEvent): ProjectState = when (e) {
        is ServerEvent.SessionUpserted -> s.copy(sessions = s.sessions + (e.info.id to e.info))
        is ServerEvent.SessionDeleted -> s.copy(sessions = s.sessions - e.info.id, messages = s.messages - e.info.id,
            status = s.status - e.info.id, todos = s.todos - e.info.id, diffs = s.diffs - e.info.id)
        is ServerEvent.Status -> s.copy(status = s.status + (e.sessionID to e.status),
            errors = if (e.status.type == "busy") s.errors - e.sessionID else s.errors)
        is ServerEvent.Idle -> s.copy(status = s.status + (e.sessionID to SessionStatus("idle")))
        is ServerEvent.Error -> if (e.sessionID == null || e.error == null || e.error.name == "MessageAbortedError") s
            else s.copy(errors = s.errors + (e.sessionID to e.error))
        is ServerEvent.Diff -> s.copy(diffs = s.diffs + (e.sessionID to e.diff))
        is ServerEvent.Todos -> s.copy(todos = s.todos + (e.sessionID to e.todos))
        is ServerEvent.PermissionAsked -> s.copy(permissions = s.permissions.filter { it.id != e.request.id } + e.request)
        is ServerEvent.PermissionReplied -> s.copy(permissions = s.permissions.filter { it.id != e.requestID })
        is ServerEvent.QuestionAsked -> s.copy(questions = s.questions.filter { it.id != e.request.id } + e.request)
        is ServerEvent.QuestionDone -> s.copy(questions = s.questions.filter { it.id != e.requestID })
        is ServerEvent.FileEdited -> s.copy(editedFiles = s.editedFiles + e.file)
        is ServerEvent.MessageUpdated -> updateMessages(s, e.info.sessionID) { list ->
            val i = list.indexOfFirst { it.info.id == e.info.id }
            if (i >= 0) list.toMutableList().also { it[i] = it[i].copy(info = e.info) }
            else insertSorted(list, MessageView(e.info, emptyList()))
        }
        is ServerEvent.MessageRemoved -> updateMessages(s, e.sessionID) { list -> list.filter { it.info.id != e.messageID } }
        is ServerEvent.PartUpdated -> updateParts(s, e.part.sessionID, e.part.messageID) { parts ->
            val i = parts.indexOfFirst { it.id == e.part.id }
            if (i >= 0) parts.toMutableList().also { it[i] = e.part } else (parts + e.part).sortedBy { it.id }
        }
        is ServerEvent.PartDelta -> updateParts(s, e.sessionID, e.messageID) { parts ->
            val i = parts.indexOfFirst { it.id == e.partID }
            if (i >= 0) parts.toMutableList().also { it[i] = applyDelta(it[i], e.field, e.delta) }
            else (parts + applyDelta(Part(e.partID, e.sessionID, e.messageID, type = "text", text = ""), e.field, e.delta)).sortedBy { it.id }
        }
        is ServerEvent.PartRemoved -> updateParts(s, e.sessionID, e.messageID) { parts -> parts.filter { it.id != e.partID } }
        else -> s
    }

    private fun applyDelta(p: Part, field: String, delta: String): Part = when (field) {
        "text" -> p.copy(text = (p.text ?: "") + delta)
        else -> p
    }

    private fun insertSorted(list: List<MessageView>, m: MessageView): List<MessageView> {
        val idx = list.indexOfFirst { it.info.id > m.info.id }
        return if (idx < 0) list + m else list.toMutableList().also { it.add(idx, m) }
    }

    /** Only sessions whose messages were loaded are tracked; events for others would build half a history. */
    private inline fun updateMessages(s: ProjectState, sid: String, f: (List<MessageView>) -> List<MessageView>): ProjectState {
        val cur = s.messages[sid] ?: return s
        return s.copy(messages = s.messages + (sid to f(cur)))
    }

    private inline fun updateParts(s: ProjectState, sid: String, mid: String, f: (List<Part>) -> List<Part>): ProjectState =
        updateMessages(s, sid) { list ->
            val i = list.indexOfFirst { it.info.id == mid }
            if (i < 0) {
                // a part can arrive before its message.updated: keep it under a placeholder until the info lands
                insertSorted(list, MessageView(MessageInfo(id = mid, sessionID = sid, role = "assistant"), f(emptyList())))
            } else list.toMutableList().also { it[i] = it[i].copy(parts = f(it[i].parts)) }
        }
}
