package dev.sifi11.ditherlauncher.agents

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import dev.sifi11.ditherlauncher.UiBus
import dev.sifi11.ditherlauncher.UiEvent
import dev.sifi11.ditherlauncher.data.Settings
import dev.sifi11.ditherlauncher.linux.GuestUser
import dev.sifi11.ditherlauncher.linux.Linux
import dev.sifi11.ditherlauncher.terminal.Terminals

/**
 * Agents on their own screens, in terminal tabs: which one is current, opening and signing in to
 * them, and what a typed "/command" does. Headless work is [Runs]' instead.
 */
class AgentSessions(
    private val context: Context,
    private val linux: Linux,
    private val agents: Agents,
    private val runs: Runs,
    private val terminals: Terminals,
    private val settings: Settings,
) {
    /** The agent that gets a prompt typed on the home screen: the default, or the first installed if that one isn't. */
    val current: AgentSpec?
        get() = agents.spec(settings.defaultAgent)?.takeIf { agents.installed(it.id) } ?: agents.installedAgents.firstOrNull()

    /** An agent's interactive session in a new terminal tab: fresh, seeded with a prompt, or resumed. */
    fun open(id: String, prompt: String? = null, cwd: String = WORK, resume: Boolean = false, session: String? = null) {
        val spec = agents.spec(id) ?: return
        linux.paths.host(cwd).mkdirs()
        show(spec, AgentCatalog.interactive(spec, prompt, resume, session), cwd, spec.name)
    }

    /** Opens [run]'s conversation in a terminal, or the agent afresh in its folder after a /clear. */
    fun open(run: Run) = open(run.agentId, cwd = run.dir, resume = !run.fresh, session = run.session)

    /** Opens a command that needs the agent's own screen there, in [run]'s conversation if it has one. */
    fun openCommand(spec: AgentSpec, command: String, run: Run? = null) {
        val typed = command.takeIf { spec.resumePrompt != null }
        // Not every agent runs a command it's started with, so this one is left to paste.
        if (typed == null) context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Command", command))
        open(spec.id, typed, run?.dir ?: WORK, resume = run != null && !run.fresh, session = run?.session)
        if (typed == null) toast("Type or paste $command in ${spec.name}")
    }

    /**
     * Runs the agent's own sign-in in a terminal tab: a login needs a real terminal for its menus,
     * links and pasted codes, so it can never happen inside a headless task.
     */
    fun signIn(id: String) {
        val spec = agents.spec(id) ?: return
        if (spec.login.hint.isNotBlank()) toast(spec.login.hint.substringBefore(". ").take(140))
        show(spec, AgentCatalog.signIn(spec), WORK, "Sign in: ${spec.name}")
    }

    enum class Slash {
        /** Not a command the launcher handles: give it to the agent. */
        ForAgent,
        Handled,
        /** Couldn't be done now; the user has been told, and what they typed should stay. */
        Refused,
    }

    /**
     * Handles a prompt typed where a task would start or continue, if it's a command the launcher
     * runs itself. [run] is the open task, or null on the home screen. [SlashCommands.plan] has the rules.
     */
    fun slash(text: String, run: Run? = null): Slash {
        val agent = if (run != null) agents.spec(run.agentId) else current
        val place = when {
            run == null -> SlashPlace.Home
            run.running -> SlashPlace.WorkingTask
            else -> SlashPlace.IdleTask
        }
        when (val action = SlashCommands.plan(text, agent, place, agents::find) { agents.installed(it.id) }) {
            SlashAction.ForAgent -> return Slash.ForAgent
            is SlashAction.Refuse -> return refuse(action.why)
            is SlashAction.Tell -> toast(action.message)
            is SlashAction.SignIn -> signIn(action.agent.id)
            is SlashAction.SignOut -> open(action.agent.id, prompt = "/logout", cwd = run?.dir ?: WORK)
            is SlashAction.OnScreen -> openCommand(action.agent, action.command, run)
            is SlashAction.Aside -> if (!runs.aside(run!!, action.question)) {
                return refuse("${agent!!.name} has no conversation here yet. Send it a message first.")
            }
            SlashAction.StartOver -> {
                runs.startOver(run!!)
                toast("Your next message starts a new conversation in this folder")
            }
            is SlashAction.SetOption -> {
                runs.setOption(run!!, action.name, action.value)
                toast("/${action.name} ${action.value}, for the rest of this task")
            }
        }
        return Slash.Handled
    }

    private fun refuse(why: String): Slash {
        toast(why)
        return Slash.Refused
    }

    private fun show(spec: AgentSpec, command: List<String>, cwd: String, label: String) =
        terminals.show(listOf("/usr/local/lib/dither/run.sh") + command, cwd, label, spec.id, spec.env)

    private fun toast(text: String) = UiBus.send(UiEvent.Toast(text))

    private companion object {
        /** Where an agent opened outside any task works. */
        val WORK = "${GuestUser.Dither.home}/work"
    }
}
