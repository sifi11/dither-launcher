package dev.sifi11.ditherlauncher

import dev.sifi11.ditherlauncher.apps.AppEntry
import dev.sifi11.ditherlauncher.display.AppWindows
import dev.sifi11.ditherlauncher.display.Display
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppWindowsTest {
    private fun app(id: String, exec: String) = AppEntry.Linux(id, id, exec, false, null, "")

    @Test fun parsesWindowLines() {
        val w = Display.parseWindow("0x01600003\t412\tNavigator.firefox\tnormal\t-\tMozilla Firefox")!!
        assertEquals("0x01600003", w.id)
        assertEquals(412, w.pid)
        assertEquals("Navigator.firefox", w.wmClass)
        assertNull(w.parent)
        assertTrue(w.topLevel)

        val dialog = Display.parseWindow("0x01600010\t412\tNavigator.firefox\tdialog\t0x01600003\tSave as")!!
        assertEquals("0x01600003", dialog.parent)
        assertFalse(dialog.topLevel)

        assertEquals("Untitled", Display.parseWindow("0x00a00001\t0\tN/A\tnormal\t-\t")!!.title)
        assertEquals("", Display.parseWindow("0x00a00001\t0\tN/A\tnormal\t-\t")!!.wmClass)
        assertNull(Display.parseWindow("::end::"))
        assertNull(Display.parseWindow("0x1\tonly\tthree"))
    }

    @Test fun findsTheProgramInACommand() {
        assertEquals("firefox", AppWindows.program("exec firefox %u"))
        assertEquals("foo", AppWindows.program("env GDK_BACKEND=x11 /snap/bin/foo --new-window"))
        assertEquals("gimp", AppWindows.program("gimp"))
        assertNull(AppWindows.program(""))
    }

    @Test fun matchesWindowClassesToApps() {
        assertTrue(AppWindows.matches(AppWindows.hints(app("firefox", "firefox %u")), "Navigator.firefox"))
        assertTrue(AppWindows.matches(AppWindows.hints(app("code", "/usr/share/code/code --unity-launch %F")), "code.Code"))
        assertTrue(AppWindows.matches(AppWindows.hints(app("org.xfce.mousepad", "mousepad %U")), "mousepad.Mousepad"))
        assertTrue(AppWindows.matches(AppWindows.hints(app("libreoffice-writer", "libreoffice --writer %U")), "libreoffice.libreoffice-writer"))
        assertFalse(AppWindows.matches(AppWindows.hints(app("gimp", "gimp-2.10 %U")), "Navigator.firefox"))
        assertFalse(AppWindows.matches(AppWindows.hints(app("firefox", "firefox")), ""))
    }
}
