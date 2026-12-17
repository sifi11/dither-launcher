package dev.sifi11.rfb

/** X11 keysyms as used by the RFB KeyEvent message. */
object Keysyms {
    const val SPACE = 0x20
    const val BACKSPACE = 0xff08
    const val TAB = 0xff09
    const val RETURN = 0xff0d
    const val PAUSE = 0xff13
    const val SCROLL_LOCK = 0xff14
    const val ESCAPE = 0xff1b
    const val HOME = 0xff50
    const val LEFT = 0xff51
    const val UP = 0xff52
    const val RIGHT = 0xff53
    const val DOWN = 0xff54
    const val PAGE_UP = 0xff55
    const val PAGE_DOWN = 0xff56
    const val END = 0xff57
    const val PRINT = 0xff61
    const val INSERT = 0xff63
    const val MENU = 0xff67
    const val NUM_LOCK = 0xff7f
    const val KP_ENTER = 0xff8d
    const val F1 = 0xffbe
    const val F2 = 0xffbf
    const val F3 = 0xffc0
    const val F4 = 0xffc1
    const val F5 = 0xffc2
    const val F6 = 0xffc3
    const val F7 = 0xffc4
    const val F8 = 0xffc5
    const val F9 = 0xffc6
    const val F10 = 0xffc7
    const val F11 = 0xffc8
    const val F12 = 0xffc9
    const val SHIFT_L = 0xffe1
    const val SHIFT_R = 0xffe2
    const val CONTROL_L = 0xffe3
    const val CONTROL_R = 0xffe4
    const val CAPS_LOCK = 0xffe5
    const val META_L = 0xffe7
    const val META_R = 0xffe8
    const val ALT_L = 0xffe9
    const val ALT_R = 0xffea
    const val SUPER_L = 0xffeb
    const val SUPER_R = 0xffec
    const val DELETE = 0xffff

    /** Keysym for a Unicode code point, or 0 when there is none (e.g. other control characters). */
    fun fromCodePoint(cp: Int): Int = when {
        cp == '\n'.code || cp == '\r'.code -> RETURN
        cp == '\t'.code -> TAB
        cp == 8 -> BACKSPACE
        cp == 0x1b -> ESCAPE
        cp == 0x7f -> DELETE
        cp in 0x20..0x7e || cp in 0xa0..0xff -> cp
        cp in 0x100..0x10ffff && cp !in 0xd800..0xdfff -> 0x01000000 or cp
        else -> 0
    }
}
