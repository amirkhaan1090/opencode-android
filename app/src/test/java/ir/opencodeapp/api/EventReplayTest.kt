package ir.opencodeapp.api

import kotlinx.serialization.builtins.ListSerializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Replays SSE streams recorded from a real `opencode serve` 1.19.6 (big-pickle, a run that wrote a todo list, created
 * a file and ran it; a bash permission request; a question-tool request) through the parser and the reducer.
 */
class EventReplayTest {
    private fun events(name: String) = SseDecoder.decodeAll(Res.text(name)).mapNotNull { EventParser.parse(it) }.map { it.event }

    @Test fun decoderJoinsMultiLineDataAndSkipsComments() {
        val out = SseDecoder.decodeAll(": comment\ndata: {\"a\":1,\ndata:  \"b\":2}\n\nevent: x\ndata: last\n")
        assertEquals(listOf("{\"a\":1,\n \"b\":2}", "last"), out)
    }

    @Test fun everyRecordedEventParses() {
        for (f in listOf("sse_run1.txt", "sse_perm.txt", "sse_question.txt", "sse_global.txt")) {
            val raw = SseDecoder.decodeAll(Res.text(f))
            assertTrue("$f has events", raw.size > 10)
            val parsed = raw.map { EventParser.parse(it) }
            // only internal "sync" envelopes of /global/event may be dropped
            raw.zip(parsed).filter { it.second == null }.forEach { assertTrue("unparsed in $f: ${it.first.take(200)}", "\"type\":\"sync\"" in it.first) }
            // the typed events must not have silently fallen back to Other
            parsed.filterNotNull().map { it.event }.filterIsInstance<ServerEvent.Other>().forEach { o ->
                assertFalse("$f: ${o.type} should be typed", o.type in setOf("message.updated", "message.part.updated", "message.part.delta",
                    "session.updated", "session.status", "permission.asked", "question.asked", "todo.updated", "session.diff"))
            }
        }
    }

    @Test fun replayRebuildsTheSameTranscriptAsTheRestSnapshot() {
        val evs = events("sse_run1.txt")
        val sid = "ses_d3fa0379affeZiGBiSNLM3G3hO"
        var st = Reducer.withMessages(ProjectState(), sid, emptyList())
        evs.forEach { st = Reducer.reduce(st, it) }

        val snapshot = OcJson.decodeFromString(ListSerializer(MessageWithParts.serializer()), Res.text("session_messages.json"))
        val live = st.messages[sid]!!
        assertEquals(snapshot.map { it.info.id }, live.map { it.info.id })
        snapshot.zip(live).forEach { (rest, sse) ->
            assertEquals(rest.parts.map { it.id }, sse.parts.map { it.id })
            rest.parts.zip(sse.parts).forEach { (a, b) ->
                assertEquals(a.type, b.type)
                if (a.type == "text" || a.type == "reasoning") assertEquals("text of ${a.id}", a.text, b.text)
                if (a.type == "tool") { assertEquals(a.state?.status, b.state?.status); assertEquals(a.tool, b.tool) }
            }
        }
        // tools that ran: todowrite, write, bash
        val tools = live.flatMap { it.parts }.filter { it.type == "tool" }.map { it.tool }.toSet()
        assertTrue(tools.toString(), "todowrite" in tools && "bash" in tools)
        assertEquals("idle", st.status[sid]?.type)
        assertEquals(listOf("completed", "completed"), st.todos[sid]!!.map { it.status })
        assertTrue(st.editedFiles.any { it.endsWith("hello.py") })
        val usage = st.usage(sid)
        assertTrue("tokens counted", usage.input > 0 && usage.output > 0)
        assertEquals("opencode/big-pickle", live.last().info.modelLabel)
    }

    @Test fun permissionIsAskedThenCleared() {
        val evs = events("sse_perm.txt")
        val asked = evs.filterIsInstance<ServerEvent.PermissionAsked>().single().request
        assertEquals("bash", asked.permission)
        assertEquals(listOf("ls -la"), asked.patterns)
        assertEquals(listOf("ls *"), asked.always)
        assertEquals("ls -la", asked.metadata.str("command"))
        var st = ProjectState()
        var sawPending = false
        evs.forEach { st = Reducer.reduce(st, it); if (st.permissions.isNotEmpty()) sawPending = true }
        assertTrue(sawPending)
        assertTrue(st.permissions.isEmpty())
        assertEquals("once", evs.filterIsInstance<ServerEvent.PermissionReplied>().single().reply)
    }

    @Test fun questionIsAskedThenCleared() {
        val evs = events("sse_question.txt")
        val q = evs.filterIsInstance<ServerEvent.QuestionAsked>().single().request
        assertEquals(listOf("Red", "Blue"), q.questions.single().options.map { it.label })
        var st = ProjectState()
        evs.forEach { st = Reducer.reduce(st, it) }
        assertTrue(st.questions.isEmpty())
    }

    @Test fun globalStreamCarriesDirectory() {
        val env = SseDecoder.decodeAll(Res.text("sse_global.txt")).mapNotNull { EventParser.parse(it) }
        assertTrue(env.any { it.directory == "/workspace/work/ocref/proj" && it.event is ServerEvent.PartDelta })
        assertNull(EventParser.parse("""{"directory":"x","payload":{"type":"sync","syncEvent":{}}}"""))
        val err = env.map { it.event }.filterIsInstance<ServerEvent.Error>().first()
        assertTrue(err.error!!.message.startsWith("Command not found"))
    }

    @Test fun unknownEventAndPartTypesAreTolerated() {
        val e = EventParser.parse("""{"id":"evt_1","type":"brand.new","properties":{"x":1}}""")!!.event
        assertEquals(ServerEvent.Other("brand.new"), e)
        val p = EventParser.parse("""{"type":"message.part.updated","properties":{"sessionID":"s","part":{"id":"prt_1","sessionID":"s","messageID":"m","type":"hologram","glow":3}}}""")!!.event
        assertEquals("hologram", (p as ServerEvent.PartUpdated).part.type)
        // a part may arrive before its message: the reducer keeps it under a placeholder
        var st = Reducer.withMessages(ProjectState(), "s", emptyList())
        st = Reducer.reduce(st, p)
        assertNotNull(st.messages["s"]!!.single().parts.single())
    }
}
