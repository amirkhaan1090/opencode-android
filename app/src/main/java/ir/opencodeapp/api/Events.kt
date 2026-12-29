package ir.opencodeapp.api

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject

/**
 * Bus events from `GET /event` (bare: {"id","type","properties"}) or `GET /global/event`
 * (wrapped: {"directory","project","payload":{...}}). Only the events the app acts on are typed;
 * everything else becomes [Other] so a newer server never breaks the stream.
 */
sealed interface ServerEvent {
    data object Connected : ServerEvent
    data object Heartbeat : ServerEvent
    data class MessageUpdated(val info: MessageInfo) : ServerEvent
    data class MessageRemoved(val sessionID: String, val messageID: String) : ServerEvent
    data class PartUpdated(val part: Part) : ServerEvent
    data class PartDelta(val sessionID: String, val messageID: String, val partID: String, val field: String, val delta: String) : ServerEvent
    data class PartRemoved(val sessionID: String, val messageID: String, val partID: String) : ServerEvent
    data class SessionUpserted(val info: Session, val created: Boolean) : ServerEvent
    data class SessionDeleted(val info: Session) : ServerEvent
    data class Status(val sessionID: String, val status: SessionStatus) : ServerEvent
    data class Idle(val sessionID: String) : ServerEvent
    data class Error(val sessionID: String?, val error: NamedError?) : ServerEvent
    data class Diff(val sessionID: String, val diff: List<FileDiff>) : ServerEvent
    data class Compacted(val sessionID: String) : ServerEvent
    data class Todos(val sessionID: String, val todos: List<Todo>) : ServerEvent
    data class PermissionAsked(val request: PermissionRequest) : ServerEvent
    data class PermissionReplied(val sessionID: String, val requestID: String, val reply: String) : ServerEvent
    data class QuestionAsked(val request: QuestionRequest) : ServerEvent
    data class QuestionDone(val sessionID: String, val requestID: String, val rejected: Boolean) : ServerEvent
    data class FileEdited(val file: String) : ServerEvent
    data class PtyExited(val id: String, val exitCode: Int) : ServerEvent
    data class Other(val type: String) : ServerEvent
}

/** One parsed event plus the directory it belongs to (only known for /global/event). */
data class Envelope(val directory: String?, val event: ServerEvent)

object EventParser {
    /** Parses the `data:` payload of one SSE event. Returns null for junk or for internal "sync" envelopes. */
    fun parse(data: String): Envelope? {
        val root = runCatching { OcJson.parseToJsonElement(data).jsonObject }.getOrNull() ?: return null
        val payload = (root["payload"] as? JsonObject)
        val directory = (root["directory"] as? JsonPrimitive)?.contentOrNull
        val ev = payload ?: root
        val type = (ev["type"] as? JsonPrimitive)?.contentOrNull ?: return null
        if (type == "sync") return null
        val props = ev["properties"] as? JsonObject ?: JsonObject(emptyMap())
        return Envelope(if (payload != null) directory else null, runCatching { typed(type, props) }.getOrElse { ServerEvent.Other(type) })
    }

    private inline fun <reified T> JsonObject.obj(key: String): T = OcJson.decodeFromJsonElement(this[key] ?: error("missing $key"))
    private fun JsonObject.s(key: String): String = (this[key] as? JsonPrimitive)?.contentOrNull ?: ""

    private fun typed(type: String, p: JsonObject): ServerEvent = when (type) {
        "server.connected" -> ServerEvent.Connected
        "server.heartbeat" -> ServerEvent.Heartbeat
        "message.updated" -> ServerEvent.MessageUpdated(p.obj("info"))
        "message.removed" -> ServerEvent.MessageRemoved(p.s("sessionID"), p.s("messageID"))
        "message.part.updated" -> ServerEvent.PartUpdated(p.obj("part"))
        "message.part.delta" -> ServerEvent.PartDelta(p.s("sessionID"), p.s("messageID"), p.s("partID"), p.s("field"), p.s("delta"))
        "message.part.removed" -> ServerEvent.PartRemoved(p.s("sessionID"), p.s("messageID"), p.s("partID"))
        "session.created" -> ServerEvent.SessionUpserted(p.obj("info"), created = true)
        "session.updated" -> ServerEvent.SessionUpserted(p.obj("info"), created = false)
        "session.deleted" -> ServerEvent.SessionDeleted(p.obj("info"))
        "session.status" -> ServerEvent.Status(p.s("sessionID"), p.obj("status"))
        "session.idle" -> ServerEvent.Idle(p.s("sessionID"))
        "session.error" -> ServerEvent.Error(p.s("sessionID").ifBlank { null },
            (p["error"] as? JsonObject)?.let { OcJson.decodeFromJsonElement<NamedError>(it) })
        "session.diff" -> ServerEvent.Diff(p.s("sessionID"), p.obj("diff"))
        "session.compacted" -> ServerEvent.Compacted(p.s("sessionID"))
        "todo.updated" -> ServerEvent.Todos(p.s("sessionID"), p.obj("todos"))
        "permission.asked" -> ServerEvent.PermissionAsked(OcJson.decodeFromJsonElement(p))
        "permission.replied" -> ServerEvent.PermissionReplied(p.s("sessionID"), p.s("requestID"), p.s("reply"))
        "question.asked" -> ServerEvent.QuestionAsked(OcJson.decodeFromJsonElement(p))
        "question.replied" -> ServerEvent.QuestionDone(p.s("sessionID"), p.s("requestID"), rejected = false)
        "question.rejected" -> ServerEvent.QuestionDone(p.s("sessionID"), p.s("requestID"), rejected = true)
        "file.edited" -> ServerEvent.FileEdited(p.s("file"))
        "pty.exited" -> ServerEvent.PtyExited(p.s("id"), (p["exitCode"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0)
        else -> ServerEvent.Other(type)
    }

    /** Which session an event is about, when it is about one. */
    fun sessionOf(e: ServerEvent): String? = when (e) {
        is ServerEvent.MessageUpdated -> e.info.sessionID
        is ServerEvent.MessageRemoved -> e.sessionID
        is ServerEvent.PartUpdated -> e.part.sessionID
        is ServerEvent.PartDelta -> e.sessionID
        is ServerEvent.PartRemoved -> e.sessionID
        is ServerEvent.SessionUpserted -> e.info.id
        is ServerEvent.SessionDeleted -> e.info.id
        is ServerEvent.Status -> e.sessionID
        is ServerEvent.Idle -> e.sessionID
        is ServerEvent.Error -> e.sessionID
        is ServerEvent.Diff -> e.sessionID
        is ServerEvent.Compacted -> e.sessionID
        is ServerEvent.Todos -> e.sessionID
        is ServerEvent.PermissionAsked -> e.request.sessionID
        is ServerEvent.PermissionReplied -> e.sessionID
        is ServerEvent.QuestionAsked -> e.request.sessionID
        is ServerEvent.QuestionDone -> e.sessionID
        else -> null
    }
}

/**
 * Incremental Server-Sent-Events decoder (WHATWG rules: `data:` lines joined by '\n', dispatched on a blank line,
 * comment lines starting with ':' ignored, optional single space after the colon). Used by the stream reader and
 * by the tests that replay recorded streams.
 */
class SseDecoder(private val onEvent: (data: String) -> Unit) {
    private val data = StringBuilder()
    private var hasData = false

    fun line(raw: String) {
        val line = raw.removeSuffix("\r")
        if (line.isEmpty()) { dispatch(); return }
        if (line.startsWith(":")) return
        val colon = line.indexOf(':')
        val field = if (colon < 0) line else line.substring(0, colon)
        var value = if (colon < 0) "" else line.substring(colon + 1)
        if (value.startsWith(" ")) value = value.substring(1)
        if (field == "data") { if (hasData) data.append('\n'); data.append(value); hasData = true }
    }

    fun finish() = dispatch()

    private fun dispatch() {
        if (hasData) { val d = data.toString(); data.setLength(0); hasData = false; onEvent(d) }
    }

    companion object {
        fun decodeAll(text: String): List<String> {
            val out = mutableListOf<String>()
            val dec = SseDecoder { out += it }
            text.split('\n').forEach { dec.line(it) }
            dec.finish()
            return out
        }
    }
}

@Suppress("unused") private fun JsonElement.debug() = toString()
