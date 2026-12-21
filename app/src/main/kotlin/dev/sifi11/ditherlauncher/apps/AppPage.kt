package dev.sifi11.ditherlauncher.apps

/** A group of apps in one cell. Saved as one line: a marker, the name, then the apps' keys, split by tabs. */
data class AppGroup(val name: String, val apps: List<String>) {
    val cell get() = (listOf(MARK, name.replace(Regex("\\s+"), " ")) + apps).joinToString("\t")

    companion object {
        private const val MARK = "group:"

        fun of(cell: String): AppGroup? {
            if (!cell.startsWith("$MARK\t")) return null
            val parts = cell.split('\t')
            return AppGroup(parts[1], parts.drop(2).filter { it.isNotEmpty() })
        }
    }
}

/**
 * A widget on the page, covering [columns] by [rows] cells. Its top left cell holds this, saved as
 * one line, and every other cell it covers holds [cover], so nothing else counts them as free.
 */
data class AppWidget(val id: Int, val columns: Int, val rows: Int) {
    val cell get() = "$MARK\t$id\t$columns\t$rows"
    val cover get() = "$COVER\t$id"

    companion object {
        private const val MARK = "widget:"
        private const val COVER = "covered:"

        fun of(cell: String): AppWidget? {
            if (!cell.startsWith("$MARK\t")) return null
            val parts = cell.split('\t').drop(1).mapNotNull { it.toIntOrNull() }
            return if (parts.size == 3) AppWidget(parts[0], parts[1].coerceAtLeast(1), parts[2].coerceAtLeast(1)) else null
        }

        /** The widget in a cell, whether the cell is its first or just covered by it. */
        fun idOf(cell: String): Int? =
            if (cell.startsWith("$MARK\t") || cell.startsWith("$COVER\t")) cell.split('\t')[1].toIntOrNull() else null
    }
}

/**
 * The pages of apps you arrange yourself: one list of cells, read row by row and page after page.
 * A cell is an app's key, an [AppGroup], part of an [AppWidget], or "" when empty. Cells keep their place, so gaps stay
 * where you leave them.
 */
object AppPage {
    fun parse(saved: String): List<String> = if (saved.isEmpty()) emptyList() else saved.split('\n')

    fun format(cells: List<String>): String = cells.dropLastWhile { it.isEmpty() }.joinToString("\n")

    /** The apps in a cell: one, a group's, or none. */
    fun apps(cell: String): List<String> = AppGroup.of(cell)?.apps ?: listOf(cell).filter { it.isNotEmpty() && AppWidget.idOf(it) == null }

    fun contains(cells: List<String>, key: String): Boolean = cells.any { key in apps(it) }

    /** Moves an app or group to another cell, swapping with what's there. Widgets move with [setWidget]. */
    fun move(cells: List<String>, from: Int, to: Int): List<String> {
        if (from == to || from !in cells.indices || to < 0) return cells
        if (AppWidget.idOf(cells[from]) != null || AppWidget.idOf(cells.getOrNull(to).orEmpty()) != null) return cells
        val out = cells.toMutableList()
        while (out.size <= to) out += ""
        out[from] = out[to].also { out[to] = out[from] }
        return out
    }

    /** Whether dropping one cell on another would group them: an app onto an app or a group. */
    fun groups(cells: List<String>, from: Int, to: Int): Boolean {
        val held = cells.getOrNull(from).orEmpty()
        val there = cells.getOrNull(to).orEmpty()
        if (AppWidget.idOf(held) != null || AppWidget.idOf(there) != null) return false
        return from != to && held.isNotEmpty() && AppGroup.of(held) == null && there.isNotEmpty()
    }

    /** Drops an app onto another, making a group called [name] of the two, or onto a group, joining it. */
    fun group(cells: List<String>, from: Int, to: Int, name: String): List<String> {
        if (!groups(cells, from, to)) return cells
        val out = cells.toMutableList()
        val into = AppGroup.of(out[to]) ?: AppGroup(name, listOf(out[to]))
        out[to] = into.copy(apps = into.apps + out[from]).cell
        out[from] = ""
        return out
    }

    /** Puts an app in a group, from wherever on the page it was. */
    fun join(cells: List<String>, at: Int, key: String): List<String> {
        val into = AppGroup.of(cells.getOrNull(at).orEmpty()) ?: return cells
        if (key in into.apps) return cells
        return remove(cells, key).toMutableList().also { it[at] = into.copy(apps = into.apps + key).cell }
    }

    fun rename(cells: List<String>, at: Int, name: String): List<String> {
        val group = AppGroup.of(cells.getOrNull(at).orEmpty()) ?: return cells
        return cells.toMutableList().also { it[at] = group.copy(name = name).cell }
    }

    /** Takes an app out of its group, to the next free cell. */
    fun takeOut(cells: List<String>, at: Int, key: String): List<String> {
        if (key !in AppGroup.of(cells.getOrNull(at).orEmpty())?.apps.orEmpty()) return cells
        return put(remove(cells, key), key, at)
    }

    /** Breaks a group up: its first app stays in the cell and the others go to the next free ones. */
    fun ungroup(cells: List<String>, at: Int): List<String> {
        val group = AppGroup.of(cells.getOrNull(at).orEmpty()) ?: return cells
        return group.apps.fold(cells.toMutableList().also { it[at] = "" } as List<String>) { page, key -> put(page, key, at) }
    }

    /** Puts an app in the first empty cell. */
    fun add(cells: List<String>, key: String): List<String> = put(cells, key, 0)

    /** Puts an app in the cell that was picked, or in the next empty one if that cell is taken. */
    fun put(cells: List<String>, key: String, at: Int): List<String> = if (contains(cells, key)) cells else place(cells, key, at)

    private fun place(cells: List<String>, cell: String, at: Int): List<String> {
        val out = cells.toMutableList()
        var to = at.coerceAtLeast(0)
        while (out.getOrNull(to).orEmpty().isNotEmpty()) to++
        while (out.size <= to) out += ""
        out[to] = cell
        return out
    }

    /** Takes an app off the page, leaving its cell empty. A group left with one app becomes that app. */
    fun remove(cells: List<String>, key: String): List<String> = cells.map { cell ->
        val group = AppGroup.of(cell)
        when {
            cell == key -> ""
            group == null || key !in group.apps -> cell
            else -> (group.apps - key).let { left -> if (left.size > 1) group.copy(apps = left).cell else left.firstOrNull().orEmpty() }
        }
    }

    /** Empties a cell, or every cell of the widget in it. */
    fun clear(cells: List<String>, at: Int): List<String> {
        val widget = AppWidget.idOf(cells.getOrNull(at).orEmpty())
        return cells.mapIndexed { i, cell -> if (i == at || widget != null && AppWidget.idOf(cell) == widget) "" else cell }
    }

    /** The ids of the widgets on the page. */
    fun widgets(cells: List<String>): Set<Int> = cells.mapNotNull { AppWidget.of(it)?.id }.toSet()

    /** The first cell of whatever is in a cell: the widget's that covers it, or the cell itself. */
    fun start(cells: List<String>, at: Int): Int {
        val id = AppWidget.idOf(cells.getOrNull(at).orEmpty()) ?: return at
        return cells.indexOfFirst { AppWidget.of(it)?.id == id }.takeIf { it >= 0 } ?: at
    }

    /** The cells a widget would cover with its first at [at], kept inside that page of the grid. The first one comes first. */
    fun area(widget: AppWidget, at: Int, columns: Int, rows: Int): List<Int> {
        val wide = widget.columns.coerceIn(1, columns)
        val tall = widget.rows.coerceIn(1, rows)
        val size = columns * rows
        val page = at / size * size
        val column = (at % columns).coerceAtMost(columns - wide)
        val row = (at % size / columns).coerceAtMost(rows - tall)
        return (0 until tall).flatMap { y -> (0 until wide).map { x -> page + (row + y) * columns + column + x } }
    }

    /**
     * Puts a widget at a cell, moving or resizing it if it's already on the page. Apps in its way go
     * to the next free cells. Null if another widget is in its way.
     */
    fun setWidget(cells: List<String>, widget: AppWidget, at: Int, columns: Int, rows: Int): List<String>? {
        val area = area(widget, at.coerceAtLeast(0), columns, rows)
        val out = cells.map { if (AppWidget.idOf(it) == widget.id) "" else it }.toMutableList()
        while (out.size <= area.last()) out += ""
        if (area.any { AppWidget.idOf(out[it]) != null }) return null
        val moved = area.map { out[it] }.filter { it.isNotEmpty() }
        val fitted = widget.copy(columns = widget.columns.coerceIn(1, columns), rows = widget.rows.coerceIn(1, rows))
        area.forEachIndexed { i, cell -> out[cell] = if (i == 0) fitted.cell else fitted.cover }
        val size = columns * rows
        return moved.fold(out as List<String>) { all, cell -> place(all, cell, area.first() / size * size) }
    }

    /** Puts a new widget where it was asked for if that's free, or in the next place with room for all of it. */
    fun addWidget(cells: List<String>, widget: AppWidget, at: Int, columns: Int, rows: Int): List<String> {
        val size = columns * rows
        val first = at.coerceAtLeast(0)
        val spots = sequenceOf(first) + generateSequence(first / size * size) { it + 1 }
        // Ends at the latest on the first page with nothing on it.
        val spot = spots.first { to -> area(widget, to, columns, rows).all { cells.getOrNull(it).orEmpty().isEmpty() } }
        return setWidget(cells, widget, spot, columns, rows) ?: cells
    }

    /** How many pages of [size] cells there are, at least one. */
    fun pages(cells: List<String>, size: Int): Int = cells.indexOfLast { it.isNotEmpty() }.let { if (it < 0) 1 else it / size + 1 }

    /** Whether what's dragged from [from] could use another page after the last. Not when it's all there is on the last one. */
    fun wantsPage(cells: List<String>, size: Int, from: Int): Boolean {
        val widget = AppWidget.idOf(cells.getOrNull(from).orEmpty())
        return ((pages(cells, size) - 1) * size until cells.size).any { i ->
            i != from && cells[i].isNotEmpty() && (widget == null || AppWidget.idOf(cells[i]) != widget)
        }
    }

    /** Drops pages with nothing on them. */
    fun tidy(cells: List<String>, size: Int): List<String> =
        cells.chunked(size).filter { page -> page.any { it.isNotEmpty() } }.flatMap { page -> page + List(size - page.size) { "" } }

    /** Keeps everything on its page, row and column when the grid changes size; what's cut off goes to the next free cells. */
    fun reflow(cells: List<String>, columns: Int, rows: Int, toColumns: Int, toRows: Int): List<String> {
        if (columns == toColumns && rows == toRows) return cells
        val size = toColumns * toRows
        var out: List<String> = List(pages(cells, columns * rows) * size) { "" }
        // Widgets first, as they need the most room. One that no longer fits beside another goes after it.
        val late = mutableListOf<Pair<Int, AppWidget>>()
        cells.forEachIndexed { i, cell ->
            val widget = AppWidget.of(cell) ?: return@forEachIndexed
            val to = i / (columns * rows) * size + (i / columns % rows).coerceAtMost(toRows - 1) * toColumns + (i % columns).coerceAtMost(toColumns - 1)
            val set = setWidget(out, widget, to, toColumns, toRows)
            if (set != null) out = set else late += to to widget
        }
        late.forEach { (to, widget) -> out = addWidget(out, widget, to, toColumns, toRows) }
        val apps = out.toMutableList()
        val cut = mutableListOf<Pair<Int, String>>()
        cells.forEachIndexed { i, cell ->
            if (cell.isEmpty() || AppWidget.idOf(cell) != null) return@forEachIndexed
            val page = i / (columns * rows)
            val row = i / columns % rows
            val column = i % columns
            val to = page * size + row * toColumns + column
            if (row < toRows && column < toColumns && apps[to].isEmpty()) apps[to] = cell else cut += page to cell
        }
        return cut.fold(apps as List<String>) { all, (page, cell) -> place(all, cell, page * size) }
    }
}
