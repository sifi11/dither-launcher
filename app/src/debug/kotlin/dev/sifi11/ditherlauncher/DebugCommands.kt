package dev.sifi11.ditherlauncher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import dev.sifi11.ditherlauncher.linux.GuestUser
import java.io.File
import kotlinx.coroutines.launch

/**
 * Debug builds only: drives the app from adb, for testing on emulators and phones.
 *   adb shell am broadcast -n dev.sifi11.ditherlauncher.debug/dev.sifi11.ditherlauncher.DebugCommands \
 *       -a install | -a sh --es cmd 'uname -a' [--ez root true]
 * Output goes to logcat (tag DitherDebug) and to files/debug/<name>.log.
 */
class DebugCommands : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = DitherApp.instance
        val out = File(context.filesDir, "debug").apply { mkdirs() }
        val name = intent.getStringExtra("name") ?: "last"
        when (intent.action) {
            "install" -> app.linux.install()
            "configure" -> app.linux.configure()
            "sh" -> {
                val cmd = intent.getStringExtra("cmd") ?: return
                val user = if (intent.getBooleanExtra("root", false)) GuestUser.Root else GuestUser.Dither
                val log = File(out, "$name.log").apply { writeText("") }
                val pending = goAsync()
                pending.finish() // Long commands outlive the broadcast; the app scope keeps them.
                app.scope.launch {
                    Keepalive.hold("debug#$name")
                    val result = app.linux.guest.shell(cmd, user) { log.appendText(it) }
                    log.appendText("\n::exit ${result.code}\n")
                    Keepalive.release("debug#$name")
                    Log.i(TAG, "[$name] exit ${result.code}: ${result.output.takeLast(3000)}")
                }
            }
        }
    }

    private companion object {
        const val TAG = "DitherDebug"
    }
}
