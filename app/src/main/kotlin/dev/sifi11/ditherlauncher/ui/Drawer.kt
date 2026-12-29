package dev.sifi11.ditherlauncher.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import design.dither.components.DitherTextField
import design.dither.components.EmptyState
import design.dither.components.SegmentedTabs
import design.dither.dither.Illustration
import design.dither.dither.ditherScrollEdges
import design.dither.theme.Dither
import dev.sifi11.ditherlauncher.DitherApp
import dev.sifi11.ditherlauncher.apps.AppEntry
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

/** How far the app drawer is pulled up: 0 is away, 1 is open. It follows the finger in between. */
@Stable
class DrawerState(private val scope: CoroutineScope) {
    private val pull = Animatable(0f)
    var height = 1f
    val progress get() = pull.value
    // Derived, so a pull redraws the drawer each frame without recomposing what's in it.
    val visible by derivedStateOf { pull.value > 0f || pull.targetValue > 0f }
    val covering by derivedStateOf { pull.value >= 1f }

    fun drag(dy: Float) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) { pull.snapTo((pull.value - dy / height).coerceIn(0f, 1f)) }
    }

    /** Lets go: a flick decides by its direction, anything slower by how far the drawer has come. */
    fun settle(velocity: Float) = animate(if (abs(velocity) > FLICK) velocity < 0 else pull.value > 0.35f)
    fun open() = animate(true)
    fun close() = animate(false)

    private fun animate(open: Boolean) {
        scope.launch { pull.animateTo(if (open) 1f else 0f, tween(220)) }
    }

    private companion object {
        const val FLICK = 900f
    }
}

@Composable
fun rememberDrawerState(): DrawerState {
    val scope = rememberCoroutineScope()
    return remember { DrawerState(scope) }
}

/**
 * Pulls the drawer up with an upward swipe anywhere on this element. It looks at touches before the
 * content does, and takes them over only once they are clearly going up, so taps, sideways swipes
 * and scrolling down still reach what's underneath. [allowed] is asked as each touch lands.
 */
fun Modifier.pullsUp(drawer: DrawerState, allowed: (Offset) -> Boolean = { true }): Modifier = composed {
    val mayStart by rememberUpdatedState(allowed)
    pointerInput(drawer) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (!mayStart(down.position)) return@awaitEachGesture
            val velocity = VelocityTracker().apply { addPosition(down.uptimeMillis, down.position) }
            var last = down.position
            var pulling = false
            var speed = 0f
            try {
                while (true) {
                    val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
                    // Something around this already has the finger, such as an app being dragged.
                    if (!pulling && change.isConsumed) break
                    velocity.addPosition(change.uptimeMillis, change.position)
                    if (!pulling) {
                        val moved = change.position - down.position
                        if (!change.pressed || abs(moved.x) > viewConfiguration.touchSlop && abs(moved.x) > abs(moved.y) || moved.y > viewConfiguration.touchSlop) break
                        if (-moved.y <= viewConfiguration.touchSlop) continue
                        pulling = true
                        last = change.position
                    }
                    drawer.drag(change.position.y - last.y)
                    last = change.position
                    change.consume()
                    if (!change.pressed) {
                        speed = velocity.calculateVelocity().y
                        break
                    }
                }
            } finally {
                if (pulling) drawer.settle(speed)
            }
        }
    }
}

/** Every app in strict alphabetical order, Android and Linux together, over whatever is on screen. */
@Composable
fun AppDrawer(app: DitherApp, navigator: Navigator, drawer: DrawerState) {
    // Kept measured while away, so the first pull knows how far it has to go.
    Column(
        Modifier.fillMaxSize().onSizeChanged { drawer.height = it.height.toFloat().coerceAtLeast(1f) }
            .graphicsLayer { translationY = (1f - drawer.progress) * size.height },
    ) {
        if (drawer.visible) DrawerContent(app, navigator, drawer)
    }
}

@Composable
private fun DrawerContent(app: DitherApp, navigator: Navigator, drawer: DrawerState) {
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableIntStateOf(0) }
    val grid = rememberLazyGridState()
    val apps by remember { derivedStateOf { app.apps.byName(app.settings.list(app.settings.hidden).toSet()) } }
    val shown = (if (query.isBlank()) apps else app.apps.search(query)).filter {
        when (filter) {
            1 -> it is AppEntry.Android
            2 -> it is AppEntry.Linux
            else -> true
        }
    }
    fun open(entry: AppEntry) {
        app.openApp(entry)
        drawer.close()
    }
    // Pulling down from the top of the list puts the drawer away. A drag that scrolled the list
    // first never does, so flicking back to the top can't carry on into closing it.
    val pullDown = remember(drawer) {
        object : NestedScrollConnection {
            private var scrolled = false

            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput || drawer.progress >= 1f || available.y >= 0) return Offset.Zero
                drawer.drag(available.y)
                return Offset(0f, available.y)
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput) return Offset.Zero
                if (consumed.y != 0f) scrolled = true
                if (scrolled || available.y <= 0) return Offset.Zero
                drawer.drag(available.y)
                return Offset(0f, available.y)
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                scrolled = false
                if (drawer.progress >= 1f) return Velocity.Zero
                drawer.settle(available.y)
                return available
            }
        }
    }
    BackHandler { drawer.close() }
    Column(
        // Taps between things stay here rather than reaching the screen behind.
        Modifier.fillMaxSize().background(Dither.colors.bg).pointerInput(Unit) { detectTapGestures { } }.nestedScroll(pullDown).statusBarsPadding().imePadding(),
    ) {
        DitherTextField(
            query,
            { query = it },
            "Search ${apps.size} apps",
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            leading = Icons.Rounded.Search,
            onSubmit = { if (query.isNotBlank()) shown.firstOrNull()?.let { open(it) } },
        )
        SegmentedTabs(listOf("All", "Android", "Linux"), filter, { filter = it })
        LazyVerticalGrid(
            GridCells.Adaptive(84.dp),
            Modifier.fillMaxSize().ditherScrollEdges(grid),
            grid,
            contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 48.dp),
        ) {
            items(shown, key = { it.key }) { entry -> AppTile(app, entry) { open(entry) } }
            if (shown.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                if (query.isNotBlank()) {
                    EmptyState(Illustration.Search, "Nothing called \"$query\"", "Ask an agent to install it, or search the Linux apps you can add.")
                } else if (filter == 2) {
                    EmptyState(
                        Illustration.Stack, "No Linux apps yet",
                        if (app.linux.ready) "Install some from Download > Linux apps, or ask an agent to." else "Linux apps appear here once Ubuntu is set up.",
                        actionLabel = if (app.linux.ready) "Get Linux apps" else null,
                        onAction = { navigator.download(DownloadTab.LinuxApps) },
                    )
                }
            }
        }
    }
}
