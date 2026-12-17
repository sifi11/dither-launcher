package dev.sifi11.ditherlauncher.linux

import android.system.ErrnoException
import android.system.Os
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream

/**
 * Unpacks a tar stream into [root]. Android ships no tar we can rely on, and SELinux forbids apps
 * from creating hard links, so those become copies. Ownership is ignored (proot fakes it) and
 * device nodes are skipped (proot binds the real /dev).
 */
class TarExtractor(private val root: File) {
    private val rootPath = root.canonicalPath
    private val block = ByteArray(BLOCK)
    private val buffer = ByteArray(64 * 1024)

    fun extract(input: InputStream, onEntry: (String) -> Unit = {}) {
        root.mkdirs()
        var longName: String? = null
        var longLink: String? = null
        // Directory modes are applied last, so a read-only directory can still be filled.
        val directoryModes = ArrayList<Pair<File, Int>>()

        while (readBlock(input)) {
            if (block.all { it == 0.toByte() }) break
            val size = number(124, 12)
            val type = block[156].toInt().toChar()
            when (type) {
                'L' -> { longName = text(input, size).trimEnd('\u0000'); continue }
                'K' -> { longLink = text(input, size).trimEnd('\u0000'); continue }
                'x' -> {
                    val pax = paxRecords(text(input, size))
                    pax["path"]?.let { longName = it }
                    pax["linkpath"]?.let { longLink = it }
                    continue
                }
                'g' -> { skip(input, padded(size)); continue }
            }
            val prefix = if (string(257, 5) == "ustar") string(345, 155) else ""
            val name = longName ?: string(0, 100).let { if (prefix.isEmpty()) it else "$prefix/$it" }
            val link = longLink ?: string(157, 100)
            longName = null
            longLink = null
            val mode = number(100, 8).toInt() and 0xFFF
            val target = resolve(name)
            if (target == null) {
                skip(input, padded(size))
                continue
            }
            onEntry(name)
            when (type) {
                '5' -> {
                    target.mkdirs()
                    directoryModes += target to mode
                }
                '2' -> {
                    target.parentFile?.mkdirs()
                    target.delete()
                    Os.symlink(link, target.path)
                }
                '1' -> {
                    val source = resolve(link) ?: throw IOException("Link outside the archive: $link")
                    target.parentFile?.mkdirs()
                    target.delete()
                    source.copyTo(target)
                    chmod(target, mode)
                }
                '0', '\u0000', '7' -> {
                    target.parentFile?.mkdirs()
                    target.delete()
                    FileOutputStream(target).use { copy(input, it, size) }
                    skip(input, padded(size) - size)
                    chmod(target, mode)
                }
                else -> skip(input, padded(size))
            }
        }
        // The owner is always our own app, and must be able to enter and change every directory.
        directoryModes.asReversed().forEach { (dir, mode) -> chmod(dir, mode or 0x1C0) }
    }

    /** The file for an entry, or null for the root itself. Refuses to leave [root], also through symlinks. */
    private fun resolve(name: String): File? {
        val clean = name.trim('/').removePrefix("./").trim('/')
        if (clean.isEmpty() || clean == ".") return null
        if (clean.split('/').any { it == ".." }) throw IOException("Unsafe path in archive: $name")
        val file = File(root, clean)
        val parent = file.parentFile!!.canonicalPath
        if (parent != rootPath && !parent.startsWith("$rootPath/")) throw IOException("Unsafe path in archive: $name")
        return file
    }

    private fun chmod(file: File, mode: Int) {
        try {
            Os.chmod(file.path, mode)
        } catch (_: ErrnoException) {
            // Set-id bits can be refused; the plain permissions are what matters.
            Os.chmod(file.path, mode and 0x1FF)
        }
    }

    private fun readBlock(input: InputStream): Boolean {
        var read = 0
        while (read < BLOCK) {
            val n = input.read(block, read, BLOCK - read)
            if (n < 0) {
                if (read == 0) return false
                throw EOFException("Archive ends early")
            }
            read += n
        }
        return true
    }

    private fun copy(input: InputStream, out: FileOutputStream, size: Long) {
        var left = size
        while (left > 0) {
            val n = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
            if (n < 0) throw EOFException("Archive ends early")
            out.write(buffer, 0, n)
            left -= n
        }
    }

    private fun skip(input: InputStream, count: Long) {
        var left = count
        while (left > 0) {
            val n = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
            if (n < 0) throw EOFException("Archive ends early")
            left -= n
        }
    }

    private fun text(input: InputStream, size: Long): String {
        if (size > 1 shl 20) throw IOException("Oversized header in archive")
        val bytes = ByteArray(size.toInt())
        var read = 0
        while (read < bytes.size) {
            val n = input.read(bytes, read, bytes.size - read)
            if (n < 0) throw EOFException("Archive ends early")
            read += n
        }
        skip(input, padded(size) - size)
        return String(bytes, Charsets.UTF_8)
    }

    private fun padded(size: Long) = (size + BLOCK - 1) / BLOCK * BLOCK

    private fun string(offset: Int, length: Int): String {
        var end = offset
        while (end < offset + length && block[end] != 0.toByte()) end++
        return String(block, offset, end - offset, Charsets.UTF_8)
    }

    private fun number(offset: Int, length: Int): Long {
        if (block[offset].toInt() and 0x80 != 0) {
            var value = (block[offset].toLong() and 0x7F)
            for (i in offset + 1 until offset + length) value = (value shl 8) or (block[i].toLong() and 0xFF)
            return value
        }
        return string(offset, length).trim().ifEmpty { "0" }.toLong(8)
    }

    companion object {
        private const val BLOCK = 512

        /** Pax extended header: records of "<length> <key>=<value>\n". Length counts bytes. */
        internal fun paxRecords(text: String): Map<String, String> {
            val bytes = text.toByteArray(Charsets.UTF_8)
            val out = HashMap<String, String>()
            var at = 0
            while (at < bytes.size) {
                val space = (at until bytes.size).firstOrNull { bytes[it] == ' '.code.toByte() } ?: break
                val length = String(bytes, at, space - at).toIntOrNull() ?: break
                if (length <= space - at + 1 || at + length > bytes.size) break
                val record = String(bytes, space + 1, at + length - space - 2, Charsets.UTF_8)
                val eq = record.indexOf('=')
                if (eq > 0) out[record.substring(0, eq)] = record.substring(eq + 1)
                at += length
            }
            return out
        }
    }
}
