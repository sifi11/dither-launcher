package dev.sifi11.ditherlauncher.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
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
import kotlin.math.abs
import kotlinx.coroutines.delay

sealed interface Route {
    data object Agents : Route
    data object Home : Route
    data object Download : Route
    data object Terminal : Route
    data object Display : Route
    data object Settings : Route
    data class SettingsSection(val section: Section) : Route
    data object Tasks : Route
    data class Task(val id: String) : Route
}

/** Where the launcher opens, and where Home on the phone and Back lead: Home, between Agents and the rest. */
val StartPage: Route = Route.Home

/** Where the launcher is. The first entry is always a tab; screens stack above it. */
class Navigator {
    val stack = mutableStateListOf(StartPage)
    val current get() = stack.last()
    val tab get() = stack.first()

    /** What the Download page shows. */
    var downloads by mutableStateOf(DownloadTab.Agents)

    /** Goes to one part of the Download page. */
    fun download(what: DownloadTab) {
        downloads = what
        tab(Route.Download)
    }

    /** Counts trips to a tab, so pressing Home while already there can still put the drawer away. */
    var visits by mutableIntStateOf(0)
        private set

    /** Whether the last trip to a tab began on a screen above the tabs, with nothing to slide along. */
    var jumped = false
        private set

    fun tab(route: Route) {
        jumped = stack.size > 1
        visits++
        stack.clear()
        stack.add(route)
    }

    /** A swipe has come to rest on this tab. */
    fun settle(route: Route) {
        if (tab != route) stack[0] = route
    }

    fun push(route: Route) {
        if (current == route) return
        stack.remove(route)
        stack.add(route)
    }

    /** Opens one section of Settings, with the list of them behind it. */
    fun settings(section: Section) {
        stack.removeAll { it == Route.Settings || it is Route.SettingsSection }
        stack.add(Route.Settings)
        stack.add(Route.SettingsSection(section))
    }

    fun back(): Boolean {
        if (stack.size > 1) {
            stack.removeAt(stack.lastIndex)
            return true
        }
        if (current != StartPage) {
            tab(StartPage)
            return true
        }
        return false
    }
}

@Composable
fun Root(app: DitherApp, navigator: Navigator) {
    val settings = app.settings
    DitherTheme(palette = settings.paletteValue, mode = settings.modeValue, ditherIntensity = settings.dither) { BatterySaver(app.saver.on) {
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
                    UiEvent.ShowHome -> navigator.tab(Route.Agents)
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
        val onTabs = !setup && route in tabs
        val pager = rememberTabPager(navigator)
        val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0

        // Home lets the wallpaper through. Everything else keeps a solid background.
        val reveal by animateFloatAsState(if (settings.wallpaper && onTabs) 1f else 0f, tween(160), label = "wallpaper")
        val bg = Dither.colors.bg
        val tint = settings.wallpaperTint.coerceIn(0f, 1f)

        OverlayScaffold(
            Modifier.fillMaxSize().drawBehind {
                // Fades with the swipe. The position is only read while drawing, so moving the tabs recomposes nothing here.
                val near = (1f - abs(pager.position - tabs.indexOf(Route.Home))).coerceAtLeast(0f)
                drawRect(bg, alpha = 1f - (1f - tint) * near * reveal)
            },
            foreground = { blocked ->
                // Sheets and dialogs cover the nav rather than sit under it.
                val nav = onTabs && !imeVisible && !blocked && !drawer.covering
                Column(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = if (nav) 12.dp else 0.dp)) {
                    ToastHost(toasts, Modifier.padding(bottom = 8.dp))
                    if (nav) Box(
                        // Fades as the drawer comes up, and is itself a place to pull it up from.
                        Modifier.graphicsLayer { alpha = 1f - drawer.progress }.then(if (route == Route.Agents || route == Route.Home) Modifier.pullsUp(drawer) else Modifier),
                    ) {
                        FloatingNav(
                            listOf(
                                NavDestination("Agents", Glyphs.Agent),
                                NavDestination("Home", Glyphs.Home),
                                NavDestination("Download", Glyphs.Download),
                                NavDestination("Terminal", Glyphs.Terminal),
                            ),
                            pager.targetPage,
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
                // The tabs are one screen here. Moving between them is the pager's.
                contentKey = { if (it in tabs) "tabs" else it::class },
                label = "route",
            ) { shown ->
                Box(Modifier.fillMaxSize()) {
                    when (shown) {
                        Route.Agents, Route.Home, Route.Download, Route.Terminal -> Tabs(app, navigator, drawer, pager)
                        Route.Display -> DisplayScreen(app, navigator)
                        Route.Settings -> SettingsScreen(app, navigator)
                        is Route.SettingsSection -> SettingsSectionScreen(app, navigator, shown.section)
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

/** The height the floating nav takes up, with a little room above it, for what sits right on top of it. */
val NavSpace = 84.dp
