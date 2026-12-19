package dev.sifi11.ditherlauncher

import dev.sifi11.ditherlauncher.apps.AppPage
import org.junit.Assert.assertEquals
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

    @Test fun removingKeepsTheOthersInPlace() {
        assertEquals(listOf("a", "", "c"), AppPage.remove(listOf("a", "b", "c"), "b"))
    }

    @Test fun changingColumnsKeepsRowsAndLosesNothing() {
        val page = listOf("a", "b", "c", "d", "e", "", "", "f")
        assertEquals(listOf("a", "b", "c", "d", "", "e", "", "", "f", ""), AppPage.reflow(page, 4, 5))
        assertEquals(listOf("a", "b", "c", "e", "d", "f"), AppPage.reflow(page, 4, 3))
    }
}
