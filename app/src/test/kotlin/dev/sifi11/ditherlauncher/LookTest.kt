package dev.sifi11.ditherlauncher

import design.dither.theme.DitherPalette
import design.dither.theme.ThemeMode
import dev.sifi11.ditherlauncher.data.Look
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class LookTest {
    @Test fun namesAreReadInAnyCase() {
        for (p in DitherPalette.entries) assertEquals(listOf(p, p), listOf(Look.palette(p.name), Look.palette(p.name.lowercase())))
        for (m in ThemeMode.entries) assertEquals(listOf(m, m), listOf(Look.mode(m.name), Look.mode(m.name.lowercase())))
        assertNull(Look.palette("bogus"))
        assertNull(Look.mode(""))
    }

    @Test fun agentsAreToldEveryPalette() {
        val guide = File("src/main/assets/guest/AGENTS.md").readText()
        val listed = Regex("""--palette ([^]]+)]""").find(guide)!!.groupValues[1].split("\\|")
        assertEquals(DitherPalette.entries.map { it.name.lowercase() }, listed)
    }

    @Test fun ditherStaysInRange() {
        assertEquals(0.5f, Look.dither(0.5f))
        assertEquals(1f, Look.dither(7f))
        assertEquals(0f, Look.dither(-1f))
        assertNull(Look.dither(Float.NaN))
        assertNull(Look.dither(Float.POSITIVE_INFINITY))
    }
}
