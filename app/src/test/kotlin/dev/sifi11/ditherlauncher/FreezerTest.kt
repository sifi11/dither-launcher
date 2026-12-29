package dev.sifi11.ditherlauncher

import dev.sifi11.ditherlauncher.linux.Freezer
import dev.sifi11.ditherlauncher.linux.Freezer.Pause
import dev.sifi11.ditherlauncher.linux.Freezer.Proc
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FreezerTest {
    @Test fun readsParentAndTracerFromStatus() {
        val status = "Name:\tbash\nUmask:\t0077\nState:\tS (sleeping)\nTgid:\t812\nPid:\t812\nPPid:\t800\nTracerPid:\t800\nUid:\t10234\n"
        assertEquals(Proc(812, 800, 800), Freezer.Proc.parse(812, status))
        assertEquals(Proc(5, 1, 0), Freezer.Proc.parse(5, "PPid:\t1\nTracerPid:\t0\n"))
        assertNull(Freezer.Proc.parse(5, "Name:\tgone\n"))
    }

    @Test fun findsEverythingInOneProotAndNothingElse() {
        val processes = listOf(
            Proc(100, 1, 0), // the launcher
            Proc(800, 100, 0), // a terminal's proot
            Proc(812, 800, 800), // its bash
            Proc(813, 812, 800), // htop
            Proc(900, 1, 800), // a daemon whose parent left: still traced
            Proc(901, 900, 800),
            Proc(950, 100, 0), // the display's proot
            Proc(951, 950, 950), // Xvnc
        )
        assertEquals(setOf(812, 813, 900, 901), Freezer.members(800, processes).toSet())
        assertEquals(listOf(951), Freezer.members(950, processes))
    }

    @Test fun neverIncludesProotItselfOrInit() {
        val processes = listOf(Proc(1, 0, 0), Proc(800, 1, 0), Proc(801, 800, 800))
        assertEquals(listOf(801), Freezer.members(800, processes))
    }

    @Test fun pausesOnlyWhatNobodyUses() {
        fun wanted(awake: Boolean = true, visible: Boolean = false, working: Boolean = false, busy: Boolean = false, enabled: Boolean = true, saver: Boolean = true) =
            Freezer.wanted(awake, visible, working, busy, enabled, saver)
        // Screen off: everything, even while an agent task works, but not during an install.
        assertEquals(Pause.Everything, wanted(awake = false))
        assertEquals(Pause.Everything, wanted(awake = false, saver = false))
        assertEquals(Pause.Everything, wanted(awake = false, busy = true))
        assertEquals(Pause.Nothing, wanted(awake = false, busy = true, working = true))
        // Battery Saver pauses whatever the setting says. Without it the setting decides.
        assertEquals(Pause.Everything, wanted(awake = false, enabled = false))
        assertEquals(Pause.Nothing, wanted(awake = false, enabled = false, saver = false))
        // Another app in front: the display alone, with Battery Saver on and no agent at work.
        assertEquals(Pause.Display, wanted())
        assertEquals(Pause.Nothing, wanted(busy = true))
        assertEquals(Pause.Nothing, wanted(saver = false))
        assertEquals(Pause.Nothing, wanted(visible = true))
    }

    @Test fun recognisesAiAppsThatShipTheirOwnRuntime() {
        val bins = setOf("t3", "hermes")
        assertTrue(Freezer.runsAgent(listOf("/home/dither/.t3/runtime/versions/0.1.18/t3", "serve"), bins))
        assertTrue(Freezer.runsAgent(listOf("/home/dither/.hermes/installs/3de2/environments/9041/venv/bin/python", "-c", "import sys"), bins))
        // Editing its settings isn't running it.
        assertFalse(Freezer.runsAgent(listOf("vim", "/home/dither/.hermes/config.yaml"), bins))
        assertFalse(Freezer.runsAgent(listOf("/usr/bin/python3", "-c", "import sys"), bins))
    }

    @Test fun recognisesAgentsRunDirectlyOrThroughAnInterpreter() {
        val bins = setOf("claude", "codex", "cursor-agent")
        assertTrue(Freezer.runsAgent(listOf("claude", "--resume"), bins))
        assertTrue(Freezer.runsAgent(listOf("/home/dither/.local/bin/cursor-agent"), bins))
        assertTrue(Freezer.runsAgent(listOf("node", "--no-warnings", "/home/dither/.local/bin/codex", "exec"), bins))
        assertFalse(Freezer.runsAgent(listOf("vim", "claude"), bins))
        assertFalse(Freezer.runsAgent(listOf("node", "server.js"), bins))
        assertFalse(Freezer.runsAgent(listOf("bash"), bins))
        assertFalse(Freezer.runsAgent(emptyList(), bins))
    }
}
