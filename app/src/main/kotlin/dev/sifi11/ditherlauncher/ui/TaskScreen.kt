package dev.sifi11.ditherlauncher.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.collectIsDraggedAsState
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import design.dither.components.CircleIconButton
import design.dither.components.CircleSize
import design.dither.components.CircleStyle
import design.dither.components.EmptyState
import design.dither.components.ListRow
import design.dither.components.LoadingIndicator
import design.dither.components.PillButton
import design.dither.components.ScreenHeader
import design.dither.components.tappable
import design.dither.dither.Illustration
import design.dither.dither.ditherScrollEdges
import design.dither.theme.Dither
import design.dither.theme.DitherColors
import design.dither.theme.DitherType
import dev.sifi11.ditherlauncher.DitherApp
import dev.sifi11.ditherlauncher.UiBus
import dev.sifi11.ditherlauncher.UiEvent
import dev.sifi11.ditherlauncher.agents.AgentSessions
import dev.sifi11.ditherlauncher.agents.Aside
import dev.sifi11.ditherlauncher.agents.Part
import dev.sifi11.ditherlauncher.agents.SlashCommand
import dev.sifi11.ditherlauncher.agents.SlashCommands
import dev.sifi11.ditherlauncher.agents.Turn

@Composable
fun TaskScreen(app: DitherApp, navigator: Navigator, id: String) {
    val run = app.runs.get(id)
    if (run == null) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            ScreenHeader("Task", onBack = { navigator.back() })
            EmptyState(Illustration.Search, "This task is gone", "It may have been deleted.")
        }
        return
    }
    val spec = app.agents.spec(run.agentId)
    val colors = Dither.colors
    val draft = remember(id) { app.drafts.task(id) }
    var reply by draft
    val list = rememberLazyListState()
    // Follows the agent's words as they arrive, until the reader scrolls up to read something.
    var following by remember(id) { mutableStateOf(true) }
    val dragged by list.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(list, dragged) {
        if (dragged) following = false
        else snapshotFlow { list.isScrollInProgress }.collect { moving -> if (!moving && !list.canScrollForward) following = true }
    }
    LaunchedEffect(run.turns.size) { following = true }
    LaunchedEffect(run.turns.size, run.live, run.running, following) {
        if (following && !dragged) list.scrollToItem(run.turns.size)
    }
    fun send(text: String) {
        when (app.sessions.slash(text, run)) {
            AgentSessions.Slash.Handled -> reply = ""
            AgentSessions.Slash.Refused -> {}
            AgentSessions.Slash.ForAgent -> if (run.running) {
                UiBus.send(UiEvent.Toast("${spec?.name ?: run.agentId} is still working"))
            } else {
                app.runs.reply(run, text.trim())
                reply = ""
            }
        }
    }
    // A side question can be asked while the agent works; anything else waits its turn.
    val aside = SlashCommands.split(reply)?.let { (word, _) -> spec?.commands?.any { it.run == SlashCommand.How.Side && it.named(word) } } == true

    Column(Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
        ScreenHeader(run.title, onBack = { navigator.back() }) {
            if (run.running) {
                CircleIconButton(Glyphs.Stop, "Stop", { app.runs.stop(run) })
            } else {
                CircleIconButton(Glyphs.Terminal, "Continue in a terminal", { app.sessions.open(run) })
                CircleIconButton(Icons.Rounded.Delete, "Delete task", {
                    app.runs.delete(run)
                    reply = ""
                    navigator.back()
                })
            }
        }
        Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            AgentMark(spec, size = 22.dp, active = run.running)
            Spacer(Modifier.width(8.dp))
            Text(
                "${spec?.name ?: run.agentId} · ${run.dir.replace("/home/dither", "~")}",
                style = Dither.type.mono, color = colors.textTertiary, maxLines = 1,
                // Without this a long folder name wraps at the slash and the line shows only "~/tasks/".
                softWrap = false, overflow = TextOverflow.Ellipsis,
            )
        }
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth().ditherScrollEdges(list),
            list,
            contentPadding = PaddingValues(top = 12.dp, bottom = 16.dp),
        ) {
            itemsIndexed(run.turns, key = { i, t -> "${t.started}-$i" }) { i, turn ->
                val live = run.running && i == run.turns.lastIndex
                TurnView(turn, if (live) run.live else turn.shown(), live, spec?.name ?: run.agentId)
                if (!live && i == run.turns.lastIndex && !run.running && spec != null && SlashCommands.needsTerminal(turn.prompt, turn.output)) {
                    Box(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                        PillButton("Open in a terminal", { app.sessions.openCommand(spec, turn.prompt, run) }, icon = Glyphs.Terminal, compact = true)
                    }
                }
                // A finished answer that merely talks about logins isn't a sign-in error; failures and short replies are.
                if (!live && i == run.turns.lastIndex && spec != null && (turn.exit != 0 || turn.output.length < 400) && app.agents.needsSignIn(turn.output)) {
                    Box(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                        PillButton("Sign in to ${spec.name}", { app.sessions.signIn(spec.id) }, icon = Glyphs.Key, compact = true)
                    }
                }
            }
            item { Spacer(Modifier.height(1.dp)) }
        }
        run.asides.lastOrNull()?.let { AsideView(it) { app.runs.dismiss(run, it) } }
        SlashMenu(app, spec, run, reply, onFill = { reply = it }, onRun = { send(it) })
        Row(
            Modifier.navigationBarsPadding().padding(12.dp).widthIn(max = 640.dp).fillMaxWidth()
                .clip(RoundedCornerShape(26.dp)).background(colors.raised).border(1.dp, colors.hairlineStrong, RoundedCornerShape(26.dp))
                .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f).heightIn(min = 40.dp), contentAlignment = Alignment.CenterStart) {
                if (reply.isEmpty()) Text(if (run.running) (if (spec?.side != null) "Working… /btw asks on the side" else "Working…") else "Reply, or / for commands", style = Dither.type.body, color = colors.textTertiary)
                PromptField(reply, { reply = it }, Modifier.fillMaxWidth())
            }
            CircleIconButton(
                Glyphs.Send, "Send",
                { send(reply) },
                style = CircleStyle.Filled, enabled = reply.isNotBlank() && (!run.running || aside),
            )
        }
    }
}

@Composable
private fun TurnView(turn: Turn, parts: List<Part>, live: Boolean, agentName: String) {
    val colors = Dither.colors
    val type = Dither.type
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Box(Modifier.align(Alignment.End).widthIn(max = 320.dp).clip(RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp)).background(colors.accentWash).padding(horizontal = 14.dp, vertical = 10.dp)) {
            Text(turn.prompt, style = type.body, color = colors.text)
        }
        Spacer(Modifier.height(10.dp))
        when {
            parts.isNotEmpty() -> Parts(parts, live)
            live -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                LoadingIndicator(size = 28.dp)
                Text("$agentName is working…", style = type.small, color = colors.textSecondary)
            }
            else -> Text("No output.", style = type.small, color = colors.textTertiary)
        }
        if (live && parts.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            LoadingIndicator(size = 22.dp)
        }
        if (!live && turn.exit != null && turn.exit != 0) {
            Spacer(Modifier.height(6.dp))
            Text(
                when (turn.exit) {
                    130 -> "Stopped"
                    -1 -> "Interrupted"
                    else -> "Ended with exit code ${turn.exit}."
                },
                style = type.small, color = colors.danger,
            )
        }
    }
}

/** Tasks from before parts were kept have only their text. */
private fun Turn.shown(): List<Part> = parts.ifEmpty { if (output.isBlank()) emptyList() else listOf(Part(Part.Kind.Text, output)) }

/** What an agent said, thought and did, in order. */
@Composable
private fun Parts(parts: List<Part>, live: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        parts.forEachIndexed { i, part ->
            key(i) {
                when (part.kind) {
                    Part.Kind.Text -> {
                        val colors = Dither.colors
                        val type = Dither.type
                        val text = remember(part.text, colors, type) { markdown(part.text, colors, type) }
                        SelectionContainer { Text(text, style = type.body, color = colors.text) }
                    }
                    Part.Kind.Thinking -> ThoughtView(part, live && !part.done)
                    Part.Kind.Tool -> ToolView(part, live)
                }
            }
        }
    }
}

/** A thought: open while the agent is having it, then folded to one line that a tap opens. */
@Composable
private fun ThoughtView(part: Part, now: Boolean) {
    val colors = Dither.colors
    var opened by rememberSaveable { mutableStateOf(false) }
    val open = (now || opened) && part.text.isNotBlank()
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .tappable({ opened = !opened }, onClickLabel = if (opened) "Hide thought" else "Show thought").padding(vertical = 4.dp),
    ) {
        Text(
            when {
                now -> "Thinking…"
                open -> "Thought"
                else -> "Thought · " + part.text.lineSequence().first().replace("**", "")
            },
            style = Dither.type.small, color = colors.textTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        if (open) Text(part.text.replace("**", ""), Modifier.padding(top = 4.dp), style = Dither.type.small, color = colors.textSecondary)
    }
}

@Composable
private fun ToolView(part: Part, live: Boolean) {
    val colors = Dither.colors
    var open by rememberSaveable { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(colors.surface)
            .tappable({ open = !open }, onClickLabel = if (open) "Hide output" else "Show output").padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Text(
            part.text + if (live && !part.done) " …" else "",
            style = Dither.type.mono, color = if (part.failed) colors.danger else colors.textSecondary,
            maxLines = if (open) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis,
        )
        if (open && part.detail.isNotBlank()) {
            Text(part.detail, Modifier.padding(top = 6.dp), style = Dither.type.mono, color = colors.textTertiary)
        }
    }
}

/** The answer to a /btw question, over the prompt until it's closed. */
@Composable
private fun AsideView(aside: Aside, onClose: () -> Unit) {
    val colors = Dither.colors
    val shape = RoundedCornerShape(22.dp)
    Column(
        Modifier.padding(horizontal = 12.dp, vertical = 4.dp).widthIn(max = 640.dp).fillMaxWidth()
            .clip(shape).background(colors.raised).border(1.dp, colors.hairline, shape).padding(start = 16.dp, top = 6.dp, end = 6.dp, bottom = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("By the way: ${aside.question}", Modifier.weight(1f), style = Dither.type.small, color = colors.textSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            CircleIconButton(Icons.Rounded.Close, "Close the side answer", onClose, size = CircleSize.S)
        }
        Column(Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState()).padding(end = 10.dp)) {
            when {
                aside.parts.isNotEmpty() -> Parts(aside.parts, aside.running)
                aside.running -> LoadingIndicator(size = 22.dp)
                else -> Text("No answer.", style = Dither.type.small, color = colors.textTertiary)
            }
        }
    }
}

/** Just enough Markdown for agent answers: code blocks and inline code in mono, headings and bold strong. */
private fun markdown(text: String, colors: DitherColors, type: DitherType): AnnotatedString = buildAnnotatedString {
    val code = SpanStyle(fontFamily = type.mono.fontFamily, fontSize = type.mono.fontSize, background = colors.surface, color = colors.text)
    var inFence = false
    text.lines().forEachIndexed { i, line ->
        if (i > 0) append('\n')
        if (line.trimStart().startsWith("```")) {
            inFence = !inFence
            return@forEachIndexed
        }
        when {
            inFence -> withStyle(code) { append(line) }
            line.startsWith("#") -> withStyle(SpanStyle(fontWeight = type.bodyStrong.fontWeight, fontSize = type.title.fontSize)) { append(line.trimStart('#', ' ')) }
            else -> inline(line, code)
        }
    }
}

private fun AnnotatedString.Builder.inline(line: String, code: SpanStyle) {
    var i = 0
    while (i < line.length) {
        when {
            line[i] == '`' && line.indexOf('`', i + 1) > i -> {
                val end = line.indexOf('`', i + 1)
                withStyle(code) { append(line.substring(i + 1, end)) }
                i = end + 1
            }
            line.startsWith("**", i) && line.indexOf("**", i + 2) > i -> {
                val end = line.indexOf("**", i + 2)
                withStyle(SpanStyle(fontWeight = androidx.compose.ui.text.font.FontWeight(650))) { append(line.substring(i + 2, end)) }
                i = end + 2
            }
            else -> {
                append(line[i])
                i++
            }
        }
    }
}

@Composable
fun TasksScreen(app: DitherApp, navigator: Navigator) {
    val list = rememberLazyListState()
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        ScreenHeader("Tasks", onBack = { navigator.back() })
        if (app.runs.all.isEmpty()) {
            EmptyState(Illustration.Stack, "No tasks yet", "Ask an agent something from the home screen.")
        }
        LazyColumn(Modifier.fillMaxSize().ditherScrollEdges(list), list, contentPadding = PaddingValues(bottom = 24.dp)) {
            itemsIndexed(app.runs.all, key = { _, r -> r.id }) { _, run -> RunRow(app, run) { navigator.push(Route.Task(run.id)) } }
        }
    }
}

