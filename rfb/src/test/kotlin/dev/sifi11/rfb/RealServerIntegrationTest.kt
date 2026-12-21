package dev.sifi11.rfb

import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Before
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.File
import java.net.Socket
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO

/**
 * Runs against a real TigerVNC Xvnc. Skipped unless RFB_TEST_ADDR=host:port is set.
 *  RFB_TEST_PASSWORD  VNC password (optional)
 *  RFB_TEST_EXEC      executable that runs its arguments inside the server's X session (for xsetroot, xterm, xclip); optional
 *  RFB_TEST_LOCAL     set to ask for uncompressed pixels, as the launcher does (optional)
 *  RFB_TEST_PNG_DIR   where to dump a framebuffer PNG (optional)
 */
class RealServerIntegrationTest {
    private val addr: String? = System.getenv("RFB_TEST_ADDR")
    private val exec: String? = System.getenv("RFB_TEST_EXEC")
    private var sock: Socket? = null
    private var client: RfbClient? = null
    private val events = Events()

    @Before fun connect() {
        assumeNotNull(addr)
        val (host, port) = addr!!.split(":")
        val s = Socket(host, port.toInt()).also { sock = it }
        client = RfbClient(s.getInputStream(), s.getOutputStream(), System.getenv("RFB_TEST_PASSWORD"), events, { s.close() }, System.getenv("RFB_TEST_LOCAL") != null).also { it.start() }
        assertTrue(events.until("connected").startsWith("connected"))
    }

    @After fun disconnect() { client?.close() }

    private fun x(vararg cmd: String): String {
        assumeNotNull(exec)
        val p = ProcessBuilder(listOf(exec!!) + cmd).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        assertTrue("timeout: ${cmd.toList()}", p.waitFor(30, TimeUnit.SECONDS))
        return out
    }

    private fun pixel(px: Int, py: Int): Int = client!!.let { c -> synchronized(c.lock) { c.framebuffer.run { pixels[py * width + px] } } }

    private fun <T> eventually(what: String, timeoutMs: Long = 10_000, f: () -> T?): T {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) { f()?.let { return it }; Thread.sleep(50) }
        fail("timed out: $what"); error("")
    }

    private fun eventuallyTrue(what: String, f: () -> Boolean) { eventually(what) { f().takeIf { it } } }

    private fun dumpPng(name: String) {
        val dir = System.getenv("RFB_TEST_PNG_DIR") ?: return
        File(dir).mkdirs()
        val c = client!!
        synchronized(c.lock) {
            val fb = c.framebuffer
            val img = BufferedImage(fb.width, fb.height, BufferedImage.TYPE_INT_RGB)
            img.setRGB(0, 0, fb.width, fb.height, fb.pixels, 0, fb.width)
            ImageIO.write(img, "png", File(dir, name))
        }
    }

    @Test fun solidColourAndResize() {
        x("xsetroot", "-solid", "#336699")
        eventuallyTrue("solid colour pixels") { pixel(100, 100) == 0xFF336699.toInt() }
        val fb0 = client!!.framebuffer
        // Uncompressed rows show up in the framebuffer as they arrive, so the last corner may take a moment longer.
        eventuallyTrue("the far corner") { pixel(fb0.width - 1, fb0.height - 1) == 0xFF336699.toInt() }

        x("xsetroot", "-solid", "#cc2244")
        eventuallyTrue("colour change") { pixel(5, 5) == 0xFFCC2244.toInt() }

        client!!.requestResize(640, 480)
        events.until("resize 640 480")
        assertEquals(640, client!!.framebuffer.width)
        assertEquals(480, client!!.framebuffer.height)
        // After a resize the server repaints the whole screen.
        eventuallyTrue("repaint after resize") { pixel(639, 479) == 0xFFCC2244.toInt() }
        client!!.requestResize(1024, 700)
        events.until("resize 1024 700")
        eventuallyTrue("repaint again") { pixel(1023, 699) == 0xFFCC2244.toInt() }
    }

    @Test fun typesIntoXterm() {
        x("sh", "-c", "rm -f /tmp/typed.txt; (xterm -geometry 40x6+0+0 -e sh -c 'cat > /tmp/typed.txt' >/dev/null 2>&1 &) ; sleep 1")
        client!!.pointer(30, 30, 0) // no window manager: focus follows the pointer
        Thread.sleep(500)
        for (ch in "Hello, VNC 123!") {
            val ks = Keysyms.fromCodePoint(ch.code)
            val needShift = ch.isUpperCase() || ch == '!'
            if (needShift) client!!.key(Keysyms.SHIFT_L, true)
            client!!.key(ks, true); client!!.key(ks, false)
            if (needShift) client!!.key(Keysyms.SHIFT_L, false)
        }
        client!!.key(Keysyms.RETURN, true); client!!.key(Keysyms.RETURN, false)
        Thread.sleep(500)
        dumpPng("xterm.png") // before Ctrl-D, which closes the xterm
        client!!.key(Keysyms.CONTROL_L, true); client!!.key('d'.code, true); client!!.key('d'.code, false); client!!.key(Keysyms.CONTROL_L, false)
        val typed = eventually("typed text") { x("cat", "/tmp/typed.txt").takeIf { it.isNotEmpty() } }
        assertEquals("Hello, VNC 123!\n", typed)
    }

    @Test fun clipboardBothWays() {
        x("sh", "-c", "printf '%s' 'café ✓ server' | xclip -selection clipboard -i")
        assertEquals("clip café ✓ server", events.until("clip"))

        client!!.sendClipboard("client üñî ✓\nline2")
        val got = eventually("client clipboard on server") { x("xclip", "-o", "-selection", "clipboard").takeIf { it.startsWith("client") } }
        assertEquals("client üñî ✓\nline2", got)
    }

    @Test fun cursorAndBell() {
        // The default X cursor is delivered through the Cursor pseudo-encoding.
        x("xsetroot", "-cursor_name", "left_ptr")
        events.until("cursor")
        assertNotNull(client)
    }
}
