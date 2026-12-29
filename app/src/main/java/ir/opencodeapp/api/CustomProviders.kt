package ir.opencodeapp.api

import ir.opencodeapp.engine.ServerHost
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/** API style of an OpenAI-compatible endpoint and the AI SDK package opencode loads for it. */
enum class ApiType(val npm: String) { Chat("@ai-sdk/openai-compatible"), Responses("@ai-sdk/openai") }

@Serializable data class CustomModel(val id: String, val name: String = "", val context: Int? = null, val output: Int? = null)

/** A user-defined provider. The API key is not part of it: it lives in SecureKeys and the server's /auth. */
@Serializable data class CustomProvider(
    val id: String, val name: String = "", val baseURL: String = "", val api: ApiType = ApiType.Chat,
    val headers: Map<String, String> = emptyMap(), val models: List<CustomModel> = emptyList(),
)

data class ProbeResult(val ok: Boolean, val millis: Long, val text: String)

object CustomProviders {
    val pretty = Json { prettyPrint = true; encodeDefaults = true }
    private val store = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val ids = Regex("^[a-z0-9][a-z0-9._-]{0,63}$")

    fun validId(id: String) = ids.matches(id)
    fun normalizeBase(url: String) = url.trim().trimEnd('/')

    fun decode(s: String): List<CustomProvider> = runCatching { store.decodeFromString(ListSerializer(CustomProvider.serializer()), s) }.getOrDefault(emptyList())
    fun encode(l: List<CustomProvider>): String = store.encodeToString(ListSerializer(CustomProvider.serializer()), l)

    /** The `provider.<id>` entry of opencode.json. `whitelist` hides models removed on edit (the server merges, never deletes). */
    fun configEntry(p: CustomProvider): JsonObject = buildJsonObject {
        put("npm", p.api.npm)
        put("name", p.name.ifBlank { p.id })
        putJsonObject("options") {
            put("baseURL", normalizeBase(p.baseURL))
            if (p.headers.isNotEmpty()) putJsonObject("headers") { p.headers.forEach { (k, v) -> put(k, v) } }
        }
        putJsonObject("models") {
            p.models.forEach { m ->
                putJsonObject(m.id) {
                    put("name", m.name.ifBlank { m.id })
                    if ((m.context ?: 0) > 0 && (m.output ?: 0) > 0) putJsonObject("limit") { put("context", m.context); put("output", m.output) }
                }
            }
        }
        putJsonArray("whitelist") { p.models.forEach { add(it.id) } }
    }

    /** PATCH body: the provider entry, plus `disabled_providers` without this id if it had been deleted before. */
    fun savePatch(p: CustomProvider, global: JsonObject?): JsonObject = buildJsonObject {
        putJsonObject("provider") { put(p.id, configEntry(p)) }
        val disabled = disabled(global)
        if (p.id in disabled) putJsonArray("disabled_providers") { disabled.filter { it != p.id }.forEach { add(it) } }
    }

    fun deletePatch(id: String, global: JsonObject?): JsonObject = buildJsonObject {
        putJsonArray("disabled_providers") { (disabled(global) + id).distinct().forEach { add(it) } }
    }

    private fun disabled(g: JsonObject?) = (g?.get("disabled_providers") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()

    /** File-level merge used by the full app when the API did not persist. */
    fun mergeInto(cfg: JsonObject, p: CustomProvider): JsonObject {
        val prov = (cfg["provider"] as? JsonObject).orEmpty() + (p.id to configEntry(p))
        val dis = disabled(cfg).filter { it != p.id }
        return JsonObject(cfg + ("provider" to JsonObject(prov)) + ("disabled_providers" to JsonArray(dis.map { JsonPrimitive(it) })))
    }
    fun removeFrom(cfg: JsonObject, id: String): JsonObject {
        val prov = (cfg["provider"] as? JsonObject).orEmpty() - id
        return JsonObject(cfg + ("provider" to JsonObject(prov)))
    }

    /** Model ids from GET /models: OpenAI `{data:[{id}]}`, `{models:[{id|name}]}` or a bare array. */
    fun parseModels(body: String): List<String> {
        val root = Json.parseToJsonElement(body)
        val arr = when (root) {
            is JsonArray -> root
            is JsonObject -> (root["data"] ?: root["models"]) as? JsonArray ?: JsonArray(emptyList())
            else -> JsonArray(emptyList())
        }
        return arr.mapNotNull { e ->
            when (e) {
                is JsonPrimitive -> e.contentOrNull
                is JsonObject -> ((e["id"] ?: e["name"] ?: e["model"]) as? JsonPrimitive)?.contentOrNull?.removePrefix("models/")
                else -> null
            }
        }.filter { it.isNotBlank() }.distinct().sorted()
    }

    // ------------------------------------------------------------------ direct calls from the phone

    private val http by lazy { OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build() }

    private fun req(url: String, key: String, headers: Map<String, String>) = Request.Builder().url(url).apply {
        if (key.isNotBlank()) header("Authorization", "Bearer $key")
        headers.forEach { (k, v) -> header(k, v) }
    }

    suspend fun fetchModels(baseURL: String, key: String, headers: Map<String, String>): List<String> = withContext(Dispatchers.IO) {
        http.newCall(req(normalizeBase(baseURL) + "/models", key, headers).get().build()).execute().use { r ->
            val b = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw java.io.IOException("HTTP ${r.code}: ${b.take(500)}")
            parseModels(b)
        }
    }

    fun testBody(api: ApiType, model: String): Pair<String, String> = when (api) {
        ApiType.Chat -> "/chat/completions" to buildJsonObject {
            put("model", model); put("max_tokens", 5)
            putJsonArray("messages") { addJsonObject { put("role", "user"); put("content", "ping") } }
        }.toString()
        ApiType.Responses -> "/responses" to buildJsonObject { put("model", model); put("input", "ping"); put("max_output_tokens", 16) }.toString()
    }

    suspend fun testModel(p: CustomProvider, key: String, model: String): ProbeResult = withContext(Dispatchers.IO) {
        val (path, body) = testBody(p.api, model)
        val t0 = System.currentTimeMillis()
        runCatching {
            http.newCall(req(normalizeBase(p.baseURL) + path, key, p.headers).post(body.toRequestBody("application/json".toMediaType())).build()).execute().use { r ->
                ProbeResult(r.isSuccessful, System.currentTimeMillis() - t0, "HTTP ${r.code}\n" + r.body?.string().orEmpty().take(1500))
            }
        }.getOrElse { ProbeResult(false, System.currentTimeMillis() - t0, it.toString()) }
    }

    // ------------------------------------------------------------------ register on the server

    /** Saves through PATCH /global/config + PUT /auth. Returns how it was persisted ("api" or "file"). */
    suspend fun register(c: OpenCodeClient, host: ServerHost, p: CustomProvider, key: String): String {
        val g = runCatching { c.globalConfig() }.getOrNull()
        var apiErr: Throwable? = null
        runCatching { c.updateGlobalConfig(savePatch(p, g)) }.onFailure { apiErr = it }
        if (key.isNotBlank()) c.setApiKey(p.id, key)
        runCatching { c.disposeAll() }
        val persisted = runCatching { (c.globalConfig()["provider"] as? JsonObject)?.containsKey(p.id) == true }.getOrDefault(false)
        if (persisted) return "api"
        if (host.editGlobalConfig { mergeInto(it, p) }) { host.restartServer(); return "file" }
        throw apiErr ?: IllegalStateException("server did not keep provider ${p.id} in its config")
    }

    suspend fun unregister(c: OpenCodeClient, host: ServerHost, id: String) {
        val g = runCatching { c.globalConfig() }.getOrNull()
        runCatching { c.updateGlobalConfig(deletePatch(id, g)) }
        runCatching { c.removeAuth(id) }
        host.editGlobalConfig { removeFrom(it, id) }
        runCatching { c.disposeAll() }
    }
}
