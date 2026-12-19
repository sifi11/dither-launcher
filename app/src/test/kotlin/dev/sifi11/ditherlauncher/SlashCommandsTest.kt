package dev.sifi11.ditherlauncher

import dev.sifi11.ditherlauncher.agents.AgentCatalog
import dev.sifi11.ditherlauncher.agents.SlashCommand
import dev.sifi11.ditherlauncher.agents.SlashCommands
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SlashCommandsTest {
    private val agents = AgentCatalog.parse(JSONObject(File("src/main/assets/agents/agents.json").readText()))
    private val claude = agents.first { it.id == "claude" }
    private fun command(agent: String, name: String) = agents.first { it.id == agent }.commands.firstOrNull { it.named(name) }

    @Test fun pathsAreNotCommands() {
        assertEquals("btw" to "why?\nreally", SlashCommands.split("/btw why?\nreally "))
        assertEquals("anthropic-skills:pdf" to "", SlashCommands.split("/anthropic-skills:pdf"))
        assertNull(SlashCommands.split("/etc/hosts is wrong"))
        assertNull(SlashCommands.split("what does /btw do"))
    }

    @Test fun commandsRunWhereTheyWork() {
        assertEquals(SlashCommand.How.Side, command("claude", "btw")?.run)
        assertEquals(SlashCommand.How.Side, command("opencode", "btw")?.run)
        assertEquals(SlashCommand.How.Terminal, command("codex", "btw")?.run)
        assertEquals(SlashCommand.How.Agent, command("claude", "compact")?.run)
        assertEquals(SlashCommand.How.Option, command("claude", "model")?.run)
        assertEquals(SlashCommand.How.New, command("claude", "reset")?.run)
    }

    @Test fun catalogueIsConsistent() {
        for (a in agents) {
            assertTrue("${a.id} has commands", a.commands.isNotEmpty())
            val names = a.commands.flatMap { listOf(it.name) + it.aliases }
            assertEquals("${a.id} names each command once", names.size, names.toSet().size)
            assertEquals("${a.id} can ask on the side", a.commands.any { it.run == SlashCommand.How.Side }, a.side != null)
            assertEquals("${a.id} options", a.commands.filter { it.run == SlashCommand.How.Option }.map { it.name }.toSet(), a.options.keys)
            a.sessionFlag?.let { flag -> assertTrue("${a.id} resumes with $flag", flag in a.oneshotResume!! && flag in a.oneshotResumeAuto!! && flag in a.resume!!) }
        }
    }

    @Test fun theAgentsOwnListAddsToTheCatalogue() {
        val found = SlashCommands.parseFound("a warning\n" + File("src/test/resources/streams/claude-commands.jsonl").readText())
        val all = SlashCommands.merge(claude.commands, found)
        assertEquals(SlashCommand.How.Agent, all.first { it.name == "code-review" }.run)
        assertEquals("the catalogue wins", SlashCommand.How.Option, all.first { it.name == "model" }.run)
        assertTrue("internal commands stay out", all.none { it.name.startsWith("_") || it.name == "workflow-launch-exec" })
        assertEquals(all.size, all.map { it.name }.toSet().size)
    }

    @Test fun matchingWhileTyping() {
        fun names(text: String) = SlashCommands.matching(claude.commands, text).map { it.name }
        assertEquals(claude.commands.size, names("/").size)
        assertEquals("btw", names("/bt").single())
        assertTrue("by alias", "clear" in names("/new"))
        assertTrue("nothing once it's typed", names("/btw ").isEmpty())
        assertTrue(names("btw").isEmpty())
    }

    @Test fun sessionsAndFlagsGoWhereTheyBelong() {
        val resume = AgentCatalog.inSession(claude, claude.oneshotResumeAuto!!, "abc")
        assertEquals(listOf("claude", "-p", "--resume", "abc"), resume.take(4))
        assertEquals(claude.oneshotResumeAuto, AgentCatalog.inSession(claude, claude.oneshotResumeAuto!!, null))
        val full = AgentCatalog.fill(AgentCatalog.withFlags(resume, listOf("--model", "sonnet")), "-x")
        assertEquals(listOf("--model", "sonnet", "--", "-x"), full.takeLast(4))
        assertEquals(listOf("a", "--b"), AgentCatalog.withFlags(listOf("a"), listOf("--b")))
    }

    @Test fun refusalsOfferATerminal() {
        assertTrue(SlashCommands.needsTerminal("/vim", "/vim isn't available in this environment."))
        assertFalse(SlashCommands.needsTerminal("why?", "/vim isn't available in this environment."))
        assertFalse(SlashCommands.needsTerminal("/compact", "Compacted"))
    }
}
