package dev.sifi11.ditherlauncher

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What needs Ubuntu kept running right now. Each holder adds a reason while it works and removes
 * it after; [LinuxService] runs while any are held. Busy reasons (setup, tasks) also hold a wake lock.
 * Busy reasons that aren't a task (setup, installs) also keep terminals and the display from being
 * paused with the screen off ([working]); an agent task only needs its own proot.
 */
object Keepalive {
    private class Hold(val busy: Boolean, val task: Boolean)

    private val held = LinkedHashMap<String, Hold>()
    private val _reasons = MutableStateFlow<List<String>>(emptyList())
    val reasons: StateFlow<List<String>> = _reasons.asStateFlow()
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()
    private val _working = MutableStateFlow(false)
    /** Busy with something other than an agent task, which may be using a terminal or the display. */
    val working: StateFlow<Boolean> = _working.asStateFlow()

    /** [task] marks an agent task, which runs in a proot of its own and needs nothing else awake. */
    fun hold(reason: String, busy: Boolean = true, task: Boolean = false) = change { held[reason] = Hold(busy, task) }

    fun release(reason: String) = change { held.remove(reason) }

    private fun change(block: () -> Unit) {
        val before: List<String>
        val after: List<String>
        synchronized(held) {
            before = summary()
            block()
            after = summary()
            _busy.value = held.values.any { it.busy }
            _working.value = held.values.any { it.busy && !it.task }
        }
        if (before != after) {
            _reasons.value = after
            LinuxService.update(DitherApp.instance)
        }
    }

    private fun summary(): List<String> = held.keys.map { it.substringBefore('#') }.distinct()
}
