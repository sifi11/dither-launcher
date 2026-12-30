package dev.sifi11.ditherlauncher.clipboard

/** Android's clipboard, as much of it as [ClipboardSync] needs. */
interface PhoneClipboard {
    /** What Android says about a copy without handing it over. [stamp] differs for every copy. */
    class Clip(val stamp: Long, val hasText: Boolean, val sensitive: Boolean)

    /** Null when nothing is copied, and while another app is in front, when Android won't say. */
    fun current(): Clip?
    /** The copied text. Android may tell the user that the launcher read it. */
    fun read(): String?
    /** False if Android wouldn't take it. */
    fun write(text: String): Boolean
}

/**
 * Keeps the text copied on Android and in Ubuntu the same. Android lets only the app in front read its
 * clipboard, so [check] runs whenever one of the launcher's windows gets the focus, and on every copy made
 * while one has it. The last text is kept for programs that ask while another app is in front; it
 * is never written to storage. Main thread only.
 */
class ClipboardSync(private val phone: PhoneClipboard, private val enabled: () -> Boolean, private val toDisplay: (String) -> Unit) {
    private var text: String? = null
    private var seen: Long? = null

    /** Takes a new copy from Android, if there is one. Copies marked sensitive, such as passwords, stay there. */
    fun check() {
        if (!enabled()) return
        val clip = phone.current() ?: return
        if (clip.stamp == seen) return
        seen = clip.stamp
        if (!clip.hasText || clip.sensitive) return
        val copied = phone.read()
        // The launcher's own writes come back here too.
        if (copied.isNullOrEmpty() || copied == text) return
        text = copied
        toDisplay(copied)
    }

    /** A Linux app copied [copied]. */
    fun fromDisplay(copied: String) {
        if (enabled() && copied.isNotEmpty() && phone.write(copied)) text = copied
    }

    /** Copies for `dither copy`, which works with the sync off too, but then reaches only Android. */
    fun copy(copied: String): Boolean {
        if (!phone.write(copied)) return false
        if (enabled()) {
            text = copied
            toDisplay(copied)
        }
        return true
    }

    /** The newest text Android lets the launcher have: the clipboard's, or the last synced. */
    fun paste(): String? {
        check()
        return text?.takeIf { enabled() && it.isNotEmpty() }
    }

    /** The display has just started, with an empty clipboard. */
    fun displayStarted() {
        check()
        if (enabled()) text?.let(toDisplay)
    }

    /** The user turned the sync on or off. */
    fun switched() {
        text = null
        seen = null
        check()
    }
}
