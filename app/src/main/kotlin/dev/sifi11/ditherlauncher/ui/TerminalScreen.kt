package dev.sifi11.ditherlauncher.ui

import android.graphics.Typeface
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import com.termux.terminal.KeyHandler
import design.dither.components.pressScale
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.termux.terminal.TerminalSession
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient
import design.dither.components.CircleIconButton
import design.dither.components.DitherChip
import design.dither.components.EmptyState
import design.dither.components.MenuItem
import design.dither.components.PillButton
import design.dither.components.PopupMenu
import design.dither.dither.Illustration
import design.dither.theme.Dither
import design.dither.theme.DitherColors
import dev.sifi11.ditherlauncher.DitherApp
import dev.sifi11.ditherlauncher.terminal.TermTab

@Composable
fun TerminalScreen(app: DitherApp, navigator: Navigator, lock: SwipeLock, active: Boolean) {
    val terminals = app.terminals
    val colors = Dither.colors
    LaunchedEffect(app.linux.ready, active) {
        if (active && app.linux.ready && terminals.tabs.isEmpty()) terminals.open()
    }
    val keys = remember { ExtraKeys() }
    DisposableEffect(lock) {
        onDispose {
            lock.selecting = false
            lock.keysHeld = 0
        }
    }
    // Above the nav, or above the keyboard, which the nav makes way for.
    val below = WindowInsets.navigationBars.add(WindowInsets(bottom = NavSpace)).union(WindowInsets.ime)
    Column(Modifier.fillMaxSize().background(colors.bg).statusBarsPadding().windowInsetsPadding(below)) {
        TabBar(app, navigator)
        val tab = terminals.current
        if (!app.linux.ready) {
            EmptyState(Illustration.Stack, "Ubuntu isn't ready yet", "The terminal opens once setup finishes.", actionLabel = "Go home", onAction = { navigator.tab(Route.Agents) })
            return@Column
        }
        if (tab == null) {
            EmptyState(Illustration.Stack, "No terminals open", "Open a shell, or an agent.", actionLabel = "New shell", onAction = { terminals.open() })
            return@Column
        }
        Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 4.dp)) {
            TerminalPane(app, tab, keys, colors, lock, active)
        }
        ExtraKeyRow(keys, lock)
    }
}

@Composable
private fun TabBar(app: DitherApp, navigator: Navigator) {
    val terminals = app.terminals
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        CircleIconButton(Glyphs.Home, "Home", { navigator.tab(Route.Agents) })
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            terminals.tabs.forEach { tab ->
                DitherChip(
                    (if (tab.finished) "◌ " else "") + tab.title.take(22),
                    tab == terminals.current,
                    { terminals.current = tab },
                )
            }
        }
        val items = buildList {
            add(MenuItem("New shell", Glyphs.Terminal) { terminals.open() })
            app.agents.installedAgents.forEach { spec -> add(MenuItem(spec.name, Glyphs.Agent) { app.sessions.open(spec.id) }) }
            add(MenuItem("Linux display", Glyphs.Display) { navigator.push(Route.Display) })
        }
        PopupMenu(menu, { menu = false }, items) {
            CircleIconButton(Icons.Rounded.Add, "New tab", { menu = true })
        }
        terminals.current?.let { CircleIconButton(Icons.Rounded.Close, "Close tab", { terminals.close(it) }) }
    }
}

/** Sticky Ctrl and Alt from the key row, read by the terminal for the next key. */
class ExtraKeys {
    var ctrl by mutableStateOf(false)
    var alt by mutableStateOf(false)
    var view: TerminalView? = null
}

@Composable
private fun TerminalPane(app: DitherApp, tab: TermTab, keys: ExtraKeys, colors: DitherColors, lock: SwipeLock, active: Boolean) {
    val density = LocalDensity.current
    val textPx = with(density) { app.settings.terminalTextSp.dp.toPx() }.toInt()
    AndroidView(
        factory = { context ->
            TerminalView(context).apply {
                setTypeface(Typeface.MONOSPACE)
                isFocusableInTouchMode = true
                keepScreenOn = false
            }
        },
        modifier = Modifier.fillMaxSize(),
        update = { view ->
            keys.view = view
            view.setTerminalViewClient(ViewClient(app, tab, keys, view, lock))
            view.setTextSize(textPx)
            applyColors(view, colors)
            if (view.currentSession !== tab.session) {
                view.attachSession(tab.session)
                tab.view = view
            }
        },
    )
    LaunchedEffect(tab, active) {
        // Hardware keyboards type straight into the terminal, without a tap first.
        if (active) keys.view?.let { view -> view.post { view.requestFocus() } }
    }
    DisposableEffect(tab) {
        onDispose { if (tab.view === keys.view) tab.view = null }
    }
}

/** Dither's colours for the terminal: quiet, desaturated ANSI that sits on the palette's own background. */
private fun applyColors(view: TerminalView, colors: DitherColors) {
    val dark = intArrayOf(
        0xFF1E242E.toInt(), 0xFFD99A92.toInt(), 0xFF9DC2B0.toInt(), 0xFFD8C79A.toInt(), 0xFFA9C1D9.toInt(), 0xFFC4A9D9.toInt(), 0xFF9CCBCF.toInt(), 0xFFC8CED8.toInt(),
        0xFF4A5566.toInt(), 0xFFEBB3AC.toInt(), 0xFFB5D6C6.toInt(), 0xFFE8DAB2.toInt(), 0xFFC3D5E7.toInt(), 0xFFD7C2E6.toInt(), 0xFFB7DEE1.toInt(), 0xFFF0F3F7.toInt(),
    )
    val light = intArrayOf(
        0xFF2A313B.toInt(), 0xFFA2483D.toInt(), 0xFF3C6E57.toInt(), 0xFF8A6A1C.toInt(), 0xFF39546E.toInt(), 0xFF6A4A85.toInt(), 0xFF2F6B72.toInt(), 0xFFB9C2CE.toInt(),
        0xFF5D6878.toInt(), 0xFFB85C50.toInt(), 0xFF4C8569.toInt(), 0xFF9E7E2C.toInt(), 0xFF4A6A8A.toInt(), 0xFF7E5C9C.toInt(), 0xFF3D8189.toInt(), 0xFF6F7A8A.toInt(),
    )
    view.setColors(colors.text.toArgb(), colors.bg.toArgb(), colors.accent.toArgb(), if (colors.isDark) dark else light)
}

private class ViewClient(val app: DitherApp, val tab: TermTab, val keys: ExtraKeys, val view: TerminalView, val lock: SwipeLock) : TerminalViewClient {
    override fun onScale(scale: Float): Float {
        if (scale < 0.9f || scale > 1.1f) {
            val next = (app.settings.terminalTextSp * scale).coerceIn(8f, 24f)
            app.settings.terminalTextSp = next
            view.setTextSize((next * view.resources.displayMetrics.density).toInt())
            return 1f
        }
        return scale
    }

    override fun onSingleTapUp(e: MotionEvent) {
        view.requestFocus()
        view.context.getSystemService(InputMethodManager::class.java).showSoftInput(view, 0)
    }

    override fun shouldBackButtonBeMappedToEscape() = false
    override fun shouldEnforceCharBasedInput() = true
    override fun shouldUseCtrlSpaceWorkaround() = false
    override fun isTerminalViewSelected() = true
    override fun copyModeChanged(copyMode: Boolean) { lock.selecting = copyMode }

    override fun onKeyDown(keyCode: Int, e: KeyEvent, session: TerminalSession): Boolean {
        if (tab.finished && keyCode == KeyEvent.KEYCODE_ENTER) {
            app.terminals.close(tab)
            return true
        }
        return false
    }

    override fun onKeyUp(keyCode: Int, e: KeyEvent) = false
    override fun onLongPress(event: MotionEvent) = false

    override fun readControlKey(): Boolean = keys.ctrl.also { if (it) keys.ctrl = false }
    override fun readAltKey(): Boolean = keys.alt.also { if (it) keys.alt = false }
    override fun readShiftKey() = false
    override fun readFnKey() = false
    override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession) = false
    override fun onEmulatorSet() {}
    override fun logError(tag: String?, message: String?) {}
    override fun logWarn(tag: String?, message: String?) {}
    override fun logInfo(tag: String?, message: String?) {}
    override fun logDebug(tag: String?, message: String?) {}
    override fun logVerbose(tag: String?, message: String?) {}
    override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) {}
    override fun logStackTrace(tag: String?, e: Exception?) {}
}

private sealed interface Key {
    val label: String
    /** Arrows and paging repeat while held, the way they do on a hardware keyboard. */
    data class Code(override val label: String, val keyCode: Int, val repeats: Boolean = false) : Key
    data class Char(override val label: String, val cp: Int) : Key
    data object Ctrl : Key { override val label = "CTRL" }
    data object Alt : Key { override val label = "ALT" }
}

/**
 * Two fixed rows, as in Termux, so every key (the arrows above all) is on screen without scrolling:
 * the up arrow sits over the down arrow, between the left and right ones.
 */
private val rows = listOf(
    listOf(
        Key.Code("ESC", KeyEvent.KEYCODE_ESCAPE), Key.Char("/", '/'.code), Key.Char("-", '-'.code), Key.Char("|", '|'.code),
        Key.Code("HOME", KeyEvent.KEYCODE_MOVE_HOME), Key.Code("↑", KeyEvent.KEYCODE_DPAD_UP, repeats = true),
        Key.Code("END", KeyEvent.KEYCODE_MOVE_END), Key.Code("PGUP", KeyEvent.KEYCODE_PAGE_UP, repeats = true),
    ),
    listOf(
        Key.Code("TAB", KeyEvent.KEYCODE_TAB), Key.Ctrl, Key.Alt, Key.Char("~", '~'.code),
        Key.Code("←", KeyEvent.KEYCODE_DPAD_LEFT, repeats = true), Key.Code("↓", KeyEvent.KEYCODE_DPAD_DOWN, repeats = true),
        Key.Code("→", KeyEvent.KEYCODE_DPAD_RIGHT, repeats = true), Key.Code("PGDN", KeyEvent.KEYCODE_PAGE_DOWN, repeats = true),
    ),
)

private fun send(key: Key, keys: ExtraKeys) {
    when (key) {
        Key.Ctrl -> keys.ctrl = !keys.ctrl
        Key.Alt -> keys.alt = !keys.alt
        is Key.Code -> {
            val view = keys.view ?: return
            val mod = (if (keys.ctrl) KeyHandler.KEYMOD_CTRL else 0) or (if (keys.alt) KeyHandler.KEYMOD_ALT else 0)
            keys.ctrl = false
            keys.alt = false
            view.handleKeyCode(key.keyCode, mod)
        }
        is Key.Char -> {
            val view = keys.view ?: return
            val ctrl = keys.ctrl
            val alt = keys.alt
            keys.ctrl = false
            keys.alt = false
            view.inputCodePoint(key.cp, ctrl, alt)
        }
    }
}

@Composable
private fun ExtraKeyRow(keys: ExtraKeys, lock: SwipeLock) {
    val colors = Dither.colors
    val haptics = LocalHapticFeedback.current
    Column(
        Modifier.fillMaxWidth().background(colors.surface).padding(horizontal = 4.dp, vertical = 3.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        rows.forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                row.forEach { key ->
                    val on = (key == Key.Ctrl && keys.ctrl) || (key == Key.Alt && keys.alt)
                    val source = remember { MutableInteractionSource() }
                    val current by rememberUpdatedState(key)
                    Box(
                        Modifier.weight(1f).height(36.dp).clip(RoundedCornerShape(10.dp))
                            .background(if (on) colors.accent else colors.raised)
                            .pressScale(source, 0.92f)
                            .pointerInput(Unit) {
                                detectTapGestures(onPress = { offset ->
                                    val press = PressInteraction.Press(offset)
                                    source.emit(press)
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    send(current, keys)
                                    // A finger drifting off a key goes on holding it, rather than swiping the tab away.
                                    lock.keysHeld++
                                    val released = try {
                                        coroutineScope {
                                            val repeater = if ((current as? Key.Code)?.repeats == true) launch {
                                                delay(400)
                                                while (true) {
                                                    send(current, keys)
                                                    delay(45)
                                                }
                                            } else null
                                            tryAwaitRelease().also { repeater?.cancel() }
                                        }
                                    } finally {
                                        lock.keysHeld = (lock.keysHeld - 1).coerceAtLeast(0)
                                    }
                                    source.emit(if (released) PressInteraction.Release(press) else PressInteraction.Cancel(press))
                                })
                            }
                            .semantics { contentDescription = keyName(key); role = Role.Button },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            key.label,
                            style = Dither.type.monoSmall,
                            color = if (on) colors.onAccent else colors.text,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

private fun keyName(key: Key) = when (key.label) {
    "↑" -> "Up arrow"
    "↓" -> "Down arrow"
    "←" -> "Left arrow"
    "→" -> "Right arrow"
    "PGUP" -> "Page up"
    "PGDN" -> "Page down"
    else -> key.label
}
