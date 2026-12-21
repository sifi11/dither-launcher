package dev.sifi11.ditherlauncher.data

import android.content.Context
import androidx.compose.runtime.mutableStateMapOf
import kotlin.reflect.KProperty

/**
 * Prompts typed but not sent yet: one for the home screen and one for each task. They live here rather
 * than in the screens, which forget everything once another one is shown, and are written to disk so
 * they also outlast the launcher's process.
 */
class Drafts(context: Context) {
    private val prefs = context.getSharedPreferences("drafts", Context.MODE_PRIVATE)
    private val texts = mutableStateMapOf<String, String>().apply {
        prefs.all.forEach { (key, value) -> if (value is String) put(key, value) }
    }

    val home = Draft("home")
    fun task(id: String) = Draft("task:$id")

    /** One prompt field's text, observable by Compose. Setting it to nothing forgets it. */
    inner class Draft(private val key: String) {
        operator fun getValue(thisRef: Any?, property: KProperty<*>): String = texts[key].orEmpty()
        operator fun setValue(thisRef: Any?, property: KProperty<*>, value: String) {
            if (value.isEmpty()) {
                texts.remove(key)
                prefs.edit().remove(key).apply()
            } else {
                texts[key] = value
                prefs.edit().putString(key, value).apply()
            }
        }
    }
}
