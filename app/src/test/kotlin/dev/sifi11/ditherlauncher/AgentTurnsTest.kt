package dev.sifi11.ditherlauncher

import dev.sifi11.ditherlauncher.agents.AgentCatalog
import dev.sifi11.ditherlauncher.agents.AgentSpec
import dev.sifi11.ditherlauncher.agents.AgentTurns
import dev.sifi11.ditherlauncher.agents.Ask
import dev.sifi11.ditherlauncher.agents.Part
import dev.sifi11.ditherlauncher.agents.Progress
import dev.sifi11.ditherlauncher.agents.Turn
import dev.sifi11.ditherlauncher.agents.TurnResult
import dev.sifi11.ditherlauncher.linux.GuestResult
import dev.sifi11.ditherlauncher.linux.GuestRunner
import dev.sifi11.ditherlauncher.linux.GuestUser
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentTurnsTest {
    private val agents = AgentCatalog.parse(JSONObject(File("src/main/assets/agents/agents.json").readText())).associateBy { it.id }
    private val claude = agents.getValue("claude")
    private val muse = agents.getValue("muse")
    private val openCode = agents.getValue("opencode")
    private val recorded = File("src/test/resources/streams/claude-tool.jsonl").readText()

    private class Call(val command: List<String>, val cwd: String, val env: Map<String, String>)

    /** Stands in for Ubuntu: notes each command, and does what the script for that call says. */
    private class FakeGuest(private vararg val scripts: suspend (print: (String) -> Unit) -> Int) : GuestRunner {
        val calls = mutableListOf<Call>()

        override suspend fun run(
            command: List<String>, user: GuestUser, cwd: String, env: Map<String, String>, keep: Int, onText: (String) -> Unit,
        ): GuestResult {
            assertEquals("agents never run as root", GuestUser.Dither, user)
            calls += Call(command, cwd, env)
            return GuestResult(scripts[calls.size - 1](onText), "")
        }
    }

    private fun says(text: String, exit: Int = 0): suspend ((String) -> Unit) -> Int = { print -> print(text); exit }

    private fun ask(
        kind: Ask.Kind = Ask.Kind.Start, prompt: String = "hi", session: String? = null, auto: Boolean = false,
        options: Map<String, String> = emptyMap(), earlier: List<Turn> = emptyList(),
    ) = Ask(kind, prompt, task = "t1", folder = "/home/dither/tasks/x", session = session, auto = auto, options = options, earlier = earlier)

    private fun take(guest: FakeGuest, spec: AgentSpec, ask: Ask): TurnResult =
        runBlocking { withTimeout(5_000) { AgentTurns(guest) { show -> show() }.take(spec, ask) {} } }

    private fun commandFor(spec: AgentSpec, ask: Ask): List<String> =
        FakeGuest(says("ok")).also { take(it, spec, ask) }.calls.single().command

    @Test fun aNewTaskRunsInItsFolderWithTheAgentsEnvironment() {
        val guest = FakeGuest(says("{}"))
        take(guest, openCode, ask())
        val call = guest.calls.single()
        assertEquals(listOf("/usr/local/lib/dither/run.sh", "opencode", "run", "--format", "json", "--thinking", "--", "hi"), call.command)
        assertEquals("/home/dither/tasks/x", call.cwd)
        assertEquals(mapOf("OPENCODE_DISABLE_AUTOUPDATE" to "true", "DITHER_TASK" to "t1", "CI" to "1", "NO_COLOR" to "1"), call.env)
    }

    @Test fun onlyAnAutomaticTurnMayActWithoutAsking() {
        assertFalse("bypassPermissions" in commandFor(claude, ask()))
        assertTrue("bypassPermissions" in commandFor(claude, ask(auto = true)))
        assertFalse("bypassPermissions" in commandFor(claude, ask(Ask.Kind.Reply)))
        assertTrue("bypassPermissions" in commandFor(claude, ask(Ask.Kind.Reply, auto = true)))
    }

    @Test fun aReplyGoesBackToItsOwnSession() {
        val named = commandFor(claude, ask(Ask.Kind.Reply, session = "abc"))
        assertEquals("abc", named[named.indexOf("--resume") + 1])
        assertFalse("--continue" in named)
        assertTrue("without an id, the folder's latest", "--continue" in commandFor(claude, ask(Ask.Kind.Reply)))
        assertFalse("a new conversation ignores the old id", "abc" in commandFor(claude, ask(session = "abc")))
    }

    @Test fun anAgentThatCannotResumeIsToldTheConversation() {
        val command = commandFor(muse, ask(Ask.Kind.Reply, "and now?", earlier = listOf(Turn("first", "one", 0))))
        assertEquals(listOf("/usr/local/lib/dither/run.sh", "muse", "exec", "--disable-sandbox", "--"), command.dropLast(1))
        assertEquals(
            "This continues an earlier conversation in this folder:\n\nUser: first\n\nYou: one\n\nNow the user says:\n\nand now?", command.last(),
        )
        assertEquals("agents that can aren't", "hi", commandFor(claude, ask(Ask.Kind.Reply, earlier = listOf(Turn("first", "one", 0)))).last())
    }

    @Test fun optionsBecomeFlagsBeforeThePrompt() {
        val command = commandFor(claude, ask(prompt = "--model x", options = mapOf("model" to "opus", "effort" to "high", "unknown" to "y")))
        assertEquals(listOf("--", "--model x"), command.takeLast(2))
        assertEquals("opus", command[command.indexOf("--model") + 1])
        assertEquals("high", command[command.indexOf("--effort") + 1])
        assertFalse("y" in command)
    }

    @Test fun anAsideAsksACopyOfTheSession() {
        val command = commandFor(claude, ask(Ask.Kind.Aside, "why?", session = "abc"))
        assertEquals("abc", command[command.indexOf("--resume") + 1])
        assertTrue("--fork-session" in command && "stream-json" in command)
        assertEquals("why?", command.last())
    }

    @Test fun theResultHasWhatTheAgentSaid() {
        val result = take(FakeGuest(says(recorded)), claude, ask())
        assertEquals(0, result.exit)
        assertEquals("The command printed `hi`, and 17 × 23 = **391**.", result.answer)
        assertEquals(listOf(Part.Kind.Tool, Part.Kind.Text), result.parts.map { it.kind })
        assertEquals("056a1778-e912-46ab-ad11-9f08b84fec6a", result.session)
    }

    @Test fun progressShowsBeforeTheTurnEnds() = runBlocking {
        val seen = CompletableDeferred<Progress>()
        // The agent only finishes once its first words have been shown.
        val guest = FakeGuest({ print -> print(recorded); seen.await(); 0 })
        withTimeout(5_000) { AgentTurns(guest) { show -> show() }.take(claude, ask()) { seen.complete(it) } }
        assertEquals("056a1778-e912-46ab-ad11-9f08b84fec6a", seen.await().session)
        assertTrue(seen.await().parts.isNotEmpty())
    }

    @Test fun nothingIsShownWhileThePaceHoldsItBackButNothingIsLost() = runBlocking {
        var shown = 0
        val result = withTimeout(5_000) { AgentTurns(FakeGuest(says(recorded))) { awaitCancellation() }.take(claude, ask()) { shown++ } }
        assertEquals(0, shown)
        assertEquals("The command printed `hi`, and 17 × 23 = **391**.", result.answer)
    }

    @Test fun anAgentThatDoesNotKnowTheStreamingFlagsIsAskedForPlainText() {
        val guest = FakeGuest(says("error: unknown option '--verbose'", exit = 1), says("Hello"))
        val result = take(guest, claude, ask())
        assertEquals(2, guest.calls.size)
        assertTrue("stream-json" in guest.calls[0].command)
        assertFalse("stream-json" in guest.calls[1].command)
        assertEquals("Hello", result.answer)
        assertEquals(0, result.exit)
    }

    @Test fun otherFailuresAreNotTriedAgain() {
        val broken = FakeGuest(says("Not logged in", exit = 1))
        val result = take(broken, claude, ask())
        assertEquals(1, broken.calls.size)
        assertEquals(1, result.exit)
        assertEquals("Not logged in", result.answer)
        // It understood the flags and may have acted, whatever it then says.
        val acted = FakeGuest(says(recorded + "\nunknown option\n", exit = 1))
        take(acted, claude, ask())
        assertEquals(1, acted.calls.size)
    }

    @Test fun aStoppedTurnKeepsWhatWasSaid() = runBlocking {
        val talking = CompletableDeferred<Unit>()
        var killed = false
        val guest = FakeGuest({ print ->
            print("Half an ans")
            talking.complete(Unit)
            try { awaitCancellation() } finally { killed = true }
        })
        val result = CompletableDeferred<TurnResult>()
        val job = launch { result.complete(AgentTurns(guest) { show -> show() }.take(muse, ask()) {}) }
        withTimeout(5_000) {
            talking.await()
            job.cancel()
            job.join()
        }
        assertTrue(killed)
        val stopped = result.await()
        assertTrue(stopped.stopped)
        assertEquals("Half an ans\n\nStopped.", stopped.answer)
        assertEquals("the exit code already says it stopped", listOf(Part(Part.Kind.Text, "Half an ans")), stopped.parts)
    }

    @Test fun aTurnThatCouldNotRunSaysWhy() {
        val result = take(FakeGuest({ throw IOException("No space left") }), claude, ask())
        assertEquals(-1, result.exit)
        assertEquals("No space left", result.answer)
        assertEquals(listOf(Part(Part.Kind.Text, "No space left")), result.parts)
    }

    @Test fun whatATurnCostIsPassedOn() {
        val result = take(
            FakeGuest(says(
                """{"type":"system","subtype":"init","apiKeySource":"ANTHROPIC_API_KEY"}""" + "\n" +
                    """{"type":"result","result":"ok","model_usage_since_last_result":{"m":{"costUSD":0.25}}}""",
            )),
            claude, ask(),
        )
        assertEquals(0.25, result.cost!!, 1e-9)
        assertTrue(result.payAsYouGo)
    }
}
