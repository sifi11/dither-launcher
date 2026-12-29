package dev.sifi11.ditherlauncher.skills

import java.io.IOException
import java.util.Locale
import org.json.JSONObject

/** Where a skill came from, which decides whether it can be updated or edited. Kept beside it, in [Origin.FILE]. */
data class Origin(
    val kind: Kind,
    /** What to fetch again for an update: "owner/repo/skill" on skills.sh, or a link to its folder on GitHub. */
    val ref: String? = null,
) {
    enum class Kind {
        /** Found on skills.sh. */
        SkillsSh,
        /** From a GitHub link the user gave. */
        GitHub,
        /** Written in the launcher, the only kind it edits. */
        Written,
        /** Brought in from a file on the phone. */
        Imported,
        /** Put in the folder by the user, an agent or another program. */
        Found,
    }

    val updates get() = ref != null && (kind == Kind.SkillsSh || kind == Kind.GitHub)

    fun toJson(): String = JSONObject().put("from", kind.name).apply { ref?.let { put("ref", it) } }.toString()

    companion object {
        const val FILE = ".dither-skill.json"

        fun parse(text: String?): Origin = runCatching {
            val o = JSONObject(text!!)
            Origin(Kind.valueOf(o.getString("from")), o.optString("ref").ifEmpty { null })
        }.getOrDefault(Origin(Kind.Found))
    }
}

/** A skill in Ubuntu that every agent can use. [name] is its folder, and what follows the "/" to use it. */
data class Skill(val name: String, val description: String, val origin: Origin)

/** A skill's files before they're installed, by path within its folder. */
class SkillFiles(files: Map<String, ByteArray>, val origin: Origin, fallbackName: String = "") {
    val files: Map<String, ByteArray> = files.filterKeys { it != Origin.FILE }
    /** SKILL.md, as an agent reads it. */
    val instructions: String = files[MAIN]?.decodeToString() ?: throw IOException("There's no SKILL.md in it.")
    val name: String
    val description: String

    init {
        val matter = Frontmatter.parse(instructions)
        name = folderName(matter["name"].orEmpty().ifEmpty { fallbackName })
            ?: throw IOException("Its SKILL.md doesn't give a name.")
        description = matter["description"].orEmpty()
        files.keys.forEach { if (!safe(it)) throw IOException("It has a file with a path that isn't allowed: ${it.take(80)}") }
        if (files.size > MOST_FILES || files.values.sumOf { it.size.toLong() } > MOST_BYTES) throw IOException("It's too big to be a skill.")
    }

    /** Everything besides the instructions, to list before installing. */
    val others get() = files.keys.filter { it != MAIN }.sorted()

    fun sameAs(other: Map<String, ByteArray>) =
        files.keys == other.keys && files.all { (path, bytes) -> bytes.contentEquals(other[path]) }

    companion object {
        const val MAIN = "SKILL.md"
        const val MOST_FILES = 1000
        const val MOST_BYTES = 20L * 1024 * 1024

        /** A name every agent accepts as a folder and after a "/": lowercase letters, digits and single hyphens. Null if nothing is left. */
        fun folderName(name: String): String? =
            name.lowercase(Locale.US).replace(Regex("[^a-z0-9]+"), "-").trim('-').take(64).trimEnd('-').ifEmpty { null }

        /** True for a path that stays inside the skill's folder. */
        fun safe(path: String): Boolean =
            path.isNotEmpty() && '\\' !in path && '\u0000' !in path && path.split('/').none { it.isEmpty() || it == "." || it == ".." }

        /** A skill typed into the launcher. [before] is what's being edited: its other files and settings stay. */
        fun written(name: String, description: String, instructions: String, before: Map<String, ByteArray> = emptyMap()): SkillFiles {
            val folder = folderName(name) ?: throw IOException("Give it a name.")
            val settings = before[MAIN]?.let { Frontmatter.without(it.decodeToString(), setOf("name", "description")) }.orEmpty()
            // A JSON string is a YAML string too, whatever is in it.
            val text = "---\nname: $folder\ndescription: ${JSONObject.quote(description.trim()).replace("\\/", "/")}\n$settings---\n\n${instructions.trim()}\n"
            return SkillFiles(before + (MAIN to text.encodeToByteArray()), Origin(Origin.Kind.Written))
        }
    }
}

/** The few lines of YAML at the top of a SKILL.md: only its plain top-level fields, which is all a skill needs. */
object Frontmatter {
    private val field = Regex("""^([A-Za-z][\w-]*):(?:\s+(.*))?$""")

    fun parse(text: String): Map<String, String> {
        val lines = text.removePrefix("\uFEFF").lines()
        if (lines.firstOrNull()?.trimEnd() != "---") return emptyMap()
        val end = lines.drop(1).indexOfFirst { it.trimEnd() == "---" }
        if (end < 0) return emptyMap()
        val found = LinkedHashMap<String, String>()
        var i = 1
        while (i <= end) {
            val match = field.matchEntire(lines[i].trimEnd())
            i++
            if (match == null) continue
            val value = match.groupValues[2].trim()
            // What's indented below belongs to the field: the rest of a long text, or fields of its own.
            val below = ArrayList<String>()
            while (i <= end && (lines[i].isBlank() || lines[i].startsWith(" ") || lines[i].startsWith("\t"))) below += lines[i++].trim()
            found[match.groupValues[1]] = when {
                value.isEmpty() -> ""
                value[0] == '|' -> below.joinToString("\n").trim()
                value[0] == '>' -> below.filter { it.isNotEmpty() }.joinToString(" ")
                else -> unquote((listOf(value) + below.filter { it.isNotEmpty() }).joinToString(" "))
            }
        }
        return found
    }

    /** The frontmatter's lines as they are, without the fields in [names]. */
    fun without(text: String, names: Set<String>): String {
        val lines = text.removePrefix("\uFEFF").lines()
        if (lines.firstOrNull()?.trimEnd() != "---") return ""
        val end = lines.drop(1).indexOfFirst { it.trimEnd() == "---" }
        if (end < 0) return ""
        var skipping = false
        return lines.subList(1, end + 1).filter { line ->
            // Lines that don't start a field belong to the one above.
            field.matchEntire(line.trimEnd())?.let { skipping = it.groupValues[1] in names }
            !skipping
        }.joinToString("") { "$it\n" }
    }

    /** What follows the frontmatter. */
    fun body(text: String): String {
        val lines = text.lines()
        if (lines.firstOrNull()?.trimEnd() != "---") return text.trim()
        val end = lines.drop(1).indexOfFirst { it.trimEnd() == "---" }
        return if (end < 0) text.trim() else lines.drop(end + 2).joinToString("\n").trim()
    }

    private fun unquote(value: String): String = when {
        value.length >= 2 && value.startsWith("\"") && value.endsWith("\"") ->
            runCatching { JSONObject("{\"v\":$value}").getString("v") }.getOrDefault(value.substring(1, value.length - 1))
        value.length >= 2 && value.startsWith("'") && value.endsWith("'") -> value.substring(1, value.length - 1).replace("''", "'")
        else -> value.substringBefore(" #").trim()
    }
}

/** What an agent is sent when a prompt starts with a skill's name. */
object SkillPrompt {
    /**
     * "/teach me chess" for an agent that doesn't know the command as a request to use the skill.
     * [knows] is for agents that run their own "/skill" without a screen, which get it as typed.
     */
    fun expand(prompt: String, skills: Collection<String>, knows: Boolean, taken: (String) -> Boolean): String {
        if (knows) return prompt
        val match = Regex("""^/([a-z0-9][a-z0-9-]*)(?:\s+(.*))?$""", RegexOption.DOT_MATCHES_ALL).matchEntire(prompt.trim()) ?: return prompt
        val (name, rest) = match.destructured
        if (name !in skills || taken(name)) return prompt
        val use = "Use the \"$name\" skill: read ${Skills.HOME}/$name/SKILL.md and follow it."
        return if (rest.isBlank()) use else "$use\n\n${rest.trim()}"
    }
}
