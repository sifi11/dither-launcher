package dev.sifi11.ditherlauncher.ui

import android.app.Activity
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.core.content.ContextCompat
import design.dither.theme.LocalReduceMotion

/**
 * What the battery saver changes on screen. Spinners, equalizers and drifting backdrops hold still, as
 * with Android's "remove animations": one of them alone redraws the screen on every refresh for as long as an
 * agent works. The screen refreshes at 60 Hz while the launcher is in front, rather than 90 or 120.
 */
@Composable
fun BatterySaver(on: Boolean, content: @Composable () -> Unit) {
    val activity = LocalActivity.current
    LaunchedEffect(activity, on) { activity?.let { refreshSlowly(it, on) } }
    CompositionLocalProvider(LocalReduceMotion provides (on || LocalReduceMotion.current), content = content)
}

private fun refreshSlowly(activity: Activity, on: Boolean) {
    val display = ContextCompat.getDisplayOrDefault(activity)
    val now = display.mode
    // Only rates at the resolution in use: another one would make the screen switch modes visibly.
    val slowest = display.supportedModes
        .filter { it.physicalWidth == now.physicalWidth && it.physicalHeight == now.physicalHeight && it.refreshRate > 59f }
        .minOfOrNull { it.refreshRate }
    activity.window.attributes = activity.window.attributes.apply { preferredRefreshRate = if (on && slowest != null) slowest else 0f }
}
