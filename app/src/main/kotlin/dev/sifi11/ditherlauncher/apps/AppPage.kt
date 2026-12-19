package dev.sifi11.ditherlauncher.apps

/**
 * The page of apps you arrange yourself: a grid read row by row, as app keys, where "" is an empty
 * cell. Cells keep their place, so gaps stay where you leave them.
 */
object AppPage {
    fun parse(saved: String): List<String> = if (saved.isEmpty()) emptyList() else saved.split('\n')

    fun format(cells: List<String>): String = cells.dropLastWhile { it.isEmpty() }.joinToString("\n")

    /** Moves an app to another cell, swapping with the app that's there. */
    fun move(cells: List<String>, from: Int, to: Int): List<String> {
        if (from == to || from !in cells.indices || to < 0) return cells
        val out = cells.toMutableList()
        while (out.size <= to) out += ""
        out[from] = out[to].also { out[to] = out[from] }
        return out
    }

    /** Puts an app in the first empty cell. */
    fun add(cells: List<String>, key: String): List<String> {
        if (key in cells) return cells
        val gap = cells.indexOf("")
        return if (gap < 0) cells + key else cells.toMutableList().also { it[gap] = key }
    }

    /** Puts an app in the cell that was picked, or in the first empty one if that cell is taken. */
    fun put(cells: List<String>, key: String, at: Int): List<String> {
        if (key in cells) return cells
        if (at < 0 || cells.getOrNull(at).orEmpty().isNotEmpty()) return add(cells, key)
        val out = cells.toMutableList()
        while (out.size <= at) out += ""
        out[at] = key
        return out
    }

    /** Takes an app off the page, leaving its cell empty. */
    fun remove(cells: List<String>, key: String): List<String> = cells.map { if (it == key) "" else it }

    /** Keeps every app in its row and column when the grid gets wider or narrower; the ones cut off go to the first gaps. */
    fun reflow(cells: List<String>, from: Int, to: Int): List<String> {
        if (from == to) return cells
        val rows = (cells.size + from - 1) / from
        val out = MutableList(rows * to) { "" }
        val cut = mutableListOf<String>()
        cells.forEachIndexed { i, key ->
            if (key.isEmpty()) return@forEachIndexed
            if (i % from < to) out[i / from * to + i % from] = key else cut += key
        }
        return cut.fold(out as List<String>) { page, key -> add(page, key) }
    }
}
