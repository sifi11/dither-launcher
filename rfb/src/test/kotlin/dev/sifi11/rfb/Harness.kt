package dev.sifi11.rfb

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.zip.Deflater

/** Server side of a loopback connection; the script plays the server. */
class Srv(val s: Socket) {
    val i = DataInputStream(s.getInputStream().buffered())
    val o = DataOutputStream(s.getOutputStream().buffered())

    fun u8() = i.readUnsignedByte()
    fun u16() = i.readUnsignedShort()
    fun bytes(n: Int) = ByteArray(n).also { i.readFully(it) }
    fun flush() = o.flush()

    /** Standard 3.8 / None handshake up to and including the client's initial requests. */
    fun hello(w: Int, h: Int, name: String = "test", ver: String = "RFB 003.008\n") {
        o.write(ver.toByteArray()); o.flush()
        bytes(12)
        if (ver.endsWith("008\n") || ver.endsWith("007\n")) {
            o.write(byteArrayOf(1, 1)); o.flush()
            u8()
            if (ver.endsWith("008\n")) o.writeInt(0)
        } else o.writeInt(1)
        o.flush()
        u8() // shared
        serverInit(w, h, name)
        readInitial()
    }

    fun serverInit(w: Int, h: Int, name: String) {
        o.writeShort(w); o.writeShort(h)
        o.write(byteArrayOf(32, 24, 0, 1, 0, 255.toByte(), 0, 255.toByte(), 0, 255.toByte(), 16, 8, 0, 0, 0, 0))
        val n = name.toByteArray()
        o.writeInt(n.size); o.write(n); o.flush()
    }

    /** SetPixelFormat, SetEncodings, FramebufferUpdateRequest. */
    fun readInitial(): List<Int> {
        check(u8() == 0); bytes(19)
        check(u8() == 2); u8()
        val encs = List(u16()) { i.readInt() }
        check(u8() == 3)
        return encs.also { bytes(9) }
    }

    fun update(vararg rects: ByteArray) {
        o.write(0); o.write(0); o.writeShort(rects.size)
        rects.forEach { o.write(it) }
        o.flush()
    }

    /** Reads one FramebufferUpdateRequest: incremental flag. */
    fun readRequest(): Boolean { check(u8() == 3); val inc = u8(); bytes(8); return inc == 1 }
}

fun hdr(x: Int, y: Int, w: Int, h: Int, enc: Int): ByteArray =
    java.nio.ByteBuffer.allocate(12).putShort(x.toShort()).putShort(y.toShort()).putShort(w.toShort()).putShort(h.toShort()).putInt(enc).array()

fun px(rgb: Int): ByteArray = byteArrayOf(rgb.toByte(), (rgb shr 8).toByte(), (rgb shr 16).toByte(), 0)
fun cpx(rgb: Int): ByteArray = byteArrayOf(rgb.toByte(), (rgb shr 8).toByte(), (rgb shr 16).toByte())
fun cat(vararg p: Any): ByteArray {
    val bo = java.io.ByteArrayOutputStream()
    for (x in p) when (x) { is Int -> bo.write(x); is ByteArray -> bo.write(x); else -> error("bad") }
    return bo.toByteArray()
}

/** Persistent zlib stream, as ZRLE uses. */
class ZStream {
    private val d = Deflater()
    fun rect(x: Int, y: Int, w: Int, h: Int, raw: ByteArray): ByteArray {
        d.setInput(raw)
        val buf = ByteArray(raw.size + 1024)
        val n = d.deflate(buf, 0, buf.size, Deflater.SYNC_FLUSH)
        return hdr(x, y, w, h, 16) + java.nio.ByteBuffer.allocate(4).putInt(n).array() + buf.copyOf(n)
    }
}

class Events : RfbListener {
    val q = LinkedBlockingQueue<String>()
    @Volatile var cause: Throwable? = null
    @Volatile var cursor: IntArray? = null
    override fun onConnected(width: Int, height: Int, name: String) { q.add("connected $width $height $name") }
    override fun onResize(width: Int, height: Int) { q.add("resize $width $height") }
    override fun onDamage(x: Int, y: Int, w: Int, h: Int) { q.add("damage $x $y $w $h") }
    override fun onFrameEnd() { q.add("frame") }
    override fun onCursor(width: Int, height: Int, hotX: Int, hotY: Int, argb: IntArray) { cursor = argb; q.add("cursor $width $height $hotX $hotY") }
    override fun onCursorPos(x: Int, y: Int) { q.add("cursorpos $x $y") }
    override fun onClipboard(text: String) { q.add("clip $text") }
    override fun onBell() { q.add("bell") }
    override fun onDisconnected(cause: Throwable?) { this.cause = cause; q.add("disconnected") }

    fun next(): String = q.poll(10, TimeUnit.SECONDS) ?: throw IllegalStateException("timed out waiting for event", cause)
    fun expect(s: String) { val n = next(); check(n == s) { "expected '$s' got '$n'" } }
    fun until(prefix: String): String { while (true) { val n = next(); if (n.startsWith(prefix)) return n } }
}

class Session(
    password: String? = null,
    wrap: (OutputStream) -> OutputStream = { it },
    local: Boolean = false,
    script: Srv.() -> Unit,
) : AutoCloseable {
    private val ss = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
    val events = Events()
    @Volatile var serverError: Throwable? = null
    private val sock = Socket(InetAddress.getLoopbackAddress(), ss.localPort)
    private val srvSock = ss.accept()
    private val thread = Thread {
        try { Srv(srvSock).script() } catch (e: Throwable) { serverError = e }
    }.apply { isDaemon = true; start() }
    val client = RfbClient(sock.getInputStream(), wrap(sock.getOutputStream()), password, events, { sock.close() }, local)

    init { client.start() }
    fun join() { thread.join(10_000); serverError?.let { throw AssertionError("server script failed", it) } }
    override fun close() {
        client.close(); thread.join(2000); srvSock.close(); ss.close()
        val e = serverError
        if (e != null && e !is java.io.IOException) throw AssertionError("server script failed", e)
    }
}
