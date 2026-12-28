package dev.sifi11.ditherlauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HoldsTest {
    private var changes = 0
    private val holds = Holds { changes++ }

    @Test fun aReasonShowsUntilEveryHoldForItIsReleased() {
        val one = holds.hold("Terminal", busy = false)
        val two = holds.hold("Terminal", busy = false)
        assertEquals(listOf("Terminal"), holds.reasons.value)
        one.release()
        assertEquals(listOf("Terminal"), holds.reasons.value)
        two.release()
        assertEquals(emptyList<String>(), holds.reasons.value)
        assertEquals("told only when what's shown changes", 2, changes)
    }

    @Test fun releasingTwiceLetsGoOfNothingElse() {
        val closed = holds.hold("Terminal", busy = false)
        holds.hold("Terminal", busy = false)
        closed.release()
        closed.release()
        assertEquals(listOf("Terminal"), holds.reasons.value)
    }

    @Test fun onlySomeHoldsAreBusyOrWorking() {
        val terminal = holds.hold("Terminal", busy = false)
        assertFalse(holds.busy.value || holds.working.value)
        val task = holds.hold("Codex is working", task = true)
        assertTrue(holds.busy.value)
        assertFalse("a task needs nothing else awake", holds.working.value)
        val install = holds.hold("Installing gimp")
        assertTrue(holds.working.value)
        assertEquals(listOf("Terminal", "Codex is working", "Installing gimp"), holds.reasons.value)
        install.release()
        assertTrue(holds.busy.value && !holds.working.value)
        task.release()
        terminal.release()
        assertFalse(holds.busy.value)
    }
}
