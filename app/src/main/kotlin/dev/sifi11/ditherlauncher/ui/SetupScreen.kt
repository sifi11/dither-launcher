package dev.sifi11.ditherlauncher.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import design.dither.components.DitherChip
import design.dither.components.Overline
import design.dither.components.PillButton
import design.dither.components.PillStyle
import design.dither.components.SegmentedTabs
import design.dither.dither.DitherIllustration
import design.dither.dither.DitherProgressBar
import design.dither.dither.Illustration
import design.dither.theme.Dither
import dev.sifi11.ditherlauncher.DitherApp
import dev.sifi11.ditherlauncher.linux.LinuxState

/** First run: what this is, how agents should behave, which to install, then Ubuntu's setup. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SetupScreen(app: DitherApp) {
    val state by app.linux.state.collectAsState()
    val log by app.linux.log.collectAsState()
    val colors = Dither.colors
    val picked = remember { mutableStateListOf("claude") }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

    Column(
        Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(24.dp),
    ) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { DitherIllustration(Illustration.Stack, size = 120.dp) }
        Spacer(Modifier.height(16.dp))
        Text("Dither Launcher", style = Dither.type.display, color = colors.text)
        Text(
            "A home screen run by agents. Ubuntu lives inside it, with a terminal, Linux apps, and coding agents you can hand any task to.",
            style = Dither.type.body, color = colors.textSecondary,
        )
        Spacer(Modifier.height(24.dp))
        when (val s = state) {
            LinuxState.Missing -> {
                Overline("When an agent works")
                Spacer(Modifier.height(8.dp))
                SegmentedTabs(listOf("Act on its own", "Only read and answer"), if (app.settings.autoApprove) 0 else 1, { app.settings.autoApprove = it == 0 }, inset = 0.dp)
                Text(
                    if (app.settings.autoApprove) "Agents edit files and run commands without asking, inside Ubuntu only. Your phone's own files stay out of reach."
                    else "Agents answer and plan, but don't change anything unless you open them in a terminal.",
                    Modifier.padding(top = 6.dp), style = Dither.type.small, color = colors.textTertiary,
                )
                Spacer(Modifier.height(20.dp))
                Overline("Agents to install")
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    app.agents.catalog.forEach { spec ->
                        DitherChip(spec.name, spec.id in picked, { if (spec.id in picked) picked.remove(spec.id) else picked.add(spec.id) })
                    }
                }
                Text("You can add or remove agents any time from the Agents tab. Each needs its own sign-in.", Modifier.padding(top = 6.dp), style = Dither.type.small, color = colors.textTertiary)
                Spacer(Modifier.height(28.dp))
                PillButton("Set up Ubuntu", {
                    if (Build.VERSION.SDK_INT >= 33) notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                    app.settings.pendingAgents = picked.joinToString("\n")
                    if (picked.isNotEmpty()) app.settings.defaultAgent = picked.first()
                    app.linux.install()
                }, Modifier.widthIn(min = 200.dp), icon = Glyphs.Download)
                Text("Downloads about 700 MB over a few minutes, and uses about 3 GB.", Modifier.padding(top = 8.dp), style = Dither.type.small, color = colors.textTertiary)
            }
            is LinuxState.Working, LinuxState.Ready -> {
                val working = s as? LinuxState.Working
                Overline(working?.step ?: "Ready")
                Spacer(Modifier.height(10.dp))
                DitherProgressBar({ working?.fraction ?: 1f }, Modifier.fillMaxWidth(), indeterminate = working != null && working.fraction == null)
                if (working != null && working.detail.isNotEmpty()) {
                    Text(working.detail, Modifier.padding(top = 6.dp), style = Dither.type.mono, color = colors.textTertiary, maxLines = 1)
                }
                Spacer(Modifier.height(16.dp))
                if (log.isNotBlank()) LogBox(dev.sifi11.ditherlauncher.linux.plainText(log))
                Spacer(Modifier.height(20.dp))
                PillButton(if (s == LinuxState.Ready) "Go to the home screen" else "Use the launcher meanwhile", { app.settings.onboarded = true }, style = if (s == LinuxState.Ready) PillStyle.Primary else PillStyle.Secondary)
            }
            is LinuxState.Failed -> {
                Text("${s.step} didn't finish", style = Dither.type.title, color = colors.text)
                Text(s.message, style = Dither.type.body, color = colors.textSecondary)
                Spacer(Modifier.height(12.dp))
                if (log.isNotBlank()) LogBox(dev.sifi11.ditherlauncher.linux.plainText(log))
                Spacer(Modifier.height(16.dp))
                PillButton("Try again", { app.linux.install() })
                Spacer(Modifier.height(8.dp))
                PillButton("Skip for now", { app.settings.onboarded = true }, style = PillStyle.Ghost)
            }
        }
    }
}
