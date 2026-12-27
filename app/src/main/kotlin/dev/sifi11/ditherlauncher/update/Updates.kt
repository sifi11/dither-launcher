package dev.sifi11.ditherlauncher.update

import android.content.Context
import dev.sifi11.ditherlauncher.bridge.KeyboardLink
import dev.sifi11.ditherlauncher.data.Settings
import kotlinx.coroutines.CoroutineScope

/** Every app the launcher keeps up to date. A new companion app is added here, and nowhere else has to know. */
class Updates(context: Context, private val settings: Settings, scope: CoroutineScope, foreground: () -> Boolean) {
    val launcher: Updater = Updater(context, UpdateTarget(
        "Dither Launcher", "dither-launcher", { context.packageName }, settings::lastUpdateCheck, settings::notifiedUpdate,
    ), scope, foreground)

    /** Dither Keyboard has no internet access, so the launcher updates it too. */
    val keyboard: Updater = Updater(context, UpdateTarget(
        "Dither Keyboard", "dither-keyboard", { KeyboardLink.installed(context) }, settings::lastKeyboardCheck, settings::notifiedKeyboardUpdate,
    ), scope, foreground)

    /** Dither Island can update itself, but leaves it to the launcher when both are installed. */
    val island: Updater = Updater(context, UpdateTarget(
        "Dither Island", "dither-island", { KeyboardLink.island(context) }, settings::lastIslandCheck, settings::notifiedIslandUpdate,
    ), scope, foreground)

    /** The apps that ask the launcher for their updates over [KeyboardLink]. */
    val companions: List<Updater> = listOf(keyboard, island)
    private val all = listOf(launcher) + companions

    /** Those whose app is on this phone. */
    val installed: List<Updater> get() = all.filter { it.target.packageName() != null }

    /** The one whose releases come from [repo], or the launcher's own. */
    fun of(repo: String?): Updater = all.firstOrNull { it.target.repo == repo } ?: launcher

    /** Looks for new releases if the user wants that and it's been a while. */
    fun check() {
        if (settings.checkUpdates) all.forEach { it.check(force = false) }
    }

    /** Carries on with installs that were waiting for the launcher to be on screen. */
    fun resume() = all.forEach { it.resume() }
}
