package dev.sifi11.ditherlauncher.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import design.dither.components.DitherSheet
import design.dither.components.ListRow
import design.dither.components.LoadingIndicator
import design.dither.components.PillButton
import design.dither.components.PillStyle
import design.dither.components.SectionHeader
import design.dither.dither.ditherScrollEdges
import design.dither.theme.Dither
import dev.sifi11.ditherlauncher.DitherApp
import dev.sifi11.ditherlauncher.apps.AiApp
import dev.sifi11.ditherlauncher.apps.AiCatalog
import dev.sifi11.ditherlauncher.apps.PackageStatus

@Composable
fun AiAppList(app: DitherApp) {
    var open by remember { mutableStateOf<AiApp?>(null) }
    val list = rememberLazyListState()
    LazyColumn(Modifier.fillMaxSize().ditherScrollEdges(list), list, contentPadding = PaddingValues(bottom = NavClearance + 16.dp)) {
        items(AiCatalog.all, key = { it.id }) { ai ->
            val status = app.aiApps.status(ai)
            ListRow(
                ai.name,
                supporting = when (status) {
                    is PackageStatus.Working -> "Working…"
                    is PackageStatus.Failed -> "Didn't finish: tap for details"
                    PackageStatus.Installed -> "${ai.vendor} · Installed in Ubuntu"
                    PackageStatus.Absent -> ai.summary
                },
                onClick = { open = ai },
                leading = { Mark(ai.id, ai.name, active = status == PackageStatus.Installed) },
                trailing = {
                    Box(Modifier.padding(end = 12.dp), contentAlignment = Alignment.Center) {
                        when (status) {
                            is PackageStatus.Working -> LoadingIndicator(size = 28.dp)
                            PackageStatus.Installed -> PillButton("Open", { app.aiApps.open(ai) }, compact = true, style = PillStyle.Secondary)
                            // Never installs straight away: the sheet recommends the Android app first.
                            else -> PillButton("Install", { open = ai }, compact = true, icon = Glyphs.Download)
                        }
                    }
                },
            )
        }
    }
    open?.let { ai -> AiAppSheet(app, ai) { open = null } }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AiAppSheet(app: DitherApp, ai: AiApp, onDismiss: () -> Unit) {
    val colors = Dither.colors
    val status = app.aiApps.status(ai)
    val onPhone = app.apps.android.firstOrNull { it.packageName == ai.phonePackage }
    DitherSheet(onDismiss) { close ->
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Row(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Mark(ai.id, ai.name, size = 52.dp, active = status == PackageStatus.Installed)
                Column(Modifier.padding(start = 14.dp).weight(1f)) {
                    Text(ai.name, style = Dither.type.headline, color = colors.text)
                    Text(ai.vendor, style = Dither.type.small, color = colors.textSecondary)
                }
            }
            Text(ai.summary, Modifier.padding(horizontal = 20.dp), style = Dither.type.body, color = colors.textSecondary)

            @Composable
            fun phoneButton(style: PillStyle) =
                if (onPhone != null) PillButton("Open the Android app", { close { app.openApp(onPhone) } }, style = style)
                else PillButton("Get the Android app", { close { app.openLink(ai.playUrl) } }, style = style, icon = Glyphs.Download)

            when (status) {
                is PackageStatus.Working -> {
                    LogBox(status.log, Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                }
                PackageStatus.Installed -> {
                    Buttons {
                        PillButton("Open", { close { app.aiApps.open(ai) } }, icon = if (ai.port == null) Glyphs.Terminal else null)
                        if (ai.pair != null && onPhone != null) PillButton("Connect phone app", { close { app.aiApps.connectPhone(ai) } }, style = PillStyle.Secondary)
                        else phoneButton(PillStyle.Secondary)
                    }
                    Buttons {
                        PillButton("Update", { app.aiApps.update(ai) }, style = PillStyle.Ghost, compact = true)
                        PillButton("Remove", { app.aiApps.uninstall(ai) }, style = PillStyle.Danger, compact = true)
                    }
                }
                else -> {
                    if (status is PackageStatus.Failed) LogBox(status.log, Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                    SectionHeader("The Android app is recommended")
                    Text(ai.phoneNote, Modifier.padding(horizontal = 20.dp), style = Dither.type.body, color = colors.textSecondary)
                    Buttons {
                        phoneButton(PillStyle.Primary)
                        PillButton(if (status is PackageStatus.Failed) "Try again in Ubuntu" else "Install in Ubuntu", { app.aiApps.install(ai) }, style = PillStyle.Secondary, enabled = app.linux.ready)
                    }
                    Text(
                        if (app.linux.ready) "Downloads about ${ai.downloadMb} MB into Ubuntu." else "Ubuntu has to be set up before it can be installed there.",
                        Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = Dither.type.small, color = colors.textTertiary,
                    )
                }
            }
            if (ai.pair == null && status == PackageStatus.Installed) {
                ListRow("Connect the Android app", supporting = "Its instructions for linking the copy in Ubuntu", onClick = { app.aiApps.connectPhone(ai) })
            }
            ListRow("Website", supporting = ai.homepage, onClick = { app.openLink(ai.homepage) })
            Spacer(Modifier.height(16.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Buttons(content: @Composable () -> Unit) {
    FlowRow(
        Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
    ) { content() }
}
