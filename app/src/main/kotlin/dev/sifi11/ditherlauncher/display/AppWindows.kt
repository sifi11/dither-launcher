package dev.sifi11.ditherlauncher.display

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import dev.sifi11.ditherlauncher.LinuxWindowActivity
import dev.sifi11.ditherlauncher.apps.AppEntry
import dev.sifi11.ditherlauncher.apps.Apps
import dev.sifi11.ditherlauncher.apps.DesktopEntries
import dev.sifi11.ditherlauncher.data.Settings
import dev.sifi11.ditherlauncher.linux.GuestUser
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What one Linux app task shows: the app starting, its window, or why it didn't open. */
sealed interface WindowSlot {
    data class Opening(val label: String, val entry: AppEntry.Linux?, val hints: Set<String>, val since: Long = System.currentTimeMillis()) : WindowSlot
    data class Shown(val windowId: String) : WindowSlot
    data class Failed(val label: String, val message: String) : WindowSlot
}

/**
 * Gives every Linux app window its own Android task, so Linux apps open, switch and close like
 * Android ones, each with its own card in Recents. They all still draw on the one Linux display;
 * the task that comes forward raises its window there and sizes the display to itself.
 *
 * Each task is a [LinuxWindowActivity] started as a new document, keyed by a token in its intent
 * data. A token starts out [WindowSlot.Opening] when the user opens an app, and becomes
 * [WindowSlot.Shown] when a window turns up for it. Windows that appear on their own (a second
 * window, a program an agent started) get a task of their own. Dialogs stay in their window's task.
 */
class AppWindows(
    private val context: Context,
    private val display: Display,
    private val apps: Apps,
    private val settings: Settings,
    private val scope: CoroutineScope,
) {
    private val _slots = MutableStateFlow<Map<String, WindowSlot>>(emptyMap())
    val slots: StateFlow<Map<String, WindowSlot>> = _slots.asStateFlow()
    private var seen = emptySet<String>()

    init {
        // Tasks left in Recents from before the launcher last stopped have no window any more.
        tasks().forEach { (token, task) -> if (token !in _slots.value) runCatching { task.finishAndRemoveTask() } }
        scope.launch { display.windowList.collect(::update) }
        scope.launch {
            display.state.collect { state ->
                if (state is DisplayState.Failed) _slots.update { slots ->
                    slots.mapValues { (_, s) -> if (s is WindowSlot.Opening) WindowSlot.Failed(s.label, state.message) else s }
                }
            }
        }
    }

    fun slot(token: String) = _slots.value[token]

    /** Opens a Linux GUI program in a task of its own; an app that's already open comes forward instead. */
    fun launch(argv: List<String>, cwd: String = GuestUser.Dither.home, label: String, entry: AppEntry.Linux? = null) {
        val command = if (argv.size >= 3 && argv[0].endsWith("bash")) argv.last() else argv.firstOrNull().orEmpty()
        val hints = entry?.let(::hints) ?: setOfNotNull(program(command))
        // Opening an app from the launcher again goes back to it, as with Android apps. A command
        // (`dither gui gimp photo.png`) always runs: it may mean to open something in the app.
        if (entry != null) shownFor(hints)?.let { token ->
            front(token)
            return
        }
        val token = newToken()
        _slots.update { it + (token to WindowSlot.Opening(label, entry, hints)) }
        start(token)
        display.launch(argv, cwd, show = false) { code -> exited(token, code) }
        scope.launch {
            delay(OPEN_TIMEOUT)
            if (slot(token) is WindowSlot.Opening) fail(token, "$label didn't open a window.")
        }
    }

    /** The user closed the task (swiped it from Recents, or the close button): close its window too. */
    fun closed(token: String) {
        val slot = slot(token) ?: return
        _slots.update { it - token }
        if (slot is WindowSlot.Shown) display.close(slot.windowId)
    }

    fun window(id: String): LinuxWindow? = display.windowList.value.firstOrNull { it.id == id }

    /** The app a window belongs to, by its X window class. */
    fun entryFor(window: LinuxWindow): AppEntry.Linux? =
        apps.linuxApps.firstOrNull { matches(hints(it), window.wmClass) }

    private fun update(windows: List<LinuxWindow>) {
        val ids = windows.map { it.id }.toSet()
        // Windows that closed take their tasks with them.
        _slots.value.filter { (_, s) -> s is WindowSlot.Shown && s.windowId !in ids }.keys.forEach { token ->
            _slots.update { it - token }
            finish(token)
        }
        val fresh = windows.filter { it.id !in seen }
        seen = ids
        if (!settings.linuxAppWindows) return
        // Main windows first, so a dialog that turns up with its window knows the window has a task.
        fresh.filter { it.kind == "normal" }.forEach(::place)
        val shown = _slots.value.values.filterIsInstance<WindowSlot.Shown>().map { it.windowId }.toSet()
        fresh.filter { it.kind == "dialog" && (it.parent == null || it.parent !in shown) }.forEach(::place)
    }

    private fun place(window: LinuxWindow) {
        val opening = _slots.value.entries.mapNotNull { (token, s) -> (s as? WindowSlot.Opening)?.let { token to it } }.sortedBy { it.second.since }
        val token = opening.firstOrNull { matches(it.second.hints, window.wmClass) }?.first ?: opening.firstOrNull()?.first
        if (token != null) {
            _slots.update { it + (token to WindowSlot.Shown(window.id)) }
        } else {
            val new = newToken()
            _slots.update { it + (new to WindowSlot.Shown(window.id)) }
            start(new)
        }
    }

    private fun exited(token: String, code: Int) {
        val slot = slot(token) as? WindowSlot.Opening ?: return
        if (code != 0) {
            fail(token, "${slot.label} stopped (exit $code) before opening a window.\n\n${logTail()}".trim())
            return
        }
        // Programs that hand off to one already running (a second Firefox, say) exit at once, and
        // that one comes forward. Anything else that quits without a window says why, rather
        // than its task vanishing as if nothing happened.
        scope.launch {
            delay(4000)
            if (slot(token) !is WindowSlot.Opening) return@launch
            val running = shownFor(slot.hints)
            if (running != null) {
                _slots.update { it - token }
                finish(token)
                front(running)
            } else {
                fail(token, "${slot.label} closed before opening a window.\n\n${logTail()}".trim())
            }
        }
    }

    private fun fail(token: String, message: String) {
        val slot = slot(token) as? WindowSlot.Opening ?: return
        _slots.update { it + (token to WindowSlot.Failed(slot.label, message)) }
    }

    private fun logTail(): String = runCatching {
        display.linuxFile("/home/dither/.cache/dither/gui.log").readLines().takeLast(6).joinToString("\n")
    }.getOrDefault("")

    private fun shownFor(hints: Set<String>): String? = _slots.value.entries.firstOrNull { (_, s) ->
        s is WindowSlot.Shown && window(s.windowId)?.let { matches(hints, it.wmClass) } == true
    }?.key

    private fun start(token: String) {
        val intent = Intent(context, LinuxWindowActivity::class.java)
            .setData(uri(token))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NEW_DOCUMENT or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        runCatching { context.startActivity(intent) }.onFailure { Log.w(TAG, "Couldn't open a task for a Linux window", it) }
    }

    /** Brings a token's task forward, opening it again if it has gone from Recents. */
    fun front(token: String) {
        val task = tasks()[token]
        if (task == null || runCatching { task.moveToFront() }.isFailure) start(token)
    }

    private fun finish(token: String) {
        tasks()[token]?.let { runCatching { it.finishAndRemoveTask() } }
    }

    private fun tasks(): Map<String, ActivityManager.AppTask> =
        context.getSystemService(ActivityManager::class.java).appTasks.mapNotNull { task ->
            val data = runCatching { task.taskInfo.baseIntent.data }.getOrNull()
            if (data?.scheme == SCHEME) data.lastPathSegment?.let { it to task } else null
        }.toMap()

    companion object {
        private const val TAG = "AppWindows"
        const val SCHEME = "dither-window"
        private const val OPEN_TIMEOUT = 90_000L

        fun uri(token: String): Uri = Uri.parse("$SCHEME://task/$token")
        private fun newToken() = UUID.randomUUID().toString().take(12)

        /** Names a program's windows may carry as their X class: its desktop file id and its command. */
        fun hints(entry: AppEntry.Linux): Set<String> = setOfNotNull(
            entry.id.lowercase(),
            entry.id.substringAfterLast('.').lowercase(),
            program(DesktopEntries.command(entry.exec)),
        ).filter { it.length >= 2 }.toSet()

        /** The program a command line runs, past `env` and VAR=value words: "/snap/bin/foo --x" is foo. */
        fun program(command: String): String? = command.removePrefix("exec ").trim().split(Regex("\\s+"))
            .firstOrNull { it.isNotEmpty() && it != "env" && '=' !in it && !it.startsWith("-") }
            ?.substringAfterLast('/')?.lowercase()?.takeIf { it.isNotEmpty() }

        /** Whether an X class like "Navigator.firefox" or "libreoffice.libreoffice-writer" belongs to [hints]. */
        fun matches(hints: Set<String>, wmClass: String): Boolean {
            if (wmClass.isBlank()) return false
            val cls = wmClass.lowercase()
            val parts = cls.split('.')
            return hints.any { h -> h == cls || h in parts || (h.length >= 4 && h in cls) }
        }
    }
}
