package dev.sifi11.ditherlauncher.linux

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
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
import kotlinx.coroutines.launch

/**
 * Pauses the Linux programs nobody is waiting on while the screen is off, and lets them carry on
 * when it comes back on. Android does this itself to an app in the background (the cached app
 * freezer), but the foreground service that keeps an open terminal or the Linux display from being
 * killed also keeps them running: a Linux browser animating a page, `htop`, a dev server's file
 * watcher or a stuck program would burn the battery whenever the phone is awake for anything else,
 * such as music playing, a download or a push message.
 *
 * Only open terminals and the Linux display with its apps are paused, and only once the screen
 * has been off for [GRACE_MILLIS]. An agent task runs in a proot of its own, so it keeps working
 * while everything else is paused: the phone then spends its battery on the agent alone, not on a
 * browser left open or the display server behind it. A terminal with an agent running in it is left
 * running too. An install or setup keeps all of Linux running, and starting one wakes everything up
 * again; so does a `dither` command that opens something on the display or in a terminal ([wake]).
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
    /** The proot processes that may be paused: terminals and the display's. */
    private val roots: () -> Collection<Int>,
    /** The commands agents are started with, such as `claude`: a terminal running one isn't paused. */
    private val agents: () -> Collection<String> = { emptyList() },
) {
    /** Signals go out from one thread, in order, so a resume can't overtake the pause before it. */
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "linux-freezer").apply { isDaemon = true } }
    /** Paused proots and the programs paused with each. Only touched on [worker]. */
    private val frozen = HashMap<Int, List<Int>>()
    private var screenOn = true
    private var pending: Job? = null

    fun start() {
        screenOn = context.getSystemService(PowerManager::class.java).isInteractive
        ContextCompat.registerReceiver(
            context,
            object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    screenOn = intent.action == Intent.ACTION_SCREEN_ON
                    update()
                }
            },
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        // A task starting or ending changes nothing by itself, but an agent's terminal may have finished meanwhile.
        scope.launch { Keepalive.busy.collect { update() } }
        scope.launch { Keepalive.working.collect { update() } }
    }

    /** Pauses or resumes to match the screen, what's busy and the setting. Call on the main thread. */
    fun update() {
        pending?.cancel()
        pending = null
        if (screenOn || Keepalive.working.value || !enabled()) {
            worker.execute(::thaw)
            return
        }
        pending = scope.launch {
            delay(GRACE_MILLIS)
            if (screenOn || Keepalive.working.value || !enabled()) return@launch
            val pids = roots().filter { it > 1 }
            val bins = agents().toSet()
            worker.execute { freeze(pids, bins) }
        }
    }

    /**
     * Lets everything run again for now, such as when an agent working with the screen off opens a
     * Linux app or a terminal, and pauses it again once nothing has asked for [GRACE_MILLIS].
     * Safe from any thread.
     */
    fun wake() {
        worker.execute(::thaw)
        scope.launch(Dispatchers.Main) { update() }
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
        Log.i(TAG, "Paused ${frozen.size} Linux sessions while the screen is off; ${candidates.size - todo.size} left running for an agent")
    }

    private fun thaw() {
        if (frozen.isEmpty()) return
        val was = HashMap(frozen)
        frozen.clear()
        was.keys.forEach { signal(it, OsConstants.SIGCONT) }
        // proot lets its programs go on its own. Should one stay stopped anyway, it's sent on its way.
        Thread.sleep(250)
        was.values.flatten().filter { Proc.state(it) == 'T' }.forEach { signal(it, OsConstants.SIGCONT) }
        Log.i(TAG, "Resumed ${was.size} Linux sessions")
    }

    private fun signal(pid: Int, signal: Int): Boolean = runCatching { Os.kill(pid, signal) }.isSuccess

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

        /** Programs that run a script named after them, as `node ~/.local/bin/codex` does. */
        private val interpreters = setOf("node", "nodejs", "bun", "deno", "python", "python3")

        /** True if [argv] is one of the agents in [bins], run directly or through an interpreter. */
        fun runsAgent(argv: List<String>, bins: Set<String>): Boolean {
            val program = argv.firstOrNull()?.substringAfterLast('/') ?: return false
            if (program in bins) return true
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
