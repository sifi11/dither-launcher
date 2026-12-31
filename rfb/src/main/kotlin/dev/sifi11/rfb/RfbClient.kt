package dev.sifi11.rfb

import java.io.BufferedOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import java.util.zip.Deflater
import java.util.zip.Inflater
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.withLock

private const val MAX_DIM = 16384
private const val MAX_AREA = 1 shl 25
private const val MAX_CLIP = 4 shl 20
private const val MAX_ZRLE = 32 shl 20
private const val MAX_CURSOR_DIM = 1024
private const val MAX_QUEUE = 8192

private const val ENC_RAW = 0
private const val ENC_COPYRECT = 1
private const val ENC_HEXTILE = 5
private const val ENC_ZRLE = 16
private const val ENC_CURSOR = -239
private const val ENC_DESKTOP_SIZE = -223
private const val ENC_LAST_RECT = -224
private const val ENC_EXT_DESKTOP_SIZE = -308
private const val ENC_EXT_CLIPBOARD = -1063131698 // 0xC0A1E5CE
private const val ENC_VMWARE_CURSOR_POS = 0x574d5666

private const val CLIP_TEXT = 1
private const val CLIP_CAPS = 1 shl 24
private const val CLIP_REQUEST = 1 shl 25
private const val CLIP_PEEK = 1 shl 26
private const val CLIP_NOTIFY = 1 shl 27
private const val CLIP_PROVIDE = 1 shl 28

private const val K_PLAIN = 0
private const val K_POINTER = 1
private const val K_RESIZE = 2

/** VNC auth: DES-ECB over the challenge, key = password bytes with every byte's bits reversed. */
internal fun vncAuthResponse(password: String, challenge: ByteArray): ByteArray {
    val key = ByteArray(8)
    val pw = password.toByteArray(Charsets.ISO_8859_1)
    for (i in 0 until minOf(8, pw.size)) key[i] = (Integer.reverse(pw[i].toInt() and 0xff) ushr 24).toByte()
    val c = Cipher.getInstance("DES/ECB/NoPadding")
    c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "DES"))
    return c.doFinal(challenge)
}

class RfbClient(
    private val input: InputStream,
    private val output: OutputStream,
    private val password: String?,
    private val listener: RfbListener,
    private val onClose: () -> Unit = {},
    /**
     * The server is on this device, so pixels come uncompressed: squeezing them to cross a local
     * socket costs both ends far more than copying them does.
     */
    private val local: Boolean = false,
) {
    @Volatile var framebuffer: Framebuffer = Framebuffer(0, 0)
        private set

    /** Held while pixels are written. */
    val lock = Any()

    private class Msg(val kind: Int, val arg: Int, val bytes: ByteArray)

    private val qLock = ReentrantLock()
    private val notEmpty = qLock.newCondition()
    private val queue = java.util.ArrayDeque<Msg>()
    private val out = BufferedOutputStream(output, 1 shl 15)
    private var ready = false // guarded by qLock; sends before the handshake ends are dropped

    private val closed = AtomicBoolean()
    private val cause = AtomicReference<Throwable?>()
    private val started = AtomicBoolean()

    private val resizeLock = Any()
    private var extResize = false
    private var wantW = 0
    private var wantH = 0
    private var sentW = 0
    private var sentH = 0
    private var resizing = false // a request is with the server; guarded by resizeLock, like the rest
    @Volatile private var screenId = 0

    private val pauseLock = Any()
    private var paused = false
    private var owed = false // an update request was held back while paused; guarded by pauseLock
    private var owedFull = false

    @Volatile private var extClipboard = false
    @Volatile private var localClipboard: String? = null

    fun start() {
        check(started.compareAndSet(false, true)) { "already started" }
        Thread(::readerMain, "rfb-reader").apply { isDaemon = true }.start()
        Thread(::writerMain, "rfb-writer").apply { isDaemon = true }.start()
    }

    fun pointer(x: Int, y: Int, buttonMask: Int) {
        val m = buttonMask and 0xff
        enqueue(K_POINTER, m, ByteBuffer.allocate(6).put(5).put(m.toByte())
            .putShort(x.coerceIn(0, 0xffff).toShort()).putShort(y.coerceIn(0, 0xffff).toShort()).array())
    }

    fun key(keysym: Int, down: Boolean) {
        enqueue(K_PLAIN, 0, ByteBuffer.allocate(8).put(4).put(if (down) 1 else 0).putShort(0).putInt(keysym).array())
    }

    /**
     * Asks for a screen of this size. Every resize makes each app on the display lay out and draw
     * again, so only one is asked for at a time: sizes asked for meanwhile wait for the answer,
     * and then only the last one is sent.
     */
    fun requestResize(width: Int, height: Int) {
        if (width !in 1..MAX_DIM || height !in 1..MAX_DIM || width * height > MAX_AREA) return
        synchronized(resizeLock) {
            wantW = width; wantH = height
            if (extResize && !resizing && (width != framebuffer.width || height != framebuffer.height)) sendResize()
        }
    }

    /**
     * While paused, no more updates are asked for, so the server sends no pixels (one update may
     * still be on its way). It keeps track of what changed, and sends that once resumed.
     */
    fun setPaused(pause: Boolean) {
        synchronized(pauseLock) {
            paused = pause
            if (!pause && owed) {
                requestUpdate(owedFull)
                owed = false
                owedFull = false
            }
        }
    }

    private fun requestUpdate(full: Boolean) {
        val fb = framebuffer
        enqueue(K_PLAIN, 0, updateRequest(!full, fb.width, fb.height))
    }

    fun sendClipboard(text: String) {
        if (text.length > MAX_CLIP / 4) return
        localClipboard = text
        if (extClipboard) {
            enqueue(K_PLAIN, 0, clipAction(CLIP_NOTIFY))
        } else {
            val data = text.toByteArray(Charsets.ISO_8859_1) // unmappable chars become '?'
            enqueue(K_PLAIN, 0, ByteBuffer.allocate(8 + data.size).put(6).put(0).putShort(0).putInt(data.size).put(data).array())
        }
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        qLock.withLock { notEmpty.signalAll() }
        try { input.close() } catch (_: IOException) {}
        try { output.close() } catch (_: IOException) {}
        try { onClose() } catch (_: Throwable) {}
    }

    private fun fail(t: Throwable) {
        if (!closed.get()) cause.compareAndSet(null, t)
        close()
    }

    // ---- writer ----

    private fun enqueue(kind: Int, arg: Int, bytes: ByteArray) {
        qLock.withLock {
            if (!ready || closed.get()) return
            if (kind != K_PLAIN) {
                val last = queue.peekLast()
                if (last != null && last.kind == kind && last.arg == arg) queue.pollLast()
            }
            if (queue.size >= MAX_QUEUE) return
            queue.addLast(Msg(kind, arg, bytes))
            notEmpty.signal()
        }
    }

    private fun writerMain() {
        val batch = ArrayList<Msg>()
        try {
            while (true) {
                qLock.withLock {
                    while (queue.isEmpty() && !closed.get()) notEmpty.await()
                    if (closed.get()) return
                    batch.addAll(queue)
                    queue.clear()
                }
                for (m in batch) out.write(m.bytes)
                batch.clear()
                out.flush()
            }
        } catch (e: Exception) {
            fail(e)
        }
    }

    // ---- reader ----

    private fun readerMain() {
        val z = ZrleDecoder()
        try {
            val r = Reader(input)
            handshake(r)
            loop(r, z)
        } catch (e: Exception) {
            fail(e)
        } finally {
            z.end()
            close()
            listener.onDisconnected(cause.get())
        }
    }

    private fun send(bytes: ByteArray) = out.write(bytes)

    private fun handshake(r: Reader) {
        val v = String(r.bytes(12), Charsets.ISO_8859_1)
        val major = v.substring(4, 7).toIntOrNull()
        val minor = v.substring(8, 11).toIntOrNull()
        if (!v.startsWith("RFB ") || v[7] != '.' || v[11] != '\n' || major == null || minor == null || major < 3)
            throw IOException("not an RFB server")
        val ver = if (major > 3 || minor >= 8) 8 else if (minor == 7) 7 else 3
        send("RFB 003.00$ver\n".toByteArray(Charsets.ISO_8859_1))
        out.flush()

        val sec: Int
        if (ver == 3) {
            sec = r.s32()
            if (sec == 0) throw IOException("server refused connection: ${r.string(4096)}")
        } else {
            val n = r.u8()
            if (n == 0) throw IOException("server refused connection: ${r.string(4096)}")
            val types = List(n) { r.u8() }
            sec = when {
                password != null && 2 in types -> 2
                1 in types -> 1
                2 in types -> 2
                else -> throw IOException("no supported security type offered: $types")
            }
            send(byteArrayOf(sec.toByte()))
            out.flush()
        }
        when (sec) {
            1 -> {}
            2 -> {
                val pw = password ?: throw IOException("server requires a password")
                send(vncAuthResponse(pw, r.bytes(16)))
                out.flush()
            }
            else -> throw IOException("unsupported security type $sec")
        }
        if (sec == 2 || ver == 8) {
            if (r.s32() != 0) {
                throw IOException(if (ver == 8) "authentication failed: ${r.string(4096)}" else "authentication failed")
            }
        }

        send(byteArrayOf(1)) // ClientInit: shared
        out.flush()
        val w = r.u16()
        val h = r.u16()
        r.skip(16) // server pixel format; we override it below
        val name = r.string(1 shl 16)
        checkSize(w, h)
        framebuffer = Framebuffer(w, h)

        send(ByteBuffer.allocate(20).put(0).put(0).putShort(0).put(32).put(24).put(0).put(1)
            .putShort(255).putShort(255).putShort(255).put(16).put(8).put(0).put(0).put(0).put(0).array())
        // The compressed ones aren't even offered to a local server, which would otherwise pick them.
        val pixels = if (local) intArrayOf(ENC_COPYRECT, ENC_RAW) else intArrayOf(ENC_ZRLE, ENC_HEXTILE, ENC_COPYRECT, ENC_RAW)
        val encs = pixels + intArrayOf(ENC_CURSOR, ENC_DESKTOP_SIZE,
            ENC_EXT_DESKTOP_SIZE, ENC_LAST_RECT, ENC_EXT_CLIPBOARD, ENC_VMWARE_CURSOR_POS)
        val eb = ByteBuffer.allocate(4 + 4 * encs.size).put(2).put(0).putShort(encs.size.toShort())
        for (e in encs) eb.putInt(e)
        send(eb.array())
        send(updateRequest(false, w, h))
        out.flush()
        qLock.withLock { ready = true; notEmpty.signal() }
        listener.onConnected(w, h, name)
    }

    private fun checkSize(w: Int, h: Int) {
        if (w !in 1..MAX_DIM || h !in 1..MAX_DIM || w * h > MAX_AREA) throw IOException("bad framebuffer size ${w}x$h")
    }

    private fun updateRequest(incremental: Boolean, w: Int, h: Int): ByteArray =
        ByteBuffer.allocate(10).put(3).put(if (incremental) 1 else 0).putShort(0).putShort(0)
            .putShort(w.toShort()).putShort(h.toShort()).array()

    private fun loop(r: Reader, z: ZrleDecoder) {
        val raw = RawDecoder()
        val hex = HextileDecoder()
        while (true) {
            when (val type = r.u8()) {
                0 -> update(r, z, raw, hex)
                1 -> { r.skip(1); r.u16(); r.skip(r.u16() * 6L) } // SetColourMap: ignored
                2 -> listener.onBell()
                3 -> cutText(r)
                else -> throw IOException("unknown server message $type")
            }
        }
    }

    private fun update(r: Reader, z: ZrleDecoder, raw: RawDecoder, hex: HextileDecoder) {
        r.skip(1)
        val n = r.u16()
        var fullRefresh = false
        var i = 0
        while (i++ < n) {
            val x = r.u16()
            val y = r.u16()
            val w = r.u16()
            val h = r.u16()
            val enc = r.s32()
            val fb = framebuffer
            when (enc) {
                ENC_RAW -> { checkRect(fb, x, y, w, h); raw.decode(r, lock, fb, x, y, w, h); listener.onDamage(x, y, w, h) }
                ENC_HEXTILE -> { checkRect(fb, x, y, w, h); hex.decode(r, lock, fb, x, y, w, h); listener.onDamage(x, y, w, h) }
                ENC_ZRLE -> {
                    checkRect(fb, x, y, w, h)
                    val len = r.s32()
                    if (len < 0 || len > MAX_ZRLE) throw IOException("bad ZRLE length $len")
                    z.decode(r.bytesGrowing(len), lock, fb, x, y, w, h)
                    listener.onDamage(x, y, w, h)
                }
                ENC_COPYRECT -> {
                    checkRect(fb, x, y, w, h)
                    val sx = r.u16()
                    val sy = r.u16()
                    checkRect(fb, sx, sy, w, h)
                    synchronized(lock) { copyRect(fb, sx, sy, x, y, w, h) }
                    listener.onDamage(x, y, w, h)
                }
                ENC_CURSOR -> cursor(r, x, y, w, h)
                ENC_VMWARE_CURSOR_POS -> listener.onCursorPos(x, y)
                ENC_DESKTOP_SIZE -> { resize(w, h); fullRefresh = true }
                ENC_EXT_DESKTOP_SIZE -> {
                    val screens = r.u8()
                    r.skip(3)
                    for (s in 0 until screens) {
                        val id = r.s32()
                        r.skip(12)
                        if (s == 0) screenId = id
                    }
                    // x = reason (0 server, 1 us, 2 other client), y = status for our own requests
                    if (!(x == 1 && y != 0) && (w != fb.width || h != fb.height)) { resize(w, h); fullRefresh = true }
                    synchronized(resizeLock) {
                        if (x == 1) resizing = false
                        if (!extResize) { extResize = true; if (wantW > 0) sendResize() }
                        else if (x == 1 && wantW > 0 && (wantW != sentW || wantH != sentH)) sendResize()
                    }
                }
                ENC_LAST_RECT -> break
                else -> throw IOException("unsupported encoding $enc")
            }
        }
        synchronized(pauseLock) {
            if (paused) {
                owed = true
                owedFull = owedFull || fullRefresh
            } else requestUpdate(fullRefresh)
        }
        listener.onFrameEnd()
    }

    private fun checkRect(fb: Framebuffer, x: Int, y: Int, w: Int, h: Int) {
        if (x + w > fb.width || y + h > fb.height) throw IOException("rect ${w}x$h@$x,$y outside ${fb.width}x${fb.height} framebuffer")
    }

    private fun copyRect(fb: Framebuffer, sx: Int, sy: Int, dx: Int, dy: Int, w: Int, h: Int) {
        val px = fb.pixels
        val s = fb.width
        if (dy <= sy) for (row in 0 until h) System.arraycopy(px, (sy + row) * s + sx, px, (dy + row) * s + dx, w)
        else for (row in h - 1 downTo 0) System.arraycopy(px, (sy + row) * s + sx, px, (dy + row) * s + dx, w)
    }

    private fun resize(w: Int, h: Int) {
        checkSize(w, h)
        val nf = Framebuffer(w, h)
        synchronized(lock) { framebuffer = nf }
        listener.onResize(w, h)
    }

    private fun sendResize() { // called with resizeLock held
        sentW = wantW; sentH = wantH
        resizing = true
        val b = ByteBuffer.allocate(24).put(251.toByte()).put(0).putShort(wantW.toShort()).putShort(wantH.toShort())
            .put(1).put(0).putInt(screenId).putShort(0).putShort(0).putShort(wantW.toShort()).putShort(wantH.toShort()).putInt(0)
        enqueue(K_RESIZE, 0, b.array())
    }

    private fun cursor(r: Reader, hotX: Int, hotY: Int, w: Int, h: Int) {
        if (w > MAX_CURSOR_DIM || h > MAX_CURSOR_DIM) throw IOException("cursor too large")
        val argb = IntArray(w * h)
        if (argb.isNotEmpty()) {
            val pix = r.bytes(w * h * 4)
            val stride = (w + 7) / 8
            val mask = r.bytes(stride * h)
            var j = 0
            for (yy in 0 until h) for (xx in 0 until w) {
                val on = mask[yy * stride + (xx shr 3)].toInt() shr (7 - (xx and 7)) and 1 != 0
                if (on) argb[yy * w + xx] = (pix[j].toInt() and 0xff) or ((pix[j + 1].toInt() and 0xff) shl 8) or
                    ((pix[j + 2].toInt() and 0xff) shl 16) or (0xff shl 24)
                j += 4
            }
        }
        listener.onCursor(w, h, hotX, hotY, argb)
    }

    // ---- clipboard ----

    private fun cutText(r: Reader) {
        r.skip(3)
        val len = r.s32()
        if (len >= 0) {
            if (len > MAX_CLIP) { r.skip(len.toLong()); return }
            listener.onClipboard(String(r.bytes(len), Charsets.ISO_8859_1))
            return
        }
        if (len == Int.MIN_VALUE) throw IOException("bad clipboard length")
        val size = -len
        if (size < 4) throw IOException("bad extended clipboard length")
        if (size > MAX_CLIP + 64) { r.skip(size.toLong()); return }
        val flags = r.s32()
        val data = r.bytes(size - 4)
        when {
            flags and CLIP_CAPS != 0 -> {
                extClipboard = true
                enqueue(K_PLAIN, 0, ByteBuffer.allocate(16).put(6).put(0).putShort(0).putInt(-8)
                    .putInt(CLIP_CAPS or CLIP_REQUEST or CLIP_NOTIFY or CLIP_PROVIDE or CLIP_TEXT).putInt(MAX_CLIP).array())
                // Text sent before now went as Latin-1, or not at all.
                if (localClipboard != null) enqueue(K_PLAIN, 0, clipAction(CLIP_NOTIFY))
            }
            flags and CLIP_NOTIFY != 0 -> if (flags and CLIP_TEXT != 0) enqueue(K_PLAIN, 0, clipAction(CLIP_REQUEST))
            flags and CLIP_REQUEST != 0 -> localClipboard?.let { if (flags and CLIP_TEXT != 0) enqueue(K_PLAIN, 0, clipProvide(it)) }
            flags and CLIP_PEEK != 0 -> if (localClipboard != null) enqueue(K_PLAIN, 0, clipAction(CLIP_NOTIFY))
            flags and CLIP_PROVIDE != 0 -> if (flags and CLIP_TEXT != 0) providedText(data)?.let(listener::onClipboard)
        }
    }

    private fun clipAction(action: Int): ByteArray =
        ByteBuffer.allocate(12).put(6).put(0).putShort(0).putInt(-4).putInt(action or CLIP_TEXT).array()

    private fun clipProvide(text: String): ByteArray {
        val utf8 = (text.replace("\r\n", "\n").replace("\n", "\r\n") + "\u0000").toByteArray(Charsets.UTF_8)
        val plain = ByteBuffer.allocate(4 + utf8.size).putInt(utf8.size).put(utf8).array()
        val d = Deflater()
        d.setInput(plain)
        d.finish()
        val bo = java.io.ByteArrayOutputStream()
        val tmp = ByteArray(8192)
        while (!d.finished()) bo.write(tmp, 0, d.deflate(tmp))
        d.end()
        val z = bo.toByteArray()
        return ByteBuffer.allocate(12 + z.size).put(6).put(0).putShort(0).putInt(-(4 + z.size))
            .putInt(CLIP_PROVIDE or CLIP_TEXT).put(z).array()
    }

    /** Inflates a Provide payload (bounded) and returns its text entry, which is always the first format. */
    private fun providedText(z: ByteArray): String? {
        val inf = Inflater()
        try {
            inf.setInput(z)
            val head = ByteArray(4)
            if (!inflateFully(inf, head, 4)) return null
            val n = ByteBuffer.wrap(head).int
            if (n < 0 || n > MAX_CLIP) return null
            val body = ByteArray(n)
            if (!inflateFully(inf, body, n)) return null
            var end = n
            while (end > 0 && body[end - 1].toInt() == 0) end--
            return String(body, 0, end, Charsets.UTF_8).replace("\r\n", "\n")
        } catch (_: java.util.zip.DataFormatException) {
            return null
        } finally {
            inf.end()
        }
    }

    private fun inflateFully(inf: Inflater, dst: ByteArray, n: Int): Boolean {
        var got = 0
        while (got < n) {
            val c = inf.inflate(dst, got, n - got)
            if (c == 0) return false
            got += c
        }
        return true
    }
}
