package dev.sifi11.ditherlauncher.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import design.dither.components.tappable
import design.dither.theme.Dither
import dev.sifi11.ditherlauncher.DitherApp
import dev.sifi11.ditherlauncher.agents.AgentSpec
import dev.sifi11.ditherlauncher.agents.Run
import dev.sifi11.ditherlauncher.agents.SlashCommand
import dev.sifi11.ditherlauncher.agents.SlashCommands
import dev.sifi11.ditherlauncher.linux.GuestUser

/**
 * The agent's slash commands, shown above the prompt while one is being typed. Tapping a command
 * that takes something after it fills it in through [onFill]; any other goes to [onRun].
 */
@Composable
fun SlashMenu(app: DitherApp, spec: AgentSpec?, run: Run?, text: String, onFill: (String) -> Unit, onRun: (String) -> Unit) {
    if (spec == null || !text.startsWith("/")) return
    val cwd = run?.dir ?: "${GuestUser.Dither.home}/work"
    LaunchedEffect(spec.id, cwd) { app.agents.loadCommands(spec, cwd) }
    val all = app.agents.commands(spec, cwd).filter {
        // These two are about a conversation, and the home screen has none.
        run != null || (it.run != SlashCommand.How.Side && it.run != SlashCommand.How.New)
    }
    val shown = SlashCommands.matching(all, text)
    if (shown.isEmpty()) return
    val colors = Dither.colors
    val shape = RoundedCornerShape(22.dp)
    val list = rememberLazyListState()
    LaunchedEffect(text) { list.scrollToItem(0) }
    LazyColumn(
        Modifier.padding(horizontal = 16.dp, vertical = 6.dp).widthIn(max = 560.dp).fillMaxWidth().heightIn(max = 264.dp)
            .clip(shape).background(colors.raised).border(1.dp, colors.hairlineStrong, shape),
        list,
        contentPadding = PaddingValues(vertical = 6.dp),
    ) {
        items(shown, key = { it.name }) { command ->
            Row(
                Modifier.fillMaxWidth().tappable({
                    // Skills found on disk rarely say what they take, so they wait for more too.
                    val takesMore = command.hint.isNotBlank() || (command.run == SlashCommand.How.Agent && spec.commands.none { it.name == command.name })
                    if (takesMore) onFill("/${command.name} ") else onRun("/${command.name}")
                }).padding(horizontal = 16.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Row {
                        Text("/${command.name}", style = Dither.type.mono, color = colors.text, maxLines = 1)
                        if (command.hint.isNotBlank()) {
                            Spacer(Modifier.width(8.dp))
                            Text(command.hint, style = Dither.type.mono, color = colors.textTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    if (command.description.isNotBlank()) {
                        Text(command.description, style = Dither.type.small, color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (command.run == SlashCommand.How.Terminal) {
                    Icon(Glyphs.Terminal, "Opens in a terminal", Modifier.padding(start = 10.dp).size(16.dp), tint = colors.textTertiary)
                }
            }
        }
    }
}

/** A prompt field whose cursor goes to the end when the text is filled in from outside, so typing carries on there. */
@Composable
fun PromptField(
    text: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    maxLines: Int = 6,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
) {
    var held by remember { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
    val value = if (held.text == text) held else TextFieldValue(text, TextRange(text.length))
    BasicTextField(
        value,
        {
            held = it
            if (it.text != text) onChange(it.text)
        },
        modifier,
        textStyle = Dither.type.body.copy(color = Dither.colors.text),
        cursorBrush = SolidColor(Dither.colors.accent),
        maxLines = maxLines,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
    )
}
