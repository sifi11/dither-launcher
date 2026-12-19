package dev.sifi11.ditherlauncher

import dev.sifi11.ditherlauncher.agents.AgentStream
import dev.sifi11.ditherlauncher.agents.Part
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The files in resources/streams are real output, with fields nothing here reads taken out. */
class AgentStreamTest {
    private fun recorded(name: String) = File("src/test/resources/streams/$name.jsonl").readText()

    private fun read(format: String?, text: String, chunk: Int = 7): AgentStream {
        val stream = AgentStream.of(format)
        text.chunked(chunk).forEach(stream::feed)
        stream.finish()
        return stream
    }

    @Test fun claudeWordsArriveAsTheyAreSaid() {
        val stream = AgentStream.of("claude")
        val seen = recorded("claude-tool").lines().map { line ->
            stream.feed(line + "\n")
            stream.parts().lastOrNull { it.kind == Part.Kind.Text }?.text
        }.distinct()
        assertTrue("in pieces, not all at once: $seen", "The" in seen && seen.size > 3)
        assertEquals("The command printed `hi`, and 17 × 23 = **391**.", seen.last())
    }

    @Test fun claudeToolsAndSession() {
        val stream = read("claude", recorded("claude-tool"))
        val (tool, text) = stream.parts()
        assertEquals(Part(Part.Kind.Tool, "Bash  echo hi", "hi"), tool)
        assertEquals(Part.Kind.Text, text.kind)
        assertEquals("the whole message isn't added to the streamed one", 2, stream.parts().size)
        assertEquals("The command printed `hi`, and 17 × 23 = **391**.", stream.answer())
        assertEquals("056a1778-e912-46ab-ad11-9f08b84fec6a", stream.session)
    }

    @Test fun claudeThoughtsShowWhileTheyHappen() {
        val stream = AgentStream.of("claude")
        val states = recorded("claude-thinking").lines().mapNotNull { line ->
            stream.feed(line + "\n")
            stream.parts().firstOrNull { it.kind == Part.Kind.Thinking }
        }
        assertFalse("shown before it's finished", states.first().done)
        assertTrue(states.last().done)
        assertTrue(states.last().text.contains("twin prime"))
    }

    @Test fun claudeAnswersToCommandsArriveWhole() {
        val stream = read("claude", recorded("claude-btw-refused"))
        assertEquals("/btw isn't available in this environment.", stream.parts().single().text)
        assertEquals("/btw isn't available in this environment.", stream.answer())
    }

    @Test fun openCode() {
        val stream = read("opencode", recorded("opencode"))
        val kinds = stream.parts().map { it.kind }.toSet()
        assertEquals(Part.Kind.entries.toSet(), kinds)
        assertEquals("shell  echo hi", stream.parts().first { it.kind == Part.Kind.Tool }.text)
        assertTrue(stream.answer().endsWith("17 × 23 = 391."))
        assertTrue(stream.session!!.startsWith("ses_"))
    }

    /** Written from Codex's documented events: there was no signed-in Codex to record. */
    @Test fun codex() {
        val stream = read(
            "codex",
            """
            {"type":"thread.started","thread_id":"t-1"}
            {"type":"turn.started"}
            {"type":"item.completed","item":{"id":"i0","type":"reasoning","text":"**Looking around**"}}
            {"type":"item.started","item":{"id":"i1","type":"command_execution","command":"ls","aggregated_output":"","exit_code":null,"status":"in_progress"}}
            {"type":"error","message":"Reconnecting... 1/5"}
            {"type":"item.completed","item":{"id":"i1","type":"command_execution","command":"ls","aggregated_output":"a.txt\n","exit_code":0,"status":"completed"}}
            {"type":"item.completed","item":{"id":"i2","type":"agent_message","text":"One file."}}
            {"type":"turn.completed","usage":{}}
            """.trimIndent(),
        )
        assertEquals(
            listOf(Part(Part.Kind.Thinking, "**Looking around**"), Part(Part.Kind.Tool, "ls", "a.txt"), Part(Part.Kind.Text, "One file.")),
            stream.parts(),
        )
        assertEquals("One file.", stream.answer())
        assertEquals("t-1", stream.session)
    }

    @Test fun errorsOutsideTheFormatAreShown() {
        val stream = read("codex", "Error: Not logged in. Run `codex login` or set CODEX_API_KEY.\n")
        assertFalse(stream.understood)
        assertEquals("Error: Not logged in. Run `codex login` or set CODEX_API_KEY.", stream.answer())
    }

    @Test fun plainAgentsStillStream() {
        val stream = AgentStream.of(null)
        stream.feed("\u001B[1mHel")
        assertEquals("Hel", stream.answer())
        stream.feed("lo\u001B[0m\n")
        assertEquals(listOf(Part(Part.Kind.Text, "Hello")), stream.parts())
    }

    @Test fun partsSurviveSaving() {
        val parts = read("opencode", recorded("opencode")).parts()
        assertEquals(parts, parts.map { Part.fromJson(it.toJson()) })
    }
}
