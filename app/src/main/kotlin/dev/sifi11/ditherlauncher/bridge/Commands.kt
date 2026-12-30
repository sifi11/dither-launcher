package dev.sifi11.ditherlauncher.bridge

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import androidx.core.content.FileProvider
import design.dither.theme.DitherPalette
import design.dither.theme.ThemeMode
import dev.sifi11.ditherlauncher.DitherApp
import dev.sifi11.ditherlauncher.data.Look
import dev.sifi11.ditherlauncher.data.setLook
import dev.sifi11.ditherlauncher.display.DisplayState
import dev.sifi11.ditherlauncher.Notifier
import dev.sifi11.ditherlauncher.UiBus
import dev.sifi11.ditherlauncher.UiEvent
import dev.sifi11.ditherlauncher.agents.AgentStatus
import dev.sifi11.ditherlauncher.apps.AppEntry
import dev.sifi11.ditherlauncher.home.Card
import dev.sifi11.ditherlauncher.home.CardLink
import dev.sifi11.ditherlauncher.linux.GuestFs
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking

/** What each `dither` subcommand does. Runs on a bridge thread; UI work is posted to the main thread. */
class Commands(private val app: DitherApp) {
    private val main = Handler(Looper.getMainLooper())

    fun handle(args: List<String>, cwd: String): BridgeReply {
        val command = args.firstOrNull() ?: "help"
        val rest = args.drop(1)
        if (command in controlling && !app.settings.bridgeControl) {
            return BridgeReply(403, "Agent control of the launcher is off (Settings > Agents > Let agents control the launcher).")
        }
        // With the screen off an agent's task runs while the display and terminals are paused; these need them.
        if (command in waking) app.freezer.wake()
        return try {
            when (command) {
                "help", "--help", "-h" -> ok(HELP)
                "status" -> ok(onMain { status() })
                "apps" -> ok(onMain { apps(rest.joinToString(" ")) })
                "open" -> onMain { open(rest.joinToString(" ")) }
                "url" -> url(rest.firstOrNull() ?: return usage("dither url <url>"))
                "notify" -> notify(rest)
                "toast" -> { UiBus.send(UiEvent.Toast(rest.joinToString(" "))); ok("") }
                "card" -> onMain { card(rest) }
                "cards" -> ok(onMain { app.cards.all.joinToString("\n") { "${it.id}\t${it.title}" } })
                "copy" -> copy(rest)
                "paste" -> onMain { paste() }
                "share" -> share(rest.firstOrNull() ?: return usage("dither share <file>"), cwd)
                "theme" -> onMain { theme(rest) }
                "gui" -> gui(rest, cwd)
                "term", "terminal" -> onMain { term(rest, cwd) }
                "ask", "run" -> ask(rest, cwd)
                "tasks", "runs" -> ok(onMain { app.runs.all.take(30).joinToString("\n") { "${it.id}\t${it.agentId}\t${if (it.running) "working" else if (it.failed) "failed" else "done"}\t${it.title}" } })
                "agents" -> onMain { agents(rest) }
                "home" -> { UiBus.send(UiEvent.ShowHome); ok("") }
                else -> BridgeReply(404, "Unknown command: $command. Try `dither help`.")
            }
        } catch (e: IllegalArgumentException) {
            BridgeReply(400, e.message ?: "Bad arguments")
        }
    }

    private fun ok(text: String) = BridgeReply(200, text)
    private fun usage(text: String) = BridgeReply(400, "usage: $text")

    private fun <T> onMain(block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        var result: Result<T>? = null
        val latch = CountDownLatch(1)
        main.post {
            result = runCatching(block)
            latch.countDown()
        }
        if (!latch.await(20, TimeUnit.SECONDS)) throw IllegalStateException("The launcher is busy; try again.")
        return result!!.getOrThrow()
    }

    /** Splits `--flag value` pairs (and bare `--flag`) from positional words. */
    private fun options(args: List<String>): Pair<Map<String, String>, List<String>> {
        val flags = LinkedHashMap<String, String>()
        val words = ArrayList<String>()
        var i = 0
        while (i < args.size) {
            val a = args[i]
            if (a.startsWith("--") && a.length > 2) {
                val name = a.removePrefix("--").substringBefore('=')
                val inline = a.substringAfter('=', "").takeIf { '=' in a }
                if (inline != null) flags[name] = inline
                else if (i + 1 < args.size && !args[i + 1].startsWith("--")) flags[name] = args[++i]
                else flags[name] = ""
            } else words += a
            i++
        }
        return flags to words
    }

    private fun status(): String {
        val context: Context = app
        val battery = context.getSystemService(BatteryManager::class.java)
        val level = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        val network = when {
            caps == null -> "offline"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
            else -> "online"
        }
        val stat = StatFs(context.filesDir.path)
        val agents = app.agents.catalog.filter { app.agents.installed(it.id) }.joinToString { it.id }
        return buildString {
            appendLine("battery\t$level%${if (battery.isCharging) " charging" else ""}")
            appendLine("network\t$network")
            appendLine("storage\t${stat.availableBytes shr 30} GB free of ${stat.totalBytes shr 30} GB")
            appendLine("device\t${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}, Android ${android.os.Build.VERSION.RELEASE}")
            appendLine("agents\t${agents.ifEmpty { "none installed" }}")
            appendLine("tasks\t${app.runs.active.size} working")
            // Spelled out: class names are renamed in minified release builds.
            val display = when (val d = app.display.state.value) {
                DisplayState.Stopped -> "stopped"
                DisplayState.Starting -> "starting"
                DisplayState.Running -> "running"
                is DisplayState.Failed -> "failed: ${d.message}"
            }
            append("display\t$display")
        }
    }

    private fun apps(query: String): String {
        val list = if (query.isBlank()) app.apps.android + app.apps.linuxApps else app.apps.search(query)
        return list.joinToString("\n") {
            when (it) {
                is AppEntry.Android -> "${it.label}\t${it.packageName}"
                is AppEntry.Linux -> "${it.label}\tlinux:${it.id}"
            }
        }
    }

    private fun open(query: String): BridgeReply {
        if (query.isBlank()) return usage("dither open <app name or package>")
        val entry = app.apps.find("linux:${query.removePrefix("linux:")}") ?: app.apps.match(query.removePrefix("linux:"))
            ?: return BridgeReply(404, "No app matches \"$query\". `dither apps` lists them.")
        app.openApp(entry)
        return ok("Opened ${entry.label}")
    }

    private fun url(target: String): BridgeReply {
        val uri = Uri.parse(target)
        if (uri.scheme.isNullOrEmpty()) return usage("dither url <url> (with a scheme, like https://)")
        val intent = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            main.post { runCatching { app.startActivity(intent) }.onFailure { UiBus.send(UiEvent.Toast("Nothing on this phone opens $target")) } }
            ok("")
        } catch (e: Exception) {
            BridgeReply(404, "Nothing on this phone opens that link.")
        }
    }

    private fun notify(args: List<String>): BridgeReply {
        val (flags, words) = options(args)
        val title = words.firstOrNull() ?: return usage("dither notify <title> [body]")
        val body = words.drop(1).joinToString(" ")
        val id = (flags["id"] ?: title).hashCode()
        Notifier.fromAgent(app, title, body, id)
        return ok("")
    }

    private fun card(args: List<String>): BridgeReply {
        val (flags, words) = options(args)
        val id = words.firstOrNull() ?: return usage("dither card <id> --title T [--body B] [--progress 0..1] [--link \"URL Text\"]... [--refresh CMD] [--button Label --url U|--run CMD|--prompt P] | dither card <id> --remove")
        if ("remove" in flags) return if (app.cards.remove(id)) ok("") else BridgeReply(404, "No card $id")
        val old = app.cards.all.firstOrNull { it.id == id }
        val title = flags["title"] ?: old?.title ?: return usage("dither card $id --title <title>")
        val progress = flags["progress"]?.let { it.toFloatOrNull()?.coerceIn(0f, 1f) ?: throw IllegalArgumentException("--progress takes a number from 0 to 1") }
        val card = Card(
            id = id,
            title = title,
            body = flags["body"] ?: old?.body.orEmpty(),
            progress = if ("progress" in flags) progress else old?.progress,
            actionLabel = (flags["button"] ?: old?.actionLabel)?.ifBlank { null },
            actionUrl = flags["url"] ?: old?.actionUrl.takeIf { "run" !in flags && "prompt" !in flags },
            actionRun = flags["run"] ?: old?.actionRun.takeIf { "url" !in flags && "prompt" !in flags },
            actionPrompt = flags["prompt"] ?: old?.actionPrompt.takeIf { "url" !in flags && "run" !in flags },
            links = CardLink.fromArgs(args) ?: old?.links.orEmpty(),
            refresh = (flags["refresh"] ?: old?.refresh)?.ifBlank { null },
        )
        app.cards.put(card)
        return ok("")
    }

    private fun copy(args: List<String>): BridgeReply {
        val text = args.joinToString(" ")
        return if (onMain { app.clipboard.copy(text) }) ok("") else BridgeReply(500, "Android didn't take the text; it may be too long.")
    }

    private fun paste(): BridgeReply {
        if (!app.settings.clipboardSync) return BridgeReply(403, "The clipboard sync is off (Settings > Linux > Sync clipboard).")
        return app.clipboard.paste()?.let(::ok) ?: BridgeReply(404, "No text has been copied.")
    }

    private fun share(path: String, cwd: String): BridgeReply {
        val guestPath = if (path.startsWith("/")) path else "$cwd/$path"
        val file = GuestFs(app.linux.paths).resolve(guestPath)?.takeIf { it.isFile } ?: return BridgeReply(404, "No file at $guestPath")
        val uri = FileProvider.getUriForFile(app, "${app.packageName}.files", file)
        val type = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase()) ?: "application/octet-stream"
        val send = Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        main.post { app.startActivity(Intent.createChooser(send, file.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        return ok("")
    }

    private fun theme(args: List<String>): BridgeReply {
        val (flags, words) = options(args)
        val s = app.settings
        val palette = flags["palette"] ?: words.firstOrNull { Look.palette(it) != null }
        val mode = flags["mode"] ?: words.firstOrNull { Look.mode(it) != null }
        if (palette == null && mode == null && "dither" !in flags) {
            return ok("palette\t${s.palette.lowercase()}\nmode\t${s.mode.lowercase()}\ndither\t${s.dither}")
        }
        // All read before any is set, so a mistake in one changes nothing.
        s.setLook(
            palette?.let { Look.palette(it) ?: throw IllegalArgumentException("Palettes: ${DitherPalette.entries.joinToString { p -> p.name.lowercase() }}") },
            mode?.let { Look.mode(it) ?: throw IllegalArgumentException("Modes: ${ThemeMode.entries.joinToString { m -> m.name.lowercase() }}") },
            flags["dither"]?.let { it.toFloatOrNull()?.let(Look::dither) ?: throw IllegalArgumentException("--dither takes a number from 0 to 1") },
        )
        return ok("")
    }

    private fun gui(args: List<String>, cwd: String): BridgeReply {
        if (args.isEmpty()) return usage("dither gui <command...>")
        main.post { app.openGui(args, cwd, label = args.first().substringAfterLast('/')) }
        return ok(if (app.settings.linuxAppWindows) "Opening ${args.first()} in its own window" else "Starting ${args.first()} on the Linux display")
    }

    private fun term(args: List<String>, cwd: String): BridgeReply {
        app.terminals.show(args.ifEmpty { null }, cwd)
        return ok("")
    }

    private fun ask(args: List<String>, cwd: String): BridgeReply {
        val (flags, words) = options(args)
        if (words.size < 2) return usage("dither ask <agent> <prompt> [--wait] [--here]")
        val agent = words[0]
        if (!onMain { app.agents.installed(agent) }) return BridgeReply(404, "$agent isn't installed. `dither agents` lists them.")
        val run = onMain { app.runs.start(agent, words.drop(1).joinToString(" "), folder = if ("here" in flags) cwd else null) }
        if ("wait" !in flags) return ok(run.id)
        val turn = runBlocking { app.runs.await(run) }
        return BridgeReply(if (turn.exit == 0) 200 else 500, turn.output)
    }

    private fun agents(args: List<String>): BridgeReply {
        val agents = app.agents
        if (args.firstOrNull() == "install" || args.firstOrNull() == "update" || args.firstOrNull() == "remove") {
            if (!app.settings.bridgeControl) return BridgeReply(403, "Agent control of the launcher is off.")
            val id = args.getOrNull(1) ?: return usage("dither agents ${args[0]} <id>")
            agents.spec(id) ?: return BridgeReply(404, "No agent called $id")
            when (args[0]) {
                "install" -> agents.install(id)
                "update" -> agents.update(id)
                else -> agents.uninstall(id)
            }
            val doing = mapOf("install" to "Installing", "update" to "Updating", "remove" to "Removing").getValue(args[0])
            return ok("$doing $id; watch it on the Download page, or run `dither agents` to check.")
        }
        return ok(agents.catalog.joinToString("\n") { spec ->
            val state = when (val s = agents.status[spec.id]) {
                is AgentStatus.Installed -> "installed ${s.version.orEmpty()}".trim()
                is AgentStatus.Working -> s.action.lowercase()
                is AgentStatus.Failed -> "failed"
                else -> "not installed"
            }
            "${spec.id}\t${spec.name}\t$state"
        })
    }

    companion object {
        private val waking = setOf("open", "gui", "term", "terminal")
        /** Commands that change something or see what the user copied; the rest only read the launcher's state. */
        private val controlling = setOf("open", "url", "notify", "toast", "card", "copy", "paste", "share", "theme", "gui", "term", "terminal", "ask", "run", "home")

        val HELP = """
            dither: control Dither Launcher, the Android home screen this Ubuntu runs in.

              status                          battery, network, storage, agents, tasks
              apps [query]                    list Android and Linux apps
              open <name|package>             open an app
              url <url>                       open a link on the phone
              notify <title> [body]           post a notification
              toast <text>                    show a short message on screen
              card <id> --title T [--body B] [--progress 0..1]
                        [--button Label (--url U | --run CMD | --prompt P)]
                        [--link "URL Text"]...  a line that opens a link; repeat for more
                        [--refresh CMD]       an icon that runs CMD in the background
                                              add or update a card on the Agents page
              card <id> --remove              remove a card;  cards  lists them
              copy [text]                     copy text (or stdin) to the clipboard
              copy -                          copy stdin as it is, last line break and all
              paste                           print the clipboard's text
              share <file>                    share a file through Android
              theme [--palette P] [--mode M] [--dither 0..1]
                                              read or change the launcher's look
              gui <command...>                run a Linux GUI app in its own window and show it
              term [command...]               open a terminal tab
              ask <agent> <prompt> [--wait] [--here]
                                              give a task to an agent (--here: in this folder)
              tasks                           list recent tasks
              agents [install|update|remove <id>]
                                              list or manage agents
              home                            go to the Home page, with the user's apps
        """.trimIndent()
    }
}
