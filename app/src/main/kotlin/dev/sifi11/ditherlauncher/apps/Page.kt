package dev.sifi11.ditherlauncher.apps

/** Where the Home page is kept: its cells in [AppPage]'s format, and the grid they were laid out on. */
interface PageStore {
    var page: String
    var pageColumns: Int
    var pageRows: Int
}

/**
 * The Home page as it is now. Every change is laid out on the current grid and saved at once, and a
 * widget that leaves the page is given back to Android. [AppPage] has the rules for where things go.
 *
 * Cells are numbered row by row and page after page. Reads follow the store, so Compose sees changes.
 */
class Page(
    private val store: PageStore,
    /** Gives a widget's id back, once it's off the page. */
    private val forgetWidget: (Int) -> Unit,
) {
    /** The cells as last read, with what they were read from: a drag asks again with each move of the finger. */
    private var read = "" to emptyList<String>()

    val cells: List<String> get() {
        val saved = store.page
        return (read.takeIf { it.first == saved } ?: (saved to AppPage.parse(saved)).also { read = it }).second
    }
    val columns get() = store.pageColumns.coerceIn(COLUMNS)
    val rows get() = store.pageRows.coerceIn(ROWS)
    /** The ids of the widgets on it. */
    val widgets: Set<Int> get() = AppPage.widgets(cells)

    fun contains(key: String) = AppPage.contains(cells, key)

    /** The apps in a cell: one, a group's, or none. */
    fun apps(at: Int): List<String> = AppPage.apps(cells.getOrNull(at).orEmpty())

    fun group(at: Int): AppGroup? = AppGroup.of(cells.getOrNull(at).orEmpty())

    /** The first cell of whatever covers a cell. */
    fun start(at: Int) = AppPage.start(cells, at)

    /** How many screens it fills. An app that isn't [there] any more keeps its cell but fills nothing. */
    fun screens(there: (String) -> Boolean) = AppPage.pages(seen(there), columns * rows)

    /** Whether what's dragged from a cell could use another screen after the last. */
    fun wantsScreen(from: Int, there: (String) -> Boolean) = AppPage.wantsPage(seen(there), columns * rows, from)

    private fun seen(there: (String) -> Boolean) =
        cells.map { if (AppGroup.of(it) == null && AppWidget.idOf(it) == null && !there(it)) "" else it }

    /** Puts an app in the first empty cell. */
    fun add(key: String) = edit { AppPage.add(it, key) }

    /** Puts an app in a cell, or in the next empty one if that's taken. */
    fun put(key: String, at: Int) = edit { AppPage.put(it, key, at) }

    /** Takes an app off, wherever it is. */
    fun remove(key: String) = edit { AppPage.remove(it, key) }

    /** Empties a cell, with all of the group or widget in it. */
    fun clear(at: Int) = edit { AppPage.clear(it, at) }

    fun clearAll() = edit { emptyList() }

    /** Moves an app or group, swapping with what's there. */
    fun move(from: Int, to: Int) = edit { AppPage.move(it, from, to) }

    /** Whether dropping one cell on another could group them. */
    fun canGroup(from: Int, to: Int) = AppPage.groups(cells, from, to)

    /** Drops an app onto another, making a group called [name], or onto a group, joining it. */
    fun group(from: Int, to: Int, name: String) = edit { AppPage.group(it, from, to, name) }

    fun joinGroup(at: Int, key: String) = edit { AppPage.join(it, at, key) }

    fun renameGroup(at: Int, name: String) = edit { AppPage.rename(it, at, name) }

    /** Takes an app out of a group, to the next free cell. */
    fun takeOut(at: Int, key: String) = edit { AppPage.takeOut(it, at, key) }

    fun ungroup(at: Int) = edit { AppPage.ungroup(it, at) }

    /** The first cell a widget would take if it were put at a cell, or null if another widget is in the way. */
    fun landing(widget: AppWidget, at: Int): Int? =
        if (AppPage.setWidget(cells, widget, at, columns, rows) == null) null else AppPage.area(widget, at, columns, rows).first()

    /** Moves or resizes a widget; apps in its way go to the next free cells. False if another widget is in the way. */
    fun setWidget(widget: AppWidget, at: Int): Boolean {
        val after = AppPage.setWidget(cells, widget, at, columns, rows) ?: return false
        edit { after }
        return true
    }

    /** Puts a new widget at a cell, or in the next place with room for all of it. */
    fun addWidget(widget: AppWidget, at: Int) = edit { AppPage.addWidget(it, widget, at, columns, rows) }

    fun removeWidget(id: Int) = edit { all -> all.map { if (AppWidget.idOf(it) == id) "" else it } }

    /** Drops screens with nothing on them. Cells after one get new numbers. */
    fun tidy() = edit { AppPage.tidy(it, columns * rows) }

    /** Changes the grid, keeping everything on its screen, row and column as far as it fits. */
    fun resizeGrid(toColumns: Int, toRows: Int) {
        val wide = toColumns.coerceIn(COLUMNS)
        val tall = toRows.coerceIn(ROWS)
        edit { AppPage.reflow(it, columns, rows, wide, tall) }
        store.pageColumns = wide
        store.pageRows = tall
    }

    private fun edit(change: (List<String>) -> List<String>) {
        val before = cells
        val after = change(before)
        val saved = AppPage.format(after)
        if (saved == store.page) return
        store.page = saved
        (AppPage.widgets(before) - AppPage.widgets(after)).forEach(forgetWidget)
    }

    companion object {
        val COLUMNS = 3..6
        val ROWS = 4..7
    }
}
