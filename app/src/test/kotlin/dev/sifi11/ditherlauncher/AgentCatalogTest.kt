package dev.sifi11.ditherlauncher

import dev.sifi11.ditherlauncher.agents.AgentCatalog
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AgentCatalogTest {
    private val agents = AgentCatalog.parse(JSONObject(File("src/main/assets/agents/agents.json").readText()))

    @Test fun everyPromisedAgentIsInTheCatalog() {
        val ids = agents.map { it.id }.toSet()
        for (id in listOf("claude", "pi", "codex", "antigravity", "opencode", "copilot", "cursor", "muse", "grok")) {
            assertTrue("missing $id", id in ids)
        }
        assertEquals("ids are unique", agents.size, ids.size)
    }

    @Test fun everyAgentCanRunATask() {
        for (a in agents) {
            assertTrue("${a.id} oneshot takes the prompt", a.oneshot.any { "{prompt}" in it })
            assertTrue("${a.id} oneshotAuto takes the prompt", a.oneshotAuto.any { "{prompt}" in it })
            assertTrue("${a.id} has an install script", a.install.isNotBlank())
            assertTrue("${a.id} has a binary", a.bin.isNotBlank())
        }
    }

    @Test fun nullFieldsAreAbsentNotTheWordNull() {
        val json = JSONObject("""{"agents":[{"id":"x","name":"X","bin":"x","install":"i","oneshot":["x","{prompt}"],"setup":null,"update":null,"instructionsFile":null}]}""")
        val x = AgentCatalog.parse(json).single()
        assertEquals(null, x.setup)
        assertEquals(null, x.instructionsFile)
        assertEquals("i", x.update)
        for (a in agents) assertTrue("${a.id} setup", a.setup != "null")
    }

    @Test fun fillReplacesOrAppendsThePrompt() {
        assertEquals(listOf("claude", "-p", "hi there"), AgentCatalog.fill(listOf("claude", "-p", "{prompt}"), "hi there"))
        assertEquals(listOf("x", "--q=hi"), AgentCatalog.fill(listOf("x", "--q={prompt}"), "hi"))
        assertEquals(listOf("x", "run", "hi"), AgentCatalog.fill(listOf("x", "run"), "hi"))
    }
}
