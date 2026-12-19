package dev.sifi11.ditherlauncher

import dev.sifi11.ditherlauncher.apps.AppGroup
import dev.sifi11.ditherlauncher.apps.AppPage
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

    private fun trim(cells: List<String>) = cells.dropLastWhile { it.isEmpty() }
}
