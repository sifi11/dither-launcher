package dev.sifi11.ditherlauncher

import dev.sifi11.ditherlauncher.clipboard.ClipboardSync
import dev.sifi11.ditherlauncher.clipboard.PhoneClipboard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipboardSyncTest {
    private class Phone : PhoneClipboard {
        var inFront = true
        var takes = true
        var reads = 0
        var text: String? = null
        private var clip: PhoneClipboard.Clip? = null
        private var stamp = 0L

        fun copy(value: String?, sensitive: Boolean = false) {
            text = value
            clip = PhoneClipboard.Clip(++stamp, value != null, sensitive)
        }

        override fun current() = clip.takeIf { inFront }
        override fun read() = text.also { reads++ }
        override fun write(text: String) = takes.also { if (it) copy(text) }
    }

    private val phone = Phone()
    private var on = true
    private val display = ArrayList<String>()
    private val sync = ClipboardSync(phone, { on }) { display += it }

    @Test fun aCopyOnAndroidReachesLinuxOnceAndIsReadOnce() {
        phone.copy("hello")
        sync.check()
        sync.check()
        assertEquals(listOf("hello"), display)
        assertEquals("Android may tell the user about every read", 1, phone.reads)
    }

    @Test fun aCopyInLinuxReachesAndroidAndIsNotSentBack() {
        sync.fromDisplay("from gimp")
        sync.check()
        assertEquals("from gimp", phone.text)
        assertEquals(emptyList<String>(), display)
    }

    @Test fun theSameTextCopiedAgainInLinuxReplacesWhatAndroidCopiedMeanwhile() {
        sync.fromDisplay("same")
        phone.copy(null)
        sync.check()
        sync.fromDisplay("same")
        assertEquals("same", phone.text)
    }

    @Test fun sensitiveCopiesAreNeitherReadNorPasted() {
        phone.copy("before")
        sync.check()
        phone.copy("hunter2", sensitive = true)
        assertEquals("before", sync.paste())
        assertEquals(listOf("before"), display)
        assertEquals(1, phone.reads)
    }

    @Test fun pastingWithAnotherAppInFrontGivesTheLastSyncedText() {
        phone.copy("old")
        sync.check()
        phone.inFront = false
        phone.copy("new")
        assertEquals("old", sync.paste())
        phone.inFront = true
        assertEquals("new", sync.paste())
    }

    @Test fun aDisplayThatStartsGetsTheText() {
        sync.displayStarted()
        assertEquals(emptyList<String>(), display)
        phone.copy("waiting")
        sync.check()
        display.clear()
        sync.displayStarted()
        assertEquals(listOf("waiting"), display)
    }

    @Test fun switchedOffOnlyCopyWorks() {
        phone.copy("before")
        sync.check()
        display.clear()
        on = false
        sync.switched()
        assertNull(sync.paste())
        sync.fromDisplay("from gimp")
        assertEquals("before", phone.text)
        assertTrue(sync.copy("from dither"))
        assertEquals("from dither", phone.text)
        assertEquals(emptyList<String>(), display)
        on = true
        sync.switched()
        assertEquals("switched on, it takes what's there", listOf("from dither"), display)
    }

    @Test fun textAndroidRefusesIsNotKept() {
        phone.takes = false
        assertFalse(sync.copy("too long"))
        sync.fromDisplay("too long")
        assertNull(sync.paste())
    }
}
