package dev.sifi11.ditherlauncher.ui

import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import design.dither.components.CircleIconButton
import design.dither.components.CircleSize
import design.dither.components.CircleStyle
import design.dither.components.DitherChip
import design.dither.components.DitherSheet
import design.dither.components.DitherSwitch
import design.dither.components.ListRow
import design.dither.components.Overline
import design.dither.components.PillButton
import design.dither.components.PillStyle
import design.dither.components.SectionHeader
import design.dither.components.appear
import design.dither.components.rememberAppearance
import design.dither.components.tappable
import design.dither.dither.DitherBackdrop
import design.dither.dither.DitherProgressBar
import design.dither.dither.ditherScrollEdges
import design.dither.dither.rememberSyntheticArt
import design.dither.theme.Dither
import dev.sifi11.ditherlauncher.DitherApp
import dev.sifi11.ditherlauncher.UiBus
import dev.sifi11.ditherlauncher.UiEvent
import dev.sifi11.ditherlauncher.agents.AgentSessions
import dev.sifi11.ditherlauncher.agents.Run
import dev.sifi11.ditherlauncher.apps.AppEntry
import dev.sifi11.ditherlauncher.home.Card
import dev.sifi11.ditherlauncher.linux.LinuxState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay

private val suggestions = listOf(
    "Make a small website about my day and open it",
    "Put a card on my Agents page with a tip for using Linux",
    "Install htop and tell me what's using the most memory",
    "Write a Python script that renames photos by date",
)

@Composable
fun AgentsScreen(app: DitherApp, navigator: Navigator, drawer: DrawerState) {
    val colors = Dither.colors
    val linuxState by app.linux.state.collectAsState()
    var prompt by app.drafts.home
    var picker by remember { mutableStateOf(false) }
    var usage by remember { mutableStateOf(false) }
    val list = rememberLazyListState()
    val appearance = rememberAppearance()
    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0

    fun send(text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        if (t.startsWith("$")) {
            val script = t.removePrefix("$").trim()
            app.terminals.showScript(script, script.take(24))
            prompt = ""
            return
        }
        when (app.sessions.slash(t)) {
            AgentSessions.Slash.Handled -> {
                prompt = ""
                return
            }
            AgentSessions.Slash.Refused -> return
            AgentSessions.Slash.ForAgent -> {}
        }
        val agent = app.sessions.current?.id
        if (agent == null) {
            UiBus.send(UiEvent.Toast(if (app.linux.ready) "Install an agent first" else "Ubuntu is still setting up"))
            navigator.download(DownloadTab.Agents)
            return
        }
        app.settings.defaultAgent = agent
        val run = app.runs.start(agent, t)
        prompt = ""
        navigator.push(Route.Task(run.id))
    }

    val dockArea = with(LocalDensity.current) { 220.dp.toPx() }
    var height by remember { mutableIntStateOf(0) }
    // A prompt left unsent mustn't keep the dock and drawer away: only typing, or the slash menu, does.
    val typing = imeVisible || prompt.startsWith("/")
    // A swipe up opens the drawer, except where it would scroll tasks and cards that don't fit, or while typing.
    val pull = Modifier.onSizeChanged { height = it.height }
        .pullsUp(drawer) { at -> !typing && (!list.canScrollForward || at.y > height - dockArea) }
    Box(Modifier.fillMaxSize().then(pull)) {
        Box(Modifier.fillMaxWidth().height(340.dp)) {
            DitherBackdrop(rememberSyntheticArt("dither-home-${app.settings.palette}"), drifting = rememberDrift())
        }
        LazyColumn(
            Modifier.fillMaxSize().ditherScrollEdges(list),
            list,
            contentPadding = PaddingValues(bottom = 220.dp),
        ) {
            item(key = "header") { Header(app, navigator) { usage = true } }
            if (linuxState != LinuxState.Ready) item(key = "linux") { LinuxCard(app, linuxState) }
            val active = app.runs.active
            if (active.isNotEmpty()) {
                item(key = "working") { SectionHeader("Working", count = active.size.toString()) }
                items(active, key = { "a-${it.id}" }) { run -> RunRow(app, run, Modifier.appear(appearance, run.id), besideTabs = true) { navigator.push(Route.Task(run.id)) } }
            }
            if (app.cards.all.isNotEmpty()) {
                item(key = "cards") { SectionHeader("From your agents") }
                items(app.cards.all, key = { "c-${it.id}" }) { card -> CardView(app, card, Modifier.appear(appearance, card.id)) }
            }
            val recent = app.runs.all.filter { !it.running }.take(4)
            if (recent.isNotEmpty()) {
                item(key = "recent") {
                    SectionHeader("Recent tasks", actionLabel = if (app.runs.all.size > 4) "See all" else null, onAction = { navigator.push(Route.Tasks) })
                }
                items(recent, key = { "r-${it.id}" }) { run -> RunRow(app, run, Modifier.appear(appearance, run.id), besideTabs = true) { navigator.push(Route.Task(run.id)) } }
            }
            if (app.runs.all.isEmpty() && app.cards.all.isEmpty() && linuxState == LinuxState.Ready) {
                item(key = "ideas") {
                    Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
                        Overline("Try asking")
                        Spacer(Modifier.height(8.dp))
                        suggestions.forEach { s ->
                            Text(
                                s,
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).tappable({ prompt = s }).padding(vertical = 10.dp, horizontal = 4.dp),
                                style = Dither.type.body,
                                color = colors.textSecondary,
                            )
                        }
                    }
                }
            }
        }

        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().imePadding().navigationBarsPadding()
                .padding(bottom = if (imeVisible) 8.dp else NavSpace),
        ) {
            if (prompt.isBlank() || !typing) Dock(app)
            if (prompt.startsWith("/")) SlashMenu(app, app.sessions.current, null, prompt, onFill = { prompt = it }, onRun = { send(it) })
            else Matches(app, prompt) { prompt = "" }
            Composer(app, prompt, { prompt = it }, onPick = { picker = true }, onSend = { send(prompt) })
        }
    }

    if (picker) AgentPicker(app, navigator, prompt, onSent = { prompt = "" }) { picker = false }
    if (usage) UsageSheet(app) { usage = false }
}

/**
 * Whether the backdrop drifts: for a little while each time the page comes forward, then it
 * rests. Drifting redraws it some 20 times a second, which adds up on the screen a phone is left on.
 */
@Composable
private fun rememberDrift(): Boolean {
    val owner = LocalLifecycleOwner.current
    val power = LocalContext.current.getSystemService(PowerManager::class.java)
    var drifting by remember { mutableStateOf(false) }
    LaunchedEffect(owner) {
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (power.isPowerSaveMode) return@repeatOnLifecycle
            drifting = true
            try {
                delay(DRIFT_MILLIS)
            } finally {
                drifting = false
            }
        }
    }
    return drifting
}

private const val DRIFT_MILLIS = 10_000L

@Composable
private fun Header(app: DitherApp, navigator: Navigator, onUsage: () -> Unit) {
    val colors = Dither.colors
    val owner = LocalLifecycleOwner.current
    val now by produceState(System.currentTimeMillis(), owner) {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                value = System.currentTimeMillis()
                delay(60_000 - value % 60_000)
            }
        }
    }
    val context = LocalContext.current
    val battery = remember(now) {
        context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let {
            val level = it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) * 100 / it.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
            if (level >= 0) "$level%" else null
        }
    }
    Column(Modifier.statusBarsPadding().padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Overline(listOfNotNull(SimpleDateFormat("EEE d MMM", Locale.getDefault()).format(Date(now)), battery).joinToString("  ·  "), Modifier.weight(1f))
            CircleIconButton(Icons.Rounded.Settings, "Settings", { navigator.push(Route.Settings) })
        }
        if (app.settings.showClock) {
            Text(
                SimpleDateFormat(if (android.text.format.DateFormat.is24HourFormat(context)) "HH:mm" else "h:mm", Locale.getDefault()).format(Date(now)),
                style = Dither.type.monoLarge.copy(fontSize = Dither.type.monoLarge.fontSize * 1.5f, lineHeight = Dither.type.monoLarge.lineHeight * 1.5f),
                color = colors.text,
            )
        }
        val working = app.runs.active.size
        val installed = app.agents.installedAgents.size
        Text(
            when {
                working > 0 -> "$working agent${if (working > 1) "s" else ""} working"
                installed == 0 && app.linux.ready -> "No agents yet. Install one from Download."
                installed > 0 -> "$installed agent${if (installed > 1) "s" else ""} ready"
                else -> "Setting up Ubuntu"
            },
            style = Dither.type.small,
            color = colors.textSecondary,
        )
        if (app.settings.showUsage) HomeUsage(app, onUsage)
    }
}

@Composable
private fun LinuxCard(app: DitherApp, state: LinuxState) {
    val colors = Dither.colors
    Column(
        Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth().clip(RoundedCornerShape(22.dp))
            .background(colors.raised).border(1.dp, colors.hairline, RoundedCornerShape(22.dp)).padding(16.dp),
    ) {
        when (state) {
            is LinuxState.Working -> {
                Text(state.step, style = Dither.type.bodyStrong, color = colors.text)
                if (state.detail.isNotEmpty()) Text(state.detail, style = Dither.type.mono, color = colors.textTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(10.dp))
                DitherProgressBar({ state.fraction ?: 0f }, Modifier.fillMaxWidth(), indeterminate = state.fraction == null)
            }
            is LinuxState.Failed -> {
                Text("${state.step} didn't finish", style = Dither.type.bodyStrong, color = colors.text)
                Text(state.message, style = Dither.type.small, color = colors.textSecondary, maxLines = 4, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(10.dp))
                PillButton("Try again", { app.linux.install() }, compact = true)
            }
            else -> {
                Text("Ubuntu isn't installed", style = Dither.type.bodyStrong, color = colors.text)
                Text("Agents, the terminal and Linux apps run in it.", style = Dither.type.small, color = colors.textSecondary)
                Spacer(Modifier.height(10.dp))
                PillButton("Set up Ubuntu", { app.linux.install() }, compact = true)
            }
        }
    }
}

/** [besideTabs] leaves swipes towards the next tab to the tabs, so that only the other way deletes. */
@Composable
fun RunRow(app: DitherApp, run: Run, modifier: Modifier = Modifier, besideTabs: Boolean = false, onClick: () -> Unit) {
    val spec = app.agents.spec(run.agentId)
    val last = (if (run.running) run.live.lastOrNull { it.text.isNotBlank() }?.text else run.turns.lastOrNull()?.output).orEmpty()
        .lineSequence().lastOrNull { it.isNotBlank() }?.trim()
    // Deleting a working task would stop its agent, which can't be undone.
    SwipeToDelete({ deleteWithUndo(app, run) }, modifier, enabled = !run.running, oneWay = besideTabs) {
        ListRow(
            run.title,
            // The swipe, for screen readers.
            if (run.running) Modifier else Modifier.semantics {
                customActions = listOf(CustomAccessibilityAction("Delete task") { deleteWithUndo(app, run); true })
            },
            supporting = when {
                run.running -> last ?: "${spec?.name ?: run.agentId} is starting…"
                run.failed -> "Stopped · ${last ?: "no output"}"
                else -> last ?: "Done"
            },
            meta = if (run.running) null else ago(run.updated),
            current = run.running,
            onClick = onClick,
            leading = { AgentMark(spec, size = 40.dp, active = run.running) },
            trailing = if (run.running) ({ RunningMark(Modifier.padding(end = 14.dp)) }) else null,
        )
    }
}

/** Deletes a task and its unsent reply, and offers to bring both back. */
private fun deleteWithUndo(app: DitherApp, run: Run) {
    var draft by app.drafts.task(run.id)
    val unsent = draft
    draft = ""
    val restore = app.runs.delete(run)
    UiBus.send(UiEvent.Toast("Task deleted", "Undo") {
        restore()
        draft = unsent
    })
}

@Composable
private fun CardView(app: DitherApp, card: Card, modifier: Modifier) {
    val colors = Dither.colors
    val shape = RoundedCornerShape(22.dp)
    Column(
        modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth().clip(shape)
            .background(colors.raised).border(1.dp, colors.hairline, shape).padding(start = 16.dp, top = 12.dp, end = 8.dp, bottom = 14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(card.title, Modifier.weight(1f), style = Dither.type.bodyStrong, color = colors.text)
            if (card.refresh != null) {
                CircleIconButton(Icons.Rounded.Refresh, "Refresh card", { app.refreshCard(card) }, size = CircleSize.S, enabled = card.id !in app.cards.refreshing)
            }
            CircleIconButton(Icons.Rounded.Close, "Remove card", { app.cards.remove(card.id) }, size = CircleSize.S)
        }
        if (card.body.isNotBlank()) Text(card.body, Modifier.padding(end = 8.dp), style = Dither.type.body, color = colors.textSecondary)
        card.links.forEach { link ->
            Text(
                link.text,
                Modifier.fillMaxWidth().padding(end = 8.dp).clip(RoundedCornerShape(10.dp))
                    .tappable({ app.openLink(link.url) }, onClickLabel = "Open link").padding(vertical = 8.dp),
                style = Dither.type.body, color = colors.text, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        card.progress?.let { p ->
            Spacer(Modifier.height(10.dp))
            DitherProgressBar({ p }, Modifier.fillMaxWidth().padding(end = 8.dp))
        }
        if (card.actionLabel != null && (card.actionUrl != null || card.actionRun != null || card.actionPrompt != null)) {
            Spacer(Modifier.height(10.dp))
            PillButton(card.actionLabel, { app.cardAction(card) }, compact = true, style = PillStyle.Secondary)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Dock(app: DitherApp) {
    val pinned = app.settings.list(app.settings.dock).mapNotNull { app.apps.find(it) }
    if (pinned.isEmpty()) return
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
    ) {
        pinned.take(5).forEach { entry ->
            Box(
                Modifier.clip(RoundedCornerShape(16.dp)).combinedClickable(
                    onClick = { app.openApp(entry) },
                    onLongClick = { app.settings.dock = app.settings.list(app.settings.dock).minus(entry.key).joinToString("\n") },
                    onClickLabel = "Open ${entry.label}",
                    onLongClickLabel = "Remove from dock",
                ).padding(6.dp),
            ) { AppIcon(app, entry, size = 50.dp) }
        }
    }
}

@Composable
private fun Matches(app: DitherApp, prompt: String, clear: () -> Unit) {
    val q = prompt.trim()
    if (q.isEmpty()) return
    val matches = if (q.startsWith("$")) emptyList() else app.apps.search(q).take(4)
    if (matches.isEmpty() && !q.startsWith("$")) return
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (q.startsWith("$")) {
            DitherChip("Run in a terminal", false, {}, icon = Glyphs.Terminal)
        }
        matches.forEach { entry ->
            DitherChip("Open ${entry.label}", false, {
                app.openApp(entry)
                clear()
            }, icon = if (entry is AppEntry.Linux) Glyphs.Display else null)
        }
    }
}

@Composable
private fun Composer(app: DitherApp, prompt: String, onChange: (String) -> Unit, onPick: () -> Unit, onSend: () -> Unit) {
    val colors = Dither.colors
    val spec = app.sessions.current
    val shape = RoundedCornerShape(28.dp)
    Row(
        Modifier.padding(horizontal = 16.dp).widthIn(max = 560.dp).fillMaxWidth()
            .clip(shape).background(colors.raised).border(1.dp, colors.hairlineStrong, shape).padding(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.clip(RoundedCornerShape(20.dp)).tappable(onPick, onClickLabel = "Choose agent").padding(4.dp)) {
            AgentMark(spec, size = 38.dp)
        }
        Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f).heightIn(min = 44.dp), contentAlignment = Alignment.CenterStart) {
            if (prompt.isEmpty()) {
                Text(
                    if (spec != null) "Ask ${spec.name}…" else "Search apps, or set up an agent",
                    style = Dither.type.body, color = colors.textTertiary, maxLines = 1,
                )
            }
            PromptField(
                prompt,
                onChange,
                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                maxLines = 5,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { onSend() }),
            )
        }
        Spacer(Modifier.width(6.dp))
        CircleIconButton(Glyphs.Send, "Send to agent", onSend, style = if (prompt.isBlank()) CircleStyle.Ghost else CircleStyle.Filled, enabled = prompt.isNotBlank())
    }
}

@Composable
private fun AgentPicker(app: DitherApp, navigator: Navigator, prompt: String, onSent: () -> Unit, onDismiss: () -> Unit) {
    val colors = Dither.colors
    DitherSheet(onDismiss) { close ->
        Text("Who should do it?", Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = Dither.type.headline)
        val installed = app.agents.installedAgents
        if (installed.isEmpty()) {
            Text("No agents are installed yet.", Modifier.padding(horizontal = 20.dp), style = Dither.type.body, color = colors.textSecondary)
        }
        installed.forEach { spec ->
            ListRow(
                spec.name,
                supporting = spec.vendor,
                current = spec.id == app.settings.defaultAgent,
                onClick = { close { app.settings.defaultAgent = spec.id } },
                leading = { AgentMark(spec, size = 36.dp, active = spec.id == app.settings.defaultAgent) },
                trailing = {
                    CircleIconButton(Glyphs.Terminal, "Open ${spec.name} in a terminal", {
                        close {
                            app.sessions.open(spec.id, prompt.ifBlank { null })
                            // Agents that can't be started with a prompt didn't get it, so it stays.
                            if (spec.interactivePrompt != null) onSent()
                        }
                    })
                },
            )
        }
        ListRow(
            "Act without asking",
            supporting = "Agents edit files and run commands in Ubuntu on their own",
            onClick = { app.settings.autoApprove = !app.settings.autoApprove },
            trailing = { DitherSwitch(app.settings.autoApprove, null, Modifier.padding(end = 12.dp)) },
        )
        ListRow("Install more agents", leading = { Icon(Glyphs.Download, null, Modifier.padding(start = 8.dp).size(22.dp), tint = colors.textSecondary) }, onClick = { close { navigator.download(DownloadTab.Agents) } })
        Spacer(Modifier.height(12.dp))
    }
}
