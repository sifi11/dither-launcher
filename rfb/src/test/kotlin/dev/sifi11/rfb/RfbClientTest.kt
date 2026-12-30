package dev.sifi11.rfb

import org.junit.Assert.*
import org.junit.Test
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private const val RED = 0xFF0000
private const val GREEN = 0x00FF00
private const val BLUE = 0x0000FF
private fun argb(rgb: Int) = rgb or (0xff shl 24)

class RfbClientTest {
    private fun session(password: String? = null, script: Srv.() -> Unit) = Session(password, script = script)

    private fun Session.px(x: Int, y: Int): Int = synchronized(client.lock) { client.framebuffer.let { it.pixels[y * it.width + x] } }

    private fun Session.expectFailure(): Throwable {
        events.until("disconnected")
        return events.cause ?: fail("expected a failure cause").let { error("") }
    }

    // ---- handshake / auth ----

    @Test fun handshake38() = session {
        hello(40, 30, "my desktop")
        while (true) u8()
    }.use {
        it.events.expect("connected 40 30 my desktop")
        assertEquals(40, it.client.framebuffer.width)
    }

    @Test fun initialMessagesAreCorrect() {
        val got = LinkedBlockingQueueHolder()
        session {
            o.write("RFB 003.008\n".toByteArray()); flush(); bytes(12)
            o.write(byteArrayOf(1, 1)); flush(); u8(); o.writeInt(0); flush(); u8()
            serverInit(10, 10, "x")
            val pf = bytes(20)
            check(u8() == 2); u8(); val encs = List(u16()) { i.readInt() }
            val req = bytes(10)
            got.pf = pf; got.encs = encs; got.req = req
            got.latch.countDown()
        }.use {
            assertTrue(got.latch.await(10, TimeUnit.SECONDS))
            assertArrayEquals(byteArrayOf(0, 0, 0, 0, 32, 24, 0, 1, 0, -1, 0, -1, 0, -1, 16, 8, 0, 0, 0, 0), got.pf)
            assertEquals(listOf(16, 5, 1, 0, -239, -223, -308, -224, -1063131698, 0x574d5666), got.encs)
            assertArrayEquals(byteArrayOf(3, 0, 0, 0, 0, 0, 0, 10, 0, 10), got.req)
        }
    }

    class LinkedBlockingQueueHolder { var pf = ByteArray(0); var encs = listOf<Int>(); var req = ByteArray(0); val latch = CountDownLatch(1) }

    @Test fun handshake33And37() {
        for (v in listOf("RFB 003.003\n", "RFB 003.007\n")) {
            session { hello(8, 8, "v", v); while (true) u8() }.use { it.events.expect("connected 8 8 v") }
        }
    }

    private fun authServer(ver: String, ok: Boolean, pw: String): Srv.() -> Unit = {
        o.write(ver.toByteArray()); flush(); bytes(12)
        if (ver.endsWith("003\n")) o.writeInt(2) else { o.write(byteArrayOf(2, 1, 2)); flush(); check(u8() == 2) }
        val ch = ByteArray(16) { (it * 7 + 1).toByte() }
        o.write(ch); flush()
        val resp = bytes(16)
        if (ok) check(resp.contentEquals(vncAuthResponse(pw, ch)))
        if (ok) { o.writeInt(0); flush(); u8(); serverInit(4, 4, "ok"); readInitial(); while (true) u8() }
        else {
            o.writeInt(1)
            if (ver.endsWith("008\n")) { val m = "bad password".toByteArray(); o.writeInt(m.size); o.write(m) }
            flush(); while (true) u8()
        }
    }

    @Test fun vncAuthAllVersions() {
        for (v in listOf("RFB 003.003\n", "RFB 003.007\n", "RFB 003.008\n"))
            Session("secret", script = authServer(v, true, "secret")).use { it.events.expect("connected 4 4 ok") }
    }

    @Test fun vncAuthFailureAndMissingPassword() {
        Session("wrong", script = authServer("RFB 003.008\n", false, "other")).use {
            val e = it.expectFailure()
            assertTrue(e.message, e.message!!.contains("bad password"))
        }
        Session("wrong", script = authServer("RFB 003.003\n", false, "other")).use {
            assertTrue(it.expectFailure() is IOException)
        }
        Session(null, script = { o.write("RFB 003.008\n".toByteArray()); flush(); bytes(12); o.write(byteArrayOf(1, 2)); flush(); while (true) u8() })
            .use { assertTrue(it.expectFailure().message!!.contains("password")) }
    }

    @Test fun desKnownVector() {
        // FIPS key 133457799BBCDFF1 / plaintext 0123456789ABCDEF -> 85E813540F0AB405; VNC reverses key bits.
        val key = "133457799BBCDFF1".chunked(2).map { (Integer.reverse(it.toInt(16)) ushr 24).toChar() }.joinToString("")
        val pt = "0123456789ABCDEF".chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val r = vncAuthResponse(key, pt + pt)
        val expect = "85E813540F0AB405".chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        assertArrayEquals(expect + expect, r)
    }

    @Test fun serverRefusal() {
        session { o.write("RFB 003.008\n".toByteArray()); flush(); bytes(12); o.writeByte(0); val m = "go away".toByteArray(); o.writeInt(m.size); o.write(m); flush() }
            .use { assertTrue(it.expectFailure().message!!.contains("go away")) }
    }

    // ---- pausing ----

    @Test fun asksForNothingWhilePaused() {
        val paused = CountDownLatch(1)
        val asked = java.util.concurrent.LinkedBlockingQueue<Boolean>()
        session {
            hello(4, 4)
            check(paused.await(10, TimeUnit.SECONDS))
            update(hdr(0, 0, 1, 1, 0) + px(RED))
            while (true) asked.add(readRequest())
        }.use {
            it.events.expect("connected 4 4 test")
            it.client.setPaused(true)
            paused.countDown()
            it.events.until("frame")
            assertNull(asked.poll(300, TimeUnit.MILLISECONDS))
            it.client.setPaused(false)
            assertEquals(true, asked.poll(10, TimeUnit.SECONDS))
            // Once, however often it's told.
            it.client.setPaused(false)
            assertNull(asked.poll(300, TimeUnit.MILLISECONDS))
        }
    }

    @Test fun resizeWhilePausedAsksForEverythingAfter() {
        val paused = CountDownLatch(1)
        val asked = java.util.concurrent.LinkedBlockingQueue<Boolean>()
        session {
            hello(4, 4)
            check(paused.await(10, TimeUnit.SECONDS))
            update(hdr(0, 0, 8, 6, -223))
            while (true) asked.add(readRequest())
        }.use {
            it.events.expect("connected 4 4 test")
            it.client.setPaused(true)
            paused.countDown()
            it.events.until("frame")
            it.client.setPaused(false)
            assertEquals(false, asked.poll(10, TimeUnit.SECONDS))
        }
    }

    // ---- encodings ----

    private fun check(script: Srv.() -> Unit, verify: (Session) -> Unit) = session(script = script).use(verify)

    @Test fun rawAndFrameEvents() = check({
        hello(4, 3)
        update(hdr(1, 1, 2, 2, 0) + px(RED) + px(GREEN) + px(BLUE) + px(0xffffff))
        check(readRequest())
        while (true) u8()
    }) {
        it.events.until("damage")
        it.events.expect("frame")
        assertEquals(argb(RED), it.px(1, 1)); assertEquals(argb(GREEN), it.px(2, 1))
        assertEquals(argb(BLUE), it.px(1, 2)); assertEquals(argb(0xffffff), it.px(2, 2))
        assertEquals(0, it.px(0, 0))
    }

    @Test fun aLocalServerIsNotOfferedCompression() {
        val encodings = java.util.concurrent.CompletableFuture<List<Int>>()
        Session(local = true) {
            o.write("RFB 003.008\n".toByteArray()); flush(); bytes(12)
            o.write(byteArrayOf(1, 1)); flush(); u8(); o.writeInt(0); flush(); u8()
            serverInit(4, 4, "local")
            encodings.complete(readInitial())
            while (true) u8()
        }.use {
            assertEquals(listOf(1, 0, -239, -223, -308, -224, -1063131698, 0x574d5666), encodings.get(10, TimeUnit.SECONDS))
        }
    }

    @Test fun copyRectIncludingOverlap() = check({
        hello(8, 1)
        update(hdr(0, 0, 4, 1, 0) + px(1) + px(2) + px(3) + px(4), hdr(2, 0, 4, 1, 1) + cat(0, 0, 0, 0))
        while (true) u8()
    }) {
        it.events.until("frame")
        assertEquals(listOf(1, 2, 1, 2, 3, 4), (0 until 6).map { x -> it.px(x, 0) and 0xffffff })
    }

    @Test fun copyRectOverlapVertical() = check({
        hello(1, 4)
        update(hdr(0, 0, 1, 3, 0) + px(1) + px(2) + px(3), hdr(0, 1, 1, 3, 1) + cat(0, 0, 0, 0))
        while (true) u8()
    }) {
        it.events.until("frame")
        assertEquals(listOf(1, 1, 2, 3), (0 until 4).map { y -> it.px(0, y) and 0xffffff })
    }

    @Test fun hextile() {
        val data = cat(
            // tile 0 (16x2): bg + fg + one fg subrect at x=1,y=0 size 2x2
            2 or 4 or 8, px(0x102030), px(0x405060), 1, 0x10, 0x11,
            // tile 1 (4x2): coloured subrect red at x=2,y=1 size 1x1, bg carried over
            8 or 16, 1, px(RED), 0x21, 0x00,
        )
        check({
            hello(20, 2)
            update(hdr(0, 0, 20, 2, 5) + data)
            while (true) u8()
        }) {
            it.events.until("frame")
            val bg = argb(0x102030)
            assertEquals(bg, it.px(0, 0)); assertEquals(argb(0x405060), it.px(1, 0)); assertEquals(argb(0x405060), it.px(2, 1))
            assertEquals(bg, it.px(3, 0)); assertEquals(bg, it.px(16, 0)); assertEquals(argb(RED), it.px(18, 1))
        }
    }

    @Test fun hextileTilesPersistBackground() = check({
        hello(32, 16)
        // tile 0: bg=RED only; tile 1: sub=0 reuses bg; foreground subrect in tile 1 uses fg=BLUE set earlier
        update(hdr(0, 0, 32, 16, 5) + cat(2 or 4, px(RED), px(BLUE), 8, 1, 0x00, 0x00))
        update(hdr(0, 0, 2, 1, 5) + cat(1, px(GREEN), px(BLUE)))
        while (true) u8()
    }) {
        it.events.until("frame"); it.events.until("frame")
        assertEquals(argb(RED), it.px(15, 15)); assertEquals(argb(BLUE), it.px(16, 0))
        assertEquals(argb(RED), it.px(17, 0))
        assertEquals(argb(GREEN), it.px(0, 0)); assertEquals(argb(BLUE), it.px(1, 0))
    }

    @Test fun zrleAllSubencodings() {
        val z = ZStream()
        // rect 70x2 -> tiles of 64 and 6 columns
        val t0 = cat(128, cpx(RED), 127) // tile 0 is 64x2: plain RLE, one run of 128 pixels (length byte = n-1)
        val t1 = cat(1, cpx(GREEN)) // tile 1 (6x2) solid
        val rectA = z.rect(0, 0, 70, 2, t0 + t1)
        // second rect on same stream: palette tile 4x2 (2 colours, 1bpp), raw tile, palette-RLE tile
        val pal = cat(2, cpx(RED), cpx(BLUE), 0b1010_0000, 0b0101_0000)
        val rectB = z.rect(0, 2, 4, 2, pal)
        val raw = cat(0, cpx(1), cpx(2), cpx(3), cpx(4))
        val rectC = z.rect(0, 4, 2, 2, raw)
        // palette RLE: idx0 run of 2, idx1, idx1
        val rectD = z.rect(0, 6, 2, 2, cat(130, cpx(GREEN), cpx(BLUE), 0x80, 1, 1, 1))
        check({
            hello(70, 8)
            o.write(0); o.write(0); o.writeShort(1); o.write(rectA); flush()
            o.write(0); o.write(0); o.writeShort(3); o.write(rectB); o.write(rectC); o.write(rectD); flush()
            while (true) u8()
        }) {
            it.events.until("frame"); it.events.until("frame")
            assertEquals(argb(RED), it.px(63, 1)); assertEquals(argb(GREEN), it.px(64, 0)); assertEquals(argb(GREEN), it.px(69, 1))
            assertEquals(listOf(BLUE, RED, BLUE, RED), (0 until 4).map { x -> it.px(x, 2) and 0xffffff })
            assertEquals(listOf(RED, BLUE, RED, BLUE), (0 until 4).map { x -> it.px(x, 3) and 0xffffff })
            assertEquals(listOf(1, 2, 3, 4), listOf(it.px(0, 4), it.px(1, 4), it.px(0, 5), it.px(1, 5)).map { c -> c and 0xffffff })
            assertEquals(listOf(GREEN, GREEN, BLUE, BLUE), listOf(it.px(0, 6), it.px(1, 6), it.px(0, 7), it.px(1, 7)).map { c -> c and 0xffffff })
        }
    }

    @Test fun zrlePackedPaletteMultiBit() {
        val z = ZStream()
        // 3-colour palette -> 2 bits per pixel, rows padded: 5 pixels
        val cols = intArrayOf(RED, GREEN, BLUE)
        val body = cat(3, cpx(RED), cpx(GREEN), cpx(BLUE), 0b00_01_10_00, 0b01_000000)
        check({
            hello(5, 1)
            update(z.rect(0, 0, 5, 1, body)); while (true) u8()
        }) {
            it.events.until("frame")
            assertEquals(listOf(0, 1, 2, 0, 1).map { i -> cols[i] }, (0 until 5).map { x -> it.px(x, 0) and 0xffffff })
        }
    }

    // ---- pseudo encodings & messages ----

    @Test fun cursorShapeAndBell() = check({
        hello(8, 8)
        val pixels = px(RED) + px(GREEN) + px(BLUE) + px(0xffffff)
        update(hdr(1, 1, 2, 2, -239) + pixels + cat(0b1000_0000, 0b0100_0000))
        o.write(2); flush()
        while (true) u8()
    }) {
        assertEquals("cursor 2 2 1 1", it.events.until("cursor"))
        assertArrayEquals(intArrayOf(argb(RED), 0, 0, argb(0xffffff)), it.events.cursor)
        it.events.until("bell")
    }

    @Test fun cursorPositionFromServer() = check({
        hello(8, 8)
        update(hdr(5, 3, 0, 0, 0x574d5666))
        while (true) u8()
    }) {
        assertEquals("cursorpos 5 3", it.events.until("cursorpos"))
        it.events.until("frame")
    }

    @Test fun desktopSizeAndFollowUpFullRequest() {
        val incr = LinkedBlockingQueueHolder2()
        check({
            hello(4, 4)
            update(hdr(0, 0, 6, 5, -223))
            incr.first = readRequest()
            update(hdr(0, 0, 1, 1, 0) + px(RED))
            incr.second = readRequest()
            incr.latch.countDown()
            while (true) u8()
        }) {
            it.events.expect("connected 4 4 test"); it.events.expect("resize 6 5")
            assertTrue(incr.latch.await(10, TimeUnit.SECONDS))
            assertFalse(incr.first); assertTrue(incr.second)
            assertEquals(6, it.client.framebuffer.width)
        }
    }

    class LinkedBlockingQueueHolder2 { @Volatile var first = true; @Volatile var second = false; val latch = CountDownLatch(1) }

    private fun extSize(reason: Int, status: Int, w: Int, h: Int, id: Int = 7): ByteArray =
        hdr(reason, status, w, h, -308) + ByteBuffer.allocate(4 + 16).put(1).put(0).put(0).put(0).putInt(id)
            .putShort(0).putShort(0).putShort(w.toShort()).putShort(h.toShort()).putInt(0).array()

    @Test fun requestResizeIsRememberedUntilSupportKnown() {
        val got = java.util.concurrent.LinkedBlockingQueue<ByteArray>()
        val release = CountDownLatch(1)
        val s = session {
            hello(4, 4)
            release.await()
            update(extSize(0, 0, 4, 4))
            check(u8() == 251); got.add(bytes(23))
            check(readRequest())
            update(extSize(1, 0, 10, 6))
            while (true) u8()
        }
        s.use {
            it.events.until("connected")
            it.client.requestResize(10, 6)
            it.client.requestResize(10, 6)
            release.countDown()
            val m = got.poll(10, TimeUnit.SECONDS)!!
            val b = ByteBuffer.wrap(m)
            assertEquals(0.toByte(), b.get()); assertEquals(10, b.short.toInt()); assertEquals(6, b.short.toInt())
            assertEquals(1, b.get().toInt()); b.get(); assertEquals(7, b.int)
            assertEquals("resize 10 6", it.events.until("resize"))
            assertEquals(10, it.client.framebuffer.width)
        }
    }

    /** Reads client messages up to the next SetDesktopSize and returns the size it asks for. */
    private fun Srv.resizeRequest(): String {
        while (true) when (val type = u8()) {
            3 -> bytes(9)
            251 -> { bytes(1); val size = "${u16()}x${u16()}"; bytes(18); return size }
            else -> error("unexpected message $type")
        }
    }

    @Test fun resizesWaitForTheAnswerAndOnlyTheLastIsSent() {
        val got = java.util.concurrent.LinkedBlockingQueue<String>()
        val answer = CountDownLatch(1)
        session {
            hello(4, 4)
            update(extSize(0, 0, 4, 4))
            got.add(resizeRequest())
            answer.await()
            update(extSize(1, 0, 4, 9))
            got.add(resizeRequest())
            update(extSize(1, 0, 4, 4))
            while (true) u8()
        }.use {
            it.events.until("frame")
            it.client.requestResize(4, 9)
            assertEquals("4x9", got.poll(10, TimeUnit.SECONDS))
            // The keyboard closes again before the server has answered: back to the size it still has.
            it.client.requestResize(4, 7)
            it.client.requestResize(4, 5)
            it.client.requestResize(4, 4)
            answer.countDown()
            assertEquals("4x4", got.poll(10, TimeUnit.SECONDS))
            assertEquals("resize 4 9", it.events.until("resize"))
            assertEquals("resize 4 4", it.events.until("resize"))
        }
    }

    @Test fun refusedResizeIsNotRepeated() {
        val got = java.util.concurrent.LinkedBlockingQueue<String>()
        session {
            hello(4, 4)
            update(extSize(0, 0, 4, 4))
            got.add(resizeRequest())
            update(extSize(1, 3, 4, 4))
            got.add(resizeRequest())
            while (true) u8()
        }.use {
            it.events.until("frame")
            it.client.requestResize(4, 9)
            assertEquals("4x9", got.poll(10, TimeUnit.SECONDS))
            it.events.until("frame")
            it.client.requestResize(4, 8)
            assertEquals("4x8", got.poll(10, TimeUnit.SECONDS))
        }
    }

    @Test fun failedResizeKeepsOldSize() = check({
        hello(4, 4)
        update(extSize(0, 0, 4, 4))
        update(extSize(1, 1, 4, 4))
        update(extSize(2, 0, 9, 9))
        while (true) u8()
    }) {
        assertEquals("resize 9 9", it.events.until("resize"))
    }

    @Test fun lastRectStopsUpdate() = check({
        hello(4, 4)
        o.write(0); o.write(0); o.writeShort(0xffff)
        o.write(hdr(0, 0, 1, 1, 0)); o.write(px(RED)); o.write(hdr(0, 0, 0, 0, -224)); flush()
        while (true) u8()
    }) { it.events.until("frame"); assertEquals(argb(RED), it.px(0, 0)) }

    @Test fun latin1CutText() = check({
        hello(4, 4)
        val t = byteArrayOf(0x63, 0xe9.toByte())
        o.write(3); o.write(0); o.writeShort(0); o.writeInt(2); o.write(t); flush()
        while (true) u8()
    }) { assertEquals("clip c\u00e9", it.events.until("clip")) }

    @Test fun extendedClipboardRoundTrip() {
        val got = java.util.concurrent.LinkedBlockingQueue<String>()
        val caps = cat(3, 0, 0, 0, java.nio.ByteBuffer.allocate(12).putInt(-8).putInt(CAPS_ALL).putInt(1 shl 20).array())
        session {
            hello(4, 4)
            o.write(caps); flush()
            // client answers with its own caps
            check(u8() == 6); bytes(3); got.add("caps ${i.readInt()}"); bytes(i.let { 8 })
            // server clipboard -> client: notify, expect request, provide
            o.write(cat(3, 0, 0, 0, ByteBuffer.allocate(8).putInt(-4).putInt((1 shl 27) or 1).array())); flush()
            check(u8() == 6); bytes(3); i.readInt(); got.add("flags ${Integer.toHexString(i.readInt())}")
            val text = "h\u00e9llo\r\nw\u00f6rld\u0000".toByteArray()
            val plain = ByteBuffer.allocate(4 + text.size).putInt(text.size).put(text).array()
            val d = java.util.zip.Deflater(); d.setInput(plain); d.finish(); val buf = ByteArray(200); val n = d.deflate(buf)
            o.write(cat(3, 0, 0, 0, ByteBuffer.allocate(8 + n).putInt(-(4 + n)).putInt((1 shl 28) or 1).put(buf, 0, n).array())); flush()
            // client clipboard -> server: notify
            check(u8() == 6); bytes(3); i.readInt(); got.add("notify ${Integer.toHexString(i.readInt())}")
            o.write(cat(3, 0, 0, 0, ByteBuffer.allocate(8).putInt(-4).putInt((1 shl 25) or 1).array())); flush()
            check(u8() == 6); bytes(3); val len = -i.readInt(); val flags = i.readInt()
            val z = bytes(len - 4)
            val inf = java.util.zip.Inflater(); inf.setInput(z); val out = ByteArray(100); val k = inf.inflate(out)
            got.add("provide ${Integer.toHexString(flags)} " + String(out, 4, k - 4, Charsets.UTF_8).replace("\u0000", "\\0").replace("\r\n", "<crlf>"))
            while (true) u8()
        }.use {
            it.events.until("connected")
            assertTrue(got.poll(10, TimeUnit.SECONDS)!!.startsWith("caps"))
            assertEquals("flags 2000001", got.poll(10, TimeUnit.SECONDS))
            assertEquals("clip h\u00e9llo\nw\u00f6rld", it.events.until("clip"))
            it.client.sendClipboard("a\r\nb\u20ac")
            assertEquals("notify 8000001", got.poll(10, TimeUnit.SECONDS))
            assertEquals("provide 10000001 a<crlf>b\u20ac\\0", got.poll(10, TimeUnit.SECONDS))
        }
    }

    @Test fun textSentBeforeTheServerSaysItTakesUnicodeIsOfferedAgain() {
        val got = java.util.concurrent.LinkedBlockingQueue<String>()
        val sent = java.util.concurrent.CountDownLatch(1)
        session {
            hello(4, 4)
            check(sent.await(10, TimeUnit.SECONDS))
            check(u8() == 6); bytes(3); got.add("legacy " + String(bytes(i.readInt()), Charsets.ISO_8859_1))
            o.write(cat(3, 0, 0, 0, ByteBuffer.allocate(12).putInt(-8).putInt(CAPS_ALL).putInt(1 shl 20).array())); flush()
            check(u8() == 6); bytes(3); i.readInt(); i.readInt(); i.readInt() // the client's own caps
            check(u8() == 6); bytes(3); i.readInt(); got.add("notify ${Integer.toHexString(i.readInt())}")
            while (true) u8()
        }.use {
            it.events.until("connected")
            it.client.sendClipboard("\u20ac")
            sent.countDown()
            assertEquals("legacy ?", got.poll(10, TimeUnit.SECONDS))
            assertEquals("notify 8000001", got.poll(10, TimeUnit.SECONDS))
        }
    }

    private val CAPS_ALL = (1 shl 24) or (1 shl 25) or (1 shl 27) or (1 shl 28) or 1

    @Test fun plainClipboardSendWithoutExtension() {
        val got = java.util.concurrent.LinkedBlockingQueue<String>()
        session {
            hello(4, 4)
            check(u8() == 6); bytes(3); val n = i.readInt(); got.add(String(bytes(n), Charsets.ISO_8859_1))
            while (true) u8()
        }.use { it.events.until("connected"); it.client.sendClipboard("caf\u00e9"); assertEquals("caf\u00e9", got.poll(10, TimeUnit.SECONDS)) }
    }

    // ---- input ----

    @Test fun keyAndPointerEncoding() {
        val got = java.util.concurrent.LinkedBlockingQueue<List<Int>>()
        session {
            hello(4, 4)
            check(u8() == 4); got.add(listOf(u8(), u16(), i.readInt()))
            check(u8() == 5); got.add(listOf(u8(), u16(), u16()))
            while (true) u8()
        }.use {
            it.events.until("connected")
            it.client.key(Keysyms.fromCodePoint('A'.code), true)
            it.client.pointer(300, 20, 5)
            assertEquals(listOf(1, 0, 0x41), got.poll(10, TimeUnit.SECONDS))
            assertEquals(listOf(5, 300, 20), got.poll(10, TimeUnit.SECONDS))
        }
    }

    private class Gate(o: OutputStream) : FilterOutputStream(o) {
        @Volatile var closedGate = false
        val blocked = CountDownLatch(1)
        val open = CountDownLatch(1)
        override fun write(b: ByteArray, off: Int, len: Int) {
            if (closedGate) { blocked.countDown(); open.await() }
            out.write(b, off, len)
        }
        override fun write(b: Int) = out.write(b)
    }

    @Test fun pointerMovesAreCoalescedWhileQueued() {
        lateinit var gate: Gate
        val count = java.util.concurrent.LinkedBlockingQueue<List<Int>>()
        val s = Session(null, wrap = { Gate(it).also { g -> gate = g } }) {
            hello(4, 4)
            // read until a sentinel key event
            while (true) {
                when (u8()) {
                    4 -> { bytes(7); count.add(listOf(-1)); }
                    5 -> count.add(listOf(u8(), u16(), u16()))
                    3 -> bytes(9)
                }
            }
        }
        s.use {
            it.events.until("connected")
            gate.closedGate = true
            it.client.key(1, true)
            assertTrue(gate.blocked.await(10, TimeUnit.SECONDS))
            for (i in 1..500) it.client.pointer(i, i, 0)
            it.client.pointer(600, 600, 1)
            for (i in 1..500) it.client.pointer(i, 2 * i, 1)
            it.client.pointer(7, 8, 0)
            it.client.pointer(9, 10, 0)
            gate.open.countDown()
            val seen = List(4) { count.poll(10, TimeUnit.SECONDS)!! }
            // the press at 600,600 was folded into the later same-mask moves; mask changes are never dropped
            assertEquals(listOf(listOf(-1), listOf(0, 500, 500), listOf(1, 500, 1000), listOf(0, 9, 10)), seen)
            Thread.sleep(200); assertNull(count.poll())
        }
    }

    // ---- hostile servers ----

    private fun hostile(name: String, w: Int = 8, h: Int = 8, evil: Srv.() -> Unit) = session { hello(w, h); evil(); while (true) u8() }.use {
        val e = it.expectFailure()
        assertTrue("$name: $e", e is IOException)
    }

    @Test fun rectOutsideFramebuffer() = hostile("raw") { update(hdr(6, 6, 4, 4, 0)) }
    @Test fun copyRectSourceOutside() = hostile("copy") { update(hdr(0, 0, 4, 4, 1) + cat(0, 6, 0, 6)) }
    @Test fun unknownEncoding() = hostile("enc") { update(hdr(0, 0, 1, 1, 77)) }
    @Test fun unknownMessage() = hostile("msg") { o.write(99); flush() }
    @Test fun hugeZrleLength() = hostile("zrle") { update(hdr(0, 0, 1, 1, 16) + ByteBuffer.allocate(4).putInt(0x7fffffff).array()) }
    @Test fun negativeZrleLength() = hostile("zrle-neg") { update(hdr(0, 0, 1, 1, 16) + ByteBuffer.allocate(4).putInt(-5).array()) }
    @Test fun truncatedZrle() = hostile("zrle-trunc") { update(ZStream().rect(0, 0, 4, 4, cat(0, cpx(1)))) }
    @Test fun garbageZrle() = hostile("zrle-garbage") { update(hdr(0, 0, 4, 4, 16) + ByteBuffer.allocate(4).putInt(8).array() + ByteArray(8) { 0x7f }) }
    @Test fun badZrleSubencoding() = hostile("zrle-sub") { update(ZStream().rect(0, 0, 4, 4, cat(100))) }
    @Test fun zrleRunTooLong() = hostile("zrle-run") { update(ZStream().rect(0, 0, 2, 2, cat(128, cpx(1), 200))) }
    @Test fun zrlePaletteIndexTooBig() = hostile("zrle-idx") { update(ZStream().rect(0, 0, 2, 1, cat(3, cpx(1), cpx(2), cpx(3), 0b11_000000))) }
    @Test fun hextileSubrectOutsideTile() = hostile("hextile") { update(hdr(0, 0, 4, 4, 5) + cat(8, 1, 0x00, 0x77)) }
    @Test fun hugeCursor() = hostile("cursor") { update(hdr(0, 0, 60000, 60000, -239)) }
    @Test fun desktopSizeTooBig() = hostile("dsize") { update(hdr(0, 0, 16384, 16384, -223)) }
    @Test fun desktopSizeZero() = hostile("dsize0") { update(hdr(0, 0, 0, 5, -223)) }
    @Test fun truncatedStream() = hostile("eof") { o.write(0); o.write(0); o.writeShort(1); o.write(hdr(0, 0, 4, 4, 0)); o.write(ByteArray(10)); flush(); s.close() }
    @Test fun oversizedServerInit() = session { o.write("RFB 003.008\n".toByteArray()); flush(); bytes(12); o.write(byteArrayOf(1, 1)); flush(); u8(); o.writeInt(0); flush(); u8(); serverInit(20000, 20000, "x"); while (true) u8() }
        .use { assertTrue(it.expectFailure() is IOException) }
    @Test fun notAnRfbServer() = session { o.write("HTTP/1.1 200 OK\r\n".toByteArray()); flush(); while (true) u8() }.use { assertTrue(it.expectFailure() is IOException) }
    @Test fun oversizedClipboardIsSkippedNotBuffered() = check({
        hello(4, 4)
        val n = 5 * 1024 * 1024
        o.write(3); o.write(0); o.writeShort(0); o.writeInt(n); o.write(ByteArray(n)); flush()
        o.write(2); flush()
        while (true) u8()
    }) { it.events.until("bell"); assertNull(it.events.q.poll().takeIf { s -> s?.startsWith("clip") == true }) }

    @Test fun closeIsCleanAndCallsOnClose() {
        val s = Session(null, script = { hello(4, 4); try { while (true) u8() } catch (_: Exception) {} })
        s.events.until("connected")
        s.client.close(); s.client.close()
        s.events.until("disconnected")
        assertNull(s.events.cause)
        s.close()
    }
}
