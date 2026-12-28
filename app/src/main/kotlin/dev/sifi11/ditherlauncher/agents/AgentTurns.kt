package dev.sifi11.ditherlauncher.agents

import dev.sifi11.ditherlauncher.linux.GuestRunner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** How every agent command is started, in a terminal or without one. */
internal object AgentLaunch {
    /** Picks up the user's keys and the agent's settings, then becomes the command. */
    private const val WRAPPER = "/usr/local/lib/dither/run.sh"

    fun command(command: List<String>): List<String> = listOf(WRAPPER) + command

    fun script(script: String): List<String> = command(listOf("/bin/bash", "-c", script))

    /** For an agent nobody is sitting in front of: no questions, no colors. */
    fun headless(spec: AgentSpec): Map<String, String> = spec.env + mapOf("CI" to "1", "NO_COLOR" to "1")
}

/** Something to ask an agent, and the conversation it belongs to. */
class Ask(
    val kind: Kind,
    val prompt: String,
    /** The task's id, which the agent's `dither` commands can see. */
    val task: String,
    /** Where the agent works, as a guest path. */
    val folder: String,
    /** The agent's own id for the conversation. An aside needs one; a reply without one goes to the folder's latest. */
    val session: String? = null,
    /** Lets the agent act without asking. An aside never acts. */
    val auto: Boolean = false,
    /** Flags set for the task, by command name, such as model. */
    val options: Map<String, String> = emptyMap(),
    /** The turns before this one, for agents that can't resume a conversation themselves. */
    val earlier: List<Turn> = emptyList(),
) {
    enum class Kind {
        /** A new conversation. */
        Start,
        /** The next message in one. */
        Reply,
        /** A question about one, asked of a copy so the conversation itself doesn't change. */
        Aside,
    }
}

/** What a turn has said, thought and done so far, and the conversation's id once the agent has told. */
class Progress(val parts: List<Part>, val session: String?)

/** How a turn ended. */
class TurnResult(
    val parts: List<Part>,
    /** The answer as plain text, with why the turn was cut short if it was. */
    val answer: String,
    /** The agent's exit code, [STOPPED], or -1 if it couldn't be run. */
    val exit: Int,
    val session: String?,
    /** What it cost in US dollars, from agents that say. */
    val cost: Double?,
    /** True if the agent said it's using an API key rather than a plan. */
    val payAsYouGo: Boolean,
) {
    val stopped get() = exit == STOPPED

    companion object {
        const val STOPPED = 130
    }
}

/**
 * Runs one turn of an agent without a terminal: which command that takes, how it finds its way back
 * to a conversation, reading what it prints, and what to make of it when it fails or is stopped.
 */
class AgentTurns(
    private val guest: GuestRunner,
    /** Decides when progress is shown, by when it calls what it's given. What arrives meanwhile is shown together. */
    private val pace: suspend (show: suspend () -> Unit) -> Unit,
) {
    /**
     * Takes the turn. Always returns a result: a failure is described in it, and cancelling the
     * caller stops the agent and returns what it had said. So the caller must finish up in a
     * NonCancellable context. [onProgress] runs in the caller's own context.
     */
    suspend fun take(spec: AgentSpec, ask: Ask, onProgress: (Progress) -> Unit): TurnResult {
        val plain = command(spec, ask)
        var stream = AgentStream.of(spec.stream)
        var note: String? = null
        var exit = -1
        try {
            exit = read(spec, ask, AgentCatalog.withFlags(plain, spec.streamArgs), stream, onProgress)
            // An older or newer agent may not know the streaming flags. It did nothing yet, so ask for plain text.
            if (ask.kind != Ask.Kind.Aside && exit != 0 && spec.stream != null && !stream.understood && badFlag.containsMatchIn(stream.answer())) {
                stream = PlainStream()
                exit = read(spec, ask, plain, stream, onProgress)
            }
        } catch (e: CancellationException) {
            note = "Stopped."
            exit = TurnResult.STOPPED
        } catch (e: Exception) {
            note = e.message ?: "Couldn't ask".takeIf { ask.kind == Ask.Kind.Aside }
            exit = -1
        }
        stream.finish()
        return TurnResult(
            // "Stopped" is shown from the exit code.
            parts = stream.parts() + listOfNotNull(note?.takeIf { exit != TurnResult.STOPPED }?.let { Part(Part.Kind.Text, it) }),
            answer = listOfNotNull(stream.answer().ifEmpty { null }, note).joinToString("\n\n"),
            exit = exit,
            session = stream.session,
            cost = stream.cost,
            payAsYouGo = stream.payAsYouGo,
        )
    }

    /** The command template for [ask], without the streaming flags or the prompt. */
    private fun command(spec: AgentSpec, ask: Ask): List<String> {
        val template = when (ask.kind) {
            Ask.Kind.Start -> if (ask.auto) spec.oneshotAuto else spec.oneshot
            Ask.Kind.Reply -> AgentCatalog.inSession(
                spec,
                spec.oneshotResumeAuto?.takeIf { ask.auto } ?: spec.oneshotResume ?: if (ask.auto) spec.oneshotAuto else spec.oneshot,
                ask.session,
            )
            Ask.Kind.Aside -> AgentCatalog.named(
                requireNotNull(spec.side) { "${spec.name} can't answer on the side" },
                requireNotNull(ask.session) { "There's no conversation to ask about" },
            )
        }
        val flags = ask.options.entries.sortedBy { it.key }.flatMap { (name, value) -> spec.options[name].orEmpty().map { it.replace("{value}", value) } }
        return AgentCatalog.withFlags(template, flags)
    }

    /** Runs the agent to its end, passing on what it says at the [pace] allowed. */
    private suspend fun read(
        spec: AgentSpec, ask: Ask, template: List<String>, stream: AgentStream, onProgress: (Progress) -> Unit,
    ): Int = coroutineScope {
        val news = Channel<Unit>(Channel.CONFLATED)
        val painter = launch {
            for (unused in news) pace {
                onProgress(withContext(Dispatchers.Default) { synchronized(stream) { Progress(stream.parts(), stream.session) } })
            }
        }
        try {
            guest.run(
                AgentLaunch.command(AgentCatalog.fill(template, prompt(spec, ask))),
                cwd = ask.folder, env = AgentLaunch.headless(spec) + ("DITHER_TASK" to ask.task), keep = 4096,
            ) { chunk ->
                synchronized(stream) { stream.feed(chunk) }
                news.trySend(Unit)
            }.code.also { synchronized(stream) { stream.finish() } }
        } finally {
            painter.cancel()
        }
    }

    /** Agents with no way to resume a headless session get the conversation so far instead. */
    private fun prompt(spec: AgentSpec, ask: Ask): String {
        if (ask.kind != Ask.Kind.Reply || spec.oneshotResume != null) return ask.prompt
        val earlier = ask.earlier.takeLast(4).joinToString("\n\n") { "User: ${it.prompt}\n\nYou: ${it.output.takeLast(3000)}" }
        return "This continues an earlier conversation in this folder:\n\n$earlier\n\nNow the user says:\n\n${ask.prompt}"
    }

    private companion object {
        val badFlag = Regex("unknown option|unexpected argument|unrecognized|unknown flag", RegexOption.IGNORE_CASE)
    }
}
