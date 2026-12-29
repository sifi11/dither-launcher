package dev.sifi11.ditherlauncher.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import design.dither.components.DitherSheet
import design.dither.components.DitherTextField
import design.dither.components.ListRow
import design.dither.components.LoadingIndicator
import design.dither.components.PillButton
import design.dither.components.PillStyle
import design.dither.components.SectionHeader
import design.dither.components.SegmentedTabs
import design.dither.dither.ditherScrollEdges
import design.dither.theme.Dither
import dev.sifi11.ditherlauncher.DitherApp
import dev.sifi11.ditherlauncher.agents.AgentSpec
import dev.sifi11.ditherlauncher.agents.AgentStatus
import dev.sifi11.ditherlauncher.UiBus
import dev.sifi11.ditherlauncher.UiEvent
import dev.sifi11.ditherlauncher.apps.LaunchTarget
import dev.sifi11.ditherlauncher.apps.LinuxKind
import dev.sifi11.ditherlauncher.apps.LinuxPackage
import dev.sifi11.ditherlauncher.apps.PackageStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The parts of the Download page. */
enum class DownloadTab(val label: String, val title: String, val about: String) {
    Agents("Agents", "Agents", "Coding agents that live in Ubuntu on this phone. One tap installs one."),
    Ai("AI", "AI apps", "AI programs with an interface of their own. They don't take tasks from the Agents page."),
    LinuxApps("Linux apps", "Linux apps", "Programs for the Linux display and the terminal. One tap installs one."),
    Skills("Skills", "Skills", "Instructions that teach every agent how to do one kind of job."),
}

@Composable
fun DownloadScreen(app: DitherApp, navigator: Navigator) {
    val tab = navigator.downloads
    var open by remember { mutableStateOf<AgentSpec?>(null) }
    val list = rememberLazyListState()
    LaunchedEffect(Unit) {
        app.agents.refresh()
        app.store.refresh()
        app.aiApps.refresh()
    }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 4.dp)) {
            Text(tab.title, style = Dither.type.display, color = Dither.colors.text)
            Text(tab.about, style = Dither.type.body, color = Dither.colors.textSecondary)
        }
        SegmentedTabs(DownloadTab.entries.map { it.label }, tab.ordinal, { navigator.downloads = DownloadTab.entries[it] })
        if (!app.linux.ready) {
            Text(
                "These install once Ubuntu is set up. Agents you pick now are installed when it's ready.",
                Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                style = Dither.type.small,
                color = Dither.colors.textTertiary,
            )
        }
        when (tab) {
            DownloadTab.Agents -> LazyColumn(Modifier.fillMaxSize().ditherScrollEdges(list), list, contentPadding = PaddingValues(bottom = NavClearance + 16.dp)) {
                items(app.agents.catalog, key = { it.id }) { spec ->
                    Column {
                        AgentRow(app, spec) { open = spec }
                        if (app.agents.status[spec.id] is AgentStatus.Installed) AgentUsage(app, spec) { open = spec }
                    }
                }
            }
            DownloadTab.Ai -> AiAppList(app)
            DownloadTab.LinuxApps -> LinuxApps(app)
            DownloadTab.Skills -> SkillList(app)
        }
    }
    open?.let { spec -> AgentSheet(app, spec) { open = null } }
}

@Composable
private fun AgentRow(app: DitherApp, spec: AgentSpec, onOpen: () -> Unit) {
    val status = app.agents.status[spec.id] ?: AgentStatus.NotInstalled
    val pending = spec.id in app.settings.list(app.settings.pendingAgents)
    ListRow(
        spec.name,
        supporting = when (status) {
            is AgentStatus.Installed -> listOfNotNull(spec.vendor, status.version).joinToString(" · ")
            is AgentStatus.Working -> status.action + "…"
            is AgentStatus.Failed -> "${status.action} failed: tap for details"
            else -> if (pending) "Installs when Ubuntu is ready" else spec.summary
        },
        current = status is AgentStatus.Installed && app.settings.defaultAgent == spec.id,
        onClick = onOpen,
        leading = { AgentMark(spec, active = status is AgentStatus.Installed) },
        trailing = {
            Box(Modifier.padding(end = 12.dp), contentAlignment = Alignment.Center) {
                when (status) {
                    is AgentStatus.Working -> LoadingIndicator(size = 28.dp)
                    is AgentStatus.Installed -> PillButton("Open", { app.sessions.open(spec.id) }, compact = true, style = PillStyle.Secondary)
                    else -> if (pending) {
                        PillButton("Queued", { app.settings.pendingAgents = app.settings.list(app.settings.pendingAgents).minus(spec.id).joinToString("\n") }, compact = true, style = PillStyle.Ghost)
                    } else {
                        PillButton("Install", {
                            if (app.linux.ready) app.agents.install(spec.id)
                            else app.settings.pendingAgents = (app.settings.list(app.settings.pendingAgents) + spec.id).distinct().joinToString("\n")
                        }, compact = true, icon = Glyphs.Download)
                    }
                }
            }
        },
    )
}

@Composable
private fun AgentSheet(app: DitherApp, spec: AgentSpec, onDismiss: () -> Unit) {
    val colors = Dither.colors
    val context = LocalContext.current
    val status = app.agents.status[spec.id] ?: AgentStatus.NotInstalled
    DitherSheet(onDismiss) { close ->
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Row(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                AgentMark(spec, size = 52.dp, active = status is AgentStatus.Installed)
                Column(Modifier.padding(start = 14.dp).weight(1f)) {
                    Text(spec.name, style = Dither.type.headline, color = colors.text)
                    Text(
                        listOfNotNull(spec.vendor, (status as? AgentStatus.Installed)?.version, if (spec.downloadMb > 0 && status !is AgentStatus.Installed) "about ${spec.downloadMb} MB" else null).joinToString(" · "),
                        style = Dither.type.small, color = colors.textSecondary,
                    )
                }
            }
            Text(spec.summary, Modifier.padding(horizontal = 20.dp), style = Dither.type.body, color = colors.textSecondary)
            val log = when (status) {
                is AgentStatus.Working -> status.log
                is AgentStatus.Failed -> status.log
                else -> null
            }
            if (!log.isNullOrBlank()) LogBox(log, Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
            Spacer(Modifier.height(12.dp))
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when (status) {
                    is AgentStatus.Installed -> {
                        PillButton("Open", { close { app.sessions.open(spec.id) } }, icon = Glyphs.Terminal)
                        PillButton("Sign in", { close { app.sessions.signIn(spec.id) } }, style = PillStyle.Secondary, icon = Glyphs.Key)
                        if (app.settings.defaultAgent != spec.id) PillButton("Make default", { app.settings.defaultAgent = spec.id }, style = PillStyle.Secondary)
                    }
                    is AgentStatus.Working -> PillButton("Cancel", { app.agents.cancel(spec.id) }, style = PillStyle.Secondary)
                    else -> PillButton(if (status is AgentStatus.Failed) "Try again" else "Install", { app.agents.install(spec.id) }, icon = Glyphs.Download, enabled = app.linux.ready)
                }
            }
            if (status is AgentStatus.Installed) {
                Spacer(Modifier.height(8.dp))
                Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PillButton("Update", { app.agents.update(spec.id) }, style = PillStyle.Ghost, compact = true)
                    PillButton("Remove", { app.agents.uninstall(spec.id) }, style = PillStyle.Danger, compact = true)
                }
            }
            if (status is AgentStatus.Installed && spec.usage != null) {
                SectionHeader("Usage")
                UsageDetail(app, spec)
            }
            if (spec.login.hint.isNotBlank()) {
                SectionHeader("Signing in")
                Text(spec.login.hint, Modifier.padding(horizontal = 20.dp), style = Dither.type.small, color = colors.textSecondary)
                if (spec.login.env.isNotEmpty()) {
                    Text(
                        "Or put ${spec.login.env.joinToString(" or ")} in Settings > Agents > Keys and environment.",
                        Modifier.padding(horizontal = 20.dp, vertical = 4.dp), style = Dither.type.small, color = colors.textTertiary,
                    )
                }
            }
            if (spec.homepage.isNotBlank()) {
                ListRow("Website", supporting = spec.homepage, onClick = {
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(spec.homepage))) }
                })
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
fun LogBox(text: String, modifier: Modifier = Modifier) {
    val scroll = rememberScrollState()
    LaunchedEffect(text) { scroll.scrollTo(scroll.maxValue) }
    Box(
        modifier.fillMaxWidth().heightIn(max = 220.dp).clip(RoundedCornerShape(14.dp)).background(Dither.colors.surface)
            .verticalScroll(scroll).padding(12.dp),
    ) {
        Text(text.takeLast(4000), style = Dither.type.mono, color = Dither.colors.textSecondary)
    }
}

@Composable
private fun LinuxApps(app: DitherApp) {
    var query by rememberSaveable { mutableStateOf("") }
    var results by remember { mutableStateOf<List<Pair<String, String>>?>(null) }
    var snaps by remember { mutableStateOf<List<Pair<String, String>>?>(null) }
    var log by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()
    LaunchedEffect(query) {
        if (query.length < 2 || !app.linux.ready) {
            results = null
            snaps = null
            return@LaunchedEffect
        }
        delay(400)
        results = null
        snaps = null
        // Ubuntu's archive answers from disk at once; the Snap Store needs the network, so it can't hold the list up.
        launch { snaps = app.store.searchSnaps(query) }
        results = app.store.search(query)
    }
    fun open(target: suspend () -> LaunchTarget?, name: String) {
        scope.launch {
            val found = target()
            if (found == null) UiBus.send(UiEvent.Toast("$name has nothing to open: it's a library or a background service"))
            else app.openPackage(found)
        }
    }
    LazyColumn(Modifier.fillMaxSize().ditherScrollEdges(list), list, contentPadding = PaddingValues(bottom = NavClearance + 16.dp)) {
        item {
            DitherTextField(query, { query = it }, "Search Ubuntu packages and snaps", Modifier.fillMaxWidth().padding(16.dp, 8.dp), leading = Icons.Rounded.Search)
        }
        val found = results
        if (found != null) {
            item { SectionHeader("Ubuntu packages", count = found.size.toString()) }
            items(found, key = { "apt-${it.first}" }) { (name, summary) ->
                val status = app.store.aptStatus(name)
                ListRow(
                    name, supporting = if (status is PackageStatus.Failed) "Didn't install: tap Log" else summary,
                    trailing = { PackageButton(status, { app.store.installApt(name) }, { open({ app.store.launchTarget(name, snap = false) }, name) }) { log = it } },
                )
            }
            item(key = "h-snaps") { SectionHeader("Snaps", count = snaps?.size?.toString()) }
            val foundSnaps = snaps
            if (foundSnaps == null) {
                item(key = "snaps-loading") { Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) { LoadingIndicator(size = 28.dp) } }
            } else if (foundSnaps.isEmpty()) {
                item(key = "snaps-none") {
                    Text("No snaps found, or the Snap Store can't be reached.", Modifier.padding(horizontal = 20.dp), style = Dither.type.small, color = Dither.colors.textTertiary)
                }
            }
            items(foundSnaps.orEmpty(), key = { "snap-${it.first}" }) { (name, summary) ->
                val status = app.store.snapStatus(name)
                ListRow(
                    name, supporting = if (status is PackageStatus.Failed) "Didn't install: tap Log" else summary,
                    leading = { Icon(Glyphs.Download, "Snap") },
                    trailing = { PackageButton(status, { app.store.installSnap(name) }, { open({ app.store.launchTarget(name, snap = true) }, name) }) { log = it } },
                )
            }
        } else {
            LinuxKind.entries.forEach { kind ->
                val packages = app.store.catalog.filter { it.kind == kind }
                item(key = "h-$kind") {
                    SectionHeader(when (kind) { LinuxKind.Gui -> "On the Linux display"; LinuxKind.Tui -> "In the terminal"; LinuxKind.Dev -> "For building things" })
                }
                items(packages, key = { it.id }) { pkg -> PackageRow(app, pkg, { open({ app.store.launchTarget(pkg) }, pkg.name) }) { log = it } }
            }
        }
    }
    log?.let { text ->
        DitherSheet({ log = null }) {
            Text("Install log", Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = Dither.type.headline)
            LogBox(text, Modifier.padding(16.dp))
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun PackageRow(app: DitherApp, pkg: LinuxPackage, open: () -> Unit, showLog: (String) -> Unit) {
    val status = app.store.status[pkg.id]
    ListRow(
        pkg.name,
        supporting = if (status is PackageStatus.Failed) "Didn't install: tap Log" else pkg.summary,
        onClick = if (status == PackageStatus.Installed) open else null,
        leading = { Icon(if (pkg.kind == LinuxKind.Gui) Glyphs.Display else Glyphs.Terminal, pkg.name) },
        trailing = { PackageButton(status, { app.store.install(pkg) }, open, showLog) },
    )
}

@Composable
private fun Icon(glyph: androidx.compose.ui.graphics.vector.ImageVector, label: String) {
    Box(Modifier.padding(start = 8.dp).size(40.dp).clip(RoundedCornerShape(12.dp)).background(Dither.colors.raised), contentAlignment = Alignment.Center) {
        androidx.compose.material3.Icon(glyph, label, Modifier.size(20.dp), tint = Dither.colors.textSecondary)
    }
}

@Composable
private fun PackageButton(status: PackageStatus?, install: () -> Unit, open: () -> Unit, showLog: (String) -> Unit) {
    Box(Modifier.padding(end = 12.dp)) {
        when (status) {
            is PackageStatus.Working -> Box(Modifier.clip(RoundedCornerShape(20.dp)).padding(4.dp)) {
                PillButton("Log", { showLog(status.log) }, compact = true, style = PillStyle.Ghost, loading = true)
            }
            PackageStatus.Installed -> PillButton("Open", open, compact = true, style = PillStyle.Secondary)
            is PackageStatus.Failed -> PillButton("Log", { showLog(status.log) }, compact = true, style = PillStyle.Danger)
            else -> PillButton("Install", install, compact = true, style = PillStyle.Secondary)
        }
    }
}
