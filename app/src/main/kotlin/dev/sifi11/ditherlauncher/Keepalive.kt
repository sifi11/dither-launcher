package dev.sifi11.ditherlauncher

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What needs Ubuntu kept running right now. Whoever does takes a [Hold] while it works and releases
 * it after; [LinuxService] runs while any are held. Busy holds (setup, tasks) also hold a wake lock.
 * Busy holds that aren't a task (setup, installs) also keep terminals and the display from being
 * paused with the screen off ([working]); an agent task only needs its own proot.
 */
object Keepalive : Holds({ LinuxService.update(DitherApp.instance) })

/** The holds themselves. [changed] is called, on whichever thread it was, when [reasons] has changed. */
open class Holds(private val changed: () -> Unit) {
    private val held = LinkedHashSet<Hold>()
    private val _reasons = MutableStateFlow<List<String>>(emptyList())
    /** What the holds are for, to show the user. Several for the same reason show once. */
    val reasons: StateFlow<List<String>> = _reasons.asStateFlow()
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()
    private val _working = MutableStateFlow(false)
    /** Busy with something other than an agent task, which may be using a terminal or the display. */
    val working: StateFlow<Boolean> = _working.asStateFlow()

    /** One thing that needs Ubuntu running, until it's released. */
    inner class Hold internal constructor(internal val reason: String, internal val busy: Boolean, internal val task: Boolean) {
        /** Lets go. Doing so again does nothing. */
        fun release() = change { held.remove(this) }
    }

    /** [task] marks an agent task, which runs in a proot of its own and needs nothing else awake. */
    fun hold(reason: String, busy: Boolean = true, task: Boolean = false): Hold = Hold(reason, busy, task).also { change { held.add(it) } }

    private fun change(block: () -> Unit) {
        val different = synchronized(held) {
            val before = _reasons.value
            block()
            _busy.value = held.any { it.busy }
            _working.value = held.any { it.busy && !it.task }
            _reasons.value = held.map { it.reason }.distinct()
            before != _reasons.value
        }
        if (different) changed()
    }
}
