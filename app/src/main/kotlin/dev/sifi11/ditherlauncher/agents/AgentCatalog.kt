package dev.sifi11.ditherlauncher.agents

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

class AgentLogin(val command: List<String>?, val hint: String, val env: List<String>, val authFiles: List<String>)

/** One agent from assets/agents/agents.json: how to install, update, remove and run it. */
class AgentSpec(
    val id: String,
    val name: String,
    val vendor: String,
    val summary: String,
    val homepage: String,
    val bin: String,
    val aptPackages: List<String>,
    val needsNode: Boolean,
    val install: String,
    val update: String,
    val uninstall: String,
    val versionCmd: List<String>,
    val login: AgentLogin,
    val interactive: List<String>,
    val interactivePrompt: List<String>?,
    val resume: List<String>?,
    val oneshot: List<String>,
    val oneshotAuto: List<String>,
    val oneshotResume: List<String>?,
    val oneshotResumeAuto: List<String>?,
    val env: Map<String, String>,
    val setup: String?,
    val instructionsFile: String?,
    /** The agent's own skills folder, if it doesn't read the one all agents share and needs links there. */
    val skillsLink: String?,
    val downloadMb: Int,
    val installedMb: Int,
    /** Which [AgentStream] reads the output when [streamArgs] are added; null when the agent only prints text. */
    val stream: String? = null,
    val streamArgs: List<String> = emptyList(),
    /** The "latest session here" flag in the resume commands, and what names one session instead. */
    val sessionFlag: String? = null,
    val sessionArgs: List<String> = emptyList(),
    /** Asks something on the side of {session}, leaving it untouched. */
    val side: List<String>? = null,
    /** Opens the conversation in a terminal with {prompt} typed in; null if the agent can't. */
    val resumePrompt: List<String>? = null,
    /** Commands that set a flag for the rest of a task, e.g. model to --model {value}. */
    val options: Map<String, List<String>> = emptyMap(),
    val commands: List<SlashCommand> = emptyList(),
    /** A shell script that prints the commands the agent has right now, skills and all. */
    val listCommands: String? = null,
    /** How to ask what the account has used; null when the agent has no way to say. */
    val usage: UsageSpec? = null,
)

object AgentCatalog {
    fun load(context: Context): List<AgentSpec> = runCatching {
        parse(JSONObject(context.assets.open("agents/agents.json").bufferedReader().readText()))
    }.onFailure { android.util.Log.e("DitherAgents", "Agent catalog unreadable", it) }.getOrDefault(emptyList())

    fun parse(json: JSONObject): List<AgentSpec> {
        val list = json.getJSONArray("agents")
        return (0 until list.length()).map { spec(list.getJSONObject(it)) }
    }

    private fun spec(o: JSONObject): AgentSpec {
        val login = o.optJSONObject("login") ?: JSONObject()
        val oneshot = o.strings("oneshot")!!
        val oneshotResume = o.strings("oneshotResume")
        return AgentSpec(
            id = o.getString("id"),
            name = o.getString("name"),
            vendor = o.text("vendor"),
            summary = o.text("summary"),
            homepage = o.text("homepage"),
            bin = o.getString("bin"),
            aptPackages = o.strings("aptPackages").orEmpty(),
            needsNode = o.optBoolean("needsNode"),
            install = o.getString("install"),
            update = o.text("update").ifEmpty { o.getString("install") },
            uninstall = o.text("uninstall"),
            versionCmd = o.strings("versionCmd") ?: listOf(o.getString("bin"), "--version"),
            login = AgentLogin(login.strings("cmd"), login.text("hint"), login.strings("env").orEmpty(), login.strings("authFiles").orEmpty()),
            interactive = o.strings("interactive") ?: listOf(o.getString("bin")),
            interactivePrompt = o.strings("interactivePrompt"),
            resume = o.strings("resume"),
            oneshot = oneshot,
            oneshotAuto = o.strings("oneshotAuto") ?: oneshot,
            oneshotResume = oneshotResume,
            oneshotResumeAuto = o.strings("oneshotAutoResume") ?: o.strings("oneshotResumeAuto") ?: oneshotResume,
            env = o.optJSONObject("env")?.let { e -> e.keys().asSequence().associateWith { e.getString(it) } }.orEmpty(),
            setup = o.text("setup").ifEmpty { null },
            instructionsFile = o.text("instructionsFile").ifEmpty { null },
            skillsLink = o.text("skillsLink").ifEmpty { null },
            downloadMb = o.optInt("approxDownloadMb"),
            installedMb = o.optInt("approxInstalledMb"),
            stream = o.text("stream").ifEmpty { null },
            streamArgs = o.strings("streamArgs").orEmpty(),
            sessionFlag = o.text("sessionFlag").ifEmpty { null },
            sessionArgs = o.strings("sessionArgs").orEmpty(),
            side = o.strings("side"),
            resumePrompt = o.strings("resumePrompt"),
            options = o.optJSONObject("options")?.let { e -> e.keys().asSequence().associateWith { e.strings(it).orEmpty() } }.orEmpty(),
            commands = SlashCommands.parse(o.optJSONArray("commands")),
            listCommands = o.text("listCommands").ifEmpty { null },
            usage = o.optJSONObject("usage")?.let { UsageSpec(it.getString("format"), it.getString("script"), it.text("billingUrl").ifEmpty { null }) },
        )
    }

    /** Like optString, except that a JSON null is "" rather than the word "null". */
    private fun JSONObject.text(key: String): String = if (isNull(key)) "" else optString(key)

    private fun JSONObject.strings(key: String): List<String>? {
        val array: JSONArray = optJSONArray(key) ?: return null
        return (0 until array.length()).map { array.getString(it) }
    }

    /** Fills {prompt} in a command template. A template with no {prompt} gets the prompt appended. */
    fun fill(template: List<String>, prompt: String): List<String> =
        if (template.any { "{prompt}" in it }) template.map { if (it == "{prompt}") prompt else it.replace("{prompt}", prompt) }
        else template + prompt

    /** Adds flags to a command template, ahead of the "--" that ends its flags. */
    fun withFlags(template: List<String>, flags: List<String>): List<String> {
        val end = template.indexOf("--")
        return if (end < 0) template + flags else template.take(end) + flags + template.drop(end)
    }

    /** The command for the agent's own screen: fresh, with [prompt] typed in, or back in a conversation ([session], or the folder's latest). */
    fun interactive(spec: AgentSpec, prompt: String? = null, resume: Boolean = false, session: String? = null): List<String> = when {
        resume && prompt != null && spec.resumePrompt != null -> fill(inSession(spec, spec.resumePrompt, session), prompt)
        resume && spec.resume != null -> inSession(spec, spec.resume, session)
        prompt != null && spec.interactivePrompt != null -> fill(spec.interactivePrompt, prompt)
        else -> spec.interactive
    }

    /** The agent's own sign-in, which needs a terminal. */
    fun signIn(spec: AgentSpec): List<String> = spec.login.command ?: interactive(spec, "/login")

    /** Points a resume command at one session rather than the folder's latest. */
    fun inSession(spec: AgentSpec, template: List<String>, session: String?): List<String> =
        if (session == null || spec.sessionFlag == null) template
        else template.flatMap { if (it == spec.sessionFlag) named(spec.sessionArgs, session) else listOf(it) }

    fun named(template: List<String>, session: String) = template.map { it.replace("{session}", session) }
}
