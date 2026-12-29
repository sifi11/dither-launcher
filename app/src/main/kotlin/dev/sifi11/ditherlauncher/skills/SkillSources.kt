package dev.sifi11.ditherlauncher.skills

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.zip.ZipFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** A skill listed on skills.sh. [id] is "owner/repo/skill". */
data class Listed(val id: String, val name: String, val source: String, val installs: Long?, val about: String = "")

/** A place skills can be fetched from, as read from a link. */
sealed interface SkillLink {
    data class SkillsSh(val id: String) : SkillLink
    /** [path] is a folder in the repository, or empty for all of it. */
    data class GitHub(val owner: String, val repo: String, val ref: String, val path: String) : SkillLink {
        fun to(folder: String) = "https://github.com/$owner/$repo/tree/$ref" + if (folder.isEmpty()) "" else "/$folder"
    }

    companion object {
        private const val PART = """[A-Za-z0-9][\w.-]*"""
        private val listed = Regex("""^(?:https?://)?(?:www\.)?skills\.sh/($PART)/($PART)/([\w.-]+)/?$""")
        private val github = Regex("""^(?:https?://)?(?:www\.)?github\.com/($PART)/($PART?)(?:\.git)?(?:/(?:tree|blob)/([^/]+)(?:/(.*))?)?/?$""")

        /** Reads a link to a skill or to a repository of them. Null if it's to anything else. */
        fun parse(text: String): SkillLink? {
            val link = text.trim().substringBefore('#').substringBefore('?')
            listed.matchEntire(link)?.let { return SkillsSh(it.groupValues.drop(1).joinToString("/")) }
            val (owner, repo, ref, path) = github.matchEntire(link)?.destructured ?: return null
            val folder = path.trim('/').removeSuffix("SKILL.md").trim('/')
            if (folder.isNotEmpty() && !SkillFiles.safe(folder)) return null
            return GitHub(owner, repo.removeSuffix(".git"), ref.ifEmpty { "HEAD" }, folder)
        }
    }
}

/**
 * Finds and downloads skills. Nothing here touches Ubuntu, and nothing is sent but the search or the
 * skill's name. skills.sh documents an API that needs a Vercel account; these are the addresses its
 * own site and command use, which don't, so they may change without notice.
 */
class SkillSources(private val cache: File) {
    /** Skills on skills.sh that match [query], leaving out those it lists from places it can't be downloaded from. */
    suspend fun search(query: String): List<Listed> = parseSearch(text("$SKILLS_SH/api/search?q=${encode(query.trim())}&limit=40"))

    /** One skill's files, from skills.sh. */
    suspend fun listed(id: String): SkillFiles {
        require(listedId.matches(id)) { "Not a skill on skills.sh: $id" }
        return parseDownload(id, text("$SKILLS_SH/api/download/$id"))
    }

    /** Every skill a link leads to: one, or all of those in a repository. */
    suspend fun fetch(link: SkillLink): List<SkillFiles> = when (link) {
        is SkillLink.SkillsSh -> listOf(listed(link.id))
        is SkillLink.GitHub -> {
            val zip = withContext(Dispatchers.IO) { cache.mkdirs(); File.createTempFile("skills", ".zip", cache) }
            try {
                open("https://codeload.github.com/${link.owner}/${link.repo}/zip/${encode(link.ref)}") { input ->
                    zip.outputStream().use { copy(input, MOST_DOWNLOAD) { bytes, n -> it.write(bytes, 0, n) } }
                }
                withContext(Dispatchers.IO) {
                    // GitHub puts everything in a folder named after the repository and commit.
                    SkillZip.read(zip, inside = link.path, strip = true, name = link.path.substringAfterLast('/').ifEmpty { link.repo }) { Origin(Origin.Kind.GitHub, link.to(it)) }
                }
            } finally {
                zip.delete()
            }
        }
    }

    /** Fetches a skill again from where it came, for an update. */
    suspend fun again(skill: Skill): SkillFiles {
        val ref = skill.origin.ref ?: throw IOException("It didn't come from anywhere it can be updated from.")
        if (skill.origin.kind == Origin.Kind.SkillsSh) return listed(ref)
        val link = SkillLink.parse(ref) as? SkillLink.GitHub ?: throw IOException("Its link can't be read.")
        return fetch(link).let { all -> all.firstOrNull { it.origin.ref == ref } ?: all.firstOrNull { it.name == skill.name } }
            ?: throw IOException("It isn't there anymore.")
    }

    /** The skills in a file from the phone: a zip, or a SKILL.md by itself. */
    suspend fun imported(input: InputStream, fileName: String): List<SkillFiles> = withContext(Dispatchers.IO) {
        cache.mkdirs()
        val file = File.createTempFile("import", ".tmp", cache)
        val origin = Origin(Origin.Kind.Imported)
        val name = fileName.substringBeforeLast('.').takeIf { !it.equals("SKILL", true) }.orEmpty()
        try {
            file.outputStream().use { out -> copy(input, MOST_DOWNLOAD) { bytes, n -> out.write(bytes, 0, n) } }
            val zipped = file.inputStream().use { it.read() == 'P'.code && it.read() == 'K'.code }
            if (zipped) SkillZip.read(file, inside = "", strip = false, name = name) { origin }
            else if (file.length() > SkillFiles.MOST_BYTES) throw IOException("It's too big to be a skill.")
            else listOf(SkillFiles(mapOf(SkillFiles.MAIN to file.readBytes()), origin, name))
        } finally {
            file.delete()
        }
    }

    private suspend fun text(url: String): String {
        val out = ByteArrayOutputStream()
        open(url) { input -> copy(input, SkillFiles.MOST_BYTES * 2) { bytes, n -> out.write(bytes, 0, n) } }
        return out.toString("UTF-8")
    }

    private suspend fun <T> open(url: String, read: suspend (InputStream) -> T): T = withContext(Dispatchers.IO) {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
        }
        try {
            when (val code = connection.responseCode) {
                200 -> connection.inputStream.use { read(it) }
                404 -> throw IOException("There's nothing there. The link may be wrong or private.")
                429 -> throw IOException("Too many requests for now. Try again in a minute.")
                else -> throw IOException("${connection.url.host} answered $code.")
            }
        } finally {
            connection.disconnect()
        }
    }

    private suspend fun copy(input: InputStream, most: Long, write: (ByteArray, Int) -> Unit) {
        val buffer = ByteArray(64 * 1024)
        var done = 0L
        while (true) {
            kotlin.coroutines.coroutineContext.ensureActive()
            val n = input.read(buffer)
            if (n < 0) return
            done += n
            if (done > most) throw IOException("The download is too big.")
            write(buffer, n)
        }
    }

    companion object {
        private const val SKILLS_SH = "https://skills.sh"
        private const val MOST_DOWNLOAD = 100L * 1024 * 1024
        private val listedId = Regex("""[A-Za-z0-9][\w.-]*/[A-Za-z0-9][\w.-]*/[\w.-]+""")

        /**
         * Shown before anything is searched for. Each was read first: they work by themselves, on any
         * agent, and none of them installs anything.
         */
        val recommended = listOf(
            Listed("anthropics/skills/frontend-design", "frontend-design", "anthropics/skills", null, "Websites and apps that don't look like templates"),
            Listed("vercel-labs/agent-skills/web-design-guidelines", "web-design-guidelines", "vercel-labs/agent-skills", null, "Checks a page's design and accessibility"),
            Listed("coreyhaines31/marketingskills/copywriting", "copywriting", "coreyhaines31/marketingskills", null, "Writes and sharpens the words on a page"),
            Listed("mattpocock/skills/teach", "teach", "mattpocock/skills", null, "Teaches you something over several lessons"),
            Listed("mattpocock/skills/grilling", "grilling", "mattpocock/skills", null, "Questions a plan until nothing in it is vague"),
        )

        fun parseSearch(json: String): List<Listed> {
            val list = JSONObject(json).optJSONArray("skills") ?: return emptyList()
            return (0 until list.length()).mapNotNull { i ->
                val o = list.optJSONObject(i) ?: return@mapNotNull null
                val id = o.optString("id")
                if (!listedId.matches(id)) null
                else Listed(id, o.optString("name").ifEmpty { id.substringAfterLast('/') }, o.optString("source"), o.optLong("installs", -1).takeIf { it >= 0 })
            }.distinctBy { it.id }
        }

        fun parseDownload(id: String, json: String): SkillFiles {
            val list = JSONObject(json).optJSONArray("files") ?: throw IOException("skills.sh doesn't have its files.")
            val files = (0 until list.length()).associate { i -> list.getJSONObject(i).let { it.getString("path") to it.getString("contents").encodeToByteArray() } }
            return SkillFiles(files, Origin(Origin.Kind.SkillsSh, id), id.substringAfterLast('/'))
        }

        private fun encode(text: String) = URLEncoder.encode(text, "UTF-8").replace("+", "%20")
    }
}

/** Finds the skills in a zip: every folder with a SKILL.md, with what's under it. */
object SkillZip {
    /**
     * [inside] limits it to one folder. [strip] drops the first folder of every path. [name] is for a
     * skill at the top whose SKILL.md doesn't name it. [origin] is given each skill's folder.
     */
    fun read(file: File, inside: String, strip: Boolean, name: String, origin: (String) -> Origin): List<SkillFiles> = ZipFile(file).use { zip ->
        val entries = zip.entries().asSequence().filter { !it.isDirectory }
            .map { (if (strip) it.name.substringAfter('/', "") else it.name) to it }
            .filter { (path, _) -> SkillFiles.safe(path) && !path.startsWith("__MACOSX/") && (inside.isEmpty() || path.startsWith("$inside/")) }
            .toList()
        val folders = entries.map { it.first }.filter { it == SkillFiles.MAIN || it.endsWith("/${SkillFiles.MAIN}") }.map { it.substringBeforeLast('/', "") }
            // A SKILL.md inside another skill is that one's example, not a skill.
            .let { all -> all.filter { f -> all.none { it != f && (it.isEmpty() || f.startsWith("$it/")) } } }.take(MOST_SKILLS)
        if (folders.isEmpty()) throw IOException("There's no SKILL.md in it.")
        val found = folders.map { folder ->
            runCatching {
                var total = 0L
                val prefix = if (folder.isEmpty()) "" else "$folder/"
                val mine = entries.filter { it.first.startsWith(prefix) }
                if (mine.size > SkillFiles.MOST_FILES) throw IOException("It's too big to be a skill.")
                val files = mine.associate { (path, entry) ->
                    // Counted as it's unpacked: what a zip says about its sizes can't be trusted.
                    val bytes = zip.getInputStream(entry).use { it.readAtMost(SkillFiles.MOST_BYTES - total) }
                    total += bytes.size
                    path.removePrefix(prefix) to bytes
                }
                SkillFiles(files, origin(folder), folder.substringAfterLast('/').ifEmpty { name })
            }
        }
        // One bad skill shouldn't hide the rest.
        found.mapNotNull { it.getOrNull() }.ifEmpty { throw found.first().exceptionOrNull()!! }.sortedBy { it.name }
    }

    private fun InputStream.readAtMost(most: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val n = read(buffer)
            if (n < 0) return out.toByteArray()
            if (out.size() + n > most) throw IOException("It's too big to be a skill.")
            out.write(buffer, 0, n)
        }
    }

    private const val MOST_SKILLS = 500
}
