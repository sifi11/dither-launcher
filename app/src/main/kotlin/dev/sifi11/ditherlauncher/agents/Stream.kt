package dev.sifi11.ditherlauncher.agents

import dev.sifi11.ditherlauncher.linux.plainText
import org.json.JSONArray
import org.json.JSONObject

/** One piece of an agent's turn, in the order it happened: words, a thought, or a tool it used. */
data class Part(
    val kind: Kind,
    /** The words or the thought. For a tool, one line saying what it did. */
    val text: String,
    /** What a tool answered. */
    val detail: String = "",
    val done: Boolean = true,
    val failed: Boolean = false,
) {
    enum class Kind { Text, Thinking, Tool }

    fun toJson(): JSONObject = JSONObject().put("kind", kind.name).put("text", text)
        .apply { if (detail.isNotEmpty()) put("detail", detail); if (failed) put("failed", true) }

    companion object {
        fun fromJson(o: JSONObject): Part? {
            val kind = Kind.entries.firstOrNull { it.name == o.optString("kind") } ?: return null
            return Part(kind, o.optString("text"), o.optString("detail"), failed = o.optBoolean("failed"))
        }
    }
}

/**
 * Reads what a headless agent prints, as it arrives. Fed from one thread; [parts] is a copy that is
 * safe to hand to another.
 */
abstract class AgentStream {
    /** The agent's own id for this conversation, once it has said. */
    var session: String? = null
        protected set

    /** What this turn cost in US dollars at list price, from agents that say. */
    var cost: Double? = null
        protected set

    /** True once the agent has said it's using an API key rather than a plan. */
    var payAsYouGo = false
        protected set

    abstract fun feed(chunk: String)
    open fun finish() {}
    abstract fun parts(): List<Part>

    /** The answer as plain text, for notifications, `dither ask` and task lists. */
    abstract fun answer(): String

    /** False while nothing the agent printed was in the format asked for. */
    abstract val understood: Boolean

    companion object {
        fun of(format: String?): AgentStream = when (format) {
            "claude" -> ClaudeStream()
            "codex" -> CodexStream()
            "opencode" -> OpenCodeStream()
            else -> PlainStream()
        }
    }
}

/** Agents that only print text: all of it is words. */
class PlainStream : AgentStream() {
    private var raw = StringBuilder()

    override fun feed(chunk: String) {
        raw.append(chunk)
        if (raw.length > 400_000) raw = StringBuilder(raw.takeLast(300_000))
    }

    override fun parts(): List<Part> = answer().let { if (it.isEmpty()) emptyList() else listOf(Part(Part.Kind.Text, it)) }
    override fun answer() = plainText(raw.toString()).trim()
    override val understood get() = true
}

/** Agents that print one JSON event a line. Lines that aren't JSON (warnings, crashes) are kept as [stray]. */
abstract class JsonStream : AgentStream() {
    protected class Building(val kind: Part.Kind, text: String = "", var done: Boolean = false) {
        val text = StringBuilder(text)
        var input = StringBuilder()
        var name = ""
        var detail = ""
        var failed = false
    }

    protected val building = mutableListOf<Building>()
    private val line = StringBuilder()
    private var skipping = false
    private val stray = StringBuilder()
    private var events = 0

    /** The agent's own account of why the turn failed. */
    protected var failure: String? = null

    override val understood get() = events > 0

    override fun feed(chunk: String) {
        var from = 0
        while (true) {
            val end = chunk.indexOf('\n', from)
            val piece = chunk.substring(from, if (end < 0) chunk.length else end)
            if (!skipping) line.append(piece)
            // A single event this large is a tool result nobody will read on a phone.
            if (line.length > MAX_LINE) {
                line.setLength(0)
                skipping = true
            }
            if (end < 0) return
            if (!skipping) take(line.toString())
            line.setLength(0)
            skipping = false
            from = end + 1
        }
    }

    override fun finish() {
        if (line.isNotEmpty()) take(line.toString())
        line.setLength(0)
        building.forEach { it.done = true }
    }

    private fun take(text: String) {
        if (text.isBlank()) return
        val json = if (text.trimStart().startsWith("{")) runCatching { JSONObject(text) }.getOrNull() else null
        if (json == null || json.text("type").isEmpty()) {
            if (stray.length < 20_000) stray.append(text).append('\n')
            return
        }
        events++
        // One event in a shape this version doesn't know must not lose the rest of the turn.
        runCatching { event(json) }
    }

    protected abstract fun event(e: JSONObject)

    protected fun add(kind: Part.Kind, text: String = "", done: Boolean = true) = Building(kind, text, done).also { building += it }

    override fun parts(): List<Part> {
        val parts = building.mapNotNull { b ->
            val text = b.text.toString().trim()
            // An agent may think without saying what: worth showing only while it's happening.
            if (text.isEmpty() && (b.kind == Part.Kind.Text || b.done)) null
            else Part(b.kind, text, b.detail.trim().take(MAX_DETAIL), b.done, b.failed)
        }
        val said = parts.any { it.kind == Part.Kind.Text }
        val extra = failure?.takeIf { f -> parts.none { it.kind == Part.Kind.Text && f in it.text } }
            ?: plainText(stray.toString()).trim().takeIf { it.isNotEmpty() && !said && building.all { b -> b.done } }
        return (if (extra == null) parts else parts + Part(Part.Kind.Text, extra)).takeLast(MAX_PARTS)
    }

    override fun answer(): String = parts().filter { it.kind == Part.Kind.Text }.joinToString("\n\n") { it.text }

    protected fun JSONObject.text(key: String): String = if (isNull(key)) "" else optString(key)

    protected fun summary(tool: String, input: JSONObject?): String {
        val what = input?.let { i ->
            listOf("command", "file_path", "filePath", "path", "pattern", "query", "url", "description", "prompt", "skill")
                .firstNotNullOfOrNull { k -> (i.opt(k) as? String)?.takeIf { it.isNotBlank() } }
        }
        val name = tool.removePrefix("mcp__").replace("__", ": ")
        return if (what == null) name else "$name  ${what.lineSequence().first().take(200)}"
    }

    protected companion object {
        const val MAX_LINE = 4_000_000
        const val MAX_DETAIL = 2000
        const val MAX_PARTS = 400
    }
}

/** `claude -p --output-format stream-json --verbose --include-partial-messages`. */
class ClaudeStream : JsonStream() {
    private val blocks = HashMap<Int, Building>()
    private val tools = HashMap<String, Building>()
    private val streamed = HashSet<String>()
    private var result: String? = null

    override fun event(e: JSONObject) {
        // A subagent's own steps; its Task call already stands for them here.
        if (e.text("parent_tool_use_id").isNotEmpty()) return
        e.text("session_id").ifEmpty { null }?.let { session = it }
        when (e.text("type")) {
            "system" -> if (e.text("subtype") == "init") payAsYouGo = e.text("apiKeySource").let { it.isNotEmpty() && it != "none" }
            "stream_event" -> partial(e.getJSONObject("event"))
            "assistant" -> {
                val message = e.getJSONObject("message")
                // Already seen word by word. Answers to slash commands only arrive whole.
                if (message.text("id") !in streamed) message.optJSONArray("content").objects().forEach { whole(it) }
            }
            "user" -> e.optJSONObject("message")?.optJSONArray("content").objects().filter { it.text("type") == "tool_result" }.forEach { r ->
                tools[r.text("tool_use_id")]?.apply {
                    detail = (r.opt("content") as? JSONArray)?.objects()?.joinToString("\n") { it.text("text") } ?: r.text("content")
                    failed = r.optBoolean("is_error")
                    done = true
                }
            }
            "result" -> {
                result = e.text("result")
                // total_cost_usd counts the whole conversation again after every reply; this is the turn alone.
                e.optJSONObject("model_usage_since_last_result")?.let { models ->
                    cost = (cost ?: 0.0) + models.keys().asSequence().sumOf { models.optJSONObject(it)?.optDouble("costUSD", 0.0) ?: 0.0 }
                }
                if (e.optBoolean("is_error")) failure = result?.ifBlank { null } ?: e.optJSONArray("errors")?.join("\n") ?: e.text("subtype")
            }
        }
    }

    private fun partial(event: JSONObject) {
        val index = event.optInt("index")
        when (event.text("type")) {
            "message_start" -> {
                blocks.clear()
                streamed += event.getJSONObject("message").text("id")
            }
            "content_block_start" -> {
                val block = event.getJSONObject("content_block")
                val type = block.text("type")
                when {
                    type == "text" -> blocks[index] = add(Part.Kind.Text, block.text("text"), done = false)
                    type == "thinking" -> blocks[index] = add(Part.Kind.Thinking, block.text("thinking"), done = false)
                    type.endsWith("tool_use") -> blocks[index] = tool(block)
                }
            }
            "content_block_delta" -> {
                val delta = event.getJSONObject("delta")
                val block = blocks[index] ?: return
                when (delta.text("type")) {
                    "text_delta" -> block.text.append(delta.text("text"))
                    "thinking_delta" -> block.text.append(delta.text("thinking"))
                    "input_json_delta" -> block.input.append(delta.text("partial_json"))
                }
            }
            "content_block_stop" -> blocks.remove(index)?.let { block ->
                if (block.kind != Part.Kind.Tool) block.done = true
                else runCatching { JSONObject(block.input.toString()) }.getOrNull()?.let {
                    block.text.setLength(0)
                    block.text.append(summary(block.name, it))
                }
            }
        }
    }

    private fun whole(block: JSONObject) {
        when (block.text("type")) {
            "text" -> add(Part.Kind.Text, block.text("text"))
            "thinking" -> add(Part.Kind.Thinking, block.text("thinking"))
            "tool_use" -> tool(block)
        }
    }

    private fun tool(block: JSONObject): Building {
        val name = block.text("name")
        return add(Part.Kind.Tool, summary(name, block.optJSONObject("input")), done = false).also {
            it.name = name
            tools[block.text("id")] = it
        }
    }

    override fun answer() = result?.trim()?.ifEmpty { null } ?: super.answer()
}

/** `codex exec --json`: whole items, each reported as it starts, changes and ends. */
class CodexStream : JsonStream() {
    private val items = HashMap<String, Building>()

    override fun event(e: JSONObject) {
        when (e.text("type")) {
            "thread.started" -> session = e.text("thread_id").ifEmpty { null }
            "item.started", "item.updated", "item.completed" -> item(e.getJSONObject("item"), e.text("type") == "item.completed")
            "turn.failed" -> failure = e.optJSONObject("error")?.text("message")
            // Also sent for a dropped connection Codex then recovers from, so a finished turn clears it.
            "error" -> failure = e.text("message")
            "turn.completed" -> failure = null
        }
    }

    private fun item(item: JSONObject, completed: Boolean) {
        val kind = when (item.text("type")) {
            "agent_message" -> Part.Kind.Text
            "reasoning" -> Part.Kind.Thinking
            else -> Part.Kind.Tool
        }
        val text = when (item.text("type")) {
            "agent_message", "reasoning" -> item.text("text")
            "command_execution" -> item.text("command")
            "file_change" -> "Edit  " + item.optJSONArray("changes").objects().joinToString(", ") { it.text("path") }
            "mcp_tool_call" -> "${item.text("server")}: ${item.text("tool")}"
            "web_search" -> "Search  ${item.text("query")}"
            "todo_list" -> "Plan"
            "error" -> item.text("message")
            else -> item.text("type").replace('_', ' ')
        }
        val part = items.getOrPut(item.text("id")) { add(kind, done = false) }
        part.text.setLength(0)
        part.text.append(text)
        part.detail = if (item.text("type") == "todo_list") {
            item.optJSONArray("items").objects().joinToString("\n") { (if (it.optBoolean("completed")) "[x] " else "[ ] ") + it.text("text") }
        } else item.text("aggregated_output")
        part.failed = item.text("status") == "failed" || item.optInt("exit_code") != 0 || item.text("type") == "error"
        part.done = completed
    }

    /** Codex's last message is its answer; the ones before it say what it's about to do. */
    override fun answer() = failure ?: building.lastOrNull { it.kind == Part.Kind.Text && it.text.isNotBlank() }?.text?.trim()?.toString() ?: super.answer()
}

/** `opencode run --format json --thinking`: each thought, tool and paragraph once it's complete. */
class OpenCodeStream : JsonStream() {
    override fun event(e: JSONObject) {
        e.text("sessionID").ifEmpty { null }?.let { session = it }
        val part = e.optJSONObject("part")
        when (e.text("type")) {
            "text" -> part?.let { add(Part.Kind.Text, it.text("text")) }
            "reasoning" -> part?.let { add(Part.Kind.Thinking, it.text("text")) }
            "tool_use" -> part?.let {
                val state = it.optJSONObject("state")
                add(Part.Kind.Tool, summary(it.text("tool"), state?.optJSONObject("input"))).apply {
                    detail = state?.text("output").orEmpty().ifEmpty { state?.text("error").orEmpty() }
                    failed = state?.text("status") == "error"
                }
            }
            "error" -> failure = e.optJSONObject("error")?.let { err -> err.optJSONObject("data")?.text("message")?.ifEmpty { null } ?: err.text("message").ifEmpty { err.text("name") } }
                ?: e.text("error").ifEmpty { "OpenCode stopped with an error" }
        }
    }
}

private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
