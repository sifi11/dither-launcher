package dev.sifi11.ditherlauncher.ui

import android.app.Activity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import design.dither.components.Equalizer
import design.dither.theme.Dither
import design.dither.theme.LocalReduceMotion
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.delay

/** Whether only the battery saver holds motion back, not Android's "remove animations". */
private val LocalSaverOnly = staticCompositionLocalOf { false }

/**
 * What Android's Battery Saver changes on screen. Spinners, equalizers and drifting backdrops hold still, as
 * with Android's "remove animations": one of them alone redraws the screen on every refresh for as long as an
 * agent works. [RunningMark] still moves, in slow steps. The screen refreshes at 60 Hz while the launcher
 * is in front, rather than 90 or 120.
 */
@Composable
fun BatterySaver(on: Boolean, content: @Composable () -> Unit) {
    val activity = LocalActivity.current
    LaunchedEffect(activity, on) { activity?.let { refreshSlowly(it, on) } }
    val reduced = LocalReduceMotion.current
    CompositionLocalProvider(
        LocalReduceMotion provides (on || reduced),
        LocalSaverOnly provides (on && !reduced),
        content = content,
    )
}

/**
 * Marks a working agent. A still one looks stuck, so under the battery saver it steps about 7 times a
 * second instead of on every refresh. Android's "remove animations" still holds it still.
 */
@Composable
fun RunningMark(modifier: Modifier = Modifier) {
    if (LocalSaverOnly.current) SteppedEqualizer(modifier) else Equalizer(true, modifier)
}

/** The design system's Equalizer, moved by a timer rather than by the screen's refresh. */
@Composable
private fun SteppedEqualizer(modifier: Modifier) {
    val owner = LocalLifecycleOwner.current
    val color = Dither.colors.accent
    var step by remember { mutableIntStateOf(0) }
    LaunchedEffect(owner) {
        // Out of sight, the timer would wake the phone for nothing.
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                delay(STEP_MILLIS)
                step = (step + 1) % STEPS
            }
        }
    }
    // The step is only read while drawing, so a new one redraws this and recomposes nothing.
    Canvas(modifier.size(18.dp)) {
        val cellW = size.width / (COLUMNS * 2 - 1)
        val cellH = size.height / ROWS
        val phase = step / STEPS.toFloat()
        for (c in 0 until COLUMNS) {
            val wave = sin((phase * (c + 1) + c * 0.31f) * 2 * PI).toFloat()
            val level = (1 + (wave + 1f) / 2f * (ROWS - 1)).roundToInt()
            for (r in 0 until level) {
                drawRect(color, Offset(c * 2 * cellW, size.height - (r + 1) * cellH), Size(cellW, cellH - 1f))
            }
        }
    }
}

private const val STEPS = 12
private const val STEP_MILLIS = 140L
private const val COLUMNS = 3
private const val ROWS = 5

private fun refreshSlowly(activity: Activity, on: Boolean) {
    val display = ContextCompat.getDisplayOrDefault(activity)
    val now = display.mode
    // Only rates at the resolution in use: another one would make the screen switch modes visibly.
    val slowest = display.supportedModes
        .filter { it.physicalWidth == now.physicalWidth && it.physicalHeight == now.physicalHeight && it.refreshRate > 59f }
        .minOfOrNull { it.refreshRate }
    activity.window.attributes = activity.window.attributes.apply { preferredRefreshRate = if (on && slowest != null) slowest else 0f }
}
