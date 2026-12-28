package dev.sifi11.ditherlauncher.data

import design.dither.theme.DitherPalette
import design.dither.theme.ThemeMode

/** Reads the launcher's look as others name it: agents through `dither theme`, linked apps through theirs. Null for what isn't one. */
object Look {
    fun palette(name: String): DitherPalette? = DitherPalette.entries.firstOrNull { it.name.equals(name, ignoreCase = true) }

    fun mode(name: String): ThemeMode? = ThemeMode.entries.firstOrNull { it.name.equals(name, ignoreCase = true) }

    /** How much of the pixel layer shows, kept from 0 to 1. */
    fun dither(amount: Float): Float? = amount.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
}

/** Changes the look, leaving alone what's null or already so: linked apps are told of every change. */
fun Settings.setLook(palette: DitherPalette?, mode: ThemeMode?, dither: Float?) {
    if (palette != null && palette.name != this.palette) this.palette = palette.name
    if (mode != null && mode.name != this.mode) this.mode = mode.name
    if (dither != null && dither != this.dither) this.dither = dither
}
