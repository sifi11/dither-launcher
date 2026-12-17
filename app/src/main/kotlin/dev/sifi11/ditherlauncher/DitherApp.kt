package dev.sifi11.ditherlauncher

import android.app.Application
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import dev.sifi11.ditherlauncher.agents.Agents
import dev.sifi11.ditherlauncher.agents.Runs
import dev.sifi11.ditherlauncher.apps.AppEntry
import dev.sifi11.ditherlauncher.apps.Apps
import dev.sifi11.ditherlauncher.apps.DesktopEntries
import dev.sifi11.ditherlauncher.bridge.Bridge
import dev.sifi11.ditherlauncher.bridge.Commands
import dev.sifi11.ditherlauncher.data.Settings
import dev.sifi11.ditherlauncher.display.Display
import dev.sifi11.ditherlauncher.home.Card
import dev.sifi11.ditherlauncher.home.Cards
import dev.sifi11.ditherlauncher.linux.GuestUser
import dev.sifi11.ditherlauncher.linux.Linux
import dev.sifi11.ditherlauncher.linux.LinuxState
import dev.sifi11.ditherlauncher.terminal.Terminals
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
                agents.refresh()
                apps.reloadLinux()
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
            } else display.launch(entry)
        }
    }

    /** An agent's interactive session in a new terminal tab: fresh, seeded with a prompt, or resumed. */
    fun openAgent(id: String, prompt: String? = null, cwd: String = "${GuestUser.Dither.home}/work", resume: Boolean = false): Int? {
        val spec = agents.spec(id) ?: return null
        val command = when {
            resume && spec.resume != null -> spec.resume
            prompt != null && spec.interactivePrompt != null -> dev.sifi11.ditherlauncher.agents.AgentCatalog.fill(spec.interactivePrompt, prompt)
            else -> spec.interactive
        }
        linux.paths.host(cwd).mkdirs()
        val tab = terminals.open(listOf("/usr/local/lib/dither/run.sh") + command, cwd = cwd, label = spec.name, agentId = id, env = spec.env)
        UiBus.send(UiEvent.ShowTerminal(tab.id))
        return tab.id
    }

    fun signIn(id: String) {
        val spec = agents.spec(id) ?: return
        val command = spec.login.command ?: spec.interactive
        val tab = terminals.open(listOf("/usr/local/lib/dither/run.sh") + command, cwd = "${GuestUser.Dither.home}/work", label = "Sign in: ${spec.name}", agentId = id, env = spec.env)
        UiBus.send(UiEvent.ShowTerminal(tab.id))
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
        lateinit var instance: DitherApp
            private set
    }
}
