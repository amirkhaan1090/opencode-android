package ir.opencodeapp.api

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Decodes every REST answer recorded from opencode 1.19.6. */
class ModelsTest {
    private fun <T> d(ser: kotlinx.serialization.KSerializer<T>, f: String) = OcJson.decodeFromString(ser, Res.text(f))

    @Test fun sessions() {
        val s = d(Session.serializer(), "session_create.json")
        assertTrue(s.id.startsWith("ses_")); assertEquals("test", s.title); assertEquals(0.0, s.cost, 0.0)
        assertEquals(1, d(ListSerializer(Session.serializer()), "session_list.json").size)
        val reverted = d(Session.serializer(), "session_revert.json")
        assertTrue(reverted.revert!!.messageID.startsWith("msg_"))
    }

    @Test fun messagesHaveEveryPartKind() {
        val list = d(ListSerializer(MessageWithParts.serializer()), "session_messages.json")
        val kinds = list.flatMap { it.parts }.map { it.type }.toSet()
        assertTrue(kinds.toString(), kinds.containsAll(setOf("text", "reasoning", "tool", "step-start", "step-finish", "patch")))
        val tool = list.flatMap { it.parts }.first { it.type == "tool" && it.state?.status == "completed" }
        assertTrue(tool.state!!.output != null && tool.state!!.input != null)
        val finish = list.flatMap { it.parts }.first { it.type == "step-finish" }
        assertTrue(finish.tokens!!.input > 0)
        assertTrue(list.first().info.isUser)
    }

    @Test fun catalogueAndAgents() {
        val cp = d(ConfigProviders.serializer(), "config_providers.json")
        val oc = cp.providers.single { it.id == "opencode" }
        assertTrue(oc.models.containsKey("big-pickle"))
        assertTrue(oc.models.values.all { it.free })
        assertEquals("big-pickle", cp.default["opencode"])
        val cat = d(ProviderCatalog.serializer(), "provider_trimmed.json")
        assertTrue(cat.all.any { it.id == "anthropic" && "ANTHROPIC_API_KEY" in it.env })
        val auth = d(MapSerializer(String.serializer(), ListSerializer(AuthMethod.serializer())), "provider_auth.json")
        assertTrue(auth.values.flatten().any { it.type == "api" })
        val agents = d(ListSerializer(Agent.serializer()), "agent.json")
        assertTrue(agents.any { it.name == "build" && it.isPrimary })
        assertTrue(agents.any { it.name == "plan" && it.isPrimary })
        val cmds = d(ListSerializer(Command.serializer()), "command.json")
        assertTrue(cmds.any { it.name == "init" })
    }

    @Test fun filesAndSearch() {
        val nodes = d(ListSerializer(FileNode.serializer()), "file_path__.json")
        assertTrue(nodes.any { it.name == "README.md" && !it.isDir })
        assertEquals("hello world", d(FileContent.serializer(), "file_content_path_README_md.json").content)
        assertEquals(listOf("README.md"), d(ListSerializer(String.serializer()), "find_file_query_READ.json"))
        val m = d(ListSerializer(TextMatch.serializer()), "find_pattern_hello.json").single()
        assertEquals(1, m.line_number); assertEquals("README.md", m.path.text); assertEquals("hello", m.submatches.single().match.text)
        assertEquals(2, d(ListSerializer(Todo.serializer()), "session_todo.json").size)
        assertEquals("/workspace/work/ocref/proj", d(PathInfo.serializer(), "path.json").directory)
        assertEquals("git", d(Project.serializer(), "project_current.json").vcs)
        assertTrue(d(Pty.serializer(), "pty_create.json").id.startsWith("pty_"))
        assertEquals("bash", d(ListSerializer(PermissionRequest.serializer()), "permission_list.json").single().permission)
        assertEquals("Color", d(ListSerializer(QuestionRequest.serializer()), "question_list.json").single().questions.single().header)
    }

    @Test fun promptBodyMatchesTheSpec() {
        val body = PromptBody(listOf(TextPartInput("hi"), FilePartInput("image/png", "data:image/png;base64,AA", "a.png"),
            FilePartInput("text/plain", "file:///root/p/a.kt", "a.kt", FileSourceRef("file", "a.kt", SourceText("@a.kt", 0, 5)))),
            ModelRef("opencode", "big-pickle"), agent = "plan")
        val o = OcJson.parseToJsonElement(OcJson.encodeToString(PromptBody.serializer(), body)).jsonObject
        val parts = o["parts"].toString()
        assertTrue(parts, "\"type\":\"text\"" in parts && "\"type\":\"file\"" in parts && "\"mime\":\"image/png\"" in parts)
        assertEquals("plan", o["agent"]!!.jsonPrimitive.content)
        assertEquals("big-pickle", o["model"]!!.jsonObject["modelID"]!!.jsonPrimitive.content)
        assertTrue("no nulls are sent", "null" !in o.toString())
    }
}
