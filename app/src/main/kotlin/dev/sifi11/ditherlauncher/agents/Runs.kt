package dev.sifi11.ditherlauncher.agents

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.sifi11.ditherlauncher.DitherApp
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
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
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
    private val settings: Settings,
    private val usage: Usage,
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
        val side = spec.side ?: return false
        val session = run.session ?: return false
        val aside = Aside(question)
        run.asides.add(aside)
        val command = AgentCatalog.fill(AgentCatalog.withFlags(AgentCatalog.named(side, session), spec.streamArgs + flags(run, spec)), question)
        val reason = "${spec.name} is answering#aside-${System.identityHashCode(aside)}"
        Keepalive.hold(reason, task = true)
        aside.job = scope.launch {
            val stream = AgentStream.of(spec.stream)
            var error: String? = null
            try {
                read(run, spec, command, stream) { aside.parts = it }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "Couldn't ask"
            } finally {
                withContext(Dispatchers.Main + kotlinx.coroutines.NonCancellable) {
                    aside.parts = stream.parts() + listOfNotNull(error?.let { Part(Part.Kind.Text, it) })
                    aside.running = false
                    usage.finished(spec, stream)
                    Keepalive.release(reason)
                }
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
        val template = when {
            resume && auto && spec.oneshotResumeAuto != null -> spec.oneshotResumeAuto
            resume && spec.oneshotResume != null -> spec.oneshotResume
            auto -> spec.oneshotAuto
            else -> spec.oneshot
        }
        // Agents with no way to resume a headless session get the conversation so far instead.
        val text = if (resume && spec.oneshotResume == null) contextFor(run) + prompt else prompt
        val plain = AgentCatalog.withFlags(if (resume) AgentCatalog.inSession(spec, template, run.session) else template, flags(run, spec))
        val started = Turn(prompt, "", System.currentTimeMillis())
        run.turns.add(started)
        run.running = true
        run.live = emptyList()
        run.fresh = false
        save(run)
        val reason = "${spec.name} is working#run-${run.id}"
        Keepalive.hold(reason, task = true)
        run.job = scope.launch {
            var stream = AgentStream.of(spec.stream)
            var note: String? = null
            var exit = -1
            try {
                exit = read(run, spec, AgentCatalog.fill(AgentCatalog.withFlags(plain, spec.streamArgs), text), stream) { show(run, stream, it) }
                // An older or newer agent may not know the streaming flags. It did nothing yet, so ask for plain text.
                if (exit != 0 && spec.stream != null && !stream.understood && badFlag.containsMatchIn(stream.answer())) {
                    stream = PlainStream()
                    exit = read(run, spec, AgentCatalog.fill(plain, text), stream) { show(run, stream, it) }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                note = "Stopped."
                exit = 130
            } catch (e: Exception) {
                note = e.message
            } finally {
                stream.finish()
                val done = started.copy(
                    output = listOfNotNull(stream.answer().ifEmpty { null }, note).joinToString("\n\n"),
                    ended = System.currentTimeMillis(),
                    exit = exit,
                    // "Stopped" is shown from the exit code.
                    parts = stream.parts() + listOfNotNull(note?.takeIf { exit != 130 }?.let { Part(Part.Kind.Text, it) }),
                )
                withContext(Dispatchers.Main + kotlinx.coroutines.NonCancellable) {
                    run.turns[run.turns.lastIndex] = done
                    stream.session?.let { run.session = it }
                    run.running = false
                    run.live = emptyList()
                    save(run)
                    run.waiters.forEach { it.complete(done) }
                    run.waiters.clear()
                    usage.finished(spec, stream)
                    Keepalive.release(reason)
                    if (exit != 130) Notifier.taskFinished(context, run, spec, done)
                }
            }
        }
    }

    private fun flags(run: Run, spec: AgentSpec): List<String> =
        run.options.entries.sortedBy { it.key }.flatMap { (name, value) -> spec.options[name].orEmpty().map { it.replace("{value}", value) } }

    private fun show(run: Run, stream: AgentStream, parts: List<Part>) {
        run.live = parts
        // Known from the first event, so /btw works during a task's very first turn.
        stream.session?.let { if (run.session != it) run.session = it }
    }

    /** Runs the agent, passing on what it says many times a second but never faster than a screen can show. */
    private suspend fun read(run: Run, spec: AgentSpec, command: List<String>, stream: AgentStream, show: (List<Part>) -> Unit): Int = coroutineScope {
        val news = Channel<Unit>(Channel.CONFLATED)
        val painter = launch {
            for (unused in news) {
                // Nobody sees it while the launcher is in the background; the finished turn is built from the stream itself.
                DitherApp.instance.visible.first { it }
                show(withContext(Dispatchers.Default) { synchronized(stream) { stream.parts() } })
                // Each showing lays the whole answer out again.
                delay(if (settings.batterySaver) 250 else 60)
            }
        }
        try {
            val env = spec.env + mapOf("DITHER_TASK" to run.id, "CI" to "1", "NO_COLOR" to "1")
            linux.guest.run(listOf("/usr/local/lib/dither/run.sh") + command, cwd = run.dir, env = env, keep = 4096) { chunk ->
                synchronized(stream) { stream.feed(chunk) }
                news.trySend(Unit)
            }.code.also { synchronized(stream) { stream.finish() } }
        } finally {
            painter.cancel()
        }
    }

    private fun contextFor(run: Run): String {
        val earlier = run.turns.takeLast(4).joinToString("\n\n") { "User: ${it.prompt}\n\nYou: ${it.output.takeLast(3000)}" }
        return "This continues an earlier conversation in this folder:\n\n$earlier\n\nNow the user says:\n\n"
    }

    private fun save(run: Run) {
        File(dir, "${run.id}.json").writeText(run.toJson().toString())
    }

    private val badFlag = Regex("unknown option|unexpected argument|unrecognized|unknown flag", RegexOption.IGNORE_CASE)

    private fun slug(text: String) = text.lowercase(Locale.US).replace(Regex("[^a-z0-9]+"), "-").trim('-').take(32).trimEnd('-').ifEmpty { "task" }
}
