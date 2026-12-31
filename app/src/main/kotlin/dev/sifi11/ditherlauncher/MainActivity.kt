package dev.sifi11.ditherlauncher

import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import dev.sifi11.ditherlauncher.ui.DownloadTab
import dev.sifi11.ditherlauncher.ui.Navigator
import dev.sifi11.ditherlauncher.ui.Root
import dev.sifi11.ditherlauncher.ui.Route
import dev.sifi11.ditherlauncher.ui.Section
import dev.sifi11.ditherlauncher.ui.StartPage
import dev.sifi11.ditherlauncher.update.UpdateState

class MainActivity : ComponentActivity() {
    private val navigator = Navigator()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handle(intent, fresh = true)
        setContent {
            val wallpaper = DitherApp.instance.settings.wallpaper
            LaunchedEffect(wallpaper) { showWallpaper(wallpaper) }
            Root(DitherApp.instance, remember { navigator })
        }
    }

    override fun onStart() {
        super.onStart()
        DitherApp.instance.widgets.start()
    }

    // Android lets the launcher read the clipboard only while one of its windows has the focus.
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) DitherApp.instance.clipboard.check()
    }

    override fun onStop() {
        DitherApp.instance.widgets.stop()
        super.onStop()
    }

    // Android starts a widget's setup screen itself and only answers here, not through a result launcher.
    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (DitherApp.instance.widgets.onResult(this, requestCode, resultCode)) return
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
    }

    /** Puts the phone's wallpaper behind the window. Screens draw over it, except where the Home page lets it through. */
    private fun showWallpaper(on: Boolean) {
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER) else window.clearFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
        window.setBackgroundDrawable(ColorDrawable(if (on) Color.TRANSPARENT else getColor(R.color.icon_bg)))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent, fresh = false)
    }

    private fun handle(intent: Intent?, fresh: Boolean) {
        intent ?: return
        val app = DitherApp.instance
        when {
            intent.action == Intent.ACTION_SEND -> {
                val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
                val agent = app.sessions.current?.id
                if (agent == null) {
                    navigator.download(DownloadTab.Agents)
                    UiBus.send(UiEvent.Toast("Install an agent to hand things to"))
                } else {
                    navigator.push(Route.Task(app.runs.start(agent, text).id))
                }
            }
            // Dither Keyboard and Dither Island send people here to install their updates: Android's questions need a screen to appear over.
            intent.getStringExtra(EXTRA_ROUTE) in setOf("keyboard-update", "island-update") -> {
                navigator.settings(Section.About)
                val updater = if (intent.getStringExtra(EXTRA_ROUTE) == "island-update") app.updates.island else app.updates.keyboard
                // Not again when Android recreates this screen with the same intent.
                val update = updater.state.value
                if (update is UpdateState.ReadyToInstall || update == UpdateState.NeedsPermission) updater.install()
            }
            intent.getStringExtra(EXTRA_ROUTE) == "updates" -> navigator.settings(Section.About)
            intent.getStringExtra(EXTRA_ROUTE) == "settings" -> navigator.push(Route.Settings)
            intent.getStringExtra(EXTRA_ROUTE)?.startsWith("run:") == true ->
                navigator.push(Route.Task(intent.getStringExtra(EXTRA_ROUTE)!!.removePrefix("run:")))
            // Pressing Home while already home goes back to the start page.
            !fresh && intent.hasCategory(Intent.CATEGORY_HOME) -> navigator.tab(StartPage)
        }
    }

    companion object {
        const val EXTRA_ROUTE = "route"
    }
}
