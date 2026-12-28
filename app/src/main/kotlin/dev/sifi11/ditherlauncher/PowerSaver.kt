package dev.sifi11.ditherlauncher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat

/**
 * Whether Android's Battery Saver is on, as Compose state. While it is, the launcher trades polish for battery:
 * still indicators, a 60 Hz screen, fewer redraws, a slower Linux display and quicker pausing.
 */
class PowerSaver(private val context: Context) {
    private val power = context.getSystemService(PowerManager::class.java)

    var on by mutableStateOf(power.isPowerSaveMode)
        private set

    /** Calls [changed], on the main thread, each time Battery Saver goes on or off. */
    fun start(changed: () -> Unit) {
        fun read() {
            if (on == power.isPowerSaveMode) return
            on = power.isPowerSaveMode
            changed()
        }
        ContextCompat.registerReceiver(
            context,
            object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) = read()
            },
            IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        // It may have changed before anyone was listening.
        read()
    }
}
