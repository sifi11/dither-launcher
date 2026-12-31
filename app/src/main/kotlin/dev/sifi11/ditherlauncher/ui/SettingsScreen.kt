package dev.sifi11.ditherlauncher.ui

import android.app.role.RoleManager
import android.content.Intent
import android.net.Uri
import android.os.StatFs
import android.provider.Settings as AndroidSettings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import design.dither.components.DitherChip
import design.dither.components.DitherDialog
import design.dither.components.DitherSheet
import design.dither.components.DitherSwitch
import design.dither.components.ListRow
import design.dither.components.PillButton
import design.dither.components.PillStyle
import design.dither.components.ScreenHeader
import design.dither.components.SectionHeader
import design.dither.components.SegmentedTabs
import design.dither.dither.ditherScrollEdges
import design.dither.theme.Dither
import design.dither.theme.DitherPalette
import design.dither.theme.ThemeMode
import design.dither.theme.isBright
import design.dither.theme.label
import dev.sifi11.ditherlauncher.BuildConfig
import dev.sifi11.ditherlauncher.DitherApp
import dev.sifi11.ditherlauncher.UiBus
import dev.sifi11.ditherlauncher.UiEvent
import dev.sifi11.ditherlauncher.linux.LinuxState
import dev.sifi11.ditherlauncher.update.UpdateState
import dev.sifi11.ditherlauncher.update.Updater
import kotlinx.coroutines.launch

private val modes = listOf("Auto" to ThemeMode.SYSTEM, "Light" to ThemeMode.LIGHT, "Soft" to ThemeMode.SOFT, "White" to ThemeMode.WHITE, "Dark" to ThemeMode.DARK, "Black" to ThemeMode.BLACK)

/** The big entries in Settings, each a page of its own. */
enum class Section(val title: String) {
    Appearance("Appearance"),
    HomeAndAgents("Home and Agents"),
    Agents("Agents"),
    Linux("Linux"),
    About("Updates and about"),
}

@Composable
fun SettingsScreen(app: DitherApp, navigator: Navigator) {
    SettingsList("Settings", navigator, large = true) {
        items(Section.entries) { section ->
            ListRow(section.title, supporting = summary(app, section), onClick = { navigator.push(Route.SettingsSection(section)) }, trailing = {
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, Modifier.padding(end = 12.dp), tint = Dither.colors.textTertiary)
            })
        }
        item { ListRow("Android settings", supporting = "Wi-Fi, sound, battery and the rest of the phone", onClick = { app.apps.openSystemSettings() }) }
    }
}

/** What a section is set to, in a line under its name. */
@Composable
private fun summary(app: DitherApp, section: Section): String {
    val s = app.settings
    return when (section) {
        Section.Appearance -> "${s.paletteValue.label} · ${modes.first { it.second == s.modeValue }.first}"
        Section.HomeAndAgents -> "${app.page.columns} × ${app.page.rows} apps" + if (s.wallpaper) " · Wallpaper" else ""
        Section.Agents -> "${app.agents.installedAgents.size} installed" + if (s.autoApprove) " · Act without asking" else ""
        Section.Linux -> "Ubuntu · ${linuxStatus(app)}"
        Section.About -> {
            val waiting = app.updates.installed.filter { updater ->
                val state by updater.state.collectAsState()
                state is UpdateState.Available || state is UpdateState.ReadyToInstall || state is UpdateState.NeedsPermission
            }
            if (waiting.isEmpty()) "Version ${BuildConfig.VERSION_NAME}" else "Update for ${waiting.joinToString { it.target.name }}"
        }
    }
}

@Composable
private fun linuxStatus(app: DitherApp): String {
    val state by app.linux.state.collectAsState()
    return when (val now = state) {
        LinuxState.Ready -> "Ready"
        is LinuxState.Working -> now.step
        is LinuxState.Failed -> "${now.step} failed"
        LinuxState.Missing -> "Not installed"
    }
}

@Composable
private fun SettingsList(title: String, navigator: Navigator, large: Boolean = false, content: LazyListScope.() -> Unit) {
    val list = rememberLazyListState()
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        ScreenHeader(title, onBack = { navigator.back() }, large = large)
        LazyColumn(Modifier.fillMaxSize().ditherScrollEdges(list), list, contentPadding = PaddingValues(bottom = 48.dp), content = content)
    }
}

@Composable
fun SettingsSectionScreen(app: DitherApp, navigator: Navigator, section: Section) {
    when (section) {
        Section.Appearance -> AppearanceSettings(app, navigator)
        Section.HomeAndAgents -> HomeAndAgentsSettings(app, navigator)
        Section.Agents -> AgentSettings(app, navigator)
        Section.Linux -> LinuxSettings(app, navigator)
        Section.About -> AboutSettings(app, navigator)
    }
}

@Composable
private fun AppearanceSettings(app: DitherApp, navigator: Navigator) {
    val s = app.settings
    SettingsList(Section.Appearance.title, navigator) {
        item { SectionHeader("Palette") }
        for (bright in listOf(false, true)) item {
            Text(if (bright) "BRIGHT" else "QUIET", Modifier.padding(horizontal = 20.dp, vertical = 8.dp), color = Dither.colors.textTertiary, style = Dither.type.overline)
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DitherPalette.entries.filter { it.isBright == bright }.forEach { p -> DitherChip(p.label, s.paletteValue == p, { s.palette = p.name }) }
            }
        }

        item { SectionHeader("Mode") }
        item { SegmentedTabs(modes.map { it.first }, modes.indexOfFirst { it.second == s.modeValue }.coerceAtLeast(0), { s.mode = modes[it].second.name }) }

        item { SectionHeader("Dither") }
        item { Toggle("Dithering", "The pixel layer: fades, backdrops and edges in Bayer dots", s.dither > 0f) { s.dither = if (it) 1f else 0f } }
        item { Toggle("Dithered icons", "Draw app icons in one color through the dither matrix", s.ditheredIcons) { s.ditheredIcons = it } }
    }
}

@Composable
private fun HomeAndAgentsSettings(app: DitherApp, navigator: Navigator) {
    val s = app.settings
    val context = LocalContext.current
    SettingsList(Section.HomeAndAgents.title, navigator) {
        item { SectionHeader("Agents page") }
        item { Toggle("Clock", null, s.showClock) { s.showClock = it } }
        item {
            Toggle("Usage", "The agent's 5-hour and weekly limits, or what it has spent on an API key", s.showUsage) {
                s.showUsage = it
                app.refreshUsage()
            }
        }

        item { SectionHeader("Home") }
        item { PageGridSettings(app) }
        item { WallpaperSettings(app) }

        item { SectionHeader("Phone") }
        item {
            ListRow("Make Dither your home screen", onClick = {
                val roles = context.getSystemService(RoleManager::class.java)
                val intent = if (roles.isRoleAvailable(RoleManager.ROLE_HOME) && !roles.isRoleHeld(RoleManager.ROLE_HOME)) roles.createRequestRoleIntent(RoleManager.ROLE_HOME)
                else Intent(AndroidSettings.ACTION_HOME_SETTINGS)
                runCatching { (context as android.app.Activity).startActivityForResult(intent, 1) }
            })
        }
    }
}

@Composable
private fun AgentSettings(app: DitherApp, navigator: Navigator) {
    val s = app.settings
    var keys by remember { mutableStateOf(false) }
    SettingsList(Section.Agents.title, navigator) {
        item {
            Toggle("Act without asking", "Tasks edit files and run commands in Ubuntu on their own. They can't reach the phone's own files.", s.autoApprove) { s.autoApprove = it }
        }
        item {
            Toggle("Let agents control the launcher", "Through `dither`: open apps and links, notify, add cards, change the theme", s.bridgeControl) { s.bridgeControl = it }
        }
        item { ListRow("Keys and environment", supporting = "API keys and variables every agent and shell gets", onClick = { keys = true }) }
        item { ListRow("Manage agents", supporting = "${app.agents.installedAgents.size} installed", onClick = { navigator.download(DownloadTab.Agents) }) }
    }
    if (keys) KeysSheet(app) { keys = false }
}

@Composable
private fun LinuxSettings(app: DitherApp, navigator: Navigator) {
    val s = app.settings
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var erase by remember { mutableStateOf(false) }
    SettingsList(Section.Linux.title, navigator) {
        item { SectionHeader("Ubuntu") }
        item {
            val free = StatFs(context.filesDir.path).availableBytes shr 30
            ListRow("Ubuntu 24.04 LTS", supporting = linuxStatus(app) + if (app.linux.ready) " · $free GB free on the phone" else "")
        }
        item {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton("Repair", { app.linux.repair() }, style = PillStyle.Secondary, compact = true, enabled = app.linux.state.value !is LinuxState.Working)
                PillButton("Erase Ubuntu", { erase = true }, style = PillStyle.Danger, compact = true)
            }
        }
        item {
            ListRow(
                "Update Linux packages",
                supporting = if (app.linux.ready) "Runs sudo apt update and full-upgrade in a terminal, as you" else "Available once Ubuntu is ready",
                onClick = {
                    if (!app.linux.ready) return@ListRow
                    app.terminals.showScript("sudo apt-get update && sudo apt-get full-upgrade; echo; read -rp 'Press Enter to close' _", "Update Linux")
                },
            )
        }

        item { SectionHeader("Apps and display") }
        item {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
                Text("Linux display scale", style = Dither.type.bodyStrong, color = Dither.colors.text)
                Text("Phone pixels per Linux pixel. Bigger is easier to tap.", style = Dither.type.small, color = Dither.colors.textSecondary)
            }
        }
        item {
            Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(1f, 1.5f, 2f, 2.5f, 3f).forEach { v -> DitherChip("${v}×".replace(".0×", "×"), s.displayScale == v, { s.displayScale = v }) }
            }
        }
        item { Toggle("Trackpad mode", "Drag to move a cursor instead of touching directly", s.displayTrackpad) { s.displayTrackpad = it } }
        item { Toggle("Linux apps in their own windows", "Each Linux app opens as its own app, with a card in Recents. Off: they share the Linux display.", s.linuxAppWindows) { s.linuxAppWindows = it } }
        item {
            Toggle("Sync clipboard", "Copy on Android and paste in Linux, or the other way round. Every Linux program can read what you copy, except passwords marked as sensitive.", s.clipboardSync) {
                s.clipboardSync = it
                app.clipboard.switched()
            }
        }

        item { SectionHeader("In the background") }
        item {
            Toggle("Pause while the screen is off", "Always on during Battery Saver", s.pauseWhenScreenOff) {
                s.pauseWhenScreenOff = it
                app.freezer.update()
            }
        }
        item {
            ListRow(
                "Keep Linux running in the background",
                supporting = "Android 12+ may stop long tasks. Allow unrestricted battery use for the launcher.",
                onClick = {
                    runCatching {
                        context.startActivity(Intent(AndroidSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}")))
                    }
                },
            )
        }
    }
    if (erase) {
        DitherDialog({ erase = false }, "Erase Ubuntu?", buttons = {
            PillButton("Cancel", { erase = false }, Modifier.weight(1f), style = PillStyle.Secondary)
            PillButton("Erase", {
                erase = false
                app.display.stop()
                app.terminals.tabs.toList().forEach { app.terminals.close(it) }
                scope.launch { app.linux.erase() }
            }, Modifier.weight(1f), style = PillStyle.Danger)
        }) {
            Text("Everything in it goes: agents, their sign-ins, task folders and Linux apps. Your Android apps are untouched.", style = Dither.type.body, color = Dither.colors.textSecondary)
        }
    }
}

@Composable
private fun AboutSettings(app: DitherApp, navigator: Navigator) {
    val s = app.settings
    val context = LocalContext.current
    var licenses by remember { mutableStateOf(false) }
    SettingsList(Section.About.title, navigator) {
        item { SectionHeader("Updates") }
        app.updates.installed.forEach { updater -> item { UpdateRow(updater) } }
        item { Toggle("Check for updates automatically", null, s.checkUpdates) { s.checkUpdates = it } }

        item { SectionHeader("About") }
        item { ListRow("Dither Launcher ${BuildConfig.VERSION_NAME}", supporting = "Built with the Dither design system", onClick = { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/sifi11/dither-launcher"))) }) }
        item { ListRow("Open-source licenses", onClick = { licenses = true }) }
    }
    if (licenses) {
        DitherSheet({ licenses = false }) {
            Text("Licenses", Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = Dither.type.headline)
            LogBox(context.assets.open("NOTICE.md").bufferedReader().readText(), Modifier.padding(16.dp).heightIn(max = 480.dp))
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun UpdateRow(updater: Updater) {
    val update by updater.state.collectAsState()
    val u = update
    Column {
        ListRow("${updater.target.name} ${updater.installed.orEmpty()}", supporting = updateStatus(u))
        Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when (u) {
                UpdateState.Idle, UpdateState.UpToDate -> PillButton("Check for updates", { updater.check(force = true) }, compact = true)
                UpdateState.Checking -> PillButton("Checking…", {}, compact = true, enabled = false)
                is UpdateState.Available -> PillButton("Download and install ${u.version} (${formatSize(u.size)})", { updater.downloadAndInstall() }, compact = true)
                is UpdateState.Downloading -> PillButton("Downloading ${(u.fraction * 100).toInt()}%", {}, compact = true, enabled = false)
                is UpdateState.ReadyToInstall, is UpdateState.NeedsPermission -> PillButton("Install", { updater.install() }, compact = true)
                UpdateState.Installing -> PillButton("Installing…", {}, compact = true, enabled = false)
                is UpdateState.Failed -> PillButton("Try again", { updater.check(force = true) }, compact = true)
            }
            if (u is UpdateState.Available && u.notes.isNotBlank()) {
                Text(u.notes.trim().lines().take(12).joinToString("\n"), style = Dither.type.small, color = Dither.colors.textSecondary)
            }
        }
    }
}

private fun updateStatus(u: UpdateState) = when (u) {
    UpdateState.Idle -> "Not checked yet"
    UpdateState.Checking -> "Checking…"
    UpdateState.UpToDate -> "You're up to date"
    is UpdateState.Available -> "${u.version} is available"
    is UpdateState.Downloading -> "Downloading ${u.version}…"
    is UpdateState.ReadyToInstall -> "${u.version} is ready to install"
    is UpdateState.NeedsPermission -> "Allow installs from Dither in the screen that opened, then come back here to carry on."
    UpdateState.Installing -> "Installing…"
    is UpdateState.Failed -> u.message
}

private fun formatSize(bytes: Long) = if (bytes <= 0) "unknown size" else "%.1f MB".format(bytes / 1048576.0)

/** The wallpaper behind the Home page: on or off, which one, and how much of the theme goes over it. */
@Composable
fun WallpaperSettings(app: DitherApp) {
    val s = app.settings
    val context = LocalContext.current
    Column {
        Toggle("Wallpaper on Home", "Show the phone's wallpaper behind your apps and widgets", s.wallpaper) { s.wallpaper = it }
        ListRow("Choose wallpaper", supporting = "Photos, live wallpapers and whatever else your phone offers", onClick = {
            runCatching { context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SET_WALLPAPER), "Choose wallpaper")) }
                .onSuccess { s.wallpaper = true }
                .onFailure { UiBus.send(UiEvent.Toast("No app here can set a wallpaper")) }
        })
        if (s.wallpaper) {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("No tint" to 0f, "Light tint" to 0.25f, "Medium" to 0.5f, "Strong" to 0.75f).forEach { (name, tint) ->
                    DitherChip(name, s.wallpaperTint == tint, { s.wallpaperTint = tint })
                }
            }
        }
    }
}

@Composable
private fun Toggle(title: String, supporting: String?, value: Boolean, onChange: (Boolean) -> Unit) {
    ListRow(title, supporting = supporting, onClick = { onChange(!value) }, trailing = { DitherSwitch(value, null, Modifier.padding(end = 12.dp)) })
}

@Composable
private fun KeysSheet(app: DitherApp, onDismiss: () -> Unit) {
    val file = app.linux.paths.host("/home/dither/.config/dither/env")
    var text by remember { mutableStateOf(runCatching { file.readText() }.getOrDefault("")) }
    val colors = Dither.colors
    DitherSheet(onDismiss) { close ->
        Column(Modifier.imePadding()) {
            Text("Keys and environment", Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = Dither.type.headline)
            Text(
                "One KEY=value per line, like ANTHROPIC_API_KEY=… or OPENAI_API_KEY=…. Stored only inside Ubuntu on this phone, readable by the launcher alone.",
                Modifier.padding(horizontal = 20.dp), style = Dither.type.small, color = colors.textSecondary,
            )
            BasicTextField(
                text, { text = it },
                Modifier.padding(16.dp).fillMaxWidth().heightIn(min = 160.dp).clip(RoundedCornerShape(14.dp)).background(colors.surface)
                    .border(1.dp, colors.hairline, RoundedCornerShape(14.dp)).padding(12.dp),
                textStyle = Dither.type.mono.copy(color = colors.text),
                cursorBrush = SolidColor(colors.accent),
            )
            Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton("Save", {
                    file.parentFile?.mkdirs()
                    file.writeText(text.trimEnd() + "\n")
                    android.system.Os.chmod(file.path, 0x180)
                    close {}
                })
                PillButton("Cancel", { close {} }, style = PillStyle.Ghost)
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}
