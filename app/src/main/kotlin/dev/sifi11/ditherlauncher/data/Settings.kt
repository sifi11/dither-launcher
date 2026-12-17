package dev.sifi11.ditherlauncher.data

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import design.dither.theme.DitherPalette
import design.dither.theme.ThemeMode

/** The launcher's settings, as Compose state written straight through to SharedPreferences. */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private fun string(key: String, default: String) = Pref(key, default, { prefs.getString(key, default) ?: default }) { prefs.edit().putString(key, it).apply() }
    private fun bool(key: String, default: Boolean) = Pref(key, default, { prefs.getBoolean(key, default) }) { prefs.edit().putBoolean(key, it).apply() }
    private fun float(key: String, default: Float) = Pref(key, default, { prefs.getFloat(key, default) }) { prefs.edit().putFloat(key, it).apply() }

    var palette by string("palette", DitherPalette.SLATE.name)
    var mode by string("mode", ThemeMode.SYSTEM.name)
    var dither by float("dither", 1f)
    var ditheredIcons by bool("ditheredIcons", false)
    var showClock by bool("showClock", true)

    /** The agent new tasks go to, by catalog id. */
    var defaultAgent by string("defaultAgent", "claude")
    /** Tasks may edit files and run commands without asking. Confined to the launcher's Ubuntu. */
    var autoApprove by bool("autoApprove", true)
    /** Agents may use `dither` to open apps, post cards, notify and change the launcher. */
    var bridgeControl by bool("bridgeControl", true)
    var onboarded by bool("onboarded", false)
    /** Agents chosen during setup, installed once Ubuntu is ready. */
    var pendingAgents by string("pendingAgents", "")

    /** Linux display: how many phone pixels make one Linux pixel. */
    var displayScale by float("displayScale", 2f)
    var displayTrackpad by bool("displayTrackpad", false)
    var terminalTextSp by float("terminalTextSp", 13f)

    /** Pinned apps in the dock, as keys from [dev.sifi11.ditherlauncher.apps.AppEntry.key], joined by newlines. */
    var dock by string("dock", "")
    var hidden by string("hidden", "")

    val paletteValue get() = runCatching { DitherPalette.valueOf(palette) }.getOrDefault(DitherPalette.SLATE)
    val modeValue get() = runCatching { ThemeMode.valueOf(mode) }.getOrDefault(ThemeMode.SYSTEM)

    fun list(value: String) = value.split('\n').filter { it.isNotEmpty() }

    /** A property backed by a preference, observable by Compose. */
    inner class Pref<T>(private val key: String, default: T, read: () -> T, private val write: (T) -> Unit) {
        private var state by mutableStateOf(read())
        operator fun getValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>): T = state
        operator fun setValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>, value: T) {
            state = value
            write(value)
        }
    }
}
