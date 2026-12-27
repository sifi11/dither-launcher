package dev.sifi11.ditherlauncher

import dev.sifi11.ditherlauncher.agents.AgentCatalog
import dev.sifi11.ditherlauncher.agents.AgentSpec
import dev.sifi11.ditherlauncher.agents.SlashAction
import dev.sifi11.ditherlauncher.agents.SlashCommand
import dev.sifi11.ditherlauncher.agents.SlashCommands
import dev.sifi11.ditherlauncher.agents.SlashPlace
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SlashPlanTest {
    private val agents = AgentCatalog.parse(JSONObject(File("src/main/assets/agents/agents.json").readText()))
    private fun agent(id: String) = agents.first { it.id == id }
    private val claude = agent("claude")
    private val codex = agent("codex")

    private fun plan(text: String, place: SlashPlace = SlashPlace.IdleTask, agent: AgentSpec? = claude, installed: Set<String> = setOf("claude", "codex")) =
        SlashCommands.plan(text, agent, place, { name -> agents.firstOrNull { it.id == name } }) { it.id in installed }

    @Test fun whatTheLauncherDoesNotKnowGoesToTheAgent() {
        for (text in listOf("fix the build", "/etc/hosts is wrong", "/no-such-command", "/compact")) assertEquals(text, SlashAction.ForAgent, plan(text))
        assertEquals(SlashAction.ForAgent, plan("/model", agent = null))
    }

    @Test fun signingInAndOutPicksTheAgentNamed() {
        assertEquals(SlashAction.SignIn(claude), plan("/login"))
        assertEquals(SlashAction.SignIn(codex), plan("/LOGIN codex"))
        assertEquals(SlashAction.SignIn(claude), plan("/login with my work account"))
        assertEquals(SlashAction.SignOut(codex), plan("/logout codex", SlashPlace.Home))
        assertTrue(plan("/login codex", installed = setOf("claude")) is SlashAction.Tell)
        assertTrue(plan("/login", agent = null) is SlashAction.Tell)
    }

    @Test fun aSideQuestionWorksMidTaskButNeedsATaskAndAQuestion() {
        assertEquals(SlashAction.Aside("why?"), plan("/btw why?", SlashPlace.WorkingTask))
        assertTrue(plan("/btw why?", SlashPlace.Home) is SlashAction.Refuse)
        assertTrue(plan("/btw") is SlashAction.Refuse)
    }

    @Test fun startingOverWaitsForTheAgent() {
        assertEquals(SlashAction.StartOver, plan("/clear"))
        assertTrue(plan("/clear", SlashPlace.WorkingTask) is SlashAction.Refuse)
        assertTrue(plan("/clear", SlashPlace.Home) is SlashAction.Refuse)
    }

    @Test fun anOptionIsSetForATaskAndOpensTheAgentElsewhere() {
        assertEquals(SlashAction.SetOption("model", "sonnet"), plan("/model sonnet", SlashPlace.WorkingTask))
        assertEquals("Claude answers with the current one", SlashAction.ForAgent, plan("/model"))
        assertEquals(SlashAction.OnScreen(claude, "/model sonnet"), plan(" /model sonnet ", SlashPlace.Home))
    }

    @Test fun commandsNeedingAScreenWaitForTheAgent() {
        val command = "/" + claude.commands.first { it.run == SlashCommand.How.Terminal }.name
        assertEquals(SlashAction.OnScreen(claude, command), plan(command))
        assertEquals(SlashAction.OnScreen(claude, command), plan(command, SlashPlace.Home))
        assertTrue("two copies would write to one conversation", plan(command, SlashPlace.WorkingTask) is SlashAction.Refuse)
    }

    @Test fun anInteractiveSessionStartsWhereItShould() {
        assertEquals(claude.interactive, AgentCatalog.interactive(claude))
        assertEquals(AgentCatalog.fill(claude.interactivePrompt!!, "hi"), AgentCatalog.interactive(claude, "hi"))
        assertEquals(AgentCatalog.inSession(claude, claude.resume!!, "abc"), AgentCatalog.interactive(claude, resume = true, session = "abc"))
        val both = AgentCatalog.interactive(claude, "/model", resume = true, session = "abc")
        assertTrue("$both", "abc" in both && both.any { "/model" in it })
    }
}
