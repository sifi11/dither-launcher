package dev.sifi11.ditherlauncher.linux

import android.system.Os
import android.system.OsConstants
import java.io.File

/** Looks at Ubuntu's files from Android, following guest symlinks the way the guest would. */
class GuestFs(private val paths: GuestPaths) {
    /** The host file for [guestPath] with every symlink resolved inside the guest, or null if it doesn't exist. */
    fun resolve(guestPath: String, depth: Int = 0): File? {
        if (depth > 16) return null
        val parts = guestPath.split('/').filter { it.isNotEmpty() && it != "." }
        var current = ""
        for ((i, part) in parts.withIndex()) {
            if (part == "..") {
                current = current.substringBeforeLast('/', "")
                continue
            }
            val next = "$current/$part"
            val host = paths.host(next)
            val stat = runCatching { Os.lstat(host.path) }.getOrNull() ?: return null
            current = if (OsConstants.S_ISLNK(stat.st_mode)) {
                val target = paths.guestTarget(Os.readlink(host.path))
                val absolute = if (target.startsWith("/")) target else "$current/$target"
                val rest = parts.drop(i + 1).joinToString("/")
                return resolve(if (rest.isEmpty()) absolute else "$absolute/$rest", depth + 1)
            } else next
        }
        return paths.host(current)
    }

    fun exists(guestPath: String) = resolve(guestPath) != null

    /** Like `command -v` for the dither user, without starting Linux. */
    fun which(bin: String): String? {
        val home = GuestUser.Dither.home
        return listOf("$home/.local/bin", "/usr/local/bin", "/usr/bin", "/bin")
            .map { "$it/$bin" }
            .firstOrNull { path -> resolve(path)?.let { it.isFile && it.canExecute() } == true }
    }

    fun readText(guestPath: String): String? = resolve(guestPath)?.takeIf { it.isFile }?.readText()
}
