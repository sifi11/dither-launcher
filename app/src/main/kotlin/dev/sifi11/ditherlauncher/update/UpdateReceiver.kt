package dev.sifi11.ditherlauncher.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import dev.sifi11.ditherlauncher.DitherApp

/** Receives the PackageInstaller result of an update: asks the user to confirm when needed, reports failures. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = DitherApp.instance
        val repo = intent.getStringExtra(EXTRA_REPO)
        val updater = listOf(app.keyboardUpdater, app.islandUpdater).firstOrNull { it.target.repo == repo } ?: app.updater
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                confirm?.let { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
            PackageInstaller.STATUS_SUCCESS -> updater.installDone()
            else -> updater.installFailed(
                intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)?.let { "The install failed: $it" } ?: "The install failed (code $status).",
            )
        }
    }

    companion object {
        const val EXTRA_REPO = "repo"
    }
}
