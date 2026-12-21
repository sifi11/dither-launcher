package dev.sifi11.ditherlauncher.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.toArgb
import design.dither.components.FloatingNav
import design.dither.components.NavDestination
import design.dither.components.OverlayScaffold
import design.dither.components.ToastHost
import design.dither.components.ToastState
import design.dither.theme.Dither
import design.dither.theme.DitherTheme
import dev.sifi11.ditherlauncher.DitherApp
import dev.sifi11.ditherlauncher.UiBus
import dev.sifi11.ditherlauncher.UiEvent
import dev.sifi11.ditherlauncher.linux.LinuxState
import kotlinx.coroutines.delay

sealed interface Route {
    data object Home : Route
    data object Apps : Route
    data object Agents : Route
    data object Terminal : Route
    data object Display : Route
    data object Settings : Route
    data object Tasks : Route
    data class Task(val id: String) : Route
}

private val tabs = listOf(Route.Home, Route.Apps, Route.Agents, Route.Terminal)

/** Where the launcher is. The first entry is always a tab; screens stack above it. */
class Navigator {
    val stack = mutableStateListOf<Route>(Route.Home)
    val current get() = stack.last()

    /** Counts trips to a tab, so pressing Home while already there can still put the drawer away. */
    var visits by mutableIntStateOf(0)
        private set

    fun tab(route: Route) {
        visits++
        stack.clear()
        stack.add(route)
    }

    fun push(route: Route) {
        if (current == route) return
        stack.remove(route)
        stack.add(route)
    }

    fun back(): Boolean {
        if (stack.size > 1) {
            stack.removeAt(stack.lastIndex)
            return true
        }
        if (current != Route.Home) {
            tab(Route.Home)
            return true
        }
        return false
    }
}

@Composable
fun Root(app: DitherApp, navigator: Navigator) {
    val settings = app.settings
    DitherTheme(palette = settings.paletteValue, mode = settings.modeValue, ditherIntensity = settings.dither) { BatterySaver(settings.batterySaver) {
        val toasts = remember { ToastState() }
        // The Linux desktop behind windows takes the launcher's background.
        app.display.desktopColor = "#%06X".format(Dither.colors.bg.toArgb() and 0xFFFFFF)
        val linuxState by app.linux.state.collectAsState()
        LaunchedEffect(Unit) {
            UiBus.events.collect { event ->
                when (event) {
                    is UiEvent.Toast -> toasts.show(event.text, event.actionLabel, event.onAction)
                    is UiEvent.ShowRun -> navigator.push(Route.Task(event.id))
                    is UiEvent.ShowTerminal -> {
                        app.terminals.get(event.id)?.let { app.terminals.current = it }
                        navigator.tab(Route.Terminal)
                    }
                    UiEvent.ShowDisplay -> navigator.push(Route.Display)
                    UiEvent.ShowHome -> navigator.tab(Route.Home)
                }
            }
        }
        // The design system leaves a toast up until it's swiped away or replaced.
        val accessibility = LocalAccessibilityManager.current
        LaunchedEffect(toasts.current) {
            val toast = toasts.current ?: return@LaunchedEffect
            // Android's "time to take action" setting can ask for longer.
            delay(accessibility?.calculateRecommendedTimeoutMillis(TOAST_MILLIS, containsText = true, containsControls = toast.message.actionLabel != null) ?: TOAST_MILLIS)
            toasts.dismiss(toast)
        }
        BackHandler(enabled = true) { navigator.back() }

        val setup = !settings.onboarded || linuxState is LinuxState.Failed && !app.linux.paths.root.isDirectory
        val route = navigator.current
        val drawer = rememberDrawerState()
        LaunchedEffect(route, navigator.visits) { drawer.close() }
        val showNav = !setup && route in tabs && route != Route.Terminal
        val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0

        // The Apps page lets the wallpaper through. Everything else keeps a solid background.
        val through = settings.wallpaper && !setup && route == Route.Apps
        val background by animateColorAsState(if (through) Dither.colors.bg.copy(alpha = settings.wallpaperTint.coerceIn(0f, 1f)) else Dither.colors.bg, tween(160), label = "background")

        OverlayScaffold(
            Modifier.fillMaxSize().background(background),
            foreground = { blocked ->
                // Sheets and dialogs cover the nav rather than sit under it.
                val nav = showNav && !imeVisible && !blocked && !drawer.covering
                Column(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = if (nav) 12.dp else 0.dp)) {
                    ToastHost(toasts, Modifier.padding(bottom = 8.dp))
                    if (nav) Box(
                        // Fades as the drawer comes up, and is itself a place to pull it up from.
                        Modifier.graphicsLayer { alpha = 1f - drawer.progress }.then(if (route == Route.Home || route == Route.Apps) Modifier.pullsUp(drawer) else Modifier),
                    ) {
                        FloatingNav(
                            listOf(
                                NavDestination("Home", Glyphs.Home),
                                NavDestination("Apps", Glyphs.Apps),
                                NavDestination("Agents", Glyphs.Agent),
                                NavDestination("Terminal", Glyphs.Terminal),
                            ),
                            tabs.indexOf(route).coerceAtLeast(0),
                            { navigator.tab(tabs[it]) },
                        )
                    }
                }
            },
        ) {
            if (setup) {
                SetupScreen(app)
                return@OverlayScaffold
            }
            AnimatedContent(
                route,
                transitionSpec = { fadeIn(tween(160)) togetherWith fadeOut(tween(120)) },
                contentKey = { it::class },
                label = "route",
            ) { shown ->
                Box(Modifier.fillMaxSize()) {
                    when (shown) {
                        Route.Home -> HomeScreen(app, navigator, drawer)
                        Route.Apps -> AppsScreen(app, drawer)
                        Route.Agents -> AgentsScreen(app, navigator)
                        Route.Terminal -> TerminalScreen(app, navigator)
                        Route.Display -> DisplayScreen(app, navigator)
                        Route.Settings -> SettingsScreen(app, navigator)
                        Route.Tasks -> TasksScreen(app, navigator)
                        is Route.Task -> TaskScreen(app, navigator, shown.id)
                    }
                }
            }
            AppDrawer(app, navigator, drawer)
        }
    } }
}

private const val TOAST_MILLIS = 5_000L

/** Bottom padding that clears the floating nav, for scrolling screens under it. */
val NavClearance = 104.dp
