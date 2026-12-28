package dev.sifi11.ditherlauncher.data

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import design.dither.theme.DitherPalette
import design.dither.theme.ThemeMode
import dev.sifi11.ditherlauncher.apps.PageStore

/** The launcher's settings, as Compose state written straight through to SharedPreferences. */
class Settings(context: Context) : PageStore {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private fun string(key: String, default: String) = Pref(key, default, { prefs.getString(key, default) ?: default }) { prefs.edit().putString(key, it).apply() }
    private fun bool(key: String, default: Boolean) = Pref(key, default, { prefs.getBoolean(key, default) }) { prefs.edit().putBoolean(key, it).apply() }
    private fun float(key: String, default: Float) = Pref(key, default, { prefs.getFloat(key, default) }) { prefs.edit().putFloat(key, it).apply() }

    private fun int(key: String, default: Int) = Pref(key, default, { prefs.getInt(key, default) }) { prefs.edit().putInt(key, it).apply() }
    private fun long(key: String, default: Long) = Pref(key, default, { prefs.getLong(key, default) }) { prefs.edit().putLong(key, it).apply() }

    var palette by string("palette", DitherPalette.SLATE.name)
    var mode by string("mode", ThemeMode.SYSTEM.name)
    var dither by float("dither", 1f)
    var ditheredIcons by bool("ditheredIcons", false)
    var showClock by bool("showClock", true)
    /** What the current agent's plan or API key has used, on the home screen. */
    var showUsage by bool("showUsage", true)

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
    /** Linux GUI apps open as their own Android tasks, each with a card in Recents, instead of on the shared Linux display. */
    var linuxAppWindows by bool("linuxAppWindows", true)
    /** Terminals and Linux apps pause a minute after the screen goes off, unless a task is running. */
    var pauseWhenScreenOff by bool("pauseWhenScreenOff", true)

    /**
     * Trades polish for battery everywhere: still indicators, a 60 Hz screen, fewer redraws, a slower Linux display,
     * quicker pausing, and fewer agent starts just to ask about usage.
     */
    var batterySaver by bool("batterySaver", true)

    /** Look for new releases on GitHub now and then. */
    var checkUpdates by bool("checkUpdates", true)
    /** When the last update check ran, in epoch milliseconds. */
    var lastUpdateCheck by long("lastUpdateCheck", 0L)
    /** The newest version we already posted a notification for. */
    var notifiedUpdate by string("notifiedUpdate", "")
    /** The same two for Dither Keyboard, which the launcher also updates. */
    var lastKeyboardCheck by long("lastKeyboardCheck", 0L)
    var notifiedKeyboardUpdate by string("notifiedKeyboardUpdate", "")
    /** And for Dither Island. */
    var lastIslandCheck by long("lastIslandCheck", 0L)
    var notifiedIslandUpdate by string("notifiedIslandUpdate", "")

    /** Pinned apps in the dock, as keys from [dev.sifi11.ditherlauncher.apps.AppEntry.key], joined by newlines. */
    var dock by string("dock", "")
    var hidden by string("hidden", "")

    /** The Apps page as the user arranged it. Empty until apps are added. Changed only through [dev.sifi11.ditherlauncher.apps.Page]. */
    override var page by string("page", "")
    override var pageColumns by int("pageColumns", 4)
    override var pageRows by int("pageRows", 5)
    var pageLabels by bool("pageLabels", true)
    /** Shows the phone's wallpaper behind the Apps page, under this much of the theme's background. */
    var wallpaper by bool("wallpaper", false)
    var wallpaperTint by float("wallpaperTint", 0.5f)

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
