package dev.sifi11.rfb

import java.io.EOFException
import java.io.IOException
import java.io.InputStream

/** Buffered big-endian reader; used from the reader thread only. */
internal class Reader(private val input: InputStream) {
    private val buf = ByteArray(1 shl 16)
    private var pos = 0
    private var lim = 0

    private fun fill() {
        var n = 0
        while (n == 0) n = input.read(buf, 0, buf.size)
        if (n < 0) throw EOFException("connection closed by server")
        pos = 0
        lim = n
    }

    fun u8(): Int {
        if (pos == lim) fill()
        return buf[pos++].toInt() and 0xff
    }

    fun u16(): Int = (u8() shl 8) or u8()
    fun s32(): Int = (u16() shl 16) or u16()

    /** Little-endian 32bpp pixel as 0xFFRRGGBB. */
    fun pixel(): Int = (u8() or (u8() shl 8) or (u8() shl 16) or (0xff shl 24)).also { u8() }

    fun readFully(dst: ByteArray, off: Int, len: Int) {
        var o = off
        var n = len
        while (n > 0) {
            if (pos == lim) {
                if (n >= buf.size) { // large read: bypass the buffer
                    val r = input.read(dst, o, n)
                    if (r < 0) throw EOFException("connection closed by server")
                    o += r; n -= r
                    continue
                }
                fill()
            }
            val c = minOf(n, lim - pos)
            System.arraycopy(buf, pos, dst, o, c)
            pos += c; o += c; n -= c
        }
    }

    fun skip(len: Long) {
        var n = len
        while (n > 0) {
            if (pos == lim) fill()
            val c = minOf(n, (lim - pos).toLong()).toInt()
            pos += c; n -= c
        }
    }

    fun bytes(len: Int): ByteArray = ByteArray(len).also { readFully(it, 0, len) }

    /** Reads [len] bytes into a buffer that grows as data actually arrives, so a lying length can't allocate up front. */
    fun bytesGrowing(len: Int): ByteArray {
        var out = ByteArray(minOf(len, 1 shl 16))
        var got = 0
        while (got < len) {
            if (got == out.size) out = out.copyOf(minOf(len, out.size * 2))
            readFully(out, got, out.size - got)
            got = out.size
        }
        return out
    }

    fun string(max: Int): String {
        val n = s32()
        if (n < 0 || n > max) throw IOException("string length $n out of range")
        return String(bytes(n), Charsets.UTF_8)
    }
}
