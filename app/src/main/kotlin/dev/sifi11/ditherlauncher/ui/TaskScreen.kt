package dev.sifi11.ditherlauncher.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import design.dither.components.CircleIconButton
import design.dither.components.CircleStyle
import design.dither.components.EmptyState
import design.dither.components.ListRow
import design.dither.components.LoadingIndicator
import design.dither.components.PillButton
import design.dither.components.ScreenHeader
import design.dither.dither.Illustration
import design.dither.dither.ditherScrollEdges
import design.dither.theme.Dither
import design.dither.theme.DitherColors
import design.dither.theme.DitherType
import dev.sifi11.ditherlauncher.DitherApp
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
    var reply by rememberSaveable(id) { mutableStateOf("") }
    val list = rememberLazyListState()
    val count = run.turns.size
    LaunchedEffect(count, run.live.length / 400) {
        if (count > 0) list.animateScrollToItem(count + 1)
    }

    Column(Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
        ScreenHeader(run.title, onBack = { navigator.back() }) {
            if (run.running) {
                CircleIconButton(Glyphs.Stop, "Stop", { app.runs.stop(run) })
            } else {
                CircleIconButton(Glyphs.Terminal, "Continue in a terminal", { app.openAgent(run.agentId, cwd = run.dir, resume = true) })
                CircleIconButton(Icons.Rounded.Delete, "Delete task", {
                    app.runs.delete(run)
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
                TurnView(turn, if (live) run.live else turn.output, live, spec?.name ?: run.agentId)
                // A finished answer that merely talks about logins isn't a sign-in error; failures and short replies are.
                if (!live && i == run.turns.lastIndex && spec != null && (turn.exit != 0 || turn.output.length < 400) && app.agents.needsSignIn(turn.output)) {
                    Box(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                        PillButton("Sign in to ${spec.name}", { app.signIn(spec.id) }, icon = Glyphs.Key, compact = true)
                    }
                }
            }
            item { Spacer(Modifier.height(1.dp)) }
        }
        Row(
            Modifier.navigationBarsPadding().padding(12.dp).widthIn(max = 640.dp).fillMaxWidth()
                .clip(RoundedCornerShape(26.dp)).background(colors.raised).border(1.dp, colors.hairlineStrong, RoundedCornerShape(26.dp))
                .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f).heightIn(min = 40.dp), contentAlignment = Alignment.CenterStart) {
                if (reply.isEmpty()) Text(if (run.running) "Working…" else "Reply", style = Dither.type.body, color = colors.textTertiary)
                BasicTextField(reply, { reply = it }, Modifier.fillMaxWidth(), textStyle = Dither.type.body.copy(color = colors.text), cursorBrush = SolidColor(colors.accent), maxLines = 6)
            }
            CircleIconButton(
                Glyphs.Send, "Send",
                {
                    if (!app.slashCommand(reply, run.agentId, run.dir)) app.runs.reply(run, reply.trim())
                    reply = ""
                },
                style = CircleStyle.Filled, enabled = reply.isNotBlank() && !run.running,
            )
        }
    }
}

@Composable
private fun TurnView(turn: Turn, output: String, live: Boolean, agentName: String) {
    val colors = Dither.colors
    val type = Dither.type
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Box(Modifier.align(Alignment.End).widthIn(max = 320.dp).clip(RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp)).background(colors.accentWash).padding(horizontal = 14.dp, vertical = 10.dp)) {
            Text(turn.prompt, style = type.body, color = colors.text)
        }
        Spacer(Modifier.height(10.dp))
        when {
            output.isNotBlank() -> SelectionContainer { Text(markdown(output, colors, type), style = type.body, color = colors.text) }
            live -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                LoadingIndicator(size = 28.dp)
                Text("$agentName is working…", style = type.small, color = colors.textSecondary)
            }
            else -> Text("No output.", style = type.small, color = colors.textTertiary)
        }
        if (live && output.isNotBlank()) {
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

