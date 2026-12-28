package dev.sifi11.ditherlauncher

import dev.sifi11.ditherlauncher.apps.AppGroup
import dev.sifi11.ditherlauncher.apps.AppPage
import dev.sifi11.ditherlauncher.apps.AppWidget
import dev.sifi11.ditherlauncher.apps.Page
import dev.sifi11.ditherlauncher.apps.PageStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The page over a store in memory. Where things go is [AppPageTest]'s; this is what's kept, and what's given back. */
class PageTest {
    private class Store(page: List<String> = emptyList(), override var pageColumns: Int = 4, override var pageRows: Int = 5) : PageStore {
        var writes = 0
        override var page = AppPage.format(page)
            set(value) {
                field = value
                writes++
            }
    }

    private val forgotten = mutableListOf<Int>()
    private fun page(store: Store) = Page(store) { forgotten += it }
    private val clock = AppWidget(7, 2, 2)

    @Test fun changesAreSavedAsTheyAreMade() {
        val store = Store(listOf("a"))
        page(store).put("b", 3)
        page(store).add("c")
        // Another page over the same store, as after a restart.
        assertEquals(listOf("a", "c", "", "b"), page(store).cells)
        page(store).move(0, 2)
        page(store).remove("c")
        assertEquals(listOf("", "", "a", "b"), page(store).cells)
        page(store).clearAll()
        assertEquals("", store.page)
    }

    @Test fun changesMadeToTheStoreItselfAreSeen() {
        val store = Store(listOf("a"))
        val page = page(store)
        assertEquals(listOf("a"), page.cells)
        store.page = "b"
        assertEquals(listOf("b"), page.cells)
    }

    @Test fun whatChangesNothingIsNotSaved() {
        val store = Store(listOf("a", "b"))
        page(store).run {
            add("a")
            tidy()
            move(0, 0)
            removeWidget(9)
        }
        assertEquals(0, store.writes)
    }

    @Test fun groupsAreMadeChangedAndBrokenUp() {
        val page = page(Store(listOf("a", "b", "c")))
        assertTrue(page.canGroup(1, 0))
        page.group(1, 0, "Games")
        page.joinGroup(0, "c")
        page.renameGroup(0, "Mine")
        assertEquals(AppGroup("Mine", listOf("a", "b", "c")), page.group(0))
        assertEquals(listOf("a", "b", "c"), page.apps(0))
        page.takeOut(0, "b")
        assertEquals("b", page.cells[1])
        page.ungroup(0)
        assertNull(page.group(0))
        assertEquals(listOf("a", "b", "c"), page.cells)
    }

    @Test fun aWidgetIsGivenBackOnceHoweverItLeaves() {
        val leave = listOf<Page.() -> Unit>({ removeWidget(7) }, { clear(5) }, { clearAll() })
        for (how in leave) {
            forgotten.clear()
            val page = page(Store(listOf("a")))
            page.addWidget(clock, 1)
            assertEquals(setOf(7), page.widgets)
            page.how()
            page.removeWidget(7)
            assertEquals(emptySet<Int>(), page.widgets)
            assertEquals(listOf(7), forgotten)
        }
    }

    @Test fun aWidgetThatStaysIsKept() {
        val page = page(Store(listOf("a", "b", "c", "d")))
        page.addWidget(clock, 4)
        assertTrue(page.setWidget(clock, 0))
        assertTrue(page.setWidget(clock.copy(columns = 4), 0))
        page.resizeGrid(3, 7)
        page.tidy()
        assertEquals(setOf(7), page.widgets)
        assertEquals(emptyList<Int>(), forgotten)
    }

    @Test fun aWidgetIsSavedBeforeItIsGivenBack() {
        val store = Store(listOf(clock.cell))
        var left: String? = null
        Page(store) { left = store.page }.removeWidget(7)
        assertEquals("", left)
    }

    @Test fun aWidgetLandsOnThePageUnlessAnotherIsInTheWay() {
        val store = Store()
        val page = page(store)
        page.addWidget(clock, 0)
        page.addWidget(AppWidget(8, 1, 1), 2)
        val saved = store.page
        assertEquals("kept inside the right and bottom edges", 14, page.landing(clock, 19))
        assertNull(page.landing(clock, 1))
        assertFalse(page.setWidget(clock, 1))
        assertEquals("only asking, or being refused, changes nothing", saved, store.page)
        assertEquals(0, page.start(5))
    }

    @Test fun changingTheGridMovesTheCellsWithIt() {
        val store = Store(listOf("a", "b", "c", "d", "e"))
        val page = page(store)
        page.resizeGrid(5, 6)
        assertEquals(5 to 6, page.columns to page.rows)
        assertEquals(listOf("a", "b", "c", "d", "", "e"), page.cells)
        page.resizeGrid(99, 0)
        assertEquals(6 to 4, store.pageColumns to store.pageRows)
        assertEquals("e", page.cells[6])
    }

    @Test fun aGridOutOfRangeIsReadAsTheNearestOne() {
        val page = page(Store(pageColumns = 1, pageRows = 50))
        assertEquals(3 to 7, page.columns to page.rows)
    }

    @Test fun appsThatAreGoneKeepTheirCellButFillNoScreen() {
        val page = page(Store(listOf("a") + List(19) { "" } + "gone"))
        assertEquals(2, page.screens { true })
        assertEquals(1, page.screens { it != "gone" })
        assertTrue(page.wantsScreen(0) { true })
        assertFalse(page.wantsScreen(20) { true })
        assertEquals("gone", page.cells[20])
    }

    @Test fun tidyingDropsEmptyScreens() {
        val page = page(Store(List(20) { "" } + "a"))
        page.tidy()
        assertEquals(listOf("a"), page.cells)
    }
}
