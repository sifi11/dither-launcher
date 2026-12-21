package dev.sifi11.ditherlauncher

import dev.sifi11.ditherlauncher.apps.AppGroup
import dev.sifi11.ditherlauncher.apps.AppPage
import dev.sifi11.ditherlauncher.apps.AppWidget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppPageTest {
    @Test fun gapsSurviveSaving() {
        val cells = listOf("", "a", "", "", "b")
        assertEquals(cells, AppPage.parse(AppPage.format(cells)))
        assertEquals(emptyList<String>(), AppPage.parse(AppPage.format(listOf("", ""))))
    }

    @Test fun movingToAnEmptyCellLeavesAGap() {
        assertEquals(listOf("", "b", "", "", "", "a"), AppPage.move(listOf("a", "b"), 0, 5))
    }

    @Test fun movingOntoAnAppSwaps() {
        assertEquals(listOf("c", "b", "a"), AppPage.move(listOf("a", "b", "c"), 0, 2))
        assertEquals(listOf("c", "b", "a"), AppPage.move(listOf("a", "b", "c"), 2, 0))
    }

    @Test fun addingFillsTheFirstGapOnce() {
        assertEquals(listOf("a", "x", "b"), AppPage.add(listOf("a", "", "b"), "x"))
        assertEquals(listOf("a", "x"), AppPage.add(listOf("a"), "x"))
        assertEquals(listOf("a"), AppPage.add(listOf("a"), "a"))
    }

    @Test fun puttingUsesThePickedCellIfItIsFree() {
        assertEquals(listOf("", "", "", "x"), AppPage.put(emptyList(), "x", 3))
        assertEquals(listOf("a", "", "x"), AppPage.put(listOf("a", "", ""), "x", 2))
        assertEquals(listOf("a", "", "b", "x"), AppPage.put(listOf("a", "", "b"), "x", 2))
        assertEquals(listOf("a", "x"), AppPage.put(listOf("a"), "x", -1))
        assertEquals(listOf("a"), AppPage.put(listOf("a"), "a", 4))
    }

    @Test fun removingKeepsTheOthersInPlace() {
        assertEquals(listOf("a", "", "c"), AppPage.remove(listOf("a", "b", "c"), "b"))
    }

    @Test fun changingTheGridKeepsPagesRowsAndColumns() {
        // Two pages of 4 by 2.
        val cells = listOf("a", "b", "c", "d", "e", "", "", "f", "g")
        assertEquals(listOf("a", "b", "c", "d", "", "e", "", "", "f", "", "g"), trim(AppPage.reflow(cells, 4, 2, 5, 2)))
        assertEquals(listOf("a", "b", "c", "e", "d", "f", "g"), trim(AppPage.reflow(cells, 4, 2, 3, 2)))
        assertEquals(listOf("a", "b", "c", "d", "e", "", "", "f", "", "", "", "", "g"), trim(AppPage.reflow(cells, 4, 2, 4, 3)))
        // A full page pushes what's cut off to the next one.
        assertEquals(listOf("a", "b", "c", "d", "g", "e", "f"), trim(AppPage.reflow(cells, 4, 2, 4, 1)))
    }

    @Test fun pagesAreCountedAndEmptyOnesDropped() {
        assertEquals(1, AppPage.pages(emptyList(), 4))
        assertEquals(1, AppPage.pages(listOf("a", "", "", "", "", ""), 4))
        assertEquals(2, AppPage.pages(listOf("", "", "", "", "a"), 4))
        assertEquals(listOf("", "a", "b", ""), AppPage.tidy(listOf("", "", "", "a", "", "", "b"), 2))
    }

    @Test fun anotherPageIsOnlyWantedWhenTheLastHasSomethingElse() {
        assertTrue(AppPage.wantsPage(listOf("a", "b"), 4, 0))
        assertFalse(AppPage.wantsPage(listOf("a"), 4, 0))
        // From an earlier page, and alone on the last one.
        assertTrue(AppPage.wantsPage(listOf("a", "", "", "", "b"), 4, 0))
        assertFalse(AppPage.wantsPage(listOf("a", "", "", "", "b"), 4, 4))
        // A widget's own cells don't count as something else.
        val widget = AppPage.addWidget(emptyList(), clock, 0, 4, 3)
        assertFalse(AppPage.wantsPage(widget, 12, 0))
        assertTrue(AppPage.wantsPage(AppPage.add(widget, "a"), 12, 0))
    }

    @Test fun anAppOnAnAppMakesAGroupAndOthersJoin() {
        val two = AppPage.group(listOf("mc", "gd", "x"), 1, 0, "Games")
        assertEquals(listOf(AppGroup("Games", listOf("mc", "gd")).cell, "", "x"), two)
        val three = AppPage.group(two, 2, 0, "ignored")
        assertEquals(AppGroup("Games", listOf("mc", "gd", "x")), AppGroup.of(three[0]))
        assertEquals(three, AppPage.parse(AppPage.format(three)) + List(2) { "" })
        assertTrue(AppPage.contains(three, "gd"))
        assertEquals(three, AppPage.add(three, "gd"))
        // A group only moves: dropping it on something swaps them.
        assertFalse(AppPage.groups(two, 0, 2))
        assertFalse(AppPage.groups(two, 2, 1))
        assertEquals(two, AppPage.group(two, 0, 2, "no"))
    }

    @Test fun aGroupOfOneIsJustTheApp() {
        val cells = listOf(AppGroup("Games", listOf("mc", "gd")).cell, "x")
        assertEquals(listOf("gd", "x"), AppPage.remove(cells, "mc"))
        assertEquals(listOf("gd", "x", "mc"), AppPage.takeOut(cells, 0, "mc"))
        assertEquals(listOf("mc", "x", "gd"), AppPage.ungroup(cells, 0))
        assertEquals(listOf("", "x"), AppPage.clear(cells, 0))
    }

    @Test fun groupsCanBeRenamedAndJoinedByAppsFromThePage() {
        val cells = listOf(AppGroup("Games", listOf("mc", "gd")).cell, "x")
        assertEquals(AppGroup("My games", listOf("mc", "gd")), AppGroup.of(AppPage.rename(cells, 0, "My\tgames")[0]))
        assertEquals(listOf(AppGroup("Games", listOf("mc", "gd", "x")).cell, ""), AppPage.join(cells, 0, "x"))
        assertEquals(cells, AppPage.join(cells, 1, "mc"))
        assertNull(AppGroup.of("android:com.example/.Main"))
    }

    // Widgets below are on pages of 4 by 3.
    private val clock = AppWidget(7, 2, 2)

    @Test fun aWidgetCoversItsCellsAndSurvivesSaving() {
        val cells = AppPage.addWidget(listOf("a"), clock, 1, 4, 3)
        assertEquals(listOf("a", clock.cell, clock.cover, "", "", clock.cover, clock.cover), trim(cells))
        assertEquals(trim(cells), AppPage.parse(AppPage.format(cells)))
        assertEquals(clock, AppWidget.of(cells[1]))
        assertEquals(setOf(7), AppPage.widgets(cells))
        assertEquals(1, AppPage.start(cells, 6))
        assertEquals(emptyList<String>(), AppPage.apps(cells[1]) + AppPage.apps(cells[2]))
        // Apps go around it, and can't be dropped on it.
        assertEquals("x", AppPage.put(cells, "x", 1)[3])
        assertFalse(AppPage.groups(cells, 0, 1))
        assertEquals(cells, AppPage.move(cells, 0, 6))
        assertEquals(listOf("a"), trim(AppPage.clear(cells, 6)))
    }

    @Test fun aWidgetStaysInsideThePage() {
        assertEquals(listOf(6, 7, 10, 11), AppPage.area(clock, 11, 4, 3))
        assertEquals(listOf(18, 19, 22, 23), AppPage.area(clock, 23, 4, 3))
        assertEquals(12, AppPage.area(AppWidget(1, 9, 9), 5, 4, 3).size)
    }

    @Test fun aNewWidgetLooksForRoom() {
        val full = List(12) { "a$it" }
        assertEquals(12, AppPage.addWidget(full, clock, 3, 4, 3).indexOf(clock.cell))
        val two = AppPage.addWidget(AppPage.addWidget(emptyList(), clock, 0, 4, 3), AppWidget(8, 2, 2), 0, 4, 3)
        assertEquals(AppWidget(8, 2, 2), AppWidget.of(two[2]))
    }

    @Test fun movingOrResizingAWidgetMovesAppsButNotWidgets() {
        val cells = AppPage.setWidget(listOf("", "", "a", "b"), clock, 0, 4, 3)!!
        val moved = AppPage.setWidget(cells, clock, 2, 4, 3)!!
        assertEquals(listOf("a", "b", clock.cell, clock.cover, "", "", clock.cover, clock.cover), trim(moved))
        val wide = AppPage.setWidget(cells, clock.copy(columns = 4), 0, 4, 3)!!
        assertEquals(listOf("a", "b"), wide.subList(8, 10))
        val two = AppPage.addWidget(cells, AppWidget(8, 1, 1), 8, 4, 3)
        assertNull(AppPage.setWidget(two, clock.copy(rows = 3), 0, 4, 3))
    }

    @Test fun changingTheGridKeepsWidgetsWholeAndLosesNothing() {
        var cells = AppPage.setWidget(listOf("a", "b", "c", "d", "e"), clock, 2, 4, 3)!!
        cells = AppPage.addWidget(cells, AppWidget(8, 4, 1), 8, 4, 3)
        for (columns in 1..6) for (rows in 1..7) {
            val after = AppPage.reflow(cells, 4, 3, columns, rows)
            assertEquals(setOf("a", "b", "c", "d", "e"), after.flatMap { AppPage.apps(it) }.toSet())
            assertEquals(setOf(7, 8), AppPage.widgets(after))
            after.forEachIndexed { i, cell ->
                val widget = AppWidget.of(cell) ?: return@forEachIndexed
                val area = AppPage.area(widget, i, columns, rows)
                assertEquals(i, area.first())
                assertEquals(area, after.indices.filter { AppWidget.idOf(after[it]) == widget.id })
            }
        }
    }

    private fun trim(cells: List<String>) = cells.dropLastWhile { it.isEmpty() }
}
