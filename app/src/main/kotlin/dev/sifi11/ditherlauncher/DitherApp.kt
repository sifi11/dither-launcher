package dev.sifi11.ditherlauncher

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import dev.sifi11.ditherlauncher.agents.AgentCatalog
import dev.sifi11.ditherlauncher.agents.AgentSpec
import dev.sifi11.ditherlauncher.agents.Agents
import dev.sifi11.ditherlauncher.agents.Run
import dev.sifi11.ditherlauncher.agents.Runs
import dev.sifi11.ditherlauncher.agents.SlashCommand
import dev.sifi11.ditherlauncher.agents.SlashCommands
import dev.sifi11.ditherlauncher.agents.Usage
import dev.sifi11.ditherlauncher.apps.AppEntry
import dev.sifi11.ditherlauncher.apps.Apps
import dev.sifi11.ditherlauncher.apps.DesktopEntries
import dev.sifi11.ditherlauncher.apps.LaunchTarget
import dev.sifi11.ditherlauncher.apps.Widgets
import dev.sifi11.ditherlauncher.bridge.Bridge
import dev.sifi11.ditherlauncher.bridge.Commands
import dev.sifi11.ditherlauncher.data.Drafts
import dev.sifi11.ditherlauncher.data.Settings
import dev.sifi11.ditherlauncher.display.AppWindows
import dev.sifi11.ditherlauncher.display.Display
import dev.sifi11.ditherlauncher.home.Card
import dev.sifi11.ditherlauncher.home.Cards
import dev.sifi11.ditherlauncher.linux.Freezer
import dev.sifi11.ditherlauncher.linux.GuestUser
import dev.sifi11.ditherlauncher.linux.Linux
import dev.sifi11.ditherlauncher.linux.LinuxState
import dev.sifi11.ditherlauncher.terminal.Terminals
import dev.sifi11.ditherlauncher.bridge.KeyboardLink
import dev.sifi11.ditherlauncher.update.UpdateTarget
import dev.sifi11.ditherlauncher.update.Updater
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class DitherApp : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    lateinit var settings: Settings private set
    /** Prompts typed but not sent yet. */
    lateinit var drafts: Drafts private set
    lateinit var linux: Linux private set
    lateinit var agents: Agents private set
    lateinit var usage: Usage private set
    lateinit var runs: Runs private set
    lateinit var apps: Apps private set
    lateinit var widgets: Widgets private set
    lateinit var cards: Cards private set
    lateinit var store: dev.sifi11.ditherlauncher.apps.LinuxStore private set
    lateinit var terminals: Terminals private set
    lateinit var display: Display private set
    lateinit var appWindows: AppWindows private set
    lateinit var freezer: Freezer private set
    lateinit var updater: Updater private set
    /** Dither Keyboard has no internet access, so the launcher updates it too. */
    lateinit var keyboardUpdater: Updater private set
    /** Dither Island can update itself, but leaves it to the launcher when both are installed. */
    lateinit var islandUpdater: Updater private set
    private lateinit var bridge: Bridge

    /** True while any of the launcher's screens is visible. */
    val visible = MutableStateFlow(false)
    val foreground get() = visible.value

    override fun onCreate() {
        super.onCreate()
        instance = this
        LinuxService.channel(this)
        Notifier.channels(this)
        settings = Settings(this)
        drafts = Drafts(this)
        linux = Linux(this, scope) { settings.batterySaver }
        agents = Agents(this, linux, scope)
        usage = Usage(this, linux, agents, scope)
        runs = Runs(this, linux, agents, settings, usage, scope)
        apps = Apps(this, linux, scope)
        widgets = Widgets(this, settings)
        cards = Cards(this)
        store = dev.sifi11.ditherlauncher.apps.LinuxStore(linux, apps, scope)
        terminals = Terminals(this, linux) { settings.batterySaver }
        display = Display(this, linux, scope) { settings.batterySaver }
        appWindows = AppWindows(this, display, apps, settings, scope)
        freezer = Freezer(
            this, scope, { settings.pauseWhenScreenOff }, { settings.batterySaver }, visible,
            terminals = { terminals.pids() },
            display = { display.pids() },
            agents = { agents.catalog.map { it.bin } },
        )
        freezer.start()
        updater = Updater(this, UpdateTarget(
            "Dither Launcher", "dither-launcher", { packageName }, { settings.lastUpdateCheck }, { settings.lastUpdateCheck = it },
            found = { version ->
                if (settings.notifiedUpdate != version) {
                    settings.notifiedUpdate = version
                    Notifier.updateAvailable(this, "Dither Launcher", version)
                }
            },
        ), scope) { foreground }
        keyboardUpdater = Updater(this, UpdateTarget(
            "Dither Keyboard", "dither-keyboard", { KeyboardLink.installed(this) }, { settings.lastKeyboardCheck }, { settings.lastKeyboardCheck = it },
            found = { version ->
                if (settings.notifiedKeyboardUpdate != version) {
                    settings.notifiedKeyboardUpdate = version
                    Notifier.updateAvailable(this, "Dither Keyboard", version)
                }
            },
        ), scope) { foreground }
        islandUpdater = Updater(this, UpdateTarget(
            "Dither Island", "dither-island", { KeyboardLink.island(this) }, { settings.lastIslandCheck }, { settings.lastIslandCheck = it },
            found = { version ->
                if (settings.notifiedIslandUpdate != version) {
                    settings.notifiedIslandUpdate = version
                    Notifier.updateAvailable(this, "Dither Island", version)
                }
            },
        ), scope) { foreground }
        checkUpdates()

        val commands = Commands(this)
        bridge = Bridge(File(linux.paths.run, "bridge.sock")) { args, cwd -> commands.handle(args, cwd) }
        runCatching { linux.configure() }
        bridge.start()
        writeAgentInstructions()

        scope.launch {
            linux.state.collect { state ->
                if (state == LinuxState.Ready) {
                    agents.refresh()
                    refreshUsage()
                    store.refresh()
                    apps.reloadLinux()
                    installPendingAgents()
                }
            }
        }

        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                visible.value = true
                // Anything that started while the launcher was in the background is kept alive from now on.
                LinuxService.update(this@DitherApp)
                agents.refresh()
                refreshUsage()
                apps.reloadLinux()
                updater.resume()
                keyboardUpdater.resume()
                islandUpdater.resume()
                checkUpdates()
            }

            override fun onStop(owner: LifecycleOwner) {
                visible.value = false
            }
        })

        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = linux.refreshNetwork()
            override fun onLinkPropertiesChanged(network: Network, linkProperties: android.net.LinkProperties) = linux.refreshNetwork()
        })
    }

    private fun checkUpdates() {
        if (!settings.checkUpdates) return
        updater.check(force = false)
        keyboardUpdater.check(force = false)
        islandUpdater.check(force = false)
    }

    /** The shared instructions every agent reads: how to live in this Ubuntu and use `dither`. */
    fun writeAgentInstructions() {
        val file = linux.paths.host("${GuestUser.Dither.home}/.agents/AGENTS.md")
        if (!linux.paths.root.isDirectory) return
        file.parentFile?.mkdirs()
        val text = assets.open("guest/AGENTS.md").bufferedReader().readText()
        if (!file.exists() || file.readText() != text) file.writeText(text)
    }

    /** Agents picked during setup are installed as soon as Ubuntu is ready. */
    private fun installPendingAgents() {
        val pending = settings.list(settings.pendingAgents)
        if (pending.isEmpty()) return
        settings.pendingAgents = ""
        writeAgentInstructions()
        pending.forEach { id -> if (!agents.installed(id)) agents.install(id) }
    }

    fun openApp(entry: AppEntry) {
        when (entry) {
            is AppEntry.Android -> runCatching { apps.launch(entry) }.onFailure { UiBus.send(UiEvent.Toast("Couldn't open ${entry.label}")) }
            is AppEntry.Linux -> if (entry.terminal) {
                val tab = terminals.open(listOf("/bin/bash", "-lc", DesktopEntries.command(entry.exec)), label = entry.label)
                UiBus.send(UiEvent.ShowTerminal(tab.id))
            } else openGui(Display.command(entry), label = entry.label, entry = entry)
        }
    }

    /**
     * Runs a Linux GUI program: in an Android task of its own, like any other app, or on the shared
     * Linux display when Settings turns app windows off. Either way it runs as the dither user.
     */
    fun openGui(argv: List<String>, cwd: String = GuestUser.Dither.home, label: String, entry: AppEntry.Linux? = null) {
        if (settings.linuxAppWindows) appWindows.launch(argv, cwd, label, entry) else display.launch(argv, cwd)
    }

    /** Opens what a Linux package installed: its app, or its command in a terminal or on the display. */
    fun openPackage(target: LaunchTarget) {
        when (target) {
            is LaunchTarget.App -> openApp(target.entry)
            is LaunchTarget.Command -> if (target.gui) {
                openGui(listOf("/bin/bash", "-lc", "exec ${target.command}"), label = target.label)
            } else {
                val tab = terminals.open(listOf("/bin/bash", "-lc", target.command), label = target.label)
                UiBus.send(UiEvent.ShowTerminal(tab.id))
            }
        }
    }

    /** Brings the home screen's usage line up to date, now and then. */
    fun refreshUsage() {
        if (settings.showUsage) currentAgent?.let { usage.refresh(it, maxAge = if (settings.batterySaver) 60 * 60_000L else 15 * 60_000L) }
    }

    /** The agent that gets a prompt typed on the home screen. */
    val currentAgent: AgentSpec?
        get() = agents.spec(settings.defaultAgent)?.takeIf { agents.installed(it.id) } ?: agents.installedAgents.firstOrNull()

    /** An agent's interactive session in a new terminal tab: fresh, seeded with a prompt, or resumed. */
    fun openAgent(id: String, prompt: String? = null, cwd: String = "${GuestUser.Dither.home}/work", resume: Boolean = false, session: String? = null): Int? {
        val spec = agents.spec(id) ?: return null
        val command = when {
            resume && prompt != null && spec.resumePrompt != null -> AgentCatalog.fill(AgentCatalog.inSession(spec, spec.resumePrompt, session), prompt)
            resume && spec.resume != null -> AgentCatalog.inSession(spec, spec.resume, session)
            prompt != null && spec.interactivePrompt != null -> AgentCatalog.fill(spec.interactivePrompt, prompt)
            else -> spec.interactive
        }
        linux.paths.host(cwd).mkdirs()
        val tab = terminals.open(listOf("/usr/local/lib/dither/run.sh") + command, cwd = cwd, label = spec.name, agentId = id, env = spec.env)
        UiBus.send(UiEvent.ShowTerminal(tab.id))
        return tab.id
    }

    /** Opens a command that needs the agent's own screen there, in [run]'s conversation if it has one. */
    fun openCommand(spec: AgentSpec, command: String, run: Run? = null) {
        val resume = run != null && !run.fresh
        val cwd = run?.dir ?: "${GuestUser.Dither.home}/work"
        if (spec.resumePrompt != null) {
            openAgent(spec.id, command, cwd, resume, run?.session)
            return
        }
        // Not every agent runs a command it's started with, so this one is left to paste.
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Command", command))
        openAgent(spec.id, null, cwd, resume, run?.session)
        UiBus.send(UiEvent.Toast("Type or paste $command in ${spec.name}"))
    }

    /**
     * Runs the agent's own sign-in in a terminal tab: a login needs a real terminal for its menus,
     * links and pasted codes, so it can never happen inside a headless task.
     */
    fun signIn(id: String) {
        val spec = agents.spec(id) ?: return
        val command = spec.login.command ?: spec.interactivePrompt?.let { AgentCatalog.fill(it, "/login") } ?: spec.interactive
        val tab = terminals.open(listOf("/usr/local/lib/dither/run.sh") + command, cwd = "${GuestUser.Dither.home}/work", label = "Sign in: ${spec.name}", agentId = id, env = spec.env)
        if (spec.login.hint.isNotBlank()) UiBus.send(UiEvent.Toast(spec.login.hint.substringBefore(". ").take(140)))
        UiBus.send(UiEvent.ShowTerminal(tab.id))
    }

    enum class Slash {
        /** Not a command the launcher handles: give it to the agent. */
        ForAgent,
        Handled,
        /** Couldn't be done now; the user has been told, and what they typed should stay. */
        Refused,
    }

    /**
     * Handles a prompt like "/btw why?" or "/login codex", typed where a task would start or
     * continue. A headless agent refuses the commands that need its screen, forgets a "/model" as
     * soon as it exits, and can't sign in, so the catalogue says how each one runs instead.
     * [run] is the open task, or null on the home screen. Anything the catalogue doesn't list goes
     * to the agent, including prompts that merely start with a path such as "/etc/hosts".
     */
    fun slashCommand(text: String, run: Run? = null): Slash {
        val (word, rest) = SlashCommands.split(text) ?: return Slash.ForAgent
        val own = run?.let { agents.spec(it.agentId) } ?: currentAgent
        val signingIn = word.lowercase() in loginWords
        if (signingIn || word.lowercase() in logoutWords) {
            val agent = rest.takeIf { it.isNotEmpty() && ' ' !in it }?.let { agents.find(it) } ?: own
            when {
                agent == null -> UiBus.send(UiEvent.Toast("Install an agent first"))
                !agents.installed(agent.id) -> UiBus.send(UiEvent.Toast("${agent.name} isn't installed"))
                signingIn -> signIn(agent.id)
                else -> openAgent(agent.id, prompt = "/logout", cwd = run?.dir ?: "${GuestUser.Dither.home}/work")
            }
            return Slash.Handled
        }
        val spec = own ?: return Slash.ForAgent
        val command = spec.commands.firstOrNull { it.named(word) } ?: return Slash.ForAgent
        fun refuse(why: String): Slash {
            UiBus.send(UiEvent.Toast(why))
            return Slash.Refused
        }
        return when (command.run) {
            SlashCommand.How.Agent -> Slash.ForAgent
            SlashCommand.How.Side -> when {
                run == null -> refuse("Open a task to ask about it on the side")
                rest.isEmpty() -> refuse("Type your question after /$word")
                runs.aside(run, rest) -> Slash.Handled
                else -> refuse("${spec.name} has no conversation here yet. Send it a message first.")
            }
            SlashCommand.How.New -> {
                if (run == null) return refuse("Each prompt here already starts a new task")
                if (run.running) return refuse("${spec.name} is still working")
                runs.startOver(run)
                UiBus.send(UiEvent.Toast("Your next message starts a new conversation in this folder"))
                Slash.Handled
            }
            SlashCommand.How.Option -> when {
                run != null && rest.isNotEmpty() -> {
                    runs.setOption(run, command.name, rest)
                    UiBus.send(UiEvent.Toast("/${command.name} $rest, for the rest of this task"))
                    Slash.Handled
                }
                // Agents that understand commands without a screen answer with the current value.
                run != null && spec.listCommands != null -> Slash.ForAgent
                else -> terminalCommand(spec, text, run)
            }
            SlashCommand.How.SignIn -> Slash.Handled.also { signIn(spec.id) }
            SlashCommand.How.SignOut, SlashCommand.How.Terminal, SlashCommand.How.Hidden -> terminalCommand(spec, text, run)
        }
    }

    private fun terminalCommand(spec: AgentSpec, text: String, run: Run?): Slash {
        // Two copies of an agent writing to one conversation would lose some of it.
        if (run?.running == true) {
            UiBus.send(UiEvent.Toast("${spec.name} is still working. This command opens its own screen, so wait for it or stop it."))
            return Slash.Refused
        }
        openCommand(spec, text.trim(), run)
        return Slash.Handled
    }

    fun openLink(url: String) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { UiBus.send(UiEvent.Toast("Nothing on this phone opens $url")) }
    }

    /** Runs a card's refresh command out of sight. The command updates the card itself, with `dither card`. */
    fun refreshCard(card: Card) {
        val command = card.refresh ?: return
        if (card.id in cards.refreshing) return
        cards.refreshing += card.id
        scope.launch {
            try {
                val result = withTimeoutOrNull(CARD_REFRESH_MILLIS) { linux.guest.run(listOf("/bin/bash", "-lc", command), keep = 4096) }
                if (result?.ok != true) UiBus.send(UiEvent.Toast("Couldn't refresh ${card.title}"))
            } catch (e: java.io.IOException) {
                UiBus.send(UiEvent.Toast("Couldn't refresh ${card.title}"))
            } finally {
                cards.refreshing -= card.id
            }
        }
    }

    fun cardAction(card: Card) {
        when {
            card.actionUrl != null -> openLink(card.actionUrl)
            card.actionRun != null -> {
                val tab = terminals.open(listOf("/bin/bash", "-lc", card.actionRun), label = card.title)
                UiBus.send(UiEvent.ShowTerminal(tab.id))
            }
            card.actionPrompt != null -> {
                val agent = settings.defaultAgent.takeIf { agents.installed(it) } ?: agents.installedAgents.firstOrNull()?.id
                if (agent == null) UiBus.send(UiEvent.Toast("Install an agent first"))
                else UiBus.send(UiEvent.ShowRun(runs.start(agent, card.actionPrompt).id))
            }
        }
    }

    companion object {
        private const val CARD_REFRESH_MILLIS = 60_000L
        private val loginWords = setOf("login", "signin", "sign-in", "auth")
        private val logoutWords = setOf("logout", "signout", "sign-out")

        lateinit var instance: DitherApp
            private set
    }
}
