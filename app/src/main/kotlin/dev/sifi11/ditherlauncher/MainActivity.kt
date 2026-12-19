package dev.sifi11.ditherlauncher

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.remember
import dev.sifi11.ditherlauncher.ui.Navigator
import dev.sifi11.ditherlauncher.ui.Root
import dev.sifi11.ditherlauncher.ui.Route

class MainActivity : ComponentActivity() {
    private val navigator = Navigator()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handle(intent, fresh = true)
        setContent { Root(DitherApp.instance, remember { navigator }) }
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
                val agent = app.settings.defaultAgent.takeIf { app.agents.installed(it) } ?: app.agents.installedAgents.firstOrNull()?.id
                if (agent == null) {
                    navigator.tab(Route.Agents)
                    UiBus.send(UiEvent.Toast("Install an agent to hand things to"))
                } else {
                    navigator.push(Route.Task(app.runs.start(agent, text).id))
                }
            }
            intent.getStringExtra(EXTRA_ROUTE) == "settings" -> navigator.push(Route.Settings)
            intent.getStringExtra(EXTRA_ROUTE)?.startsWith("run:") == true ->
                navigator.push(Route.Task(intent.getStringExtra(EXTRA_ROUTE)!!.removePrefix("run:")))
            // Pressing Home while already home goes back to the top of the home screen.
            !fresh && intent.hasCategory(Intent.CATEGORY_HOME) -> navigator.tab(Route.Home)
        }
    }

    companion object {
        const val EXTRA_ROUTE = "route"
    }
}
