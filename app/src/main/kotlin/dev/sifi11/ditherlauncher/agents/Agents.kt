package dev.sifi11.ditherlauncher.agents

import android.content.Context
import android.system.Os
import androidx.compose.runtime.mutableStateMapOf
import dev.sifi11.ditherlauncher.Keepalive
import dev.sifi11.ditherlauncher.linux.GuestFs
import dev.sifi11.ditherlauncher.linux.GuestUser
import dev.sifi11.ditherlauncher.linux.Linux
import dev.sifi11.ditherlauncher.linux.plainText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

sealed interface AgentStatus {
    data object NotInstalled : AgentStatus
    data class Working(val action: String, val log: String) : AgentStatus
    data class Installed(val version: String?) : AgentStatus
    data class Failed(val action: String, val log: String) : AgentStatus
}

/** Installs, updates and removes agents in Ubuntu, and knows which are there. */
class Agents(private val context: Context, private val linux: Linux, private val scope: CoroutineScope) {
    val catalog: List<AgentSpec> = AgentCatalog.load(context)
    val status = mutableStateMapOf<String, AgentStatus>()
    private val fs = GuestFs(linux.paths)
    private val jobs = HashMap<String, Job>()
    // apt and npm both take locks of their own; one install at a time keeps errors readable.
    private val queue = Mutex()

    fun spec(id: String) = catalog.firstOrNull { it.id == id }

    /** An agent by id, command or name, as a person might type it: "codex", "agy", "Claude Code", "claude-code". */
    fun find(name: String): AgentSpec? {
        val q = name.trim().lowercase().replace('-', ' ')
        if (q.isEmpty()) return null
        return catalog.firstOrNull { it.id == q || it.bin.lowercase() == q || it.name.lowercase() == q }
            ?: catalog.firstOrNull { it.name.lowercase().startsWith(q) }
    }

    /**
     * True when a task's output says the agent isn't signed in, so the task can offer Sign in.
     * Agents word this differently; these cover the ones in the catalogue.
     */
    fun needsSignIn(output: String): Boolean = signInHints.any { it.containsMatchIn(output.takeLast(4000)) }

    fun installed(id: String) = status[id] is AgentStatus.Installed

    private val found = mutableStateMapOf<String, List<SlashCommand>>()
    private val asking = HashSet<String>()

    /** The slash commands [spec] has in [cwd]: the catalogue's at once, plus any the agent has since listed. */
    fun commands(spec: AgentSpec, cwd: String): List<SlashCommand> =
        SlashCommands.merge(spec.commands, found["${spec.id}:$cwd"].orEmpty() + skillCommands())

    /** The skills every agent has, as commands. */
    var skillCommands: () -> List<SlashCommand> = { emptyList() }

    /** Asks each agent for its commands again the next time they're needed: what it has may have changed. */
    fun forgetCommands() = found.clear()

    /** Asks the agent which commands it has in [cwd], where a project may add its own. No model is called. */
    fun loadCommands(spec: AgentSpec, cwd: String) {
        val script = spec.listCommands ?: return
        val key = "${spec.id}:$cwd"
        if (!installed(spec.id) || key in found || !asking.add(key)) return
        scope.launch {
            try {
                linux.paths.host(cwd).mkdirs()
                val result = linux.guest.run(
                    AgentLaunch.script(script), cwd = cwd, env = AgentLaunch.headless(spec),
                    keep = 2 * 1024 * 1024,
                )
                SlashCommands.parseFound(result.output).takeIf { it.isNotEmpty() }?.let { found[key] = it }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("DitherAgents", "Couldn't list ${spec.name}'s commands", e)
            } finally {
                asking.remove(key)
            }
        }
    }

    /** Called when an agent was installed, updated or removed. */
    var changed: () -> Unit = {}

    val installedAgents get() = catalog.filter { installed(it.id) }

    /** Looks at Ubuntu's files to see which agents are installed. Quick: nothing is started. */
    fun refresh() {
        if (!linux.ready) return
        catalog.forEach { spec ->
            if (status[spec.id] is AgentStatus.Working) return@forEach
            val found = fs.which(spec.bin) != null
            val known = status[spec.id]
            status[spec.id] = when {
                !found -> AgentStatus.NotInstalled
                known is AgentStatus.Installed -> known
                else -> AgentStatus.Installed(versions()[spec.id])
            }
        }
    }

    fun install(id: String) = act(id, "Installing") { spec, log ->
        prepare(spec, log)
        guestScript(spec.install, spec, log)
        afterInstall(spec, log)
    }

    fun update(id: String) = act(id, "Updating") { spec, log ->
        guestScript(spec.update, spec, log)
        afterInstall(spec, log)
    }

    fun uninstall(id: String) = act(id, "Removing") { spec, log ->
        guestScript(spec.uninstall.ifEmpty { "rm -f ~/.local/bin/${spec.bin}" }, spec, log)
        saveVersion(spec.id, null)
    }

    private fun act(id: String, action: String, work: suspend (AgentSpec, StringBuilder) -> Unit): Job? {
        val spec = spec(id) ?: return null
        jobs[id]?.takeIf { it.isActive }?.let { return it }
        val log = StringBuilder()
        status[id] = AgentStatus.Working("Waiting", "")
        return scope.launch(Dispatchers.IO) {
            val hold = Keepalive.hold("$action ${spec.name}")
            try {
                queue.withLock {
                    status[id] = AgentStatus.Working(action, "")
                    work(spec, log)
                }
                status[id] = if (fs.which(spec.bin) != null) AgentStatus.Installed(versions()[id]) else AgentStatus.NotInstalled
                changed()
            } catch (e: kotlinx.coroutines.CancellationException) {
                status[id] = AgentStatus.NotInstalled
                throw e
            } catch (e: Exception) {
                log.append("\n").append(e.message)
                status[id] = AgentStatus.Failed(action, plainText(log.toString()).takeLast(4000))
            } finally {
                hold.release()
            }
        }.also { jobs[id] = it }
    }

    fun cancel(id: String) = jobs[id]?.cancel()

    private suspend fun prepare(spec: AgentSpec, log: StringBuilder) {
        val missing = spec.aptPackages.filter { !fs.exists("/var/lib/dpkg/info/$it.list") && !fs.exists("/var/lib/dpkg/info/$it:amd64.list") && !fs.exists("/var/lib/dpkg/info/$it:arm64.list") }
        if (missing.isNotEmpty()) {
            val script = "export DEBIAN_FRONTEND=noninteractive; apt-get install -y --no-install-recommends ${missing.joinToString(" ")} || { apt-get update && apt-get install -y --no-install-recommends ${missing.joinToString(" ")}; }"
            val result = linux.guest.shell(script, GuestUser.Root, "/root") { append(spec, log, it) }
            if (!result.ok) throw IllegalStateException("Couldn't install ${missing.joinToString()} (exit ${result.code})")
        }
        if (spec.needsNode && fs.which("node") == null) {
            val result = linux.guest.run(listOf("/usr/local/lib/dither/install-node.sh"), GuestUser.Root, "/root") { append(spec, log, it) }
            if (!result.ok) throw IllegalStateException("Couldn't install Node.js (exit ${result.code})")
        }
    }

    private suspend fun guestScript(script: String, spec: AgentSpec, log: StringBuilder) {
        val result = linux.guest.run(
            AgentLaunch.script("set -eo pipefail\n$script"),
            env = spec.env,
        ) { append(spec, log, it) }
        if (!result.ok) throw IllegalStateException("Stopped with exit code ${result.code}")
    }

    private suspend fun afterInstall(spec: AgentSpec, log: StringBuilder) {
        spec.setup?.let { guestScript(it, spec, log) }
        linkInstructions(spec)
        val version = linux.guest.run(AgentLaunch.command(spec.versionCmd), env = spec.env)
        val line = plainText(version.output).lines().map { it.trim() }.firstOrNull { it.isNotEmpty() && version.ok }
        saveVersion(spec.id, line?.take(60))
        log.append("\n").append(line ?: "Installed")
        status[spec.id] = AgentStatus.Working("Finishing", log.toString().takeLast(4000))
    }

    /** Each agent reads its own global instructions file; all of them point at one shared AGENTS.md. */
    fun linkInstructions(spec: AgentSpec) {
        val target = spec.instructionsFile ?: return
        val guestPath = target.replaceFirst("~", GuestUser.Dither.home)
        val host = linux.paths.host(guestPath)
        host.parentFile?.mkdirs()
        val exists = runCatching { Os.lstat(host.path) }.isSuccess
        if (exists) return // The user's own instructions stay theirs.
        Os.symlink("${GuestUser.Dither.home}/.agents/AGENTS.md", host.path)
    }

    private fun append(spec: AgentSpec, log: StringBuilder, text: String) {
        log.append(text)
        if (log.length > 64_000) log.delete(0, log.length - 48_000)
        val current = status[spec.id]
        val action = (current as? AgentStatus.Working)?.action ?: "Working"
        status[spec.id] = AgentStatus.Working(action, log.takeLast(4000).toString())
    }

    // From each catalogue agent's real output when it isn't signed in, e.g. Claude's "Not logged in · Please run /login",
    // Copilot's "No authentication information found", Muse's "missing meta credentials: run `muse login`".
    private val signInHints = listOf(
        """not (logged|signed) in""",
        """(please|need to|must) (run )?/?(log ?in|sign ?in|authenticate)""",
        """/login isn't available|use /login""",
        """(no|missing|invalid)( \w+)? (api[ _-]?key|credentials|auth)""",
        """authentication (is )?(required|failed)|waiting for authentication|not authenticated|unauthenticated|login required""",
        """401 unauthorized|invalid x-api-key|invalid_api_key""",
        """run [`'"]?[\w-]+ (auth )?login""",
    ).map { Regex(it, RegexOption.IGNORE_CASE) }

    private val prefs = context.getSharedPreferences("agents", Context.MODE_PRIVATE)
    private fun versions(): Map<String, String> = prefs.all.mapNotNull { (k, v) -> (v as? String)?.let { k to it } }.toMap()
    private fun saveVersion(id: String, version: String?) = prefs.edit().apply { if (version == null) remove(id) else putString(id, version) }.apply()
}
