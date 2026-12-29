package dev.sifi11.ditherlauncher

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import dev.sifi11.ditherlauncher.apps.AppEntry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Opens one Linux app for Dither Island, then goes away. Android only lets an app on screen open others,
 * and this is what puts the launcher on screen. Nothing shows of it.
 *
 * It isn't exported: only someone the launcher has given an [opening] can start it, and only for that app.
 */
class LinuxAppActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.data?.lastPathSegment
        // Android recreating this screen isn't the user asking again.
        if (id == null || savedInstanceState != null) return finish()
        val app = DitherApp.instance
        lifecycleScope.launch {
            // Read again, as the launcher may have been stopped since, or the app uninstalled.
            val entry = app.sharedLinuxApps()?.firstOrNull { it.id == id }
            if (entry != null) open(app, entry)
            finish()
        }
    }

    private suspend fun open(app: DitherApp, entry: AppEntry.Linux) {
        // The terminal and the shared display are pages of the launcher, which has to be there to turn to them.
        if (entry.terminal || !app.settings.linuxAppWindows) {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            UiBus.events.subscriptionCount.first { it > 0 }
        }
        app.openApp(entry)
    }

    companion object {
        /** Lets whoever holds it open [entry], and nothing else. */
        fun opening(context: Context, entry: AppEntry.Linux): PendingIntent = PendingIntent.getActivity(
            context, 0,
            Intent(context, LinuxAppActivity::class.java)
                // Tells one app's from another's: Android compares this, but not extras.
                .setData(Uri.Builder().scheme("dither-app").authority("linux").appendPath(entry.id).build())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}
