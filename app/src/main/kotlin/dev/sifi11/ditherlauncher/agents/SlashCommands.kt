package dev.sifi11.ditherlauncher.agents

import org.json.JSONArray
import org.json.JSONObject

/** A command typed as "/name", and what the launcher does with it. */
data class SlashCommand(
    val name: String,
    val description: String,
    /** What may follow the name, such as "[question]"; empty when nothing does. */
    val hint: String = "",
    val aliases: List<String> = emptyList(),
    val run: How = How.Agent,
) {
    enum class How {
        /** Handed to the agent in the task: it understands the command without a terminal. */
        Agent,
        /** Needs the agent's own screen, so it opens there. */
        Terminal,
        /** A question on the side, answered without joining the conversation, even mid-task. */
        Side,
        /** Starts the conversation over in the same folder. */
        New,
        /** Sets a flag, such as the model, for the rest of the task. */
        Option,
        SignIn,
        SignOut,
        /** Makes no sense here, such as /exit. */
        Hidden,
    }

    fun named(word: String) = name.equals(word, ignoreCase = true) || aliases.any { it.equals(word, ignoreCase = true) }
}

/** Where a command is typed, which decides some of what it can do. */
enum class SlashPlace { Home, IdleTask, WorkingTask }

/** What a typed command comes to. [SlashCommands.plan] decides; [AgentSessions] carries it out. */
sealed interface SlashAction {
    /** Not a command the launcher handles: give it to the agent. */
    data object ForAgent : SlashAction
    /** Can't be done now, but may be later: what was typed should stay. */
    data class Refuse(val why: String) : SlashAction
    /** There's nothing to do but say so. */
    data class Tell(val message: String) : SlashAction
    data class SignIn(val agent: AgentSpec) : SlashAction
    data class SignOut(val agent: AgentSpec) : SlashAction
    /** Needs the agent's own screen. */
    data class OnScreen(val agent: AgentSpec, val command: String) : SlashAction
    // The rest only come of a command typed in a task.
    data class Aside(val question: String) : SlashAction
    data object StartOver : SlashAction
    data class SetOption(val name: String, val value: String) : SlashAction
}

object SlashCommands {
    private val loginWords = setOf("login", "signin", "sign-in", "auth")
    private val logoutWords = setOf("logout", "signout", "sign-out")
    private val typed = Regex("""^/([A-Za-z][\w:.-]*)(?:\s+(.*))?$""", RegexOption.DOT_MATCHES_ALL)

    /** "/btw why?" as "btw" and "why?", or null for anything else, such as a path. */
    fun split(text: String): Pair<String, String>? =
        typed.matchEntire(text.trim())?.let { it.groupValues[1] to it.groupValues[2].trim() }

    /**
     * Decides what a prompt like "/btw why?" or "/login codex" does. A headless agent refuses the
     * commands that need its screen, forgets a "/model" as soon as it exits, and can't sign in, so
     * the catalogue says how each one runs instead. [agent] is the task's, or the current one at
     * home. Anything the catalogue doesn't list goes to the agent, including prompts that merely
     * start with a path such as "/etc/hosts".
     */
    fun plan(text: String, agent: AgentSpec?, place: SlashPlace, find: (String) -> AgentSpec?, installed: (AgentSpec) -> Boolean): SlashAction {
        val (word, rest) = split(text) ?: return SlashAction.ForAgent
        val signingIn = word.lowercase() in loginWords
        if (signingIn || word.lowercase() in logoutWords) {
            val who = rest.takeIf { it.isNotEmpty() && ' ' !in it }?.let(find) ?: agent
            return when {
                who == null -> SlashAction.Tell("Install an agent first")
                !installed(who) -> SlashAction.Tell("${who.name} isn't installed")
                signingIn -> SlashAction.SignIn(who)
                else -> SlashAction.SignOut(who)
            }
        }
        val spec = agent ?: return SlashAction.ForAgent
        val command = spec.commands.firstOrNull { it.named(word) } ?: return SlashAction.ForAgent
        val inTask = place != SlashPlace.Home
        // Two copies of an agent writing to one conversation would lose some of it.
        val onScreen = if (place != SlashPlace.WorkingTask) SlashAction.OnScreen(spec, text.trim())
            else SlashAction.Refuse("${spec.name} is still working. This command opens its own screen, so wait for it or stop it.")
        return when (command.run) {
            SlashCommand.How.Agent -> SlashAction.ForAgent
            SlashCommand.How.Side -> when {
                !inTask -> SlashAction.Refuse("Open a task to ask about it on the side")
                rest.isEmpty() -> SlashAction.Refuse("Type your question after /$word")
                else -> SlashAction.Aside(rest)
            }
            SlashCommand.How.New -> when (place) {
                SlashPlace.Home -> SlashAction.Refuse("Each prompt here already starts a new task")
                SlashPlace.WorkingTask -> SlashAction.Refuse("${spec.name} is still working")
                SlashPlace.IdleTask -> SlashAction.StartOver
            }
            SlashCommand.How.Option -> when {
                inTask && rest.isNotEmpty() -> SlashAction.SetOption(command.name, rest)
                // Agents that understand commands without a screen answer with the current value.
                inTask && spec.listCommands != null -> SlashAction.ForAgent
                else -> onScreen
            }
            SlashCommand.How.SignIn -> SlashAction.SignIn(spec)
            SlashCommand.How.SignOut, SlashCommand.How.Terminal, SlashCommand.How.Hidden -> onScreen
        }
    }

    /** The catalogue decides how a command runs; the agent itself knows which others exist right now. */
    fun merge(catalog: List<SlashCommand>, found: List<SlashCommand>): List<SlashCommand> {
        val extra = found.filter { f -> catalog.none { it.named(f.name) } && !f.name.startsWith("_") }
        return (catalog + extra).filter { it.run != SlashCommand.How.Hidden }.distinctBy { it.name }.sortedBy { it.name }
    }

    /** What to offer while [text] is being typed: nothing once the name is finished. */
    fun matching(all: List<SlashCommand>, text: String): List<SlashCommand> {
        if (!text.startsWith("/") || text.any { it.isWhitespace() }) return emptyList()
        val q = text.drop(1)
        val starts = all.filter { c -> c.name.startsWith(q, true) || c.aliases.any { it.startsWith(q, true) } }
        if (q.length < 2) return starts
        return starts + all.filter { it !in starts && it.name.contains(q, true) }
    }

    /** Reads the list Claude Code gives a program that starts it: names, descriptions and hints. */
    fun parseFound(output: String): List<SlashCommand> {
        val commands = output.lineSequence().filter { it.startsWith("{") }
            .mapNotNull { runCatching { JSONObject(it) }.getOrNull() }
            .firstOrNull { it.optString("type") == "control_response" }
            ?.optJSONObject("response")?.optJSONObject("response")?.optJSONArray("commands") ?: return emptyList()
        return parse(commands).map { it.copy(run = SlashCommand.How.Agent) }
    }

    fun parse(array: JSONArray?): List<SlashCommand> = if (array == null) emptyList() else (0 until array.length()).mapNotNull { i ->
        val o = array.optJSONObject(i) ?: return@mapNotNull null
        val aliases = o.optJSONArray("aliases")
        SlashCommand(
            o.optString("name").ifEmpty { return@mapNotNull null },
            o.optString("menuDescription").ifEmpty { o.optString("description") }.lineSequence().firstOrNull().orEmpty().take(160),
            o.optString("argumentHint"),
            if (aliases == null) emptyList() else (0 until aliases.length()).map { aliases.getString(it) },
            SlashCommand.How.entries.firstOrNull { it.name.equals(o.optString("run"), ignoreCase = true) } ?: SlashCommand.How.Terminal,
        )
    }

    private val refusal = Regex("""^/[\w:.-]+ isn't available (in this environment|here)""")

    /** True when an agent answered a command by saying it only works on its own screen. */
    fun needsTerminal(prompt: String, output: String) = split(prompt) != null && refusal.containsMatchIn(output.trim())
}
