package dev.sifi11.ditherlauncher.home

import android.content.Context
import androidx.compose.runtime.mutableStateListOf
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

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
    val updated: Long = System.currentTimeMillis(),
) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("title", title).put("body", body).put("updated", updated).apply {
        progress?.let { put("progress", it.toDouble()) }
        actionLabel?.let { put("actionLabel", it) }
        actionUrl?.let { put("actionUrl", it) }
        actionRun?.let { put("actionRun", it) }
        actionPrompt?.let { put("actionPrompt", it) }
    }

    companion object {
        fun fromJson(o: JSONObject) = Card(
            o.getString("id"), o.getString("title"), o.optString("body"),
            if (o.has("progress")) o.getDouble("progress").toFloat() else null,
            o.optString("actionLabel").ifEmpty { null }, o.optString("actionUrl").ifEmpty { null },
            o.optString("actionRun").ifEmpty { null }, o.optString("actionPrompt").ifEmpty { null },
            o.optLong("updated"),
        )
    }
}

class Cards(context: Context) {
    private val file = File(context.filesDir, "cards.json")
    val all = mutableStateListOf<Card>()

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
