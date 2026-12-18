package dev.sifi11.ditherlauncher

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/**
 * Keeps the app's process alive and unfrozen while Ubuntu is doing something: setup, agent tasks,
 * terminal sessions, the Linux display. Android freezes cached processes, which would stop proot
 * mid-command. The launcher asks for it through [Keepalive] and it stops itself when nothing needs it.
 */
class LinuxService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        val reasons = Keepalive.reasons.value
        if (reasons.isEmpty()) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        val started = runCatching {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification(this, reasons),
                if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0,
            )
        }
        if (started.isFailure) {
            // Android 12+ refuses a foreground service started from the background; DitherApp asks again when the launcher is next on screen.
            Log.w(TAG, "Couldn't go foreground", started.exceptionOrNull())
            stopSelf()
            return START_NOT_STICKY
        }
        running = true
        // A task must keep going with the screen off; a terminal or display left open needn't.
        val busy = Keepalive.busy.value
        if (busy && wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "dither:linux").apply { acquire(6 * 60 * 60 * 1000L) }
        } else if (!busy) {
            wakeLock?.release()
            wakeLock = null
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false
        wakeLock?.release()
        wakeLock = null
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "linux"
        private const val NOTIFICATION_ID = 1
        const val ACTION_STOP = "stop"
        private const val TAG = "LinuxService"

        /** True while the service is in the foreground, when it can be told about changes from the background too. */
        @Volatile private var running = false

        fun channel(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "Linux running", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Shown while Ubuntu is working: setup, agent tasks, terminals and the Linux display."
                    setShowBadge(false)
                },
            )
        }

        private fun notification(context: Context, reasons: List<String>): Notification {
            val open = PendingIntent.getActivity(
                context, 0,
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE,
            )
            return NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("Ubuntu is running")
                .setContentText(reasons.joinToString(" · "))
                .setOngoing(true)
                .setSilent(true)
                .setContentIntent(open)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .build()
        }

        /**
         * Starts, updates or stops the service to match [Keepalive]. This runs whenever something
         * starts or ends, often while another app is in front (a sign-in in the browser, say), and
         * Android 12+ throws if a background app starts a foreground service: that used to crash
         * the launcher and kill whatever was running. A running foreground service can still be
         * told about changes; one that couldn't start is started when the launcher is next visible.
         */
        fun update(context: Context) {
            val intent = Intent(context, LinuxService::class.java)
            runCatching {
                when {
                    Keepalive.reasons.value.isEmpty() -> if (running) context.startService(intent.setAction(ACTION_STOP))
                    running -> context.startService(intent)
                    else -> ContextCompat.startForegroundService(context, intent)
                }
            }.onFailure { Log.w(TAG, "Couldn't update the Linux service", it) }
        }
    }
}
