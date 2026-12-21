package dev.sifi11.ditherlauncher.ui

import android.app.Activity
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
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
import design.dither.theme.Dither
import dev.sifi11.ditherlauncher.DitherApp
import dev.sifi11.ditherlauncher.UiBus
import dev.sifi11.ditherlauncher.UiEvent
import dev.sifi11.ditherlauncher.apps.AppEntry
import dev.sifi11.ditherlauncher.apps.AppGroup
import dev.sifi11.ditherlauncher.apps.AppPage
import dev.sifi11.ditherlauncher.apps.AppWidget
import dev.sifi11.ditherlauncher.apps.WidgetChoice
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private fun DitherApp.pageCells(): List<String> = AppPage.parse(settings.page)

private fun DitherApp.savePage(cells: List<String>) {
    val before = AppPage.widgets(pageCells())
    settings.page = AppPage.format(cells)
    (before - AppPage.widgets(cells)).forEach(widgets::forget)
}

/**
 * Something picked up off the page: the cell it came from, what it is, and where the finger is.
 * A widget is held by any of its cells, [column] and [row] from its first.
 */
private data class Held(
    val from: Int, val cell: String, val start: Offset, val at: Offset, val moved: Boolean = false, val column: Int = 0, val row: Int = 0,
)

/** Where a drop would land, whether it would make or join a group there, and the widget it would put there. */
private data class Drop(val cell: Int, val group: Boolean, val widget: AppWidget? = null)

/** Waits for a finger to stay put for a long press. Unlike Compose's own, a widget that takes the touch doesn't end it. */
private suspend fun AwaitPointerEventScope.awaitHold(down: PointerInputChange): Offset? {
    var at = down.position
    val ended = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val change = event.changes.firstOrNull { it.id == down.id }
            if (change == null || !change.pressed || event.changes.size > 1) break
            at = change.position
            if ((at - down.position).getDistance() > viewConfiguration.touchSlop) break
        }
        true
    }
    return if (ended == null) at else null
}

/**
 * The apps page you lay out yourself, empty until you add to it. Like any launcher's home screen it
 * doesn't scroll: the grid fills the screen, and what doesn't fit goes on another page to the side.
 * Hold an empty cell to add an app there. Hold an app to drag it to any cell or onto another app to
 * group them, or let go without moving for its menu. Widgets work the same way. Everything from A to Z is in the drawer, a swipe up.
 */
@Composable
fun AppsScreen(app: DitherApp, drawer: DrawerState) {
    val columns = app.settings.pageColumns.coerceIn(3, 6)
    val rows = app.settings.pageRows.coerceIn(4, 7)
    val size = columns * rows
    // Derived, so dragging an app doesn't read the page again with each move of the finger.
    val cells by remember { derivedStateOf { app.pageCells() } }
    // As it looks: an app that's gone keeps its cell, in case it comes back, but shows nothing there.
    val seen by remember {
        derivedStateOf { cells.map { if (AppGroup.of(it) == null && AppWidget.idOf(it) == null && app.apps.find(it) == null) "" else it } }
    }
    var held by remember { mutableStateOf<Held?>(null) }
    val dragging by remember { derivedStateOf { held?.moved == true } }
    var menu by remember { mutableStateOf<Int?>(null) }
    // The cell apps are being added to, and the group that's open, by its cell.
    var adding by remember { mutableStateOf<Int?>(null) }
    var open by remember { mutableStateOf<Int?>(null) }
    var layout by remember { mutableStateOf(false) }
    // The cell a widget is being added to, and the id of the one being resized.
    var addingWidget by remember { mutableStateOf<Int?>(null) }
    var resizing by remember { mutableStateOf<Int?>(null) }
    var area by remember { mutableStateOf(IntSize.Zero) }
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    // An empty page at the end, there only once something has been dragged past the last one.
    var spare by remember { mutableStateOf(false) }
    val pages = AppPage.pages(seen, size) + if (spare) 1 else 0
    val pager = rememberPagerState { pages }
    val first = pager.currentPage * size

    fun drop(h: Held): Drop? {
        if (!h.moved || area == IntSize.Zero) return null
        val x = h.at.x / area.width * columns
        val y = h.at.y / area.height * rows
        if (x < 0 || y < 0 || x >= columns || y >= rows) return null
        val cell = pager.currentPage * size + y.toInt() * columns + x.toInt()
        AppWidget.of(h.cell)?.let { widget ->
            val corner = pager.currentPage * size + (y.toInt() - h.row).coerceAtLeast(0) * columns + (x.toInt() - h.column).coerceAtLeast(0)
            val to = AppPage.area(widget, corner, columns, rows).first()
            return if (AppPage.setWidget(cells, widget, to, columns, rows) == null) null else Drop(to, false, widget)
        }
        // Widgets stay where they are when an app is dropped on them.
        if (AppWidget.idOf(cells.getOrNull(cell).orEmpty()) != null) return null
        // The middle of an app groups, its edges swap.
        val middle = x % 1f in 0.22f..0.78f && y % 1f in 0.15f..0.85f
        // An app that's gone keeps its cell but isn't there to be grouped with.
        val shown = AppPage.apps(cells.getOrNull(cell).orEmpty()).any { app.apps.find(it) != null }
        return Drop(cell, middle && shown && AppPage.groups(cells, h.from, cell))
    }

    fun release(h: Held) {
        val to = drop(h) ?: return
        val now = app.pageCells()
        // The page may have changed under the finger, if an app was just removed.
        if (now.getOrNull(h.from) != h.cell) return
        val after = if (to.widget != null) AppPage.setWidget(now, to.widget, to.cell, columns, rows) ?: return
        else if (to.group) AppPage.group(now, h.from, to.cell, groupName(app, context, AppPage.apps(now[to.cell]) + h.cell)) else AppPage.move(now, h.from, to.cell)
        app.savePage(AppPage.tidy(after, size))
    }

    val grid = rememberUpdatedState(columns)
    val target by remember(columns, rows) { derivedStateOf { held?.let { drop(it) } } }
    val drops by rememberUpdatedState<(Held) -> Unit>(::release)
    val cellAt by rememberUpdatedState<(Offset) -> Int> { at ->
        val column = (at.x / area.width * columns).toInt().coerceIn(0, columns - 1)
        val row = (at.y / area.height * rows).toInt().coerceIn(0, rows - 1)
        pager.currentPage * size + row * columns + column
    }

    // A widget with a list in it keeps upward swipes for scrolling. Anywhere else they pull the drawer up.
    val pulls by rememberUpdatedState<(Offset) -> Boolean> { at -> AppWidget.idOf(cells.getOrNull(cellAt(at)).orEmpty())?.let { !app.widgets.scrolls(it) } ?: true }

    // Holding something at the side turns the page, and goes on turning while it stays there.
    val edge = with(density) { 28.dp.toPx() }
    val turn by remember { derivedStateOf { held?.takeIf { it.moved }?.let { if (it.at.x < edge) -1 else if (it.at.x > area.width - edge) 1 else 0 } ?: 0 } }
    LaunchedEffect(turn) {
        while (turn != 0) {
            delay(500)
            val to = pager.currentPage + turn
            if (to == pager.pageCount && !spare && held?.let { AppPage.wantsPage(seen, size, it.from) } == true) {
                spare = true
                // The pager has it from the next composition.
                snapshotFlow { pager.pageCount }.first { it > to }
            }
            if (to in 0 until pager.pageCount) {
                pager.animateScrollToPage(to)
                if (turn < 0) spare = false
            }
        }
    }

    // Removing the last thing on a page takes the page away too. Not while anything open still refers to a cell by its place.
    val idle by remember { derivedStateOf { held == null && menu == null && adding == null && open == null && addingWidget == null && resizing == null && !layout } }
    LaunchedEffect(idle, cells, size) {
        if (!idle) return@LaunchedEffect
        val tidy = AppPage.tidy(cells, size).dropLastWhile { it.isEmpty() }
        if (tidy != cells.dropLastWhile { it.isEmpty() }) app.savePage(tidy)
    }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.padding(start = 20.dp, end = 12.dp, top = 16.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Apps", Modifier.weight(1f), style = Dither.type.display, color = Dither.colors.text)
            CircleIconButton(Icons.Rounded.Search, "All apps, A to Z", { drawer.open() })
            CircleIconButton(Icons.Rounded.Add, "Add apps to this page", { adding = first })
            CircleIconButton(Icons.Rounded.Settings, "Page layout", { layout = true })
        }
        // Padding outside the touch area, so touches and cells are measured from the same corner.
        Box(
            Modifier.fillMaxWidth().weight(1f).padding(horizontal = 8.dp).onSizeChanged { area = it }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val press = awaitHold(down) ?: return@awaitEachGesture
                        val now = app.pageCells()
                        val under = cellAt(press)
                        val from = AppPage.start(now, under)
                        val cell = now.getOrNull(from).orEmpty()
                        if (cell.isNotEmpty() && AppGroup.of(cell) == null && AppWidget.of(cell) == null && app.apps.find(cell) == null) return@awaitEachGesture
                        val across = grid.value
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        held = Held(from, cell, press, press, column = under % across - from % across, row = under / across - from / across)
                        try {
                            while (true) {
                                // Ahead of the pager's own swipes and the icon's tap, which get nothing from here on.
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                val h = held ?: break
                                // An empty cell can be held but not dragged.
                                val moved = cell.isNotEmpty() && (h.moved || (change.position - h.start).getDistance() > viewConfiguration.touchSlop)
                                held = h.copy(at = change.position, moved = moved)
                                event.changes.forEach { it.consume() }
                                if (change.pressed) continue
                                // Acted on at release, so nothing opens under a finger that's still down.
                                when {
                                    moved -> held?.let { drops(it) }
                                    cell.isEmpty() -> adding = from
                                    else -> menu = from
                                }
                                break
                            }
                        } finally {
                            held = null
                            spare = false
                            // Letting go can stop a page halfway through turning.
                            scope.launch { pager.animateScrollToPage(pager.currentPage) }
                        }
                    }
                }
                // Within the hold, so a drag upwards moves the app rather than the drawer.
                .pullsUp(drawer) { pulls(it) },
        ) {
            HorizontalPager(pager, Modifier.fillMaxSize()) { page -> BoxWithConstraints(Modifier.fillMaxSize()) {
                val cellWidth = maxWidth / columns
                val cellHeight = maxHeight / rows
                fun spot(at: Int, widget: AppWidget) = Modifier.offset(cellWidth * (at % columns), cellHeight * (at % size / columns))
                    .size(cellWidth * widget.columns.coerceAtMost(columns), cellHeight * widget.rows.coerceAtMost(rows)).padding(2.dp)
                Column(Modifier.fillMaxSize()) {
                    repeat(rows) { row ->
                        Row(Modifier.fillMaxWidth().weight(1f)) {
                            repeat(columns) { column ->
                                val index = page * size + row * columns + column
                                Cell(
                                    app, cells.getOrNull(index).orEmpty(), Modifier.weight(1f).fillMaxHeight(),
                                    target = target?.takeIf { it.cell == index && it.widget == null },
                                    lifted = dragging && held?.from == index,
                                    menu = menu == index,
                                    onMenu = { menu = index },
                                    onDismiss = { menu = null },
                                    items = { pageMenu(app, index) { open = index } },
                                    onOpenGroup = { open = index },
                                )
                            }
                        }
                    }
                }
                for (index in page * size until (page + 1) * size) {
                    val widget = AppWidget.of(cells.getOrNull(index).orEmpty()) ?: continue
                    key(widget.id) {
                        WidgetCell(
                            app, widget, spot(index, widget), lifted = dragging && held?.from == index, menu = menu == index,
                            onMenu = { menu = index }, onDismiss = { menu = null }, items = { widgetMenu(app, context, widget) { resizing = widget.id } },
                        )
                    }
                }
                target?.takeIf { it.cell / size == page }?.let { to ->
                    to.widget?.let { Box(spot(to.cell, it).background(Dither.colors.accentWash, WidgetShape).border(1.dp, Dither.colors.accent, WidgetShape)) }
                }
            } }
            held?.takeIf { it.moved }?.let { h ->
                val widget = AppWidget.of(h.cell)
                if (widget != null) {
                    val wide = area.width / columns
                    val tall = area.height / rows
                    Box(
                        Modifier.offset { IntOffset((h.at.x - (h.column + 0.5f) * wide).roundToInt(), (h.at.y - (h.row + 0.5f) * tall).roundToInt()) }
                            .size(with(density) { (wide * widget.columns).toDp() }, with(density) { (tall * widget.rows).toDp() }).padding(6.dp)
                            .alpha(0.85f).background(Dither.colors.raised, WidgetShape).border(1.dp, Dither.colors.hairlineStrong, WidgetShape),
                        contentAlignment = Alignment.Center,
                    ) { Text(widgetName(app, context, widget.id), Modifier.padding(8.dp), style = Dither.type.small, color = Dither.colors.text, textAlign = TextAlign.Center) }
                } else {
                    val half = with(density) { 30.dp.toPx() }
                    CellIcon(app, h.cell, 60.dp, Modifier.offset { IntOffset((h.at.x - half).roundToInt(), (h.at.y - half).roundToInt()) })
                }
            }
            if (cells.all { it.isEmpty() }) {
                Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Nothing here yet", style = Dither.type.bodyStrong, color = Dither.colors.text)
                    Text("Add the apps and widgets you want, or hold any empty spot.", style = Dither.type.small, color = Dither.colors.textSecondary)
                    Spacer(Modifier.height(12.dp))
                    PillButton("Add apps", { adding = first }, icon = Icons.Rounded.Add)
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(bottom = NavClearance).height(16.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically,
        ) {
            if (pages > 1) repeat(pages) { page ->
                Box(Modifier.size(6.dp).clip(CircleShape).background(if (page == pager.currentPage) Dither.colors.accent else Dither.colors.hairlineStrong))
            }
        }
    }
    adding?.let { cell ->
        PickAppsSheet(
            app, "Apps on this page", { AppPage.contains(app.pageCells(), it) },
            { key, on -> app.savePage(if (on) AppPage.put(app.pageCells(), key, cell) else AppPage.remove(app.pageCells(), key)) },
            onWidgets = { addingWidget = cell },
        ) { adding = null }
    }
    val cellWidth = area.width / columns.toFloat()
    val cellHeight = area.height / rows.toFloat()
    addingWidget?.let { cell ->
        PickWidgetSheet(app, { app.widgets.span(it, cellWidth, cellHeight).let { (w, h) -> w.coerceAtMost(columns) to h.coerceAtMost(rows) } }, { info, (w, h) ->
            (context as? Activity)?.let { activity ->
                app.widgets.add(activity, info) { id ->
                    // The grid may have been changed while the widget was being set up.
                    app.savePage(AppPage.addWidget(app.pageCells(), AppWidget(id, w, h), cell, app.settings.pageColumns.coerceIn(3, 6), app.settings.pageRows.coerceIn(4, 7)))
                }
            }
        }) { addingWidget = null }
    }
    resizing?.let { id -> ResizeSheet(app, id, columns, rows, cellWidth, cellHeight) { resizing = null } }
    open?.let { at -> GroupSheet(app, at) { open = null } }
    if (layout) PageLayoutSheet(app, columns, rows) { layout = false }
}

private val WidgetShape = RoundedCornerShape(18.dp)

private fun widgetName(app: DitherApp, context: Context, id: Int) = app.widgets.info(id)?.loadLabel(context.packageManager) ?: "Widget"

private fun widgetMenu(app: DitherApp, context: Context, widget: AppWidget, onResize: () -> Unit): List<MenuItem> = buildList {
    val info = app.widgets.info(widget.id)
    if (info != null && info.resizeMode and AppWidgetProviderInfo.RESIZE_BOTH != 0) add(MenuItem("Resize", Icons.Rounded.Edit) { onResize() })
    if (info != null && app.widgets.canReconfigure(info)) add(MenuItem("Widget settings", Icons.Rounded.Settings) {
        (context as? Activity)?.let { app.widgets.reconfigure(it, widget.id) }
    })
    add(MenuItem("Remove from this page", Icons.Rounded.Close) {
        val cells = app.pageCells()
        app.savePage(AppPage.clear(cells, cells.indexOfFirst { AppWidget.of(it)?.id == widget.id }))
    })
}

/** A widget, drawn by its own app. Holding it is the page's gesture, as for an app. */
@Composable
private fun WidgetCell(
    app: DitherApp, widget: AppWidget, modifier: Modifier, lifted: Boolean, menu: Boolean,
    onMenu: () -> Unit, onDismiss: () -> Unit, items: () -> List<MenuItem>,
) {
    val context = LocalContext.current
    val info = remember(widget.id, app.widgets.version) { app.widgets.info(widget.id) }
    PopupMenu(menu, onDismiss, if (menu) items() else emptyList(), modifier) {
        BoxWithConstraints(
            Modifier.fillMaxSize().alpha(if (lifted) 0.25f else 1f).semantics { onLongClick("Options") { onMenu(); true } },
            contentAlignment = Alignment.Center,
        ) {
            if (info == null) {
                // Its app is gone, or being updated.
                Box(Modifier.fillMaxSize().background(Dither.colors.raised, WidgetShape).border(1.dp, Dither.colors.hairline, WidgetShape), contentAlignment = Alignment.Center) {
                    Text("Widget unavailable", Modifier.padding(8.dp), style = Dither.type.small, color = Dither.colors.textSecondary, textAlign = TextAlign.Center)
                }
                return@BoxWithConstraints
            }
            val view = remember(info) { app.widgets.view(context, widget.id, info) }
            DisposableEffect(view) { onDispose { app.widgets.release(widget.id, view) } }
            val width = maxWidth.value
            val height = maxHeight.value
            LaunchedEffect(view, width, height) { app.widgets.resized(view, width, height) }
            key(view) { AndroidView({ view }, Modifier.fillMaxSize()) }
        }
    }
}

/** Every widget the phone's apps offer, by app, with the cells each would take. */
@Composable
private fun PickWidgetSheet(
    app: DitherApp, span: (AppWidgetProviderInfo) -> Pair<Int, Int>, onPick: (AppWidgetProviderInfo, Pair<Int, Int>) -> Unit, onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val all by produceState<List<WidgetChoice>?>(null) { value = app.widgets.choices() }
    val q = query.trim()
    val shown = all.orEmpty().filter { q.isEmpty() || it.label.contains(q, true) || it.app.contains(q, true) }
    DitherSheet(onDismiss) { close ->
        Text("Widgets", Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = Dither.type.headline, color = Dither.colors.text)
        DitherTextField(query, { query = it }, "Search widgets", Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), leading = Icons.Rounded.Search)
        LazyColumn(Modifier.heightIn(max = 440.dp)) {
            items(shown, key = { it.key }) { choice ->
                val (wide, tall) = span(choice.info)
                ListRow(
                    choice.label,
                    supporting = if (choice.app == choice.label) null else choice.app,
                    meta = "$wide × $tall",
                    onClick = { close { onPick(choice.info, wide to tall) } },
                    leading = { WidgetPreview(app, choice) },
                )
            }
            if (all != null && shown.isEmpty()) item {
                Text(
                    if (q.isEmpty()) "None of your apps have widgets" else "No widget called \"$q\"",
                    Modifier.padding(horizontal = 20.dp, vertical = 16.dp), style = Dither.type.small, color = Dither.colors.textSecondary,
                )
            }
        }
    }
}

@Composable
private fun WidgetPreview(app: DitherApp, choice: WidgetChoice) {
    val px = with(LocalDensity.current) { 72.dp.roundToPx() }
    val image by produceState<Bitmap?>(null, choice.key, px) { value = app.widgets.preview(choice.info, px) }
    Box(Modifier.size(72.dp, 56.dp), contentAlignment = Alignment.Center) {
        image?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize()) }
    }
}

/** A widget's size in cells, as far as it can be resized. */
@Composable
private fun ResizeSheet(app: DitherApp, id: Int, columns: Int, rows: Int, cellWidth: Float, cellHeight: Float, onDismiss: () -> Unit) {
    val cells = app.pageCells()
    val at = cells.indexOfFirst { AppWidget.of(it)?.id == id }
    val widget = AppWidget.of(cells.getOrNull(at).orEmpty())
    val info = remember(id, app.widgets.version) { app.widgets.info(id) }
    val gone = widget == null || info == null
    LaunchedEffect(gone) { if (gone) onDismiss() }
    if (widget == null || info == null) return
    val (minWide, minTall) = app.widgets.minSpan(info, cellWidth, cellHeight)
    fun resize(to: AppWidget) {
        val after = AppPage.setWidget(app.pageCells(), to, at, columns, rows)
        if (after == null) UiBus.send(UiEvent.Toast("Another widget is in the way")) else app.savePage(after)
    }
    DitherSheet(onDismiss) {
        Text("Widget size", Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = Dither.type.headline, color = Dither.colors.text)
        Text("Apps in the way move to the next free spot.", Modifier.padding(horizontal = 20.dp), style = Dither.type.small, color = Dither.colors.textSecondary)
        if (info.resizeMode and AppWidgetProviderInfo.RESIZE_HORIZONTAL != 0) {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                (minOf(minWide, widget.columns)..columns).forEach { n -> DitherChip("$n wide", n == widget.columns, { resize(widget.copy(columns = n)) }) }
            }
        }
        if (info.resizeMode and AppWidgetProviderInfo.RESIZE_VERTICAL != 0) {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                (minOf(minTall, widget.rows)..rows).forEach { n -> DitherChip("$n tall", n == widget.rows, { resize(widget.copy(rows = n)) }) }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

/** What two apps have in common, if Android knows: "Games" for two games. */
private fun groupName(app: DitherApp, context: Context, keys: List<String>): String {
    val kinds = keys.map { key ->
        (app.apps.find(key) as? AppEntry.Android)?.let { entry ->
            runCatching { context.packageManager.getApplicationInfo(entry.packageName, 0).category }.getOrNull()
        } ?: ApplicationInfo.CATEGORY_UNDEFINED
    }.distinct()
    return kinds.singleOrNull()?.let { ApplicationInfo.getCategoryTitle(context, it) }?.toString() ?: "Group"
}

private fun pageMenu(app: DitherApp, index: Int, onOpen: () -> Unit): List<MenuItem> {
    val cell = app.pageCells().getOrNull(index).orEmpty()
    if (AppGroup.of(cell) != null) return listOf(
        MenuItem("Rename or add apps", Icons.Rounded.Edit) { onOpen() },
        MenuItem("Ungroup", Icons.Rounded.Clear) { app.savePage(AppPage.ungroup(app.pageCells(), index)) },
        MenuItem("Remove from this page", Icons.Rounded.Close) { app.savePage(AppPage.clear(app.pageCells(), index)) },
    )
    val entry = app.apps.find(cell) ?: return emptyList()
    return listOf(MenuItem("Remove from this page", Icons.Rounded.Close) { app.savePage(AppPage.remove(app.pageCells(), cell)) }) + appMenu(app, entry)
}

/** One spot on the page. Its icon shrinks, and its name goes, when the grid leaves little room. */
@Composable
private fun Cell(
    app: DitherApp, cell: String, modifier: Modifier, target: Drop?, lifted: Boolean, menu: Boolean,
    onMenu: () -> Unit, onDismiss: () -> Unit, items: () -> List<MenuItem>, onOpenGroup: () -> Unit,
) {
    val shape = RoundedCornerShape(18.dp)
    val colors = Dither.colors
    BoxWithConstraints(
        modifier.padding(2.dp)
            .then(if (target?.group == true) Modifier.background(colors.accentWash, shape) else Modifier)
            .then(if (target != null) Modifier.border(if (target.group) 2.dp else 1.dp, colors.accent, shape) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        if (cell.isEmpty()) return@BoxWithConstraints
        val group = AppGroup.of(cell)
        val entry = if (group == null) app.apps.find(cell) else null
        if (group == null && entry == null) return@BoxWithConstraints
        val label = app.settings.pageLabels && maxHeight >= 68.dp
        val icon = minOf(52.dp, maxWidth - 12.dp, maxHeight - if (label) 34.dp else 12.dp).coerceAtLeast(24.dp)
        PopupMenu(menu, onDismiss, if (menu) items() else emptyList()) {
            Column(
                Modifier.alpha(if (lifted) 0.25f else 1f).clip(shape)
                    .tappable({ if (entry != null) app.openApp(entry) else onOpenGroup() }, onClickLabel = "Open")
                    // The hold itself is the page's gesture; this gives screen readers the same menu.
                    .semantics { onLongClick("Options") { onMenu(); true } }
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CellIcon(app, cell, icon)
                if (label) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        group?.name ?: entry?.label.orEmpty(), Modifier.fillMaxWidth(), style = Dither.type.small, color = colors.text,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

/** An app's icon, or a group's: its first four apps on a tile. */
@Composable
private fun CellIcon(app: DitherApp, cell: String, size: Dp, modifier: Modifier = Modifier) {
    val group = AppGroup.of(cell)
    if (group == null) {
        app.apps.find(cell)?.let { AppIcon(app, it, modifier, size = size) }
        return
    }
    val shape = RoundedCornerShape(size * 0.3f)
    val small = size * 0.36f
    Column(
        modifier.size(size).clip(shape).background(Dither.colors.raised).border(1.dp, Dither.colors.hairline, shape)
            .semantics { contentDescription = "${group.name}, ${group.apps.size} apps" },
        verticalArrangement = Arrangement.spacedBy(size * 0.06f, Alignment.CenterVertically), horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        group.apps.mapNotNull { app.apps.find(it) }.take(4).chunked(2).forEach { pair ->
            Row(Modifier.width(small * 2 + size * 0.06f), horizontalArrangement = Arrangement.spacedBy(size * 0.06f)) {
                pair.forEach { AppIcon(app, it, size = small) }
            }
        }
    }
}

/** An open group: its name, which can be changed in place, and its apps. Closes itself when it's down to one app. */
@Composable
private fun GroupSheet(app: DitherApp, at: Int, onDismiss: () -> Unit) {
    val group = AppGroup.of(app.pageCells().getOrNull(at).orEmpty())
    var name by remember { mutableStateOf(group?.name.orEmpty()) }
    var adding by remember { mutableStateOf(false) }
    val gone = group == null
    LaunchedEffect(gone) { if (gone) onDismiss() }
    DitherSheet(onDismiss) { close ->
        Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            DitherTextField(
                name,
                {
                    name = it
                    app.savePage(AppPage.rename(app.pageCells(), at, it.trim().ifEmpty { "Group" }))
                },
                "Name this group", Modifier.weight(1f), leading = Icons.Rounded.Edit,
            )
            CircleIconButton(Icons.Rounded.Add, "Add apps to this group", { adding = true })
        }
        LazyVerticalGrid(GridCells.Adaptive(84.dp), Modifier.heightIn(max = 440.dp), contentPadding = PaddingValues(start = 8.dp, end = 8.dp, bottom = 16.dp)) {
            items(group?.apps.orEmpty().mapNotNull { app.apps.find(it) }, key = { it.key }) { entry ->
                MenuTile(
                    app, entry,
                    listOf(MenuItem("Take out of the group", Icons.Rounded.Close) { app.savePage(AppPage.takeOut(app.pageCells(), at, entry.key)) }) + appMenu(app, entry),
                ) { close { app.openApp(entry) } }
            }
        }
    }
    if (adding) {
        PickAppsSheet(
            app, "Apps in this group", { key -> key in AppGroup.of(app.pageCells().getOrNull(at).orEmpty())?.apps.orEmpty() },
            { key, on -> app.savePage(if (on) AppPage.join(app.pageCells(), at, key) else AppPage.takeOut(app.pageCells(), at, key)) },
        ) { adding = false }
    }
}

/** An app in the drawer. */
@Composable
fun AppTile(app: DitherApp, entry: AppEntry, onOpen: () -> Unit) {
    val add = if (AppPage.contains(app.pageCells(), entry.key)) emptyList()
    else listOf(MenuItem("Add to Apps page", Icons.Rounded.Add) { app.savePage(AppPage.add(app.pageCells(), entry.key)) })
    MenuTile(app, entry, add + appMenu(app, entry), onOpen)
}

/** An app with its name under it. Tap to open, hold for a menu. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MenuTile(app: DitherApp, entry: AppEntry, items: List<MenuItem>, onOpen: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    PopupMenu(menu, { menu = false }, items) {
        Column(
            Modifier.padding(4.dp).clip(RoundedCornerShape(18.dp))
                .combinedClickable(onClick = onOpen, onLongClick = { menu = true }, onLongClickLabel = "Options")
                .padding(vertical = 10.dp, horizontal = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            AppIcon(app, entry, size = 52.dp)
            Spacer(Modifier.height(6.dp))
            Text(entry.label, style = Dither.type.small, color = Dither.colors.text, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        }
    }
}

/** What can be done with an app wherever it's shown. */
private fun appMenu(app: DitherApp, entry: AppEntry): List<MenuItem> = buildList {
    when (entry) {
        is AppEntry.Android -> {
            add(MenuItem("App info", Icons.Rounded.Info) { app.apps.appInfo(entry) })
            add(MenuItem("Uninstall", Icons.Rounded.Delete, danger = true) { app.apps.uninstall(entry) })
        }
        is AppEntry.Linux -> if (!entry.terminal) {
            add(MenuItem("Uninstall", Icons.Rounded.Delete, danger = true) { app.store.uninstall(entry) })
        }
    }
}

/** Every app with a switch, for putting them on the page or in a group. */
@Composable
private fun PickAppsSheet(
    app: DitherApp, title: String, isOn: (String) -> Boolean, set: (String, Boolean) -> Unit, onWidgets: (() -> Unit)? = null, onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val all = app.apps.byName(app.settings.list(app.settings.hidden).toSet())
    val shown = if (query.isBlank()) all else app.apps.search(query)
    DitherSheet(onDismiss) { close ->
        Row(Modifier.padding(start = 20.dp, end = 16.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = Dither.type.headline, color = Dither.colors.text)
            if (onWidgets != null) PillButton("Widgets", { close(onWidgets) }, icon = Icons.Rounded.Add, compact = true, style = PillStyle.Secondary)
        }
        DitherTextField(query, { query = it }, "Search apps", Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), leading = Icons.Rounded.Search)
        LazyColumn(Modifier.heightIn(max = 440.dp)) {
            items(shown, key = { it.key }) { entry ->
                val on = isOn(entry.key)
                ListRow(
                    entry.label,
                    onClick = { set(entry.key, !on) },
                    leading = { AppIcon(app, entry, Modifier.padding(start = 8.dp), size = 36.dp) },
                    trailing = { DitherSwitch(on, null, Modifier.padding(end = 12.dp)) },
                )
            }
        }
    }
}

@Composable
private fun PageLayoutSheet(app: DitherApp, columns: Int, rows: Int, onDismiss: () -> Unit) {
    fun resize(toColumns: Int, toRows: Int) {
        app.savePage(AppPage.reflow(app.pageCells(), columns, rows, toColumns, toRows))
        app.settings.pageColumns = toColumns
        app.settings.pageRows = toRows
    }
    DitherSheet(onDismiss) { close ->
        Text("Page layout", Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = Dither.type.headline, color = Dither.colors.text)
        Text(
            "Hold an app or widget to drag it. Drop an app on the middle of another to group them, or hold it at the side of the screen to change page. Hold an empty spot to add apps and widgets there.",
            Modifier.padding(horizontal = 20.dp), style = Dither.type.small, color = Dither.colors.textSecondary,
        )
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            (3..6).forEach { n -> DitherChip("$n columns", n == columns, { resize(n, rows) }) }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            (4..7).forEach { n -> DitherChip("$n rows", n == rows, { resize(columns, n) }) }
        }
        ListRow("App names", onClick = { app.settings.pageLabels = !app.settings.pageLabels }, trailing = { DitherSwitch(app.settings.pageLabels, null, Modifier.padding(end = 12.dp)) })
        WallpaperSettings(app)
        if (app.pageCells().any { it.isNotEmpty() }) {
            PillButton("Clear the page", { close { app.savePage(emptyList()) } }, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), compact = true, style = PillStyle.Danger)
        }
        Spacer(Modifier.height(12.dp))
    }
}
