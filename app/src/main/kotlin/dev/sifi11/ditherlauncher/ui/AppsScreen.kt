package dev.sifi11.ditherlauncher.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import design.dither.components.CircleIconButton
import design.dither.components.DitherChip
import design.dither.components.DitherSheet
import design.dither.components.DitherSwitch
import design.dither.components.DitherTextField
import design.dither.components.ListRow
import design.dither.components.MenuItem
import design.dither.components.PillButton
import design.dither.components.PillStyle
import design.dither.components.PopupMenu
import design.dither.components.tappable
import design.dither.dither.ditherScrollEdges
import design.dither.theme.Dither
import dev.sifi11.ditherlauncher.DitherApp
import dev.sifi11.ditherlauncher.apps.AppEntry
import dev.sifi11.ditherlauncher.apps.AppPage
import kotlin.math.roundToInt

private fun DitherApp.pageCells(): List<String> = AppPage.parse(settings.page)

private fun DitherApp.savePage(cells: List<String>) {
    settings.page = AppPage.format(cells)
}

/** The add sheet was opened from the button, not by holding a cell. */
private const val ANY_CELL = -1

/** An app picked up off the page: which cell it came from, and where the finger is. */
private data class Held(val from: Int, val key: String, val start: Offset, val at: Offset, val moved: Boolean = false)

/**
 * The apps page you lay out yourself, empty until you add to it. Hold an empty cell to add an app
 * there. Hold an app and drag it to any cell, or let go without moving for its menu. The alphabetical list of everything is the drawer, a swipe up from Home.
 */
@Composable
fun AppsScreen(app: DitherApp, drawer: DrawerState) {
    val columns = app.settings.pageColumns.coerceIn(3, 6)
    val grid = rememberLazyGridState()
    // Derived, so dragging an app doesn't read the page again with each move of the finger.
    val cells by remember { derivedStateOf { app.pageCells() } }
    var held by remember { mutableStateOf<Held?>(null) }
    var menu by remember { mutableStateOf<String?>(null) }
    // The cell apps are being added to, or ANY_CELL.
    var adding by remember { mutableStateOf<Int?>(null) }
    var layout by remember { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val current by rememberUpdatedState(cells)
    // Always some empty rows to drag into, and enough to fill a tall screen.
    val count = (maxOf((cells.size + columns - 1) / columns + 1, 8)) * columns
    val target = held?.takeIf { it.moved }?.let { grid.cellAt(it.at) }

    // Holding an app near an edge scrolls the page under it.
    val edge = with(density) { 72.dp.toPx() }
    LaunchedEffect(held != null) {
        while (held != null) {
            withFrameNanos { }
            val h = held?.takeIf { it.moved } ?: continue
            val bottom = grid.layoutInfo.viewportSize.height - with(density) { NavClearance.toPx() }
            when {
                h.at.y < edge -> grid.scrollBy((h.at.y - edge) / 8)
                h.at.y > bottom - edge -> grid.scrollBy(((h.at.y - bottom + edge) / 8).coerceAtMost(edge / 8))
            }
        }
    }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.padding(start = 20.dp, end = 12.dp, top = 16.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Apps", Modifier.weight(1f), style = Dither.type.display, color = Dither.colors.text)
            CircleIconButton(Icons.Rounded.Search, "All apps, A to Z", { drawer.open() })
            CircleIconButton(Icons.Rounded.Add, "Add apps to this page", { adding = ANY_CELL })
            CircleIconButton(Icons.Rounded.Settings, "Page layout", { layout = true })
        }
        // Padding outside the touch area, so touches and cells are measured from the same corner.
        Box(Modifier.fillMaxSize().padding(horizontal = 8.dp)) {
            LazyVerticalGrid(
                GridCells.Fixed(columns),
                Modifier.fillMaxSize().ditherScrollEdges(grid).pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val press = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
                        val from = grid.cellAt(press.position) ?: return@awaitEachGesture
                        val key = current.getOrNull(from).orEmpty()
                        if (key.isNotEmpty() && app.apps.find(key) == null) return@awaitEachGesture
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        if (key.isEmpty()) {
                            // Opened on release, so the sheet doesn't come up under a finger that's still down.
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                event.changes.forEach { it.consume() }
                                if (change.pressed) continue
                                adding = from
                                break
                            }
                            return@awaitEachGesture
                        }
                        held = Held(from, key, press.position, press.position)
                        try {
                            while (true) {
                                // Ahead of the grid's own scrolling and the icon's tap, which get nothing from here on.
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                val h = held ?: break
                                held = h.copy(at = change.position, moved = h.moved || (change.position - h.start).getDistance() > viewConfiguration.touchSlop)
                                event.changes.forEach { it.consume() }
                                if (change.pressed) continue
                                val end = held ?: break
                                if (!end.moved) menu = end.key
                                else grid.cellAt(end.at)?.let { to ->
                                    // The list may have changed under the finger, if an app was just installed.
                                    val now = current
                                    if (now.getOrNull(end.from) == end.key && to != end.from) app.savePage(AppPage.move(now, end.from, to))
                                }
                                break
                            }
                        } finally {
                            held = null
                        }
                    }
                },
                grid,
                contentPadding = PaddingValues(top = 8.dp, bottom = NavClearance + 24.dp),
            ) {
                items(count) { index ->
                    val key = cells.getOrNull(index).orEmpty()
                    val entry = if (key.isEmpty()) null else app.apps.find(key)
                    val shape = RoundedCornerShape(18.dp)
                    Box(
                        Modifier.fillMaxWidth().heightIn(min = if (app.settings.pageLabels) 100.dp else 80.dp)
                            .then(if (index == target) Modifier.border(1.dp, Dither.colors.accent, shape) else Modifier),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (entry != null) PageTile(app, entry, menu == key, held?.let { it.moved && it.from == index } == true, { menu = key }) { menu = null }
                    }
                }
            }
            held?.takeIf { it.moved }?.let { h ->
                app.apps.find(h.key)?.let { entry ->
                    val half = with(density) { 30.dp.toPx() }
                    AppIcon(app, entry, Modifier.offset { IntOffset((h.at.x - half).roundToInt(), (h.at.y - half).roundToInt()) }, size = 60.dp)
                }
            }
            if (cells.all { it.isEmpty() }) {
                Column(Modifier.align(Alignment.Center).padding(bottom = NavClearance), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Nothing here yet", style = Dither.type.bodyStrong, color = Dither.colors.text)
                    Text("Add the apps you want, or hold any empty spot.", style = Dither.type.small, color = Dither.colors.textSecondary)
                    Spacer(Modifier.height(12.dp))
                    PillButton("Add apps", { adding = ANY_CELL }, icon = Icons.Rounded.Add)
                }
            }
        }
    }
    adding?.let { cell -> AddAppsSheet(app, cell) { adding = null } }
    if (layout) PageLayoutSheet(app, columns) { layout = false }
}

/** The cell under a point in the grid, empty ones included. */
private fun LazyGridState.cellAt(point: Offset): Int? {
    val y = point.y + layoutInfo.viewportStartOffset
    return layoutInfo.visibleItemsInfo.firstOrNull {
        point.x >= it.offset.x && point.x < it.offset.x + it.size.width && y >= it.offset.y && y < it.offset.y + it.size.height
    }?.index
}

@Composable
private fun PageTile(app: DitherApp, entry: AppEntry, menu: Boolean, lifted: Boolean, onMenu: () -> Unit, onDismiss: () -> Unit) {
    val remove = MenuItem("Remove from this page", Icons.Rounded.Close) { app.savePage(AppPage.remove(app.pageCells(), entry.key)) }
    PopupMenu(menu, onDismiss, listOf(remove) + appMenu(app, entry)) {
        TileFace(
            app, entry, app.settings.pageLabels,
            Modifier.alpha(if (lifted) 0.25f else 1f).clip(RoundedCornerShape(18.dp))
                .tappable({ app.openApp(entry) }, onClickLabel = "Open")
                // The hold itself is the page's gesture; this gives screen readers the same menu.
                .semantics { onLongClick("Options") { onMenu(); true } },
        )
    }
}

/** An app in the drawer. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AppTile(app: DitherApp, entry: AppEntry, onOpen: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val add = if (entry.key in app.pageCells()) emptyList()
    else listOf(MenuItem("Add to Apps page", Icons.Rounded.Add) { app.savePage(AppPage.add(app.pageCells(), entry.key)) })
    PopupMenu(menu, { menu = false }, add + appMenu(app, entry)) {
        TileFace(
            app, entry, label = true,
            Modifier.padding(4.dp).clip(RoundedCornerShape(18.dp))
                .combinedClickable(onClick = onOpen, onLongClick = { menu = true }, onLongClickLabel = "Options"),
        )
    }
}

@Composable
private fun TileFace(app: DitherApp, entry: AppEntry, label: Boolean, modifier: Modifier) {
    Column(modifier.padding(vertical = 10.dp, horizontal = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        AppIcon(app, entry, size = 52.dp)
        if (label) {
            Spacer(Modifier.height(6.dp))
            Text(entry.label, style = Dither.type.small, color = Dither.colors.text, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        }
    }
}

/** What can be done with an app wherever it's shown. */
private fun appMenu(app: DitherApp, entry: AppEntry): List<MenuItem> = buildList {
    val pinned = entry.key in app.settings.list(app.settings.dock)
    add(MenuItem(if (pinned) "Remove from dock" else "Add to dock", Icons.Rounded.Star, selected = pinned) {
        val dock = app.settings.list(app.settings.dock)
        app.settings.dock = (if (pinned) dock - entry.key else (dock + entry.key).takeLast(5)).joinToString("\n")
    })
    if (entry is AppEntry.Android) {
        add(MenuItem("App info", Icons.Rounded.Info) { app.apps.appInfo(entry) })
        add(MenuItem("Hide", Icons.Rounded.Delete) {
            app.settings.hidden = (app.settings.list(app.settings.hidden) + entry.key).joinToString("\n")
            app.savePage(AppPage.remove(app.pageCells(), entry.key))
        })
        add(MenuItem("Uninstall", Icons.Rounded.Delete, danger = true) { app.apps.uninstall(entry) })
    }
}

/** Ticks apps on and off the page. The first one goes to [cell], and others to the first gaps. */
@Composable
private fun AddAppsSheet(app: DitherApp, cell: Int, onDismiss: () -> Unit) {
    var query by remember { mutableStateOf("") }
    val cells = app.pageCells()
    val all = app.apps.byName(app.settings.list(app.settings.hidden).toSet())
    val shown = if (query.isBlank()) all else app.apps.search(query)
    DitherSheet(onDismiss) {
        Text("Apps on this page", Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = Dither.type.headline, color = Dither.colors.text)
        DitherTextField(query, { query = it }, "Search apps", Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), leading = Icons.Rounded.Search)
        LazyColumn(Modifier.heightIn(max = 440.dp)) {
            items(shown, key = { it.key }) { entry ->
                val on = entry.key in cells
                ListRow(
                    entry.label,
                    onClick = { app.savePage(if (on) AppPage.remove(app.pageCells(), entry.key) else AppPage.put(app.pageCells(), entry.key, cell)) },
                    leading = { AppIcon(app, entry, Modifier.padding(start = 8.dp), size = 36.dp) },
                    trailing = { DitherSwitch(on, null, Modifier.padding(end = 12.dp)) },
                )
            }
        }
    }
}

@Composable
private fun PageLayoutSheet(app: DitherApp, columns: Int, onDismiss: () -> Unit) {
    DitherSheet(onDismiss) { close ->
        Text("Page layout", Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = Dither.type.headline, color = Dither.colors.text)
        Text("Hold an app to drag it where you want it. Hold an empty spot to add one there.", Modifier.padding(horizontal = 20.dp), style = Dither.type.small, color = Dither.colors.textSecondary)
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            (3..6).forEach { n ->
                DitherChip("$n columns", n == columns, {
                    app.savePage(AppPage.reflow(app.pageCells(), columns, n))
                    app.settings.pageColumns = n
                })
            }
        }
        ListRow("App names", onClick = { app.settings.pageLabels = !app.settings.pageLabels }, trailing = { DitherSwitch(app.settings.pageLabels, null, Modifier.padding(end = 12.dp)) })
        if (app.pageCells().any { it.isNotEmpty() }) {
            PillButton("Clear the page", { close { app.savePage(emptyList()) } }, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), compact = true, style = PillStyle.Danger)
        }
        Spacer(Modifier.height(12.dp))
    }
}
