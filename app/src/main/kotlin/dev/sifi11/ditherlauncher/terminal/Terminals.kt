package dev.sifi11.ditherlauncher.terminal

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.view.TerminalView
import dev.sifi11.ditherlauncher.Holds
import dev.sifi11.ditherlauncher.Keepalive
import dev.sifi11.ditherlauncher.UiBus
import dev.sifi11.ditherlauncher.UiEvent
import dev.sifi11.ditherlauncher.linux.GuestUser
import dev.sifi11.ditherlauncher.linux.Linux

/** One terminal tab: a shell, or an agent's interactive session, in Ubuntu. */
class TermTab(val id: Int, val label: String, val agentId: String?) {
    lateinit var session: TerminalSession
    var title by mutableStateOf(label)
    var finished by mutableStateOf(false)
    var view: TerminalView? = null
    /** Keeps Ubuntu running until the session ends or the tab is closed, whichever is first. */
    internal var hold: Holds.Hold? = null
}

class Terminals(private val context: Context, private val linux: Linux, private val saver: () -> Boolean) {
    private val main = Handler(Looper.getMainLooper())
    val tabs = mutableStateListOf<TermTab>()
    var current by mutableStateOf<TermTab?>(null)
    private var nextId = 1

    /**
     * Opens a tab. With no [command] it's a login shell. A command runs in a login shell too, which
     * stays open after it ends so its last output can be read.
     */
    fun open(
        command: List<String>? = null,
        cwd: String = GuestUser.Dither.home,
        label: String? = null,
        agentId: String? = null,
        env: Map<String, String> = emptyMap(),
        keepShell: Boolean = true,
    ): TermTab {
        val tab = TermTab(nextId++, label ?: command?.firstOrNull()?.substringAfterLast('/') ?: "Ubuntu", agentId)
        val script = when {
            command == null -> null
            keepShell -> "${shellJoin(command)}; status=\$?; printf '\\n\\e[2m[%s exited with %s. This is a shell; type exit to close the tab.]\\e[0m\\n' ${shellJoin(listOf(tab.label))} \"\$status\"; exec bash -l"
            else -> shellJoin(command)
        }
        val argv = if (script == null) listOf("/bin/bash", "-l") else listOf("/bin/bash", "-lc", script)
        val launch = linux.proot.launch(argv, GuestUser.Dither, cwd, env)
        tab.session = TerminalSession(
            launch.executable,
            linux.paths.base.path,
            launch.argv.toTypedArray(),
            launch.env.map { (k, v) -> "$k=$v" }.toTypedArray(),
            5000,
            Client(tab),
        )
        tabs += tab
        current = tab
        tab.hold = Keepalive.hold("Terminal", busy = false)
        return tab
    }

    /** Opens a tab as [open] does, and brings it on screen from wherever the user is. */
    fun show(
        command: List<String>?, cwd: String = GuestUser.Dither.home, label: String? = null, agentId: String? = null, env: Map<String, String> = emptyMap(),
    ) {
        UiBus.send(UiEvent.ShowTerminal(open(command, cwd, label, agentId, env).id))
    }

    /** Runs a line of shell in a tab of its own, on screen. */
    fun showScript(script: String, label: String) = show(listOf("/bin/bash", "-lc", script), label = label)

    fun close(tab: TermTab) {
        tab.session.finishIfRunning()
        tabs.remove(tab)
        if (current == tab) current = tabs.lastOrNull()
        tab.hold?.release()
    }

    fun get(id: Int) = tabs.firstOrNull { it.id == id }

    /** The proot behind each tab that's still running. */
    fun pids(): List<Int> = tabs.filter { !it.finished }.map { it.session.pid }.filter { it > 1 }

    fun refreshColors() = tabs.forEach { runCatching { it.session.refreshColors() } }

    private inner class Client(private val tab: TermTab) : TerminalSessionClient {
        private var drawn = 0L
        private var waiting = false

        override fun onTextChanged(changedSession: TerminalSession) {
            if (waiting) return
            // What's typed shows at once; output that keeps coming is drawn 20 times a second at most.
            val wait = if (saver()) drawn + SAVER_GAP_MILLIS - SystemClock.uptimeMillis() else 0L
            if (wait <= 0) draw() else {
                waiting = true
                main.postDelayed(::draw, wait)
            }
        }

        private fun draw() {
            waiting = false
            drawn = SystemClock.uptimeMillis()
            tab.view?.onScreenUpdated()
        }

        override fun onTitleChanged(changedSession: TerminalSession) {
            changedSession.title?.takeIf { it.isNotBlank() }?.let { tab.title = it }
        }

        override fun onSessionFinished(finishedSession: TerminalSession) {
            tab.finished = true
            tab.hold?.release()
            tab.view?.onScreenUpdated()
        }

        override fun onCopyTextToClipboard(session: TerminalSession, text: String) {
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Terminal", text))
        }

        override fun onPasteTextFromClipboard(session: TerminalSession?) {
            val clip = context.getSystemService(ClipboardManager::class.java).primaryClip ?: return
            val text = clip.getItemAt(0)?.coerceToText(context)?.toString() ?: return
            session?.emulator?.paste(text)
        }

        override fun onBell(session: TerminalSession) {}
        override fun onColorsChanged(session: TerminalSession) {}
        override fun onTerminalCursorStateChange(state: Boolean) {}
        override fun getTerminalCursorStyle(): Int? = null
        override fun logError(tag: String?, message: String?) {}
        override fun logWarn(tag: String?, message: String?) {}
        override fun logInfo(tag: String?, message: String?) {}
        override fun logDebug(tag: String?, message: String?) {}
        override fun logVerbose(tag: String?, message: String?) {}
        override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) {}
        override fun logStackTrace(tag: String?, e: Exception?) {}
    }

    companion object {
        private const val SAVER_GAP_MILLIS = 50L

        fun shellQuote(s: String) = if (s.isNotEmpty() && s.all { it.isLetterOrDigit() || it in "-_./=:@%+," }) s else "'" + s.replace("'", "'\\''") + "'"
        fun shellJoin(argv: List<String>) = argv.joinToString(" ") { shellQuote(it) }
    }
}
