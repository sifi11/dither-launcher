package dev.sifi11.ditherlauncher.linux

import android.system.Os
import android.system.OsConstants
import android.util.Log
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class GuestResult(val code: Int, val output: String) {
    val ok get() = code == 0
}

/** Runs a command in Ubuntu to completion. [Guest] does it through proot; tests stand in for it. */
interface GuestRunner {
    /**
     * Passes on output as it arrives, off the caller's thread, and returns the last [keep] characters
     * or so of it. Cancelling the coroutine stops the command and everything it started.
     */
    suspend fun run(
        command: List<String>,
        user: GuestUser = GuestUser.Dither,
        cwd: String = user.home,
        env: Map<String, String> = emptyMap(),
        keep: Int = 256 * 1024,
        onText: (String) -> Unit = {},
    ): GuestResult
}

/** Runs commands in Ubuntu without a terminal. */
class Guest(val paths: GuestPaths, val proot: Proot) : GuestRunner {
    fun start(
        command: List<String>,
        user: GuestUser = GuestUser.Dither,
        cwd: String = user.home,
        env: Map<String, String> = emptyMap(),
        /** Keep the process's stdin open for the caller to write to; otherwise it reads as empty. */
        input: Boolean = false,
    ): Process {
        val launch = proot.launch(command, user, cwd, env)
        return ProcessBuilder(launch.argv)
            .directory(paths.base)
            .redirectErrorStream(true)
            .apply {
                environment().clear()
                environment().putAll(launch.env)
            }
            .start()
            .also { if (!input) it.outputStream.close() }
    }

    override suspend fun run(
        command: List<String>,
        user: GuestUser,
        cwd: String,
        env: Map<String, String>,
        keep: Int,
        onText: (String) -> Unit,
    ): GuestResult = withContext(Dispatchers.IO) {
        val process = start(command, user, cwd, env)
        coroutineScope {
            var finished = false
            // Reading below blocks this thread, so a sibling watches for cancellation and kills the process.
            val watcher = launch {
                try {
                    awaitCancellation()
                } finally {
                    if (!finished) stop(process)
                }
            }
            val kept = StringBuilder()
            try {
                val reader = process.inputStream.reader()
                val chars = CharArray(8192)
                while (true) {
                    val n = reader.read(chars)
                    if (n < 0) break
                    if (coroutineContext.job.isCancelled) continue // proot's own last words, as it's stopped
                    val text = String(chars, 0, n)
                    kept.append(text)
                    if (kept.length > keep * 2) kept.delete(0, kept.length - keep)
                    onText(text)
                }
            } catch (e: IOException) {
                // The pipe closes under us when the process is killed.
                if (coroutineContext.job.isCancelled) throw CancellationException("Stopped", e)
            }
            val code = process.waitFor()
            finished = true
            watcher.cancel()
            GuestResult(code, kept.toString())
        }
    }

    suspend fun shell(
        script: String,
        user: GuestUser = GuestUser.Dither,
        cwd: String = user.home,
        env: Map<String, String> = emptyMap(),
        onText: (String) -> Unit = {},
    ): GuestResult = run(listOf("/bin/bash", "-c", script), user, cwd, env, onText = onText)

    /**
     * Stops a proot and everything running in it. proot ignores SIGTERM, and SIGKILL gives it no
     * chance to take its programs along: they carry on without it, and a shell among them spins at
     * full speed for good, because waiting for a child fails without proot. On SIGABRT proot kills
     * them all and exits. (SIGQUIT would do too, but Android starts our processes with it blocked.)
     */
    fun stop(process: Process) {
        val pid = pidOf(process)
        // A proot paused with the screen off ([Freezer]) would only see SIGABRT once continued.
        if (pid != null) runCatching { Os.kill(pid, OsConstants.SIGCONT) }
        if (pid == null || runCatching { Os.kill(pid, OsConstants.SIGABRT) }.isFailure) {
            if (process.isAlive) Log.w("DitherGuest", "Couldn't ask proot to stop; killing it")
            process.destroyForcibly()
            return
        }
        thread(name = "proot-stop", isDaemon = true) {
            if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroyForcibly()
        }
    }

    fun file(guestPath: String): File = paths.host(guestPath)
}

/** Process.pid() isn't in every Android we run on, but they all name the pid in toString(). */
internal fun pidOf(process: Process): Int? = if (process.isAlive) pidIn(process.toString()) else null

internal fun pidIn(description: String): Int? =
    Regex("""\bpid=(\d+)""").find(description)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 1 }

private val ansi = Regex("\u001B(?:\\[[0-9;?<=>:]*[ -/]*[@-~]|\\][^\u0007\u001B]*(?:\u0007|\u001B\\\\)|[()][A-Z0-9]|[@-Z\\\\-_=>])")

/** Terminal output as plain text: no escape sequences, and progress lines collapsed to their last state. */
fun plainText(raw: String): String =
    raw.replace(ansi, "").replace("\r\n", "\n").lineSequence().joinToString("\n") { it.trimEnd('\r').substringAfterLast('\r') }
