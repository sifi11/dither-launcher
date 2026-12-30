package dev.sifi11.ditherlauncher

import android.app.Application
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import dev.sifi11.ditherlauncher.agents.AgentSessions
import dev.sifi11.ditherlauncher.agents.AgentTurns
import dev.sifi11.ditherlauncher.agents.Agents
import dev.sifi11.ditherlauncher.agents.Runs
import dev.sifi11.ditherlauncher.agents.SlashCommand
import dev.sifi11.ditherlauncher.agents.Usage
import dev.sifi11.ditherlauncher.apps.AiApps
import dev.sifi11.ditherlauncher.apps.AiCatalog
import dev.sifi11.ditherlauncher.apps.AppEntry
import dev.sifi11.ditherlauncher.apps.Apps
import dev.sifi11.ditherlauncher.apps.DesktopEntries
import dev.sifi11.ditherlauncher.apps.LaunchTarget
import dev.sifi11.ditherlauncher.apps.Page
import dev.sifi11.ditherlauncher.apps.Widgets
import dev.sifi11.ditherlauncher.bridge.Bridge
import dev.sifi11.ditherlauncher.bridge.Commands
import dev.sifi11.ditherlauncher.clipboard.AndroidClipboard
import dev.sifi11.ditherlauncher.clipboard.ClipboardSync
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
import dev.sifi11.ditherlauncher.skills.SkillPrompt
import dev.sifi11.ditherlauncher.skills.Skills
import dev.sifi11.ditherlauncher.skills.SkillSources
import dev.sifi11.ditherlauncher.terminal.Terminals
import dev.sifi11.ditherlauncher.update.LanguagePacks
import dev.sifi11.ditherlauncher.update.Updates
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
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
    lateinit var skills: Skills private set
    val skillSources by lazy { SkillSources(File(cacheDir, "skills")) }
    lateinit var runs: Runs private set
    lateinit var apps: Apps private set
    /** The Home page. */
    lateinit var page: Page private set
    lateinit var widgets: Widgets private set
    lateinit var saver: PowerSaver private set
    lateinit var cards: Cards private set
    lateinit var store: dev.sifi11.ditherlauncher.apps.LinuxStore private set
    lateinit var terminals: Terminals private set
    lateinit var aiApps: AiApps private set
    lateinit var sessions: AgentSessions private set
    lateinit var display: Display private set
    lateinit var clipboard: ClipboardSync private set
    lateinit var appWindows: AppWindows private set
    lateinit var freezer: Freezer private set
    lateinit var updates: Updates private set
    /** What is being downloaded for Dither Keyboard. */
    lateinit var languages: LanguagePacks private set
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
        saver = PowerSaver(this)
        drafts = Drafts(this)
        linux = Linux(this, scope) { saver.on }
        agents = Agents(this, linux, scope)
        usage = Usage(this, linux, agents, scope)
        val turns = AgentTurns(linux.guest) { show ->
            // Nobody sees it while the launcher is in the background; the finished turn has it all anyway.
            visible.first { it }
            show()
            // Many times a second, but never faster than a screen can show: each showing lays the whole answer out again.
            delay(if (saver.on) 250 else 60)
        }
        skills = Skills(linux, agents, scope)
        agents.skillCommands = { skills.all.map { SlashCommand(it.name, it.description.take(160), run = SlashCommand.How.Agent) } }
        agents.changed = skills::refresh
        runs = Runs(this, linux, agents, turns, settings, usage, scope) { spec, prompt ->
            // An agent that can list its commands runs a skill's by itself.
            SkillPrompt.expand(prompt, skills.all.map { it.name }, knows = spec.listCommands != null) { word -> spec.commands.any { it.named(word) } }
        }
        apps = Apps(this, linux, scope)
        page = Page(settings) { widgets.forget(it) }
        widgets = Widgets(this, page)
        cards = Cards(this)
        store = dev.sifi11.ditherlauncher.apps.LinuxStore(linux, apps, scope)
        terminals = Terminals(this, linux) { saver.on }
        aiApps = AiApps(this, linux, store, terminals, scope, ::openLink)
        sessions = AgentSessions(this, linux, agents, runs, terminals, settings)
        display = Display(linux, scope) { saver.on }
        val phoneClipboard = AndroidClipboard(this)
        clipboard = ClipboardSync(phoneClipboard, { settings.clipboardSync }) { display.client?.sendClipboard(it) }
        phoneClipboard.onChange(clipboard::check)
        display.onConnected = clipboard::displayStarted
        display.onCopied = clipboard::fromDisplay
        appWindows = AppWindows(this, display, apps, settings, scope)
        freezer = Freezer(
            this, scope, { settings.pauseWhenScreenOff }, { saver.on }, visible,
            terminals = { terminals.pids() },
            display = { display.pids() },
            // T3 Code and Hermes run agents of their own.
            agents = { agents.catalog.map { it.bin } + AiCatalog.all.map { it.bin } },
        )
        freezer.start()
        saver.start {
            freezer.saverChanged()
            scope.launch(Dispatchers.IO) { runCatching { linux.configureSaver() } }
        }
        updates = Updates(this, settings, scope) { foreground }
        languages = LanguagePacks(java.io.File(cacheDir, "languages"), scope)
        updates.check()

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
                    aiApps.refresh()
                    skills.refresh()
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
                skills.refresh()
                refreshUsage()
                apps.reloadLinux()
                updates.resume()
                updates.check()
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

    /** The Linux apps the drawer shows, as they are now. Null while Ubuntu is being set up, when nobody can say. */
    suspend fun sharedLinuxApps(): List<AppEntry.Linux>? {
        // A setup or repair that was cut short is missing too, but leaves its files.
        if (linux.state.value == LinuxState.Missing && !linux.paths.root.isDirectory) return emptyList()
        val reading = apps.reloadLinux() ?: return null
        reading.join()
        val hidden = settings.list(settings.hidden)
        return apps.linuxApps.filter { it.key !in hidden }
    }

    fun openApp(entry: AppEntry) {
        when (entry) {
            is AppEntry.Android -> runCatching { apps.launch(entry) }.onFailure { UiBus.send(UiEvent.Toast("Couldn't open ${entry.label}")) }
            is AppEntry.Linux -> if (entry.terminal) {
                terminals.showScript(DesktopEntries.command(entry.exec), entry.label)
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
                terminals.showScript(target.command, target.label)
            }
        }
    }

    /** Brings the Agents page's usage line up to date, now and then. */
    fun refreshUsage() {
        if (settings.showUsage) sessions.current?.let { usage.refresh(it, maxAge = 60 * 60_000L) }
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
            card.actionRun != null -> terminals.showScript(card.actionRun, card.title)
            card.actionPrompt != null -> {
                val agent = sessions.current?.id
                if (agent == null) UiBus.send(UiEvent.Toast("Install an agent first"))
                else UiBus.send(UiEvent.ShowRun(runs.start(agent, card.actionPrompt).id))
            }
        }
    }

    companion object {
        private const val CARD_REFRESH_MILLIS = 60_000L

        lateinit var instance: DitherApp
            private set
    }
}
