package dev.sifi11.ditherlauncher

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import dev.sifi11.ditherlauncher.agents.AgentSpec
import dev.sifi11.ditherlauncher.agents.Run
import dev.sifi11.ditherlauncher.agents.Turn

object Notifier {
    private const val TASKS = "tasks"
    private const val AGENTS = "agents"
    private const val UPDATES = "updates"

    fun channels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(TASKS, "Finished tasks", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "When an agent finishes a task you gave it."
        })
        manager.createNotificationChannel(NotificationChannel(AGENTS, "From agents", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "Notifications agents send with `dither notify`."
        })
        manager.createNotificationChannel(NotificationChannel(UPDATES, "Updates", NotificationManager.IMPORTANCE_LOW).apply {
            description = "When a new version of Dither Launcher is available."
        })
    }

    fun taskFinished(context: Context, run: Run, spec: AgentSpec, turn: Turn) {
        if (DitherApp.instance.foreground) return
        val body = turn.output.lines().lastOrNull { it.isNotBlank() }?.take(200) ?: "Done"
        post(context, TASKS, run.id.hashCode(), if (turn.exit == 0) "${spec.name} finished" else "${spec.name} stopped", "${run.title}\n$body", "run:${run.id}")
    }

    fun fromAgent(context: Context, title: String, body: String, id: Int) = post(context, AGENTS, id, title, body, null)

    /** Tells the user a release is out, once per version. Tapping it opens Settings. */
    fun updateAvailable(context: Context, version: String) {
        val settings = DitherApp.instance.settings
        if (settings.notifiedUpdate == version) return
        settings.notifiedUpdate = version
        post(context, UPDATES, UPDATES.hashCode(), "Update available", "Dither Launcher $version is ready to download.", "settings")
    }

    private fun post(context: Context, channel: String, id: Int, title: String, body: String, route: String?) {
        if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val intent = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(MainActivity.EXTRA_ROUTE, route)
        val notification = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(body.lineSequence().first())
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(context, id, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .build()
        NotificationManagerCompat.from(context).notify(id, notification)
    }
}
