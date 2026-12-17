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
    val downloadMb: Int,
    val installedMb: Int,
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
            downloadMb = o.optInt("approxDownloadMb"),
            installedMb = o.optInt("approxInstalledMb"),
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
}
