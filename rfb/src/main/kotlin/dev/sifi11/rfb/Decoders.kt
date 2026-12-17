package dev.sifi11.rfb

import java.io.IOException
import java.util.zip.DataFormatException
import java.util.zip.Inflater

private const val OPAQUE = 0xff shl 24

/** Raw rect body: reads chunks of rows off the wire and converts them under [lock]. */
internal class RawDecoder {
    private var scratch = ByteArray(1 shl 16)

    fun decode(r: Reader, lock: Any, fb: Framebuffer, x: Int, y: Int, w: Int, h: Int) {
        if (w == 0 || h == 0) return
        val rowBytes = w * 4
        val rows = maxOf(1, (1 shl 16) / rowBytes)
        if (scratch.size < rows * rowBytes) scratch = ByteArray(rows * rowBytes)
        val px = fb.pixels
        var row = 0
        while (row < h) {
            val n = minOf(rows, h - row)
            r.readFully(scratch, 0, n * rowBytes)
            synchronized(lock) {
                var j = 0
                for (yy in row until row + n) {
                    var o = (y + yy) * fb.width + x
                    for (i in 0 until w) {
                        px[o++] = (scratch[j].toInt() and 0xff) or ((scratch[j + 1].toInt() and 0xff) shl 8) or
                            ((scratch[j + 2].toInt() and 0xff) shl 16) or OPAQUE
                        j += 4
                    }
                }
            }
            row += n
        }
    }
}

internal class HextileDecoder {
    private var rowBuf = IntArray(0)
    private val raw = ByteArray(16 * 4)

    fun decode(r: Reader, lock: Any, fb: Framebuffer, x: Int, y: Int, w: Int, h: Int) {
        if (w == 0 || h == 0) return
        if (rowBuf.size < w * 16) rowBuf = IntArray(w * 16)
        val buf = rowBuf
        var bg = OPAQUE
        var fg = OPAQUE
        var ty = 0
        while (ty < h) {
            val th = minOf(16, h - ty)
            var tx = 0
            while (tx < w) {
                val tw = minOf(16, w - tx)
                val sub = r.u8()
                if (sub and 1 != 0) {
                    for (row in 0 until th) {
                        r.readFully(raw, 0, tw * 4)
                        var o = row * w + tx
                        var j = 0
                        for (i in 0 until tw) {
                            buf[o++] = (raw[j].toInt() and 0xff) or ((raw[j + 1].toInt() and 0xff) shl 8) or
                                ((raw[j + 2].toInt() and 0xff) shl 16) or OPAQUE
                            j += 4
                        }
                    }
                } else {
                    if (sub and 2 != 0) bg = r.pixel()
                    if (sub and 4 != 0) fg = r.pixel()
                    for (row in 0 until th) java.util.Arrays.fill(buf, row * w + tx, row * w + tx + tw, bg)
                    if (sub and 8 != 0) {
                        val coloured = sub and 16 != 0
                        repeat(r.u8()) {
                            val c = if (coloured) r.pixel() else fg
                            val xy = r.u8()
                            val wh = r.u8()
                            val sx = xy shr 4
                            val sy = xy and 15
                            val sw = (wh shr 4) + 1
                            val sh = (wh and 15) + 1
                            if (sx + sw > tw || sy + sh > th) throw IOException("hextile subrect outside tile")
                            for (row in sy until sy + sh) {
                                val o = row * w + tx + sx
                                java.util.Arrays.fill(buf, o, o + sw, c)
                            }
                        }
                    }
                }
                tx += 16
            }
            synchronized(lock) {
                for (row in 0 until th) System.arraycopy(buf, row * w, fb.pixels, (y + ty + row) * fb.width + x, w)
            }
            ty += 16
        }
    }
}

/** ZRLE: one zlib stream persists across all rects of a connection. */
internal class ZrleDecoder {
    private val inf = Inflater()
    private val buf = ByteArray(1 shl 16)
    private var pos = 0
    private var lim = 0
    private val pal = IntArray(128)

    fun end() = inf.end()

    private fun u8(): Int {
        if (pos == lim) {
            pos = 0
            lim = try {
                inf.inflate(buf)
            } catch (e: DataFormatException) {
                throw IOException("bad ZRLE data: ${e.message}")
            }
            if (lim == 0) throw IOException("truncated ZRLE data")
        }
        return buf[pos++].toInt() and 0xff
    }

    /** CPIXEL: 3 bytes (B, G, R) for our 32bpp depth-24 format. */
    private fun cpixel(): Int = u8() or (u8() shl 8) or (u8() shl 16) or OPAQUE

    private fun runLength(limit: Int): Int {
        var len = 1
        do {
            val b = u8()
            len += b
            if (len > limit) throw IOException("ZRLE run exceeds tile")
        } while (b == 255)
        return len
    }

    fun decode(payload: ByteArray, lock: Any, fb: Framebuffer, x: Int, y: Int, w: Int, h: Int) {
        inf.setInput(payload, 0, payload.size)
        pos = 0; lim = 0
        val px = fb.pixels
        val stride = fb.width
        synchronized(lock) {
            var ty = 0
            while (ty < h) {
                val th = minOf(64, h - ty)
                var tx = 0
                while (tx < w) {
                    val tw = minOf(64, w - tx)
                    tile(px, (y + ty) * stride + x + tx, stride, tw, th)
                    tx += 64
                }
                ty += 64
            }
        }
    }

    private fun tile(px: IntArray, base: Int, stride: Int, tw: Int, th: Int) {
        val sub = u8()
        val total = tw * th
        when {
            sub == 0 -> for (row in 0 until th) {
                var o = base + row * stride
                for (i in 0 until tw) px[o++] = cpixel()
            }
            sub == 1 -> {
                val c = cpixel()
                for (row in 0 until th) java.util.Arrays.fill(px, base + row * stride, base + row * stride + tw, c)
            }
            sub in 2..16 -> {
                for (i in 0 until sub) pal[i] = cpixel()
                val bits = if (sub == 2) 1 else if (sub <= 4) 2 else 4
                val mask = (1 shl bits) - 1
                for (row in 0 until th) {
                    var o = base + row * stride
                    var cur = 0
                    var left = 0
                    for (i in 0 until tw) {
                        if (left == 0) { cur = u8(); left = 8 }
                        left -= bits
                        val idx = (cur shr left) and mask
                        if (idx >= sub) throw IOException("ZRLE palette index out of range")
                        px[o++] = pal[idx]
                    }
                }
            }
            sub == 128 -> {
                var done = 0
                while (done < total) {
                    val c = cpixel()
                    val n = runLength(total - done)
                    run(px, base, stride, tw, done, n, c)
                    done += n
                }
            }
            sub >= 130 -> {
                val size = sub - 128
                for (i in 0 until size) pal[i] = cpixel()
                var done = 0
                while (done < total) {
                    var idx = u8()
                    var n = 1
                    if (idx >= 128) { idx -= 128; n = runLength(total - done) }
                    if (idx >= size) throw IOException("ZRLE palette index out of range")
                    if (n > total - done) throw IOException("ZRLE run exceeds tile")
                    run(px, base, stride, tw, done, n, pal[idx])
                    done += n
                }
            }
            else -> throw IOException("invalid ZRLE subencoding $sub")
        }
    }

    private fun run(px: IntArray, base: Int, stride: Int, tw: Int, start: Int, n: Int, c: Int) {
        var row = start / tw
        var col = start - row * tw
        var o = base + row * stride + col
        var left = n
        while (left > 0) {
            val c1 = minOf(left, tw - col)
            java.util.Arrays.fill(px, o, o + c1, c)
            left -= c1
            row++; col = 0
            o = base + row * stride
        }
    }
}
