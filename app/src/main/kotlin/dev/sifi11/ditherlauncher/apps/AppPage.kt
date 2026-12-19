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
 * The pages of apps you arrange yourself: one list of cells, read row by row and page after page.
 * A cell is an app's key, an [AppGroup], or "" when empty. Cells keep their place, so gaps stay
 * where you leave them.
 */
object AppPage {
    fun parse(saved: String): List<String> = if (saved.isEmpty()) emptyList() else saved.split('\n')

    fun format(cells: List<String>): String = cells.dropLastWhile { it.isEmpty() }.joinToString("\n")

    /** The apps in a cell: one, a group's, or none. */
    fun apps(cell: String): List<String> = AppGroup.of(cell)?.apps ?: listOf(cell).filter { it.isNotEmpty() }

    fun contains(cells: List<String>, key: String): Boolean = cells.any { key in apps(it) }

    /** Moves what's in a cell to another, swapping with what's there. */
    fun move(cells: List<String>, from: Int, to: Int): List<String> {
        if (from == to || from !in cells.indices || to < 0) return cells
        val out = cells.toMutableList()
        while (out.size <= to) out += ""
        out[from] = out[to].also { out[to] = out[from] }
        return out
    }

    /** Whether dropping one cell on another would group them: an app onto an app or a group. */
    fun groups(cells: List<String>, from: Int, to: Int): Boolean {
        val held = cells.getOrNull(from).orEmpty()
        return from != to && held.isNotEmpty() && AppGroup.of(held) == null && cells.getOrNull(to).orEmpty().isNotEmpty()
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

    fun clear(cells: List<String>, at: Int): List<String> = cells.mapIndexed { i, cell -> if (i == at) "" else cell }

    /** How many pages of [size] cells there are, at least one. */
    fun pages(cells: List<String>, size: Int): Int = cells.indexOfLast { it.isNotEmpty() }.let { if (it < 0) 1 else it / size + 1 }

    /** Drops pages with nothing on them. */
    fun tidy(cells: List<String>, size: Int): List<String> =
        cells.chunked(size).filter { page -> page.any { it.isNotEmpty() } }.flatMap { page -> page + List(size - page.size) { "" } }

    /** Keeps everything on its page, row and column when the grid changes size; what's cut off goes to the next free cells. */
    fun reflow(cells: List<String>, columns: Int, rows: Int, toColumns: Int, toRows: Int): List<String> {
        if (columns == toColumns && rows == toRows) return cells
        val size = toColumns * toRows
        val out = MutableList(pages(cells, columns * rows) * size) { "" }
        val cut = mutableListOf<Pair<Int, String>>()
        cells.forEachIndexed { i, cell ->
            if (cell.isEmpty()) return@forEachIndexed
            val page = i / (columns * rows)
            val row = i / columns % rows
            val column = i % columns
            if (row < toRows && column < toColumns) out[page * size + row * toColumns + column] = cell else cut += page to cell
        }
        return cut.fold(out as List<String>) { all, (page, cell) -> place(all, cell, page * size) }
    }
}
