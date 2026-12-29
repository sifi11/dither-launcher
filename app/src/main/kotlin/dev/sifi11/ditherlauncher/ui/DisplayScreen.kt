package dev.sifi11.ditherlauncher.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import design.dither.components.CircleIconButton
import design.dither.components.CircleStyle
import design.dither.components.DitherSheet
import design.dither.components.EmptyState
import design.dither.components.ListRow
import design.dither.components.LoadingIndicator
import design.dither.components.PillButton
import design.dither.components.tappable
import design.dither.dither.Illustration
import design.dither.theme.Dither
import dev.sifi11.ditherlauncher.DitherApp
import dev.sifi11.ditherlauncher.display.DisplayState
import dev.sifi11.ditherlauncher.display.FramebufferView
import dev.sifi11.ditherlauncher.display.LinuxWindow
import kotlinx.coroutines.launch

@Composable
fun DisplayScreen(app: DitherApp, navigator: Navigator) {
    val display = app.display
    val state by display.state.collectAsState()
    val colors = Dither.colors
    var view by remember { mutableStateOf<FramebufferView?>(null) }
    var windows by remember { mutableStateOf<List<LinuxWindow>?>(null) }
    var sticky by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { if (state == DisplayState.Stopped && app.linux.ready) display.start() }

    Column(Modifier.fillMaxSize().background(colors.bg).statusBarsPadding().keyboardPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            CircleIconButton(Glyphs.Home, "Home", { navigator.tab(Route.Agents) })
            Text("Linux display", Modifier.weight(1f).padding(start = 4.dp), style = Dither.type.bodyStrong, color = colors.text)
            CircleIconButton(Glyphs.Windows, "Windows", { scope.launch { windows = display.windows() } }, enabled = state == DisplayState.Running)
            CircleIconButton(
                if (app.settings.displayTrackpad) Glyphs.Trackpad else Glyphs.Touch,
                if (app.settings.displayTrackpad) "Trackpad mode" else "Touch mode",
                { app.settings.displayTrackpad = !app.settings.displayTrackpad },
            )
            CircleIconButton(Glyphs.Keyboard, "Keyboard", { view?.toggleKeyboard() }, enabled = state == DisplayState.Running)
            CircleIconButton(Glyphs.Power, "Stop the display", { display.stop() }, enabled = state == DisplayState.Running)
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (val s = state) {
                DisplayState.Running -> AndroidView(
                    factory = { FramebufferView(it, display).also { v -> view = v } },
                    modifier = Modifier.fillMaxSize(),
                    update = { v ->
                        v.scale = app.settings.displayScale
                        v.trackpad = app.settings.displayTrackpad
                        v.onStickyChanged = { sticky++ }
                    },
                )
                DisplayState.Starting -> Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                    LoadingIndicator(size = 48.dp)
                    Spacer(Modifier.height(12.dp))
                    Text("Starting the display", style = Dither.type.body, color = colors.textSecondary)
                }
                is DisplayState.Failed -> EmptyState(Illustration.Signal, "The display stopped", s.message, actionLabel = "Start again", onAction = { display.start() })
                DisplayState.Stopped -> EmptyState(
                    Illustration.Signal, "The display is off",
                    if (app.linux.ready) "Linux GUI apps draw here. Open one from Home, or start an empty display." else "Ubuntu isn't set up yet.",
                    actionLabel = if (app.linux.ready) "Start" else null, onAction = { display.start() },
                )
            }
        }
        if (state == DisplayState.Running) DisplayKeys(view, sticky)
    }

    windows?.let { list ->
        DitherSheet({ windows = null }) { close ->
            Text("Windows", Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = Dither.type.headline)
            if (list.isEmpty()) Text("No windows open.", Modifier.padding(horizontal = 20.dp), style = Dither.type.body, color = colors.textSecondary)
            list.forEach { w ->
                ListRow(w.title, onClick = { close { display.focus(w) } }, trailing = {
                    CircleIconButton(Icons.Rounded.Close, "Close ${w.title}", { close { display.close(w) } })
                })
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

/**
 * Room for the keyboard where it will end up, rather than for each frame of its slide as imePadding
 * makes. The Linux display is as big as its view, and every new size makes the apps on it lay out
 * and draw again: following the slide did that some 15 times whenever the keyboard came or went.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Modifier.keyboardPadding(): Modifier = windowInsetsPadding(WindowInsets.imeAnimationTarget)

/** The keys a phone keyboard lacks, for the Linux display and Linux app windows. */
@Composable
internal fun DisplayKeys(view: FramebufferView?, @Suppress("UNUSED_PARAMETER") sticky: Int, modifier: Modifier = Modifier.fillMaxWidth()) {
    val colors = Dither.colors
    val keys = listOf(
        "ESC" to FramebufferView.ESCAPE, "TAB" to FramebufferView.TAB, "CTRL" to -1, "ALT" to -2,
        "←" to FramebufferView.LEFT, "↓" to FramebufferView.DOWN, "↑" to FramebufferView.UP, "→" to FramebufferView.RIGHT,
        "DEL" to FramebufferView.DELETE, "HOME" to FramebufferView.HOME, "END" to FramebufferView.END,
    )
    Row(
        modifier.background(colors.surface).horizontalScroll(rememberScrollState()).padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        keys.forEach { (label, keysym) ->
            val on = (keysym == -1 && view?.stickyCtrl == true) || (keysym == -2 && view?.stickyAlt == true)
            Text(
                label,
                Modifier.widthIn(min = 44.dp).height(38.dp).clip(RoundedCornerShape(10.dp)).background(if (on) colors.accent else colors.raised)
                    .tappable({
                        val v = view ?: return@tappable
                        when (keysym) {
                            -1 -> v.stickyCtrl = !v.stickyCtrl
                            -2 -> v.stickyAlt = !v.stickyAlt
                            else -> v.tap(keysym)
                        }
                        v.onStickyChanged?.invoke()
                    }, scale = 0.92f)
                    .padding(horizontal = 10.dp, vertical = 10.dp),
                style = Dither.type.monoSmall,
                color = if (on) colors.onAccent else colors.text,
                textAlign = TextAlign.Center,
            )
        }
    }
}
