package dev.sifi11.ditherlauncher.linux

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.util.Log
import androidx.core.content.ContextCompat
import dev.sifi11.ditherlauncher.Keepalive
import java.io.File
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Pauses the Linux programs nobody is waiting on while the screen is off, and lets them carry on
 * when it comes back on, if Settings asks for it or Android's Battery Saver is on. Android does this
 * itself to an app in the background (the cached app freezer), but the foreground service that keeps an open terminal or the Linux display from being
 * killed also keeps them running: a Linux browser animating a page, `htop`, a dev server's file
 * watcher or a stuck program would burn the battery whenever the phone is awake for anything else,
 * such as music playing, a download or a push message.
 *
 * Only open terminals and the Linux display with its apps are paused, and only once the screen
 * has been off for [GRACE_MILLIS], or [SAVER_GRACE_MILLIS] with Battery Saver on. An agent task runs
 * in a proot of its own, so it keeps working while everything else is paused: the phone
 * then spends its battery on the agent alone, not on a browser left open or the display server behind it. A terminal with an agent running in it is left
 * running too. An install or setup keeps all of Linux running, and starting one wakes everything up
 * again; so does a `dither` command that opens something on the display or in a terminal ([wake]).
 *
 * With Battery Saver on, waking the phone to its lock screen resumes nothing until it's unlocked, and
 * the display with its apps is also paused when the launcher has been out of sight for [GRACE_MILLIS]
 * with the screen on. Terminals aren't: one may be serving a page open in the phone's browser. The display
 * runs on while any agent works, in a task or a terminal, as it may be using it.
 *
 * Under proot every program is traced by proot, and a traced program that is sent SIGSTOP is
 * handed back to proot, which lets it run on. So proot is stopped first and then each of its
 * programs: each one stops for proot to look at it, and stays stopped for as long as proot is.
 * Continuing proot lets them all go again.
 */
class Freezer(
    private val context: Context,
    private val scope: CoroutineScope,
    private val enabled: () -> Boolean,
    private val saver: () -> Boolean,
    /** True while any of the launcher's screens can be seen. */
    private val visible: StateFlow<Boolean>,
    /** The proot processes behind terminals. */
    private val terminals: () -> Collection<Int>,
    /** The proot processes behind the display and the apps on it. */
    private val display: () -> Collection<Int>,
    /** The commands agents are started with, such as `claude`: a terminal running one isn't paused. */
    private val agents: () -> Collection<String> = { emptyList() },
) {
    /** Signals go out from one thread, in order, so a resume can't overtake the pause before it. */
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "linux-freezer").apply { isDaemon = true } }
    /** Paused proots and the programs paused with each. Only touched on [worker]. */
    private val frozen = HashMap<Int, List<Int>>()
    /** The screen is on and, with Battery Saver on, unlocked. */
    private var awake = true
    private var pending: Job? = null
    private val power = context.getSystemService(PowerManager::class.java)
    private val keyguard = context.getSystemService(KeyguardManager::class.java)
    /** Whoever called [wake] has until then, whatever else changes meanwhile. */
    private var wokenUntil = 0L

    fun start() {
        awake = power.isInteractive
        ContextCompat.registerReceiver(
            context,
            object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    awake = when (intent.action) {
                        Intent.ACTION_SCREEN_OFF -> false
                        Intent.ACTION_SCREEN_ON -> !saver() || !keyguard.isKeyguardLocked
                        else -> true // Unlocked.
                    }
                    update()
                }
            },
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_USER_PRESENT)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        // A task starting or ending changes nothing by itself, but an agent's terminal may have finished meanwhile.
        scope.launch { Keepalive.busy.collect { update() } }
        scope.launch { Keepalive.working.collect { update() } }
        scope.launch {
            visible.collect { seen ->
                // On screen means unlocked, should Android not have said so.
                if (seen && power.isInteractive) awake = true
                update()
            }
        }
    }

    /** Battery Saver went on or off, which decides whether the lock screen counts as awake. Call on the main thread. */
    fun saverChanged() {
        awake = power.isInteractive && (visible.value || !saver() || !keyguard.isKeyguardLocked)
        update()
    }

    private fun wanted(): Pause =
        wanted(awake, visible.value, Keepalive.working.value, Keepalive.busy.value, enabled(), saver())

    /** Pauses or resumes to match the screen, what's busy and the settings. Call on the main thread. */
    fun update() {
        pending?.cancel()
        pending = null
        val now = wanted()
        if (now == Pause.Nothing) {
            worker.execute { thaw() }
            return
        }
        if (now == Pause.Display) {
            // Terminals paused with the screen off carry on; the display needn't start only to be paused again.
            val keep = display().toSet()
            worker.execute { thaw(keep) }
        }
        pending = scope.launch {
            val grace = if (now == Pause.Everything && saver()) SAVER_GRACE_MILLIS else GRACE_MILLIS
            delay(maxOf(grace, wokenUntil - SystemClock.uptimeMillis()))
            val still = wanted()
            if (still == Pause.Nothing) return@launch
            val shells = terminals().filter { it > 1 }
            val apps = display().filter { it > 1 }
            val bins = agents().toSet()
            worker.execute {
                if (still == Pause.Everything) freeze(shells + apps, bins)
                else if (!anyAgent(shells, bins)) freeze(apps, bins)
            }
        }
    }

    private fun anyAgent(roots: List<Int>, bins: Set<String>): Boolean {
        if (roots.isEmpty()) return false
        val processes = Proc.all()
        return roots.any { root -> members(root, processes).any { runsAgent(Proc.cmdline(it), bins) } }
    }

    /**
     * Lets everything run again for now, such as when an agent working with the screen off opens a
     * Linux app or a terminal, and pauses it again once nothing has asked for [GRACE_MILLIS].
     * Safe from any thread.
     */
    fun wake() {
        worker.execute { thaw() }
        scope.launch(Dispatchers.Main) {
            wokenUntil = SystemClock.uptimeMillis() + GRACE_MILLIS
            update()
        }
    }

    private fun freeze(pids: List<Int>, bins: Set<String>) {
        val candidates = pids.filter { it !in frozen }
        if (candidates.isEmpty()) return
        val before = Proc.all()
        val todo = candidates
            .filter { root -> members(root, before).none { runsAgent(Proc.cmdline(it), bins) } }
            .filter { signal(it, OsConstants.SIGSTOP) }
        if (todo.isEmpty()) return
        // Read again after proot has stopped, so nothing it starts can slip past.
        val processes = Proc.all()
        for (root in todo) {
            val members = members(root, processes)
            members.forEach { signal(it, OsConstants.SIGSTOP) }
            frozen[root] = members
        }
        Log.i(TAG, "Paused ${frozen.size} Linux sessions while nobody is using them; ${candidates.size - todo.size} left running for an agent")
    }

    /** Resumes everything paused, except the proots in [keep]. */
    private fun thaw(keep: Set<Int> = emptySet()) {
        val was = frozen.filterKeys { it !in keep }
        if (was.isEmpty()) return
        frozen.keys.removeAll(was.keys)
        was.keys.forEach { signal(it, OsConstants.SIGCONT) }
        // proot lets its programs go on its own. Should one stay stopped anyway, it's sent on its way.
        Thread.sleep(250)
        was.values.flatten().filter { Proc.state(it) == 'T' }.forEach { signal(it, OsConstants.SIGCONT) }
        Log.i(TAG, "Resumed ${was.size} Linux sessions")
    }

    private fun signal(pid: Int, signal: Int): Boolean = runCatching { Os.kill(pid, signal) }.isSuccess

    enum class Pause { Nothing, Display, Everything }

    /** A process as /proc tells it: its parent, and the process tracing it (0 for none). */
    data class Proc(val pid: Int, val parent: Int, val tracer: Int) {
        companion object {
            fun all(): List<Proc> = File("/proc").listFiles().orEmpty().mapNotNull { dir ->
                val pid = dir.name.toIntOrNull() ?: return@mapNotNull null
                runCatching { parse(pid, File(dir, "status").readText()) }.getOrNull()
            }

            fun parse(pid: Int, status: String): Proc? {
                fun field(name: String) = status.lineSequence().firstOrNull { it.startsWith("$name:") }?.substringAfter(':')?.trim()?.toIntOrNull()
                return Proc(pid, field("PPid") ?: return null, field("TracerPid") ?: 0)
            }

            /** The command line, as the program inside proot was started: proot keeps its argv. */
            fun cmdline(pid: Int): List<String> =
                runCatching { File("/proc/$pid/cmdline").readText().split('\u0000').filter { it.isNotEmpty() } }.getOrDefault(emptyList())

            /** The state letter from /proc/<pid>/stat, after the command name, which may hold spaces and brackets. */
            fun state(pid: Int): Char? = runCatching { File("/proc/$pid/stat").readText().substringAfterLast(')').trim().firstOrNull() }.getOrNull()
        }
    }

    companion object {
        private const val TAG = "DitherFreezer"
        const val GRACE_MILLIS = 60_000L
        const val SAVER_GRACE_MILLIS = 15_000L

        /**
         * What should be paused, once the grace is over. [working] is an install or setup, [busy] that or an agent task.
         * [saver] pauses whether or not it's [enabled].
         */
        fun wanted(awake: Boolean, visible: Boolean, working: Boolean, busy: Boolean, enabled: Boolean, saver: Boolean): Pause = when {
            working -> Pause.Nothing
            !awake -> if (enabled || saver) Pause.Everything else Pause.Nothing
            saver && !visible && !busy -> Pause.Display
            else -> Pause.Nothing
        }

        /** Programs that run a script named after them, as `node ~/.local/bin/codex` does. */
        private val interpreters = setOf("node", "nodejs", "bun", "deno", "python", "python3")

        /** True if [argv] is one of the agents in [bins], run directly, through an interpreter or from its own folder. */
        fun runsAgent(argv: List<String>, bins: Set<String>): Boolean {
            val path = argv.firstOrNull() ?: return false
            val program = path.substringAfterLast('/')
            if (program in bins) return true
            // Hermes runs on a Python of its own, and only its folder, ~/.hermes, says whose it is.
            if (bins.any { "/.$it/" in path }) return true
            if (program !in interpreters) return false
            val script = argv.drop(1).firstOrNull { !it.startsWith("-") }?.substringAfterLast('/') ?: return false
            return script in bins
        }

        /**
         * Everything running in the proot [root]: what it traces, which is every program in it even
         * after its parent has gone, and anything descended from those or from proot itself.
         */
        fun members(root: Int, processes: List<Proc>): List<Int> {
            val children = processes.groupBy { it.parent }
            val found = LinkedHashSet<Int>()
            val todo = ArrayDeque<Int>()
            processes.filter { it.tracer == root }.forEach { todo += it.pid }
            todo += children[root].orEmpty().map { it.pid }
            while (todo.isNotEmpty()) {
                val pid = todo.removeFirst()
                if (pid == root || pid <= 1 || !found.add(pid)) continue
                todo += children[pid].orEmpty().map { it.pid }
            }
            return found.toList()
        }
    }
}
