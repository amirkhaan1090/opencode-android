package ir.opencodeapp.api

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/*
 * Wire types of the OpenCode server (opencode serve, v1 API), matched against the server's own OpenAPI document
 * (GET /doc of opencode 1.19.6, kept in src/test/resources/oc/openapi.json) and the @opencode-ai/sdk 1.19.6 types.
 *
 * Every type is deliberately lenient: unknown keys are ignored, every field that is not an identifier is optional,
 * and number fields the spec types as "number" are Doubles. A newer server that adds fields or part types must never
 * crash the client; an unknown part type is rendered as a generic card instead.
 */

val OcJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
    coerceInputValues = true
    explicitNulls = false
    encodeDefaults = false
}

@Serializable data class Health(val healthy: Boolean = false, val version: String = "")

@Serializable data class TimeSpan(val created: Double? = null, val updated: Double? = null, val completed: Double? = null,
                                  val start: Double? = null, val end: Double? = null, val compacting: Double? = null,
                                  val archived: Double? = null, val compacted: Double? = null)

@Serializable data class CacheTokens(val read: Double = 0.0, val write: Double = 0.0)
@Serializable data class Tokens(val total: Double? = null, val input: Double = 0.0, val output: Double = 0.0,
                                val reasoning: Double = 0.0, val cache: CacheTokens = CacheTokens()) {
    val sum: Double get() = total ?: (input + output + reasoning + cache.read + cache.write)
}

@Serializable data class SessionSummary(val additions: Double = 0.0, val deletions: Double = 0.0, val files: Double = 0.0)
@Serializable data class ShareInfo(val url: String = "")
@Serializable data class SessionModel(val id: String = "", val providerID: String = "", val variant: String? = null)
@Serializable data class RevertState(val messageID: String = "", val partID: String? = null, val snapshot: String? = null,
                                     val diff: String? = null)

@Serializable data class Session(
    val id: String,
    val slug: String? = null,
    val projectID: String? = null,
    val directory: String? = null,
    val parentID: String? = null,
    val title: String = "",
    val version: String? = null,
    val agent: String? = null,
    val model: SessionModel? = null,
    val cost: Double = 0.0,
    val tokens: Tokens? = null,
    val summary: SessionSummary? = null,
    val share: ShareInfo? = null,
    val revert: RevertState? = null,
    val time: TimeSpan = TimeSpan(),
) {
    val updatedAt: Long get() = (time.updated ?: time.created ?: 0.0).toLong()
}

@Serializable data class ModelRef(val providerID: String = "", val modelID: String = "")

/** An error object as the server sends it: {"name": "...", "data": {"message": ...}}. */
@Serializable data class NamedError(val name: String = "", val data: JsonObject? = null) {
    val message: String get() = data?.get("message")?.let { (it as? JsonPrimitive)?.contentOrNull } ?: name
}

/**
 * UserMessage | AssistantMessage in one shape. [summary] is an object on user messages and a boolean on assistant
 * messages, so it stays a raw element.
 */
@Serializable data class MessageInfo(
    val id: String,
    val sessionID: String = "",
    val role: String = "",
    val time: TimeSpan = TimeSpan(),
    val agent: String? = null,
    val mode: String? = null,
    val model: ModelRef? = null,          // user
    val modelID: String? = null,          // assistant
    val providerID: String? = null,       // assistant
    val parentID: String? = null,
    val cost: Double? = null,
    val tokens: Tokens? = null,
    val error: NamedError? = null,
    val finish: String? = null,
    val summary: JsonElement? = null,
    val variant: String? = null,
) {
    val isUser get() = role == "user"
    val modelLabel: String? get() = (modelID ?: model?.modelID)?.let { m -> (providerID ?: model?.providerID)?.let { "$it/$m" } ?: m }
}

@Serializable data class ToolState(
    val status: String = "pending",
    val input: JsonObject? = null,
    val raw: String? = null,
    val output: String? = null,
    val title: String? = null,
    val error: String? = null,
    val metadata: JsonObject? = null,
    val time: TimeSpan? = null,
    val attachments: List<Part>? = null,
)

@Serializable data class SourceText(val value: String = "", val start: Int = 0, val end: Int = 0)
@Serializable data class FileSourceRef(val type: String = "file", val path: String? = null, val text: SourceText? = null)

/**
 * Every part type in one shape (text, reasoning, tool, file, step-start, step-finish, patch, agent, subtask, retry,
 * compaction, snapshot and whatever a newer server adds). [type] decides which fields are meaningful.
 */
@Serializable data class Part(
    val id: String,
    val sessionID: String = "",
    val messageID: String = "",
    val type: String = "",
    val text: String? = null,
    val synthetic: Boolean? = null,
    val ignored: Boolean? = null,
    val time: TimeSpan? = null,
    // tool
    val callID: String? = null,
    val tool: String? = null,
    val state: ToolState? = null,
    // file
    val mime: String? = null,
    val filename: String? = null,
    val url: String? = null,
    val source: FileSourceRef? = null,
    // step-finish
    val reason: String? = null,
    val cost: Double? = null,
    val tokens: Tokens? = null,
    val snapshot: String? = null,
    // patch
    val hash: String? = null,
    val files: List<String>? = null,
    // agent / subtask
    val name: String? = null,
    val prompt: String? = null,
    val description: String? = null,
    val agent: String? = null,
    val command: String? = null,
    // retry
    val attempt: Int? = null,
    val error: NamedError? = null,
    // compaction
    val auto: Boolean? = null,
    val overflow: Boolean? = null,
)

@Serializable data class MessageWithParts(val info: MessageInfo, val parts: List<Part> = emptyList())

@Serializable data class Todo(val content: String = "", val status: String = "pending", val priority: String = "medium", val id: String? = null)

/** SnapshotFileDiff (session diffs) and FileDiff (revert state) share these fields; the path is `file` or `path`. */
@Serializable data class FileDiff(val file: String? = null, val path: String? = null, val patch: String? = null,
                                  val additions: Double = 0.0, val deletions: Double = 0.0, val status: String? = null) {
    val name: String get() = file ?: path ?: ""
}

@Serializable data class SessionStatus(val type: String = "idle", val attempt: Int? = null, val message: String? = null, val next: Double? = null)

@Serializable data class ToolRef(val messageID: String = "", val callID: String = "")

@Serializable data class PermissionRequest(
    val id: String,
    val sessionID: String = "",
    val permission: String = "",
    val patterns: List<String> = emptyList(),
    val metadata: JsonObject? = null,
    val always: List<String> = emptyList(),
    val tool: ToolRef? = null,
)

@Serializable data class QuestionOption(val label: String = "", val description: String = "")
@Serializable data class QuestionInfo(val question: String = "", val header: String = "", val options: List<QuestionOption> = emptyList(),
                                      val multiple: Boolean = false, val custom: Boolean = true)
@Serializable data class QuestionRequest(val id: String, val sessionID: String = "", val questions: List<QuestionInfo> = emptyList(),
                                         val tool: ToolRef? = null)

@Serializable data class FileNode(val name: String, val path: String, val absolute: String = "", val type: String = "file", val ignored: Boolean = false) {
    val isDir get() = type == "directory"
}

@Serializable data class FileContent(val type: String = "text", val content: String = "", val diff: String? = null,
                                     val encoding: String? = null, val mimeType: String? = null)

@Serializable data class FileStatus(val path: String, val added: Int = 0, val removed: Int = 0, val status: String = "modified")

@Serializable data class TextValue(val text: String = "")
@Serializable data class SubMatch(val match: TextValue = TextValue(), val start: Int = 0, val end: Int = 0)
@Serializable data class TextMatch(val path: TextValue = TextValue(), val lines: TextValue = TextValue(), val line_number: Int = 0,
                                   val absolute_offset: Long = 0, val submatches: List<SubMatch> = emptyList())

@Serializable data class Position(val line: Int = 0, val character: Int = 0)
@Serializable data class Range(val start: Position = Position(), val end: Position = Position())
@Serializable data class SymbolLocation(val uri: String = "", val range: Range = Range())
@Serializable data class Symbol(val name: String = "", val kind: Int = 0, val location: SymbolLocation = SymbolLocation())

@Serializable data class Command(val name: String, val description: String? = null, val agent: String? = null, val model: String? = null,
                                 val source: String? = null, val template: String = "", val subtask: Boolean? = null,
                                 val hints: List<String> = emptyList())

@Serializable data class AgentModel(val modelID: String = "", val providerID: String = "")
@Serializable data class Agent(val name: String, val description: String? = null, val mode: String = "all", val native: Boolean? = null,
                               val hidden: Boolean? = null, val color: String? = null, val model: AgentModel? = null) {
    val isPrimary get() = mode == "primary" || mode == "all"
    val isSubagent get() = mode == "subagent" || mode == "all"
}

@Serializable data class ModelCost(val input: Double = 0.0, val output: Double = 0.0)
@Serializable data class ModelLimit(val context: Double = 0.0, val output: Double = 0.0)
@Serializable data class ModelIO(val text: Boolean = true, val image: Boolean = false, val pdf: Boolean = false,
                                 val audio: Boolean = false, val video: Boolean = false)
@Serializable data class ModelCaps(val reasoning: Boolean = false, val attachment: Boolean = false, val toolcall: Boolean = true,
                                   val input: ModelIO? = null)
@Serializable data class Model(val id: String, val providerID: String = "", val name: String = "", val family: String? = null,
                               val cost: ModelCost? = null, val limit: ModelLimit? = null, val capabilities: ModelCaps? = null,
                               val status: String? = null, val release_date: String? = null) {
    val free get() = cost != null && cost.input == 0.0 && cost.output == 0.0
    val acceptsImages get() = capabilities?.input?.image == true || capabilities?.attachment == true
}
@Serializable data class Provider(val id: String, val name: String = "", val source: String? = null, val env: List<String> = emptyList(),
                                  val models: Map<String, Model> = emptyMap())

/** GET /config/providers: only the providers opencode can use right now (configured, authenticated or free). */
@Serializable data class ConfigProviders(val providers: List<Provider> = emptyList(), val default: Map<String, String> = emptyMap())

/** GET /provider: the full catalogue (models.dev), which can be megabytes; see [OpenCodeClient.providerCatalog]. */
@Serializable data class ProviderCatalog(val all: List<Provider> = emptyList(), val default: Map<String, String> = emptyMap(),
                                         val connected: List<String> = emptyList())

@Serializable data class AuthMethod(val type: String = "api", val label: String = "")

@Serializable data class PathInfo(val home: String = "", val state: String = "", val config: String = "", val worktree: String = "", val directory: String = "")
@Serializable data class Project(val id: String, val worktree: String = "", val vcs: String? = null, val name: String? = null, val time: TimeSpan = TimeSpan())
@Serializable data class VcsInfo(val branch: String? = null)

@Serializable data class McpStatus(val status: String = "", val error: String? = null)
@Serializable data class LspStatus(val id: String = "", val name: String = "", val root: String = "", val status: String = "")

@Serializable data class Pty(val id: String, val title: String = "", val command: String = "", val args: List<String> = emptyList(),
                             val cwd: String = "", val status: String = "running", val pid: Int = 0, val exitCode: Int? = null)

// ------------------------------------------------------------------ request bodies

@Serializable sealed interface PartInput

@Serializable @kotlinx.serialization.SerialName("text")
data class TextPartInput(val text: String, val synthetic: Boolean? = null) : PartInput

@Serializable @kotlinx.serialization.SerialName("file")
data class FilePartInput(val mime: String, val url: String, val filename: String? = null, val source: FileSourceRef? = null) : PartInput

@Serializable @kotlinx.serialization.SerialName("agent")
data class AgentPartInput(val name: String, val source: SourceText? = null) : PartInput

@Serializable data class PromptBody(val parts: List<PartInput>, val model: ModelRef? = null, val agent: String? = null,
                                    val messageID: String? = null, val variant: String? = null)

@Serializable data class CommandBody(val command: String, val arguments: String, val agent: String? = null, val model: String? = null,
                                     val messageID: String? = null)

@Serializable data class ShellBody(val command: String, val agent: String, val model: ModelRef? = null)

@Serializable data class SummarizeBody(val providerID: String, val modelID: String)

@Serializable data class RevertBody(val messageID: String, val partID: String? = null)

@Serializable data class CreateSessionBody(val title: String? = null, val parentID: String? = null)

@Serializable data class UpdateSessionBody(val title: String)

@Serializable data class ForkBody(val messageID: String? = null)

@Serializable data class PermissionReplyBody(val reply: String, val message: String? = null)

@Serializable data class QuestionReplyBody(val answers: List<List<String>>)

@Serializable data class ApiAuthBody(val type: String = "api", val key: String)

@Serializable data class PtyCreateBody(val command: String? = null, val args: List<String>? = null, val cwd: String? = null, val title: String? = null)
@Serializable data class PtySize(val rows: Int, val cols: Int)
@Serializable data class PtyUpdateBody(val size: PtySize)

/** Helpers for raw JSON fields (tool inputs, metadata). */
fun JsonObject?.str(key: String): String? = (this?.get(key) as? JsonPrimitive)?.contentOrNull
fun JsonElement.asText(): String = when (this) {
    is JsonPrimitive -> contentOrNull ?: "null"
    is JsonArray, is JsonObject -> OcJson.encodeToString(JsonElement.serializer(), this)
}
fun JsonElement?.primitiveOrNull(): String? = (this as? JsonPrimitive)?.let { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }
