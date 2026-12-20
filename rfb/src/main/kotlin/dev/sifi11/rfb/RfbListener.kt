package dev.sifi11.rfb

/** All callbacks run on the reader thread. */
interface RfbListener {
    fun onConnected(width: Int, height: Int, name: String)
    fun onResize(width: Int, height: Int)
    /** Pixels for the rect were written to the framebuffer; called once per rect. */
    fun onDamage(x: Int, y: Int, w: Int, h: Int)
    /** After each FramebufferUpdate. */
    fun onFrameEnd()
    fun onCursor(width: Int, height: Int, hotX: Int, hotY: Int, argb: IntArray)
    /** The server moved the pointer itself (an app warped it). */
    fun onCursorPos(x: Int, y: Int) {}
    fun onClipboard(text: String)
    fun onBell() {}
    /** [cause] is null for a local [RfbClient.close]. */
    fun onDisconnected(cause: Throwable?)
}
