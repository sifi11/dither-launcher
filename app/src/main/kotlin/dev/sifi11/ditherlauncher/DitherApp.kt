package dev.sifi11.ditherlauncher

import android.app.Application
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import dev.sifi11.ditherlauncher.agents.AgentCatalog
import dev.sifi11.ditherlauncher.agents.Agents
import dev.sifi11.ditherlauncher.agents.Runs
import dev.sifi11.ditherlauncher.apps.AppEntry
import dev.sifi11.ditherlauncher.apps.Apps
import dev.sifi11.ditherlauncher.apps.DesktopEntries
import dev.sifi11.ditherlauncher.apps.LaunchTarget
import dev.sifi11.ditherlauncher.bridge.Bridge
import dev.sifi11.ditherlauncher.bridge.Commands
import dev.sifi11.ditherlauncher.data.Settings
import dev.sifi11.ditherlauncher.display.AppWindows
import dev.sifi11.ditherlauncher.display.Display
import dev.sifi11.ditherlauncher.home.Card
import dev.sifi11.ditherlauncher.home.Cards
import dev.sifi11.ditherlauncher.linux.GuestUser
import dev.sifi11.ditherlauncher.linux.Linux
import dev.sifi11.ditherlauncher.linux.LinuxState
import dev.sifi11.ditherlauncher.terminal.Terminals
import dev.sifi11.ditherlauncher.update.Updater
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

class DitherApp : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    lateinit var settings: Settings private set
    lateinit var linux: Linux private set
    lateinit var agents: Agents private set
    lateinit var runs: Runs private set
    lateinit var apps: Apps private set
    lateinit var cards: Cards private set
    lateinit var store: dev.sifi11.ditherlauncher.apps.LinuxStore private set
    lateinit var terminals: Terminals private set
    lateinit var display: Display private set
    lateinit var appWindows: AppWindows private set
    lateinit var updater: Updater private set
    private lateinit var bridge: Bridge

    /** True while any of the launcher's screens is visible. */
    @Volatile var foreground = false
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        LinuxService.channel(this)
        Notifier.channels(this)
        settings = Settings(this)
        linux = Linux(this, scope)
        agents = Agents(this, linux, scope)
        runs = Runs(this, linux, agents, settings, scope)
        apps = Apps(this, linux, scope)
        cards = Cards(this)
        store = dev.sifi11.ditherlauncher.apps.LinuxStore(linux, apps, scope)
        terminals = Terminals(this, linux)
        display = Display(this, linux, scope)
        appWindows = AppWindows(this, display, apps, settings, scope)
        updater = Updater(this, settings, scope)
        if (settings.checkUpdates) updater.check(force = false)

        val commands = Commands(this)
        bridge = Bridge(File(linux.paths.run, "bridge.sock")) { args, cwd -> commands.handle(args, cwd) }
        runCatching { linux.configure() }
        bridge.start()
        writeAgentInstructions()

        scope.launch {
            linux.state.collect { state ->
                if (state == LinuxState.Ready) {
                    agents.refresh()
                    store.refresh()
                    apps.reloadLinux()
                    installPendingAgents()
                }
            }
        }

        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                foreground = true
                // Anything that started while the launcher was in the background is kept alive from now on.
                LinuxService.update(this@DitherApp)
                agents.refresh()
                apps.reloadLinux()
                if (settings.checkUpdates) updater.check(force = false)
            }

            override fun onStop(owner: LifecycleOwner) {
                foreground = false
            }
        })

        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = linux.refreshNetwork()
            override fun onLinkPropertiesChanged(network: Network, linkProperties: android.net.LinkProperties) = linux.refreshNetwork()
        })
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

    /** An agent's interactive session in a new terminal tab: fresh, seeded with a prompt, or resumed. */
    fun openAgent(id: String, prompt: String? = null, cwd: String = "${GuestUser.Dither.home}/work", resume: Boolean = false): Int? {
        val spec = agents.spec(id) ?: return null
        val command = when {
            resume && spec.resume != null -> spec.resume
            prompt != null && spec.interactivePrompt != null -> AgentCatalog.fill(spec.interactivePrompt, prompt)
            else -> spec.interactive
        }
        linux.paths.host(cwd).mkdirs()
        val tab = terminals.open(listOf("/usr/local/lib/dither/run.sh") + command, cwd = cwd, label = spec.name, agentId = id, env = spec.env)
        UiBus.send(UiEvent.ShowTerminal(tab.id))
        return tab.id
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

    /**
     * A prompt like "/login" or "/login codex", typed where a task would start or continue.
     * Headless runs can't sign in (Claude answers "/login isn't available in this environment"),
     * so these open the agent's sign-in, or its interactive screen, in a terminal instead.
     * [agentId] is the task's agent, or null for the default. Returns false for anything else,
     * including prompts that merely start with a path such as "/etc/hosts".
     */
    fun slashCommand(text: String, agentId: String? = null, cwd: String = "${GuestUser.Dither.home}/work"): Boolean {
        val match = Regex("""^/([A-Za-z][\w-]*)(?:\s+(.*))?$""", RegexOption.DOT_MATCHES_ALL).matchEntire(text.trim()) ?: return false
        val word = match.groupValues[1].lowercase()
        val rest = match.groupValues[2].trim()
        val named = rest.takeIf { it.isNotEmpty() && ' ' !in it }?.let { agents.find(it) }
        val agent = named ?: agentId?.let { agents.spec(it) }
            ?: (settings.defaultAgent.takeIf { agents.installed(it) } ?: agents.installedAgents.firstOrNull()?.id)?.let { agents.spec(it) }
        when (word) {
            in loginWords, in logoutWords -> {
                if (agent == null || !agents.installed(agent.id)) {
                    UiBus.send(UiEvent.Toast(if (agent == null) "Install an agent first" else "${agent.name} isn't installed"))
                    return true
                }
                if (word in loginWords) signIn(agent.id)
                else openAgent(agent.id, prompt = "/logout", cwd = cwd)
                return true
            }
        }
        return false
    }

    fun cardAction(card: Card) {
        when {
            card.actionUrl != null -> runCatching {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(card.actionUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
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
        private val loginWords = setOf("login", "signin", "sign-in", "auth")
        private val logoutWords = setOf("logout", "signout", "sign-out")

        lateinit var instance: DitherApp
            private set
    }
}
