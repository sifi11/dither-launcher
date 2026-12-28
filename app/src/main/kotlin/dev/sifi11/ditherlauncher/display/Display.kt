package dev.sifi11.ditherlauncher.display

import android.content.Context
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.util.Log
import dev.sifi11.ditherlauncher.Holds
import dev.sifi11.ditherlauncher.Keepalive
import dev.sifi11.ditherlauncher.UiBus
import dev.sifi11.ditherlauncher.UiEvent
import dev.sifi11.ditherlauncher.apps.AppEntry
import dev.sifi11.ditherlauncher.apps.DesktopEntries
import dev.sifi11.ditherlauncher.linux.GuestUser
import dev.sifi11.ditherlauncher.linux.Linux
import dev.sifi11.ditherlauncher.linux.pidOf
import dev.sifi11.rfb.RfbClient
import dev.sifi11.rfb.RfbListener
import java.io.File
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

sealed interface DisplayState {
    data object Stopped : DisplayState
    data object Starting : DisplayState
    data object Running : DisplayState
    data class Failed(val message: String) : DisplayState
}

/**
 * A window on the Linux display. [kind] is normal, dialog, splash or other; [parent] is the window
 * a dialog belongs to, if it says.
 */
data class LinuxWindow(
    val id: String,
    val title: String,
    val pid: Int = 0,
    val wmClass: String = "",
    val kind: String = "normal",
    val parent: String? = null,
) {
    /** A window that is an app of its own, rather than a dialog over one or a splash screen. */
    val topLevel get() = kind == "normal" || kind == "dialog" && parent == null
}

/**
 * The Linux display: an Xvnc server in Ubuntu with openbox, and our RFB connection to it over a
 * private unix socket. Linux GUI apps draw there; [FramebufferView] shows it.
 */
class Display(private val context: Context, private val linux: Linux, private val scope: CoroutineScope, private val saver: () -> Boolean) {
    private val _state = MutableStateFlow<DisplayState>(DisplayState.Stopped)
    val state: StateFlow<DisplayState> = _state.asStateFlow()

    @Volatile var client: RfbClient? = null
        private set
    /** Whoever draws the framebuffer; set by the view while it's on screen. */
    @Volatile var sink: RfbListener? = null
    private val viewers = HashSet<Any>()
    private var server: Process? = null
    @Volatile private var hold: Holds.Hold? = null
    private var socket: LocalSocket? = null
    private val socketFile get() = File(linux.paths.run, "vnc.sock")
    private val pending = ArrayList<Launch>()
    private var watcher: Process? = null
    /** Programs started on the display, until they exit. */
    private val programs = HashSet<Process>()
    private val programCount = MutableStateFlow(0)
    private val viewed = MutableStateFlow(false)
    private val _windows = MutableStateFlow<List<LinuxWindow>>(emptyList())
    /** The windows open on the display, kept current while it runs. */
    val windowList: StateFlow<List<LinuxWindow>> = _windows.asStateFlow()

    init {
        // An empty display draws nothing, but it keeps the foreground service up, which keeps Android from
        // freezing the launcher. The next app starts it again. An agent may be about to use it, so not while one works.
        scope.launch {
            combine(state, windowList, programCount, viewed, Keepalive.busy) { state, windows, programs, viewed, busy ->
                state == DisplayState.Running && windows.isEmpty() && programs == 0 && !viewed && !busy
            }.distinctUntilChanged().collectLatest { unused ->
                if (!unused) return@collectLatest
                delay(UNUSED_MILLIS)
                if (saver()) stop()
            }
        }
    }

    private class Launch(val argv: List<String>, val cwd: String, val onExit: ((Int) -> Unit)?)

    /**
     * Where the X pointer is, shared by every window's view, and the buttons held down. Xvnc paints
     * the pointer into the picture whenever it isn't where this connection last put it (it starts
     * in the middle of the screen), so each time the pointer moves without us, a pointer event at
     * the same spot follows. Then the pointer only shows where the view draws it: in trackpad mode.
     */
    @Volatile var pointerX = 0
    @Volatile var pointerY = 0
    @Volatile var buttons = 0

    fun sendPointer(mask: Int = buttons) = client?.pointer(pointerX, pointerY, mask)

    /** The pointer's latest shape, for a view that comes forward after the display sent it. */
    class CursorImage(val width: Int, val height: Int, val hotX: Int, val hotY: Int, val argb: IntArray)
    @Volatile var cursor: CursorImage? = null
        private set

    /** Keeps the pointer on a [width]×[height] screen, as X does, and tells X where it is. */
    private fun syncPointer(width: Int, height: Int) {
        pointerX = pointerX.coerceIn(0, (width - 1).coerceAtLeast(0))
        pointerY = pointerY.coerceIn(0, (height - 1).coerceAtLeast(0))
        sendPointer()
    }

    /**
     * Says whether [view] can be seen. While none can, the display isn't asked for pictures: a page
     * that animates in a Linux browser would otherwise be encoded, sent and decoded with the screen off.
     */
    fun viewing(view: Any, visible: Boolean) = synchronized(viewers) {
        if (visible) viewers.add(view) else viewers.remove(view)
        viewed.value = viewers.isNotEmpty()
        client?.setPaused(viewers.isEmpty())
    }

    /** The size to start at, in Linux pixels; the view asks for its own once it's laid out. */
    var startWidth = 720
    var startHeight = 1280
    var dpi = 120

    fun start() {
        if (_state.value == DisplayState.Starting || _state.value == DisplayState.Running) return
        if (!linux.ready) {
            _state.value = DisplayState.Failed("Ubuntu isn't set up yet.")
            return
        }
        _state.value = DisplayState.Starting
        hold = Keepalive.hold("Linux display", busy = false)
        scope.launch(Dispatchers.IO) {
            try {
                val process = linux.guest.start(
                    listOf("/usr/local/lib/dither/display.sh", "${startWidth}x$startHeight", dpi.toString(), if (saver()) "30" else "60"),
                    GuestUser.Dither,
                    env = mapOf("DITHER_DESKTOP_COLOR" to desktopColor),
                )
                server = process
                var ready = false
                val reader = process.inputStream.bufferedReader()
                val tail = ArrayDeque<String>()
                while (!ready) {
                    val line = reader.readLine() ?: break
                    tail.addLast(line)
                    if (tail.size > 8) tail.removeFirst()
                    if (line.contains("::ready::")) ready = true
                }
                if (!ready) throw IllegalStateException(tail.joinToString("\n").ifBlank { "The display didn't start." })
                thread(name = "xvnc-log", isDaemon = true) {
                    runCatching { reader.forEachLine { Log.d("DitherDisplay", it) } }
                    process.waitFor()
                    if (server === process) scope.launch { stopped(null) }
                }
                connect()
                watch()
                _state.value = DisplayState.Running
                val queued = synchronized(pending) { pending.toList().also { pending.clear() } }
                queued.forEach { spawn(it) }
            } catch (e: Exception) {
                Log.w("DitherDisplay", "Display failed", e)
                stopped(e.message ?: "The display stopped.")
            }
        }
    }

    private fun connect() {
        val socket = LocalSocket(LocalSocket.SOCKET_STREAM)
        socket.connect(LocalSocketAddress(socketFile.path, LocalSocketAddress.Namespace.FILESYSTEM))
        this.socket = socket
        val client = RfbClient(socket.inputStream, socket.outputStream, null, object : RfbListener {
            override fun onConnected(width: Int, height: Int, name: String) {
                buttons = 0
                syncPointer(width, height)
                sink?.onConnected(width, height, name)
            }
            override fun onResize(width: Int, height: Int) {
                syncPointer(width, height)
                sink?.onResize(width, height)
            }
            override fun onDamage(x: Int, y: Int, w: Int, h: Int) { sink?.onDamage(x, y, w, h) }
            override fun onFrameEnd() { sink?.onFrameEnd() }
            override fun onCursor(width: Int, height: Int, hotX: Int, hotY: Int, argb: IntArray) {
                cursor = CursorImage(width, height, hotX, hotY, argb)
                sink?.onCursor(width, height, hotX, hotY, argb)
            }
            override fun onCursorPos(x: Int, y: Int) {
                pointerX = x
                pointerY = y
                sendPointer()
                sink?.onCursorPos(x, y)
            }
            override fun onClipboard(text: String) {
                scope.launch {
                    context.getSystemService(android.content.ClipboardManager::class.java)
                        .setPrimaryClip(android.content.ClipData.newPlainText("Linux", text))
                }
            }
            override fun onDisconnected(cause: Throwable?) {
                sink?.onDisconnected(cause)
                if (client != null) scope.launch { stopped(cause?.message) }
            }
        }, onClose = { runCatching { socket.close() } }, local = true)
        synchronized(viewers) {
            this.client = client
            client.setPaused(viewers.isEmpty())
        }
        client.start()
    }

    /**
     * Follows the display's windows through windows.sh, whose stdin also takes focus and close
     * requests: much quicker than starting wmctrl under proot for each.
     */
    private fun watch() {
        val process = linux.guest.start(listOf("/usr/local/lib/dither/windows.sh"), GuestUser.Dither, input = true)
        watcher = process
        thread(name = "x-windows", isDaemon = true) {
            val batch = ArrayList<LinuxWindow>()
            runCatching {
                process.inputStream.bufferedReader().forEachLine { line ->
                    when (line) {
                        "::windows::" -> batch.clear()
                        "::end::" -> _windows.value = batch.toList()
                        else -> parseWindow(line)?.let(batch::add)
                    }
                }
            }
            if (watcher === process) _windows.value = emptyList()
        }
    }

    private fun request(command: String, id: String) {
        val process = watcher
        scope.launch(Dispatchers.IO) {
            val sent = process != null && runCatching {
                process.outputStream.write("$command $id\n".toByteArray())
                process.outputStream.flush()
            }.isSuccess
            if (!sent) linux.guest.run(listOf("wmctrl", "-i", if (command == "close") "-c" else "-a", id))
        }
    }

    private fun stopped(error: String?) {
        watcher?.let(linux.guest::stop)
        watcher = null
        _windows.value = emptyList()
        client = null
        runCatching { socket?.close() }
        socket = null
        server?.let(linux.guest::stop)
        server = null
        hold?.release()
        hold = null
        _state.value = if (error == null) DisplayState.Stopped else DisplayState.Failed(error)
    }

    fun stop() {
        val c = client
        client = null
        c?.close()
        stopped(null)
    }

    /**
     * Runs a GUI program on the display, starting the display first if it isn't running. With
     * [show] the launcher switches to the shared display; [onExit] gets the program's exit code.
     */
    fun launch(argv: List<String>, cwd: String = GuestUser.Dither.home, show: Boolean = true, onExit: ((Int) -> Unit)? = null) {
        if (show) UiBus.send(UiEvent.ShowDisplay)
        val launch = Launch(argv, cwd, onExit)
        if (_state.value == DisplayState.Running) {
            spawn(launch)
        } else {
            synchronized(pending) { pending += launch }
            start()
        }
    }

    fun launch(app: AppEntry.Linux) = launch(command(app))

    private fun spawn(launch: Launch) {
        scope.launch(Dispatchers.IO) {
            val process = linux.guest.start(listOf("/usr/local/lib/dither/gui.sh") + launch.argv, GuestUser.Dither, launch.cwd)
            synchronized(programs) { programs += process; programCount.value = programs.size }
            thread(name = "gui-app", isDaemon = true) {
                runCatching { val b = ByteArray(4096); while (process.inputStream.read(b) >= 0) Unit }
                val code = process.waitFor()
                synchronized(programs) { programs -= process; programCount.value = programs.size }
                launch.onExit?.let { scope.launch { it(code) } }
            }
        }
    }

    /** The proots running the display, its window list and the programs on it, for [dev.sifi11.ditherlauncher.linux.Freezer]. */
    fun pids(): List<Int> = (listOfNotNull(server, watcher) + synchronized(programs) { programs.toList() }).mapNotNull(::pidOf)

    fun windows(): List<LinuxWindow> = if (_state.value == DisplayState.Running) _windows.value else emptyList()

    fun focus(window: LinuxWindow) = focus(window.id)
    fun focus(id: String) = request("focus", id)

    /** Asks the window to close, as its own close button would; the app may ask to save first. */
    fun close(window: LinuxWindow) = close(window.id)
    fun close(id: String) = request("close", id)

    var desktopColor = "#0B0E12"

    /** A file in Ubuntu, as the launcher sees it. */
    fun linuxFile(guestPath: String): File = linux.paths.host(guestPath)

    companion object {
        /** How long the display may sit empty before the battery saver stops it. */
        private const val UNUSED_MILLIS = 120_000L

        fun command(app: AppEntry.Linux) = listOf("/bin/bash", "-lc", "exec " + DesktopEntries.command(app.exec))

        /** One line of windows.sh: id, pid, class, kind, parent and title, tab-separated. */
        fun parseWindow(line: String): LinuxWindow? {
            val parts = line.split('\t', limit = 6)
            if (parts.size < 6 || !parts[0].startsWith("0x")) return null
            return LinuxWindow(
                id = parts[0],
                title = parts[5].ifBlank { "Untitled" },
                pid = parts[1].toIntOrNull() ?: 0,
                wmClass = parts[2].takeIf { it != "N/A" }.orEmpty(),
                kind = parts[3],
                parent = parts[4].takeIf { it.startsWith("0x") },
            )
        }
    }
}
