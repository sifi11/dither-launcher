package dev.sifi11.ditherlauncher

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What needs Ubuntu kept running right now. Each holder adds a reason while it works and removes
 * it after; [LinuxService] runs while any are held. Busy reasons (setup, tasks) also hold a wake lock.
 */
object Keepalive {
    private val held = LinkedHashMap<String, Boolean>()
    private val _reasons = MutableStateFlow<List<String>>(emptyList())
    val reasons: StateFlow<List<String>> = _reasons.asStateFlow()
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    fun hold(reason: String, busy: Boolean = true) = change { held[reason] = busy }

    fun release(reason: String) = change { held.remove(reason) }

    private fun change(block: () -> Unit) {
        val before: List<String>
        val after: List<String>
        synchronized(held) {
            before = summary()
            block()
            after = summary()
            _busy.value = held.values.any { it }
        }
        if (before != after) {
            _reasons.value = after
            LinuxService.update(DitherApp.instance)
        }
    }

    private fun summary(): List<String> = held.keys.map { it.substringBefore('#') }.distinct()
}
