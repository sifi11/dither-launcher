package dev.sifi11.ditherlauncher.ui

import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import design.dither.theme.LocalReduceMotion
import dev.sifi11.ditherlauncher.DitherApp
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull

/** The screens in the bottom nav, side by side in this order. */
val tabs = listOf(Route.Agents, Route.Home, Route.Download, Route.Terminal)

/** What a finger is doing in the terminal that a sideways move shouldn't turn into a swipe to another tab. */
@Stable
class SwipeLock {
    var selecting by mutableStateOf(false)
    var keysHeld by mutableIntStateOf(0)
    val locked get() = selecting || keysHeld > 0
}

/** Where the tabs are, in pages: 1.5 is halfway between the second and the third. */
val PagerState.position get() = currentPage + currentPageOffsetFraction

/** Whether a tab fills the screen, with no finger or animation moving it. */
private val PagerState.resting get() = !isScrollInProgress && abs(currentPageOffsetFraction) < 0.001f

/** The pager behind the tabs. It goes where [navigator] is sent, and tells it where swipes have ended. */
@Composable
fun rememberTabPager(navigator: Navigator): PagerState {
    val pager = remember(navigator) { PagerState(tabs.indexOf(navigator.tab)) { tabs.size } }
    val still by rememberUpdatedState(LocalReduceMotion.current)
    LaunchedEffect(pager, navigator) {
        // Swipes are only listened to once a trip has ended, so the tabs passed on the way don't count as places to be.
        snapshotFlow { navigator.visits }.collectLatest {
            val page = tabs.indexOf(navigator.tab)
            if (pager.position != page.toFloat()) try {
                if (still || navigator.jumped) pager.scrollToPage(page) else pager.animateScrollToPage(page, animationSpec = tween(240))
            } catch (e: CancellationException) {
                // A finger that takes hold of the tabs ends the trip, but not the listening.
                currentCoroutineContext().ensureActive()
            }
            snapshotFlow { if (pager.resting) tabs[pager.currentPage] else null }.filterNotNull().collect(navigator::settle)
        }
    }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(pager) {
        // The keyboard belongs to the tab that was left.
        snapshotFlow { pager.currentPage }.drop(1).collect {
            focus.clearFocus()
            keyboard?.hide()
        }
    }
    return pager
}

@Composable
fun Tabs(app: DitherApp, navigator: Navigator, drawer: DrawerState, pager: PagerState) {
    val lock = remember { SwipeLock() }
    val scrolling = PagerDefaults.pageNestedScrollConnection(pager, Orientation.Horizontal)
    val flick = with(LocalDensity.current) { 400.dp.toPx() }
    val forward = if (LocalLayoutDirection.current == LayoutDirection.Ltr) -1f else 1f
    HorizontalPager(
        pager,
        Modifier.fillMaxSize(),
        userScrollEnabled = !lock.locked,
        pageNestedScrollConnection = remember(pager, scrolling, flick, forward) { TabTurn(pager, scrolling, flick, forward) },
    ) { page ->
        Box(Modifier.fillMaxSize()) {
            when (tabs[page]) {
                Route.Agents -> AgentsScreen(app, navigator, drawer)
                Route.Home -> HomeScreen(app, drawer)
                Route.Download -> DownloadScreen(app, navigator)
                // Its neighbour's swipes compose it too, which mustn't start a shell or take the focus.
                else -> TerminalScreen(app, navigator, lock, active = navigator.current == Route.Terminal && pager.settledPage == page)
            }
        }
    }
}

/**
 * Lets a flick turn the tab when it began on something that scrolls sideways itself, like a row of chips
 * at its end. Compose moves the tabs along with such a drag but drops its speed, so they would spring
 * back unless dragged past halfway.
 */
private class TabTurn(
    private val pager: PagerState,
    private val scrolling: NestedScrollConnection,
    private val flick: Float,
    private val forward: Float,
) : NestedScrollConnection by scrolling {
    // Compose takes every pager to run left to right here, and would push the tabs back where they don't.
    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        val mirror = -forward
        val taken = scrolling.onPreScroll(available.copy(x = available.x * mirror), source)
        return taken.copy(x = taken.x * mirror)
    }

    override suspend fun onPreFling(available: Velocity): Velocity {
        if (abs(pager.currentPageOffsetFraction) < 0.001f) return scrolling.onPreFling(available)
        pager.animateScrollToPage(pageAfter(pager.position, available.x * forward, flick))
        return Velocity(available.x, 0f)
    }
}

/** The page to rest on when let go at [position]. A flick decides by its direction, anything slower by the nearest page. */
internal fun pageAfter(position: Float, velocity: Float, flick: Float): Int = when {
    velocity > flick -> ceil(position).toInt()
    velocity < -flick -> floor(position).toInt()
    else -> position.roundToInt()
}.coerceIn(0, tabs.lastIndex)
