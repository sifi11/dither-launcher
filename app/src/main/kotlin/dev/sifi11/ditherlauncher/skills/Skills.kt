package dev.sifi11.ditherlauncher.skills

import android.system.Os
import android.system.OsConstants
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.sifi11.ditherlauncher.agents.Agents
import dev.sifi11.ditherlauncher.linux.GuestFs
import dev.sifi11.ditherlauncher.linux.GuestUser
import dev.sifi11.ditherlauncher.linux.Linux
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The skills in Ubuntu. They live in one folder, [HOME], which most agents read by themselves; for
 * those that only read their own, each skill is linked there. That folder is the truth: a skill put
 * there by hand, by an agent or by another program counts as much as one installed here.
 */
class Skills(private val linux: Linux, private val agents: Agents, private val scope: CoroutineScope) {
    private val fs = GuestFs(linux.paths)
    private val home get() = linux.paths.host(HOME)
    private val lock = Mutex()

    /** What's installed, by name. */
    var all by mutableStateOf<List<Skill>>(emptyList())
        private set

    fun get(name: String) = all.firstOrNull { it.name == name }

    /** Looks at the folder again, and links what's in it to the agents that need that. */
    fun refresh() {
        if (linux.ready) scope.launch { reload() }
    }

    /** Installs [skill]. Something already there by its name is only replaced with [replace], after asking. */
    suspend fun install(skill: SkillFiles, replace: Boolean = false) {
        change {
            if (!replace && runCatching { Os.lstat(File(home, skill.name).path) }.isSuccess)
                throw IOException("There's already a folder named ${skill.name} in ~/.agents/skills.")
            // Written beside the folder and moved in whole, so no agent reads half a skill.
            val fresh = File(home.parentFile, ".new-${skill.name}")
            val old = File(home.parentFile, ".old-${skill.name}")
            Linux.deleteTree(fresh)
            try {
                for ((path, bytes) in skill.files) {
                    val file = File(fresh, path)
                    file.parentFile?.mkdirs()
                    file.writeBytes(bytes)
                    // Downloads don't say which files are programs.
                    if (bytes.size > 2 && bytes[0] == '#'.code.toByte() && bytes[1] == '!'.code.toByte()) file.setExecutable(true)
                }
                File(fresh, Origin.FILE).writeText(skill.origin.toJson())
                home.mkdirs()
                val place = File(home, skill.name)
                // Kept until the new one is in place.
                Linux.deleteTree(old)
                place.renameTo(old)
                if (!fresh.renameTo(place)) {
                    old.renameTo(place)
                    throw IOException("Couldn't put ${skill.name} in its folder.")
                }
            } finally {
                Linux.deleteTree(fresh)
                Linux.deleteTree(old)
            }
        }
    }

    suspend fun remove(name: String) {
        require(SkillFiles.safe(name) && '/' !in name)
        change { Linux.deleteTree(File(home, name)) }
    }

    /** An installed skill's files, to compare with a newer copy or to read. */
    suspend fun files(name: String): Map<String, ByteArray> = withContext(Dispatchers.IO) {
        val folder = fs.resolve("$HOME/$name") ?: return@withContext emptyMap()
        folder.walkTopDown().onEnter { !link(it) || it == folder }.filter { it.isFile }.take(SkillFiles.MOST_FILES + 1)
            .associate { it.relativeTo(folder).path to it.readBytes() }.filterKeys { it != Origin.FILE }
    }

    suspend fun instructions(name: String): String = withContext(Dispatchers.IO) { fs.readText("$HOME/$name/${SkillFiles.MAIN}").orEmpty() }

    private suspend fun change(work: () -> Unit) {
        if (!linux.ready) throw IOException("Ubuntu isn't ready yet.")
        withContext(Dispatchers.IO) { lock.withLock { work() } }
        reload()
    }

    private suspend fun reload() {
        val found = withContext(Dispatchers.IO) {
            lock.withLock { read().also { found -> runCatching { linkAll(found.map { it.name }.toSet()) }.onFailure { Log.w(TAG, "Couldn't link skills", it) } } }
        }
        if (found != all) {
            all = found
            agents.forgetCommands()
        }
    }

    private fun read(): List<Skill> = home.list().orEmpty().filter { !it.startsWith(".") }.sorted().mapNotNull { name ->
        val text = runCatching { fs.readText("$HOME/$name/${SkillFiles.MAIN}") }.getOrNull() ?: return@mapNotNull null
        Skill(name, Frontmatter.parse(text)["description"].orEmpty(), Origin.parse(runCatching { fs.readText("$HOME/$name/${Origin.FILE}") }.getOrNull()))
    }

    /** Gives each installed agent that needs it a link to every skill, and takes away links to skills that have gone. */
    private fun linkAll(names: Set<String>) {
        for (spec in agents.installedAgents) {
            val folder = linux.paths.host((spec.skillsLink ?: continue).replaceFirst("~", GuestUser.Dither.home))
            folder.mkdirs()
            for (name in names) {
                val place = File(folder, name)
                // The agent's own skill by that name stays.
                if (runCatching { Os.lstat(place.path) }.isFailure) Os.symlink("$HOME/$name", place.path)
            }
            for (name in folder.list().orEmpty()) {
                val place = File(folder, name)
                if (name !in names && link(place) && linux.paths.guestTarget(Os.readlink(place.path)) == "$HOME/$name") place.delete()
            }
        }
    }

    private fun link(file: File) = runCatching { OsConstants.S_ISLNK(Os.lstat(file.path).st_mode) }.getOrDefault(false)

    companion object {
        private const val TAG = "DitherSkills"
        /** Where skills live in Ubuntu, for every agent. */
        val HOME = "${GuestUser.Dither.home}/.agents/skills"
    }
}
