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

object SlashCommands {
    private val typed = Regex("""^/([A-Za-z][\w:.-]*)(?:\s+(.*))?$""", RegexOption.DOT_MATCHES_ALL)

    /** "/btw why?" as "btw" and "why?", or null for anything else, such as a path. */
    fun split(text: String): Pair<String, String>? =
        typed.matchEntire(text.trim())?.let { it.groupValues[1] to it.groupValues[2].trim() }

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
