package dev.sifi11.ditherlauncher.home

import android.content.Context
import androidx.compose.runtime.mutableStateListOf
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/** A line of a card that opens a link when tapped. */
data class CardLink(val url: String, val text: String) {
    companion object {
        /** Reads `<url> <text>`, as `dither card --link` takes it. A URL has no spaces, so the first one ends it. */
        fun parse(value: String): CardLink {
            val url = value.trim().substringBefore(' ')
            require(Regex("[A-Za-z][A-Za-z0-9+.-]*:.+").matches(url)) { "--link takes \"<url> <text>\", with a scheme like https:// on the URL" }
            return CardLink(url, value.trim().substringAfter(' ', "").trim().ifEmpty { url })
        }

        /** Every `--link` in a command, in order; null if there are none. An empty one adds nothing, so alone it clears the links. */
        fun fromArgs(args: List<String>): List<CardLink>? {
            val values = args.mapIndexedNotNull { i, a ->
                when {
                    a == "--link" -> args.getOrNull(i + 1)?.takeIf { !it.startsWith("--") }.orEmpty()
                    a.startsWith("--link=") -> a.removePrefix("--link=")
                    else -> null
                }
            }
            return if (values.isEmpty()) null else values.filter { it.isNotBlank() }.map(::parse)
        }
    }
}

/**
 * A card on the home screen that an agent made with `dither card`. Cards are how agents build the
 * home screen: a status, a reminder, a progress bar, a button that runs something.
 */
data class Card(
    val id: String,
    val title: String,
    val body: String = "",
    val progress: Float? = null,
    val actionLabel: String? = null,
    /** What the button does: a URL to open, a shell command to run in a terminal, or a prompt for the default agent. */
    val actionUrl: String? = null,
    val actionRun: String? = null,
    val actionPrompt: String? = null,
    val links: List<CardLink> = emptyList(),
    /** A shell command that brings the card up to date. It runs in the background, from an icon in the card's corner. */
    val refresh: String? = null,
    val updated: Long = System.currentTimeMillis(),
) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("title", title).put("body", body).put("updated", updated).apply {
        progress?.let { put("progress", it.toDouble()) }
        actionLabel?.let { put("actionLabel", it) }
        actionUrl?.let { put("actionUrl", it) }
        actionRun?.let { put("actionRun", it) }
        actionPrompt?.let { put("actionPrompt", it) }
        if (links.isNotEmpty()) put("links", JSONArray(links.map { JSONObject().put("url", it.url).put("text", it.text) }))
        refresh?.let { put("refresh", it) }
    }

    companion object {
        fun fromJson(o: JSONObject) = Card(
            o.getString("id"), o.getString("title"), o.optString("body"),
            if (o.has("progress")) o.getDouble("progress").toFloat() else null,
            o.optString("actionLabel").ifEmpty { null }, o.optString("actionUrl").ifEmpty { null },
            o.optString("actionRun").ifEmpty { null }, o.optString("actionPrompt").ifEmpty { null },
            o.optJSONArray("links")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.orEmpty()
                .map { CardLink(it.getString("url"), it.getString("text")) },
            o.optString("refresh").ifEmpty { null },
            o.optLong("updated"),
        )
    }
}

class Cards(context: Context) {
    private val file = File(context.filesDir, "cards.json")
    val all = mutableStateListOf<Card>()
    /** The ids of cards whose refresh command is running. */
    val refreshing = mutableStateListOf<String>()

    init {
        runCatching {
            val array = JSONArray(file.readText())
            all.addAll((0 until array.length()).map { Card.fromJson(array.getJSONObject(it)) })
        }
    }

    fun put(card: Card) {
        val index = all.indexOfFirst { it.id == card.id }
        if (index >= 0) all[index] = card else all.add(0, card)
        save()
    }

    fun remove(id: String): Boolean = all.removeAll { it.id == id }.also { save() }

    private fun save() = file.writeText(JSONArray(all.map { it.toJson() }).toString())
}
