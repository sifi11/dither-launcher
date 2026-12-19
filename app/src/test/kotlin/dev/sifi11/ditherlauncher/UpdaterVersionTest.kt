package dev.sifi11.ditherlauncher

import dev.sifi11.ditherlauncher.update.isNewer
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdaterVersionTest {
    @Test fun comparesNumerically() {
        assertTrue(isNewer("v0.10.0", "0.9.3"))
        assertTrue(isNewer("0.2.1", "0.2.0"))
        assertTrue(isNewer("v1.0", "0.9.9"))
    }

    @Test fun equalOrOlderIsNotNewer() {
        assertFalse(isNewer("0.2.0", "0.2.0"))
        assertFalse(isNewer("v0.2.0", "0.2.0"))
        assertFalse(isNewer("0.1.9", "0.2.0"))
        assertFalse(isNewer("v1.0.0", "1.0"))
    }

    @Test fun garbageIsNotNewer() {
        assertFalse(isNewer("", "0.2.0"))
        assertFalse(isNewer("nightly", "0.2.0"))
        assertFalse(isNewer("v1.x.0", "0.2.0"))
        assertFalse(isNewer("1.0.0", "garbage"))
    }
}
