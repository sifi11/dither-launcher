package dev.sifi11.ditherlauncher.apps

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import dev.sifi11.ditherlauncher.UiBus
import dev.sifi11.ditherlauncher.UiEvent
import dev.sifi11.ditherlauncher.linux.GuestFs
import dev.sifi11.ditherlauncher.linux.GuestUser
import dev.sifi11.ditherlauncher.linux.Linux
import dev.sifi11.ditherlauncher.linux.plainText
import dev.sifi11.ditherlauncher.terminal.Terminals
import java.net.InetSocketAddress
import java.net.Socket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * An AI program with an interface of its own, which never takes tasks from the prompt. Each has an
 * official Android app too, which suits a phone better, so that is recommended before installing it here.
 */
class AiApp(
    val id: String,
    val name: String,
    val vendor: String,
    val summary: String,
    val homepage: String,
    /** The command it installs in ~/.local/bin, and is started with. */
    val bin: String,
    /** What to run in a terminal to open it. */
    val command: List<String>,
    val install: String,
    val update: String,
    val uninstall: String,
    /** What it takes in Ubuntu once installed. */
    val size: String,
    /** The Android app's package on Google Play. */
    val phonePackage: String,
    /** What the Android app needs before it's any use, for whoever is choosing. */
    val phoneNote: String,
    /** The port its web page is on, if that's where it's used rather than in the terminal. */
    val port: Int? = null,
    /** Prints a link that connects the Android app to the copy running here; null when it takes more than that. */
    val pair: List<String>? = null,
    /** How to connect the Android app by hand. */
    val phoneHelp: String,
) {
    val playUrl get() = "https://play.google.com/store/apps/details?id=$phonePackage"
}

/** The AI apps on the Download page: installs them, opens them and connects their Android apps. */
class AiApps(
    private val context: Context,
    private val linux: Linux,
    private val store: LinuxStore,
    private val terminals: Terminals,
    private val scope: CoroutineScope,
    private val openLink: (String) -> Unit,
) {
    private val fs = GuestFs(linux.paths)
    /** Being started or connected, so a second tap doesn't do it twice. */
    private val opening = HashSet<String>()

    fun status(app: AiApp): PackageStatus = store.status[app.id] ?: PackageStatus.Absent

    /** Looks at Ubuntu's files to see which are installed. A failure stays until it's tried again. */
    fun refresh() {
        if (!linux.ready) return
        AiCatalog.all.forEach { app ->
            val known = store.status[app.id]
            if (known is PackageStatus.Working) return@forEach
            store.status[app.id] = when {
                fs.which(app.bin) != null -> PackageStatus.Installed
                known is PackageStatus.Failed -> known
                else -> PackageStatus.Absent
            }
        }
    }

    fun install(app: AiApp) = store.runAsUser(app.id, app.name, app.install)
    fun update(app: AiApp) = store.runAsUser(app.id, app.name, app.update)
    fun uninstall(app: AiApp) = store.runAsUser(app.id, app.name, app.uninstall, removing = true)

    /** Opens it in a terminal, or for one with a web page, starts it there if need be and opens the page. */
    fun open(app: AiApp) {
        if (app.port == null) {
            start(app)
            return
        }
        once(app) {
            val page = "http://127.0.0.1:${app.port}"
            // A browser that has been here before is still signed in.
            if (listening(app.port)) return@once openLink(page)
            if (!startServer(app)) return@once
            openLink(pairingLinks(app)?.page ?: page)
        }
    }

    /** Connects the Android app to the copy in Ubuntu, starting that first if need be. */
    fun connectPhone(app: AiApp) {
        if (app.pair == null || app.port == null) {
            openLink(app.phoneHelp)
            return
        }
        once(app) {
            if (!listening(app.port) && !startServer(app)) return@once
            val links = pairingLinks(app)
            if (links == null) {
                UiBus.send(UiEvent.Toast("Couldn't get a pairing link from ${app.name}"))
                return@once
            }
            // In case the app opens without taking the link in.
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Pairing link", links.page))
            UiBus.send(UiEvent.Toast("Pairing link copied. Paste it if ${app.name} asks for one; it works for 5 minutes."))
            openLink(links.app)
        }
    }

    private fun once(app: AiApp, work: suspend () -> Unit) {
        if (!opening.add(app.id)) return
        scope.launch {
            try {
                work()
            } finally {
                opening -= app.id
            }
        }
    }

    private fun start(app: AiApp) {
        linux.paths.host(WORK).mkdirs()
        terminals.show(listOf("/usr/local/lib/dither/run.sh") + app.command, WORK, app.name)
    }

    /** Starts it in a terminal and waits for its page. False, having said so, if that doesn't come. */
    private suspend fun startServer(app: AiApp): Boolean {
        start(app)
        val up = withTimeoutOrNull(START_MILLIS) {
            while (!listening(app.port!!)) delay(400)
            true
        } ?: false
        if (!up) UiBus.send(UiEvent.Toast("${app.name} didn't start. Its terminal says why."))
        return up
    }

    private suspend fun pairingLinks(app: AiApp): PairingLinks? {
        val command = app.pair ?: return null
        // The page can answer a moment before the server will pair.
        repeat(3) {
            val result = linux.guest.run(listOf("/usr/local/lib/dither/run.sh") + command, env = mapOf("NO_COLOR" to "1"))
            PairingLinks.parse(plainText(result.output))?.let { return it }
            delay(1000)
        }
        return null
    }

    private suspend fun listening(port: Int): Boolean = withContext(Dispatchers.IO) {
        runCatching { Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 500) } }.isSuccess
    }

    private companion object {
        const val START_MILLIS = 60_000L
        val WORK = "${GuestUser.Dither.home}/work"
    }
}

/** One-use links that let a client in: [page] in a browser, [app] in the Android app. */
data class PairingLinks(val page: String, val app: String) {
    companion object {
        /** Reads them from what `t3 pair` prints. */
        fun parse(output: String): PairingLinks? {
            fun after(label: String) = output.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("$label: ") }?.substringAfter(": ")?.trim()
            val page = after("Pairing URL")?.takeIf { it.startsWith("http://") || it.startsWith("https://") } ?: return null
            val app = after("App link")?.takeIf { it.startsWith("t3code://") } ?: return null
            return PairingLinks(page, app)
        }
    }
}
