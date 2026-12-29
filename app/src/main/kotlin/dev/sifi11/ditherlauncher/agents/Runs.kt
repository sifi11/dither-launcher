package dev.sifi11.ditherlauncher.agents

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.sifi11.ditherlauncher.Keepalive
import dev.sifi11.ditherlauncher.Notifier
import dev.sifi11.ditherlauncher.data.Settings
import dev.sifi11.ditherlauncher.linux.GuestUser
import dev.sifi11.ditherlauncher.linux.Linux
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class Turn(
    val prompt: String,
    /** The answer as plain text. */
    val output: String,
    val started: Long,
    val ended: Long? = null,
    val exit: Int? = null,
    /** Everything the agent said, thought and did. Empty in tasks saved before this was kept. */
    val parts: List<Part> = emptyList(),
)

/** A question asked with /btw. It is never saved: it isn't part of the conversation. */
class Aside(val question: String) {
    var parts by mutableStateOf<List<Part>>(emptyList())
    var running by mutableStateOf(true)
    internal var job: Job? = null
}

/**
 * A task: a conversation with one agent about one folder in Ubuntu. Each turn is one headless run
 * of the agent; follow-ups resume the agent's own session in the same folder.
 */
class Run(val id: String, val agentId: String, val title: String, val dir: String, val created: Long, turns: List<Turn>) {
    val turns = mutableStateListOf<Turn>().apply { addAll(turns) }
    var running by mutableStateOf(false)
    /** What the turn in progress has said, thought and done so far. */
    var live by mutableStateOf<List<Part>>(emptyList())
    val asides = mutableStateListOf<Aside>()
    /** The agent's own id for the conversation, so follow-ups never pick up another one in the folder. */
    var session by mutableStateOf<String?>(null)
    /** True after /clear: the next message starts a new conversation. */
    var fresh by mutableStateOf(false)
    /** Flags set with commands such as /model, by command name. */
    val options = mutableStateMapOf<String, String>()
    val updated get() = turns.lastOrNull()?.let { it.ended ?: it.started } ?: created
    val failed get() = !running && (turns.lastOrNull()?.exit ?: 0) != 0
    internal var job: Job? = null
    internal val waiters = mutableListOf<CompletableDeferred<Turn>>()

    fun toJson() = JSONObject()
        .put("id", id).put("agent", agentId).put("title", title).put("dir", dir).put("created", created)
        .apply { session?.let { put("session", it) }; if (fresh) put("fresh", true) }
        .put("options", JSONObject(options.toMap()))
        .put("turns", JSONArray(turns.map { t ->
            JSONObject().put("prompt", t.prompt).put("output", t.output).put("started", t.started)
                .apply { t.ended?.let { put("ended", it) }; t.exit?.let { put("exit", it) } }
                .apply { if (t.parts.isNotEmpty()) put("parts", JSONArray(t.parts.map { it.toJson() })) }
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
                        parts = t.optJSONArray("parts")?.let { p -> (0 until p.length()).mapNotNull { Part.fromJson(p.getJSONObject(it)) } }.orEmpty(),
                    )
                }
            }
            return Run(o.getString("id"), o.getString("agent"), o.getString("title"), o.getString("dir"), o.getLong("created"), turns).apply {
                session = o.optString("session").ifEmpty { null }
                fresh = o.optBoolean("fresh")
                o.optJSONObject("options")?.let { saved -> saved.keys().forEach { options[it] = saved.getString(it) } }
            }
        }
    }
}

class Runs(
    private val context: Context,
    private val linux: Linux,
    private val agents: Agents,
    private val turns: AgentTurns,
    private val settings: Settings,
    private val usage: Usage,
    private val scope: CoroutineScope,
    /** What an agent is sent for what was typed, which stays what's shown. */
    private val phrase: (AgentSpec, String) -> String = { _, prompt -> prompt },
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
        turn(run, prompt, resume = !run.fresh, auto = auto)
    }

    /** Forgets the conversation but keeps the folder and what's on screen. */
    fun startOver(run: Run) {
        run.session = null
        run.fresh = true
        save(run)
    }

    /** Sets a flag, such as the model, for the rest of this task. */
    fun setOption(run: Run, name: String, value: String) {
        run.options[name] = value
        save(run)
    }

    /**
     * Asks a question about the conversation without adding to it. It runs beside the task, on a
     * copy of the session, so it works while the agent is busy. False if there's no session yet.
     */
    fun aside(run: Run, question: String): Boolean {
        val spec = agents.spec(run.agentId) ?: return false
        if (spec.side == null || run.session == null) return false
        val aside = Aside(question)
        run.asides.add(aside)
        val ask = Ask(Ask.Kind.Aside, question, run.id, run.dir, run.session, options = run.options.toMap())
        val hold = Keepalive.hold("${spec.name} is answering", task = true)
        aside.job = scope.launch {
            val result = turns.take(spec, ask) { aside.parts = it.parts }
            withContext(Dispatchers.Main + NonCancellable) {
                aside.parts = result.parts
                aside.running = false
                usage.finished(spec, result)
                hold.release()
            }
        }
        return true
    }

    fun dismiss(run: Run, aside: Aside) {
        aside.job?.cancel()
        run.asides.remove(aside)
    }

    fun stop(run: Run) {
        run.job?.cancel()
    }

    /** Deletes a task but not its folder. Calling what this returns puts a finished task back in its place. */
    fun delete(run: Run): () -> Unit {
        stop(run)
        run.asides.toList().forEach { dismiss(run, it) }
        // Found again by its neighbour: tasks may be added or moved before it's put back.
        val next = all.getOrNull(all.indexOf(run) + 1)
        all.remove(run)
        File(dir, "${run.id}.json").delete()
        return {
            if (run !in all) {
                val at = all.indexOf(next)
                all.add(if (at >= 0) at else all.size, run)
                save(run)
            }
        }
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
        val ask = Ask(
            if (resume) Ask.Kind.Reply else Ask.Kind.Start, phrase(spec, prompt), run.id, run.dir, run.session, auto, run.options.toMap(), earlier = run.turns.toList(),
        )
        val started = Turn(prompt, "", System.currentTimeMillis())
        run.turns.add(started)
        run.running = true
        run.live = emptyList()
        run.fresh = false
        save(run)
        val hold = Keepalive.hold("${spec.name} is working", task = true)
        run.job = scope.launch {
            val result = turns.take(spec, ask) { now ->
                run.live = now.parts
                // Known from the first event, so /btw works during a task's very first turn.
                now.session?.let { if (run.session != it) run.session = it }
            }
            val done = started.copy(output = result.answer, ended = System.currentTimeMillis(), exit = result.exit, parts = result.parts)
            withContext(Dispatchers.Main + NonCancellable) {
                run.turns[run.turns.lastIndex] = done
                result.session?.let { run.session = it }
                run.running = false
                run.live = emptyList()
                save(run)
                run.waiters.forEach { it.complete(done) }
                run.waiters.clear()
                usage.finished(spec, result)
                hold.release()
                if (!result.stopped) Notifier.taskFinished(context, run, spec, done)
            }
        }
    }

    private fun save(run: Run) {
        // Deleting a task that's working stops it, and its last turn ends after that: the file must stay gone.
        if (run !in all) return
        File(dir, "${run.id}.json").writeText(run.toJson().toString())
    }

    private fun slug(text: String) = text.lowercase(Locale.US).replace(Regex("[^a-z0-9]+"), "-").trim('-').take(32).trimEnd('-').ifEmpty { "task" }
}
