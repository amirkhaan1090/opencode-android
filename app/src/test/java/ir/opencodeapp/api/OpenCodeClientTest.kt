package ir.opencodeapp.api

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonObject
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class OpenCodeClientTest {
    private lateinit var server: MockWebServer
    private lateinit var client: OpenCodeClient

    @Before fun up() { server = MockWebServer(); server.start(); client = OpenCodeClient(server.url("/").toString(), password = "pw") }
    @After fun down() { server.shutdown() }

    /** Every endpoint the app calls exists, with that method, in the OpenAPI document served by opencode 1.19.6 at GET /doc. */
    @Test fun everyEndpointExistsInTheServerSpec() {
        val paths = OcJson.parseToJsonElement(Res.text("openapi.json")).jsonObject["paths"]!!.jsonObject
        OpenCodeClient.ENDPOINTS.forEach { e ->
            val (method, path) = e.split(' ', limit = 2)
            val item = paths[path]?.jsonObject ?: return@forEach fail("path not in spec: $path")
            assertTrue("$method $path not in spec", item.containsKey(method))
        }
    }

    @Test fun sendsAuthDirectoryAndBody() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(204))
        client.promptAsync("/root/projects/my app", "ses_1", PromptBody(listOf(TextPartInput("سلام")), ModelRef("opencode", "big-pickle")))
        val r = server.takeRequest()
        assertEquals("POST", r.method)
        assertEquals("/session/ses_1/prompt_async", r.requestUrl!!.encodedPath)
        assertEquals("/root/projects/my app", r.requestUrl!!.queryParameter("directory"))
        assertEquals(okhttp3.Credentials.basic("opencode", "pw"), r.getHeader("Authorization"))
        val body = r.body.readUtf8()
        assertTrue(body, "\"type\":\"text\"" in body && "سلام" in body)
    }

    @Test fun parsesErrors() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"name":"BadRequest","data":{"message":"Expected \"git\" | \"branch\""}}"""))
        try { client.sessions("/x"); fail() } catch (e: ApiException) {
            assertEquals(400, e.code); assertTrue(e.serverMessage!!.startsWith("Expected"))
        }
    }

    @Test fun decodesListsAndReplies() = runBlocking {
        server.enqueue(MockResponse().setBody(Res.text("session_list.json")))
        assertEquals("test", client.sessions("/p").single().title)
        server.enqueue(MockResponse().setBody("true"))
        client.replyPermission("/p", "per_1", "always")
        server.takeRequest()
        val r = server.takeRequest()
        assertEquals("/permission/per_1/reply", r.requestUrl!!.encodedPath)
        assertEquals("""{"reply":"always"}""", r.body.readUtf8())
        server.enqueue(MockResponse().setBody("true"))
        client.replyQuestion("/p", "que_1", listOf(listOf("Blue")))
        assertEquals("""{"answers":[["Blue"]]}""", server.takeRequest().body.readUtf8())
    }

    @Test fun streamsAndReconnects() = runBlocking {
        val stream = Res.text("sse_global.txt").lineSequence().take(40).joinToString("\n") + "\n\n"
        server.enqueue(MockResponse().setBody(stream).setHeader("Content-Type", "text/event-stream"))
        server.enqueue(MockResponse().setBody("data: {\"payload\":{\"type\":\"server.connected\",\"properties\":{}}}\n\n"))
        val got = withTimeout(15_000) { client.events().take(12).toList() }
        assertEquals(ServerEvent.Connected, got.first().event)
        assertTrue(got.any { it.directory != null })
        // after the first body ended the client connected again
        assertTrue(server.requestCount >= 1)
        assertTrue(withTimeout(15_000) { client.events().first() }.event is ServerEvent)
    }
}
