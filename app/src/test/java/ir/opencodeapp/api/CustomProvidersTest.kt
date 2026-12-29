package ir.opencodeapp.api

import kotlinx.serialization.json.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomProvidersTest {
    private val p = CustomProvider("my-llm", "My LLM", "https://api.x.com/v1/", ApiType.Chat, mapOf("X-Org" to "7"),
        listOf(CustomModel("gpt-4o-mini"), CustomModel("big", "Big One", 128000, 8192), CustomModel("half", context = 1000)))

    @Test fun configEntry() {
        val e = CustomProviders.configEntry(p)
        assertEquals("@ai-sdk/openai-compatible", e["npm"]!!.jsonPrimitive.content)
        assertEquals("My LLM", e["name"]!!.jsonPrimitive.content)
        val o = e["options"]!!.jsonObject
        assertEquals("https://api.x.com/v1", o["baseURL"]!!.jsonPrimitive.content)
        assertEquals("7", o["headers"]!!.jsonObject["X-Org"]!!.jsonPrimitive.content)
        assertNull("key is stored via /auth, never in config", o["apiKey"])
        val m = e["models"]!!.jsonObject
        assertEquals("gpt-4o-mini", m["gpt-4o-mini"]!!.jsonObject["name"]!!.jsonPrimitive.content)
        assertEquals(128000, m["big"]!!.jsonObject["limit"]!!.jsonObject["context"]!!.jsonPrimitive.int)
        assertNull("limit needs both context and output", m["half"]!!.jsonObject["limit"])
        assertEquals(3, e["whitelist"]!!.jsonArray.size)
        assertEquals("@ai-sdk/openai", CustomProviders.configEntry(p.copy(api = ApiType.Responses))["npm"]!!.jsonPrimitive.content)
    }

    @Test fun patches() {
        val g = buildJsonObject { putJsonArray("disabled_providers") { add("my-llm"); add("other") } }
        val save = CustomProviders.savePatch(p, g)
        assertTrue(save["provider"]!!.jsonObject.containsKey("my-llm"))
        assertEquals(listOf("other"), save["disabled_providers"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertFalse(CustomProviders.savePatch(p, null).containsKey("disabled_providers"))
        val del = CustomProviders.deletePatch("x", g)["disabled_providers"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("my-llm", "other", "x"), del)
    }

    @Test fun fileMergeKeepsOtherKeys() {
        val cfg = buildJsonObject { put("theme", "dark"); putJsonObject("provider") { putJsonObject("keep") { put("npm", "a") } } }
        val merged = CustomProviders.mergeInto(cfg, p)
        assertEquals("dark", merged["theme"]!!.jsonPrimitive.content)
        assertEquals(setOf("keep", "my-llm"), merged["provider"]!!.jsonObject.keys)
        assertEquals(setOf("keep"), CustomProviders.removeFrom(merged, "my-llm")["provider"]!!.jsonObject.keys)
    }

    @Test fun parseModels() {
        assertEquals(listOf("a", "b"), CustomProviders.parseModels("""{"object":"list","data":[{"id":"b","object":"model"},{"id":"a"},{"id":"a"}]}"""))
        assertEquals(listOf("gemini-pro"), CustomProviders.parseModels("""{"models":[{"name":"models/gemini-pro"}]}"""))
        assertEquals(listOf("x"), CustomProviders.parseModels("""["x"]"""))
        assertEquals(emptyList<String>(), CustomProviders.parseModels("""{"error":"nope"}"""))
    }

    @Test fun idsAndStorage() {
        assertTrue(CustomProviders.validId("my-llm.2"))
        assertFalse(CustomProviders.validId("My LLM"))
        assertFalse(CustomProviders.validId(""))
        assertEquals(listOf(p), CustomProviders.decode(CustomProviders.encode(listOf(p))))
        assertEquals(emptyList<CustomProvider>(), CustomProviders.decode("garbage"))
    }

    @Test fun testBodies() {
        val (path, body) = CustomProviders.testBody(ApiType.Chat, "m")
        assertEquals("/chat/completions", path)
        assertEquals(5, Json.parseToJsonElement(body).jsonObject["max_tokens"]!!.jsonPrimitive.int)
        assertEquals("/responses", CustomProviders.testBody(ApiType.Responses, "m").first)
    }
}
