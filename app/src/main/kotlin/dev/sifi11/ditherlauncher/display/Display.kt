package dev.sifi11.ditherlauncher.display

import android.content.Context
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.util.Log
import dev.sifi11.ditherlauncher.Keepalive
import dev.sifi11.ditherlauncher.UiBus
import dev.sifi11.ditherlauncher.UiEvent
import dev.sifi11.ditherlauncher.apps.AppEntry
import dev.sifi11.ditherlauncher.apps.DesktopEntries
import dev.sifi11.ditherlauncher.linux.GuestUser
import dev.sifi11.ditherlauncher.linux.Linux
import dev.sifi11.rfb.RfbClient
import dev.sifi11.rfb.RfbListener
import java.io.File
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface DisplayState {
    data object Stopped : DisplayState
    data object Starting : DisplayState
    data object Running : DisplayState
    data class Failed(val message: String) : DisplayState
}

class LinuxWindow(val id: String, val title: String)

/**
 * The Linux display: an Xvnc server in Ubuntu with openbox, and our RFB connection to it over a
 * private unix socket. Linux GUI apps draw there; [FramebufferView] shows it.
 */
class Display(private val context: Context, private val linux: Linux, private val scope: CoroutineScope) {
    private val _state = MutableStateFlow<DisplayState>(DisplayState.Stopped)
    val state: StateFlow<DisplayState> = _state.asStateFlow()

    @Volatile var client: RfbClient? = null
        private set
    /** Whoever draws the framebuffer; set by the view while it's on screen. */
    @Volatile var sink: RfbListener? = null
    private var server: Process? = null
    private var socket: LocalSocket? = null
    private val socketFile get() = File(linux.paths.run, "vnc.sock")
    private val pending = ArrayList<Pair<List<String>, String>>()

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
        Keepalive.hold("Linux display#display", busy = false)
        scope.launch(Dispatchers.IO) {
            try {
                val process = linux.guest.start(
                    listOf("/usr/local/lib/dither/display.sh", "${startWidth}x$startHeight", dpi.toString()),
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
                _state.value = DisplayState.Running
                val queued = synchronized(pending) { pending.toList().also { pending.clear() } }
                queued.forEach { (argv, cwd) -> spawn(argv, cwd) }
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
            override fun onConnected(width: Int, height: Int, name: String) { sink?.onConnected(width, height, name) }
            override fun onResize(width: Int, height: Int) { sink?.onResize(width, height) }
            override fun onDamage(x: Int, y: Int, w: Int, h: Int) { sink?.onDamage(x, y, w, h) }
            override fun onFrameEnd() { sink?.onFrameEnd() }
            override fun onCursor(width: Int, height: Int, hotX: Int, hotY: Int, argb: IntArray) { sink?.onCursor(width, height, hotX, hotY, argb) }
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
        }, onClose = { runCatching { socket.close() } })
        this.client = client
        client.start()
    }

    private fun stopped(error: String?) {
        client = null
        runCatching { socket?.close() }
        socket = null
        server?.destroyForcibly()
        server = null
        Keepalive.release("Linux display#display")
        _state.value = if (error == null) DisplayState.Stopped else DisplayState.Failed(error)
    }

    fun stop() {
        val c = client
        client = null
        c?.close()
        stopped(null)
    }

    /** Runs a GUI program on the display, starting the display first if it isn't running. */
    fun launch(argv: List<String>, cwd: String = GuestUser.Dither.home) {
        UiBus.send(UiEvent.ShowDisplay)
        if (_state.value == DisplayState.Running) {
            spawn(argv, cwd)
        } else {
            synchronized(pending) { pending += argv to cwd }
            start()
        }
    }

    fun launch(app: AppEntry.Linux) = launch(listOf("/bin/bash", "-lc", "exec " + DesktopEntries.command(app.exec)))

    private fun spawn(argv: List<String>, cwd: String) {
        scope.launch(Dispatchers.IO) {
            val process = linux.guest.start(listOf("/usr/local/lib/dither/gui.sh") + argv, GuestUser.Dither, cwd)
            thread(name = "gui-app", isDaemon = true) {
                runCatching { val b = ByteArray(4096); while (process.inputStream.read(b) >= 0) Unit }
                process.waitFor()
            }
        }
    }

    suspend fun windows(): List<LinuxWindow> = withContext(Dispatchers.IO) {
        if (_state.value != DisplayState.Running) return@withContext emptyList()
        val result = linux.guest.run(listOf("wmctrl", "-l"))
        result.output.lines().mapNotNull { line ->
            val parts = line.trim().split(Regex("\\s+"), limit = 4)
            if (parts.size < 3) null else LinuxWindow(parts[0], parts.getOrElse(3) { "" }.ifBlank { "Untitled" })
        }
    }

    fun focus(window: LinuxWindow) = scope.launch(Dispatchers.IO) { linux.guest.run(listOf("wmctrl", "-i", "-a", window.id)) }

    fun close(window: LinuxWindow) = scope.launch(Dispatchers.IO) { linux.guest.run(listOf("wmctrl", "-i", "-c", window.id)) }

    var desktopColor = "#0B0E12"
}
