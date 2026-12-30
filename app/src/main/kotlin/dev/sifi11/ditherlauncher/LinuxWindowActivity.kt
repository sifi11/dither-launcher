package dev.sifi11.ditherlauncher

import android.app.ActivityManager
import android.graphics.Bitmap
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import design.dither.components.CircleIconButton
import design.dither.components.EmptyState
import design.dither.components.LoadingIndicator
import design.dither.dither.Illustration
import design.dither.theme.Dither
import design.dither.theme.DitherTheme
import dev.sifi11.ditherlauncher.display.AppWindows
import dev.sifi11.ditherlauncher.display.FramebufferView
import dev.sifi11.ditherlauncher.display.WindowSlot
import dev.sifi11.ditherlauncher.ui.BatterySaver
import dev.sifi11.ditherlauncher.ui.DisplayKeys
import dev.sifi11.ditherlauncher.ui.FloatingKeyboardButton
import dev.sifi11.ditherlauncher.ui.Glyphs
import dev.sifi11.ditherlauncher.ui.keyboardPadding
import dev.sifi11.ditherlauncher.ui.keyboardUp
import dev.sifi11.ditherlauncher.ui.rememberFloatingPlace

/**
 * One Linux app as an Android app: its own task, with its name and icon in Recents. It shows the
 * Linux display with its window raised, sized to this activity. Back leaves the app open, like
 * Back on an Android app's first screen; swiping it away in Recents closes the window.
 */
class LinuxWindowActivity : ComponentActivity() {
    private val app get() = DitherApp.instance
    private var token = ""
    private var view: FramebufferView? = null
    /** The window this task shows, once it has one. */
    private var windowId: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        token = intent.data?.takeIf { it.scheme == AppWindows.SCHEME }?.lastPathSegment.orEmpty()
        if (app.appWindows.slot(token) == null) {
            // A card left in Recents from before the launcher restarted: its window is gone.
            finishAndRemoveTask()
            return
        }
        enableEdgeToEdge()
        onBackPressedDispatcher.addCallback(this) { moveTaskToBack(true) }
        setContent {
            val s = app.settings
            DitherTheme(palette = s.paletteValue, mode = s.modeValue, ditherIntensity = s.dither) { BatterySaver(app.saver.on) { Content() } }
        }
    }

    override fun onResume() {
        super.onResume()
        raise()
    }

    // Android lets the launcher read the clipboard only while one of its windows has the focus.
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) app.clipboard.check()
    }

    override fun onDestroy() {
        if (isFinishing && token.isNotEmpty()) app.appWindows.closed(token)
        super.onDestroy()
    }

    /** Puts this task's window on top of the display and the display in this task. */
    private fun raise() {
        windowId?.let { app.display.focus(it) }
        view?.claim()
    }

    @Composable
    private fun Content() {
        val slots by app.appWindows.slots.collectAsState()
        val windows by app.display.windowList.collectAsState()
        val slot = slots[token]
        val colors = Dither.colors
        LaunchedEffect(slot == null) { if (slot == null) finishAndRemoveTask() }

        val window = (slot as? WindowSlot.Shown)?.let { s -> windows.firstOrNull { it.id == s.windowId } }
        val entry = when (slot) {
            is WindowSlot.Opening -> slot.entry
            else -> window?.let(app.appWindows::entryFor)
        }
        val label = when (slot) {
            is WindowSlot.Opening -> slot.label
            is WindowSlot.Failed -> slot.label
            else -> entry?.label ?: window?.title ?: "Linux app"
        }
        val iconPx = with(LocalDensity.current) { 96.dp.roundToPx() }
        val icon: Bitmap? = remember(entry, app.apps.linuxApps.size) { entry?.let { app.apps.linuxIcon(it, iconPx) } }
        val background = colors.bg.toArgb()
        LaunchedEffect(label, icon, background) {
            @Suppress("DEPRECATION")
            setTaskDescription(ActivityManager.TaskDescription(label, icon, background))
        }
        LaunchedEffect((slot as? WindowSlot.Shown)?.windowId) {
            windowId = (slot as? WindowSlot.Shown)?.windowId
            raise()
        }

        Box(Modifier.fillMaxSize().background(colors.bg)) {
            when (slot) {
                is WindowSlot.Shown -> WindowScreen()
                is WindowSlot.Opening -> Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                    if (icon != null) Image(icon.asImageBitmap(), null, Modifier.size(72.dp)) else LoadingIndicator(size = 48.dp)
                    Spacer(Modifier.height(16.dp))
                    Text("Opening $label", style = Dither.type.body, color = colors.textSecondary, textAlign = TextAlign.Center)
                }
                is WindowSlot.Failed -> Box(Modifier.align(Alignment.Center).statusBarsPadding().navigationBarsPadding()) {
                    EmptyState(Illustration.Signal, "$label didn't open", slot.message, actionLabel = "Close", onAction = { finishAndRemoveTask() })
                }
                null -> Unit
            }
        }
    }

    @Composable
    private fun WindowScreen() {
        val s = app.settings
        val typing = keyboardUp()
        val keyboardButton = rememberFloatingPlace()
        var current by remember { mutableStateOf<FramebufferView?>(null) }
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().statusBarsPadding().keyboardPadding().navigationBarsPadding()) {
                AndroidView(
                    factory = { FramebufferView(it, app.display).also { v -> view = v; current = v } },
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    update = { v ->
                        v.scale = s.displayScale
                        v.trackpad = s.displayTrackpad
                    },
                    onRelease = { v -> if (view === v) view = null },
                )
                if (typing) Row(Modifier.fillMaxWidth().background(Dither.colors.surface), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    CircleIconButton(Glyphs.Keyboard, "Keyboard", { current?.toggleKeyboard() })
                    DisplayKeys(current, Modifier.weight(1f))
                    CircleIconButton(Icons.Rounded.Close, "Close window", { finishAndRemoveTask() })
                }
            }
            if (!typing) FloatingKeyboardButton(keyboardButton) { current?.showKeyboard() }
        }
    }
}
