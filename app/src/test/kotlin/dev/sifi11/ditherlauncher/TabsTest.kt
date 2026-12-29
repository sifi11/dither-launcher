package dev.sifi11.ditherlauncher

import dev.sifi11.ditherlauncher.ui.Navigator
import dev.sifi11.ditherlauncher.ui.Route
import dev.sifi11.ditherlauncher.ui.Section
import dev.sifi11.ditherlauncher.ui.tabs
import dev.sifi11.ditherlauncher.ui.pageAfter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TabsTest {
    @Test fun aSlowSwipeEndsOnTheNearestTab() {
        assertEquals(1, pageAfter(1.4f, 0f, 1000f))
        assertEquals(2, pageAfter(1.6f, 900f, 1000f))
        assertEquals(1, pageAfter(0.6f, -900f, 1000f))
    }

    @Test fun aFlickDecidesByItsDirection() {
        assertEquals(2, pageAfter(1.1f, 2000f, 1000f))
        assertEquals(1, pageAfter(1.9f, -2000f, 1000f))
        // Back towards the tab it came from.
        assertEquals(1, pageAfter(0.7f, 2000f, 1000f))
    }

    @Test fun noTabIsPastTheEnds() {
        assertEquals(0, pageAfter(-0.2f, -2000f, 1000f))
        assertEquals(3, pageAfter(3.2f, 2000f, 1000f))
    }

    @Test fun aSwipeMovesTheTabUnderWhatIsOpen() {
        val navigator = Navigator()
        navigator.settle(Route.Terminal)
        assertEquals(Route.Terminal, navigator.current)
        // Not a trip: that would send the pager somewhere.
        assertEquals(0, navigator.visits)
        navigator.push(Route.Settings)
        navigator.settle(Route.Download)
        assertEquals(Route.Settings, navigator.current)
        assertTrue(navigator.back())
        assertEquals(Route.Download, navigator.current)
    }

    @Test fun onlyTripsFromAboveTheTabsJump() {
        val navigator = Navigator()
        navigator.tab(Route.Download)
        assertFalse(navigator.jumped)
        navigator.push(Route.Settings)
        navigator.tab(Route.Agents)
        assertTrue(navigator.jumped)
    }

    @Test fun opensOnAppsBetweenHomeAndTheRest() {
        assertEquals(Route.Home, Navigator().current)
        assertEquals(listOf(Route.Agents, Route.Home, Route.Download, Route.Terminal), tabs)
    }

    @Test fun backFromAnyTabLeadsToApps() {
        for (tab in tabs - Route.Home) {
            val navigator = Navigator()
            navigator.tab(tab)
            assertTrue(navigator.back())
            assertEquals(Route.Home, navigator.current)
            assertFalse(navigator.back())
        }
    }

    @Test fun aSectionOfSettingsHasTheListBehindIt() {
        val navigator = Navigator()
        navigator.push(Route.Settings)
        navigator.push(Route.SettingsSection(Section.Linux))
        navigator.settings(Section.About)
        assertEquals(listOf(Route.Home, Route.Settings, Route.SettingsSection(Section.About)), navigator.stack.toList())
    }
}
