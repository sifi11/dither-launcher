package dev.sifi11.ditherlauncher.agents

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.sifi11.ditherlauncher.Keepalive
import dev.sifi11.ditherlauncher.Notifier
import dev.sifi11.ditherlauncher.data.Settings
import dev.sifi11.ditherlauncher.linux.GuestUser
import dev.sifi11.ditherlauncher.linux.Linux
import dev.sifi11.ditherlauncher.linux.plainText
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class Turn(val prompt: String, val output: String, val started: Long, val ended: Long? = null, val exit: Int? = null)

/**
 * A task: a conversation with one agent about one folder in Ubuntu. Each turn is one headless run
 * of the agent; follow-ups resume the agent's own session in the same folder.
 */
class Run(val id: String, val agentId: String, val title: String, val dir: String, val created: Long, turns: List<Turn>) {
    val turns = mutableStateListOf<Turn>().apply { addAll(turns) }
    var running by mutableStateOf(false)
    /** Output of the turn in progress. */
    var live by mutableStateOf("")
    val updated get() = turns.lastOrNull()?.let { it.ended ?: it.started } ?: created
    val failed get() = !running && (turns.lastOrNull()?.exit ?: 0) != 0
    internal var job: Job? = null
    internal val waiters = mutableListOf<CompletableDeferred<Turn>>()

    fun toJson() = JSONObject()
        .put("id", id).put("agent", agentId).put("title", title).put("dir", dir).put("created", created)
        .put("turns", JSONArray(turns.map { t ->
            JSONObject().put("prompt", t.prompt).put("output", t.output).put("started", t.started)
                .apply { t.ended?.let { put("ended", it) }; t.exit?.let { put("exit", it) } }
        }))

    companion object {
        fun fromJson(o: JSONObject): Run {
            val turns = o.getJSONArray("turns").let { a ->
                (0 until a.length()).map { i ->
                    val t = a.getJSONObject(i)
                    Turn(
                        t.getString("prompt"), t.getString("output"), t.getLong("started"),
                        if (t.has("ended")) t.getLong("ended") else null,
                        // A turn that never ended was cut off when the app died.
                        if (t.has("exit")) t.getInt("exit") else -1,
                    )
                }
            }
            return Run(o.getString("id"), o.getString("agent"), o.getString("title"), o.getString("dir"), o.getLong("created"), turns)
        }
    }
}

class Runs(
    private val context: Context,
    private val linux: Linux,
    private val agents: Agents,
    private val settings: Settings,
    private val scope: CoroutineScope,
) {
    private val dir = File(context.filesDir, "runs").apply { mkdirs() }
    val all = mutableStateListOf<Run>()

    init {
        dir.listFiles { f -> f.extension == "json" }?.mapNotNull { f -> runCatching { Run.fromJson(JSONObject(f.readText())) }.getOrNull() }
            ?.sortedByDescending { it.updated }
            ?.let { all.addAll(it) }
    }

    fun get(id: String) = all.firstOrNull { it.id == id || it.id.startsWith(id) }

    val active get() = all.filter { it.running }

    /** Starts a new task. [folder] is a guest path; by default each task gets a folder of its own. */
    fun start(agentId: String, prompt: String, folder: String? = null, auto: Boolean = settings.autoApprove): Run {
        val spec = agents.spec(agentId) ?: throw IllegalArgumentException("No agent called $agentId")
        val created = System.currentTimeMillis()
        val path = folder ?: "${GuestUser.Dither.home}/tasks/" + SimpleDateFormat("yyyy-MM-dd-HHmm", Locale.US).format(Date(created)) + "-" + slug(prompt)
        linux.paths.host(path).mkdirs()
        val run = Run(UUID.randomUUID().toString().take(8), spec.id, prompt.lineSequence().first().take(80), path, created, emptyList())
        all.add(0, run)
        turn(run, prompt, resume = false, auto = auto)
        return run
    }

    fun reply(run: Run, prompt: String, auto: Boolean = settings.autoApprove) {
        if (run.running) return
        all.remove(run)
        all.add(0, run)
        turn(run, prompt, resume = true, auto = auto)
    }

    fun stop(run: Run) {
        run.job?.cancel()
    }

    fun delete(run: Run) {
        stop(run)
        all.remove(run)
        File(dir, "${run.id}.json").delete()
    }

    suspend fun await(run: Run): Turn {
        val waiter = CompletableDeferred<Turn>()
        withContext(Dispatchers.Main) {
            if (!run.running) waiter.complete(run.turns.last()) else run.waiters += waiter
        }
        return waiter.await()
    }

    private fun turn(run: Run, prompt: String, resume: Boolean, auto: Boolean) {
        val spec = agents.spec(run.agentId) ?: return
        val template = when {
            resume && auto && spec.oneshotResumeAuto != null -> spec.oneshotResumeAuto
            resume && spec.oneshotResume != null -> spec.oneshotResume
            auto -> spec.oneshotAuto
            else -> spec.oneshot
        }
        // Agents with no way to resume a headless session get the conversation so far instead.
        val text = if (resume && spec.oneshotResume == null) contextFor(run) + prompt else prompt
        val command = listOf("/usr/local/lib/dither/run.sh") + AgentCatalog.fill(template, text)
        val started = Turn(prompt, "", System.currentTimeMillis())
        run.turns.add(started)
        run.running = true
        run.live = ""
        save(run)
        val reason = "${spec.name} is working#run-${run.id}"
        Keepalive.hold(reason)
        run.job = scope.launch {
            var raw = StringBuilder()
            var exit = -1
            try {
                val result = linux.guest.run(command, cwd = run.dir, env = spec.env + mapOf("DITHER_TASK" to run.id, "CI" to "1", "NO_COLOR" to "1")) { chunk ->
                    raw.append(chunk)
                    if (raw.length > 400_000) raw = StringBuilder(raw.takeLast(300_000))
                    val shown = plainText(raw.toString())
                    scope.launch { run.live = shown }
                }
                exit = result.code
            } catch (e: kotlinx.coroutines.CancellationException) {
                raw.append("\n\nStopped.")
                exit = 130
            } catch (e: Exception) {
                raw.append("\n\n${e.message}")
            } finally {
                val done = started.copy(output = plainText(raw.toString()).trim(), ended = System.currentTimeMillis(), exit = exit)
                withContext(Dispatchers.Main + kotlinx.coroutines.NonCancellable) {
                    run.turns[run.turns.lastIndex] = done
                    run.running = false
                    run.live = ""
                    save(run)
                    run.waiters.forEach { it.complete(done) }
                    run.waiters.clear()
                    Keepalive.release(reason)
                    if (exit != 130) Notifier.taskFinished(context, run, spec, done)
                }
            }
        }
    }

    private fun contextFor(run: Run): String {
        val earlier = run.turns.takeLast(4).joinToString("\n\n") { "User: ${it.prompt}\n\nYou: ${it.output.takeLast(3000)}" }
        return "This continues an earlier conversation in this folder:\n\n$earlier\n\nNow the user says:\n\n"
    }

    private fun save(run: Run) {
        File(dir, "${run.id}.json").writeText(run.toJson().toString())
    }

    private fun slug(text: String) = text.lowercase(Locale.US).replace(Regex("[^a-z0-9]+"), "-").trim('-').take(32).trimEnd('-').ifEmpty { "task" }
}
