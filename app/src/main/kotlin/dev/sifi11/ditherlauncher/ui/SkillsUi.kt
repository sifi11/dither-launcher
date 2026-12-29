package dev.sifi11.ditherlauncher.ui

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import design.dither.components.DitherDialog
import design.dither.components.DitherSheet
import design.dither.components.DitherTextField
import design.dither.components.ListRow
import design.dither.components.LoadingIndicator
import design.dither.components.PillButton
import design.dither.components.PillStyle
import design.dither.components.SectionHeader
import design.dither.dither.ditherScrollEdges
import design.dither.theme.Dither
import dev.sifi11.ditherlauncher.DitherApp
import dev.sifi11.ditherlauncher.UiBus
import dev.sifi11.ditherlauncher.UiEvent
import dev.sifi11.ditherlauncher.skills.Frontmatter
import dev.sifi11.ditherlauncher.skills.Listed
import dev.sifi11.ditherlauncher.skills.Origin
import dev.sifi11.ditherlauncher.skills.Skill
import dev.sifi11.ditherlauncher.skills.SkillFiles
import dev.sifi11.ditherlauncher.skills.SkillLink
import dev.sifi11.ditherlauncher.skills.SkillSources
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What is open over the list of skills. */
private sealed interface SkillPane {
    data class Installed(val name: String) : SkillPane
    /** Skills about to be installed, shown in full first. [updating] is the one they'd replace. */
    class Review(val title: String, val source: String, val installs: Long?, val updating: Skill? = null, val load: suspend () -> List<SkillFiles>) : SkillPane
    /** Writing one, or changing [editing]. */
    data class Write(val editing: String?) : SkillPane
    data object Link : SkillPane
}

/** What's typed into [WriteSheet], kept when the sheet is swiped away. */
private class Draft {
    var name by mutableStateOf("")
    var description by mutableStateOf("")
    var instructions by mutableStateOf("")
    /** The skill being edited as it was when this was started. */
    var base: String? = null

    val empty get() = (name + description + instructions).isBlank()
}

@Composable
fun SkillList(app: DitherApp) {
    val context = LocalContext.current
    val colors = Dither.colors
    var query by rememberSaveable { mutableStateOf("") }
    var pane by remember { mutableStateOf<SkillPane?>(null) }
    var results by remember { mutableStateOf<Result<List<Listed>>?>(null) }
    val drafts = remember { HashMap<String?, Draft>() }
    val list = rememberLazyListState()
    val searching = query.trim().length >= 2
    LaunchedEffect(Unit) { app.skills.refresh() }
    LaunchedEffect(query) {
        results = null
        if (!searching) return@LaunchedEffect
        delay(400)
        results = attempt { app.skillSources.search(query) }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) pane = SkillPane.Review("Import", "A file on this phone", null) {
            val input = context.contentResolver.openInputStream(uri) ?: throw IOException("The file can't be opened.")
            input.use { app.skillSources.imported(it, fileName(context, uri)) }
        }
    }
    fun review(item: Listed) {
        pane = SkillPane.Review(item.name, item.source, item.installs) { listOf(app.skillSources.listed(item.id)) }
    }

    LazyColumn(Modifier.fillMaxSize().ditherScrollEdges(list), list, contentPadding = PaddingValues(bottom = NavClearance + 16.dp)) {
        item(key = "search") {
            DitherTextField(query, { query = it }, "Search skills.sh", Modifier.fillMaxWidth().padding(16.dp, 8.dp), leading = Icons.Rounded.Search)
        }
        if (searching) {
            val found = results
            item(key = "h-found") { SectionHeader("On skills.sh", count = found?.getOrNull()?.size?.toString()) }
            when {
                found == null -> item(key = "loading") { Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) { LoadingIndicator(size = 28.dp) } }
                found.isFailure -> item(key = "failed") { Note("skills.sh can't be reached. Your own skills and GitHub links still work.") }
                found.getOrThrow().isEmpty() -> item(key = "none") { Note("Nothing found.") }
                else -> items(found.getOrThrow(), key = { "s-${it.id}" }) { ListedRow(app, it) { review(it) } }
            }
            return@LazyColumn
        }
        val (listed, own) = app.skills.all.partition { it.origin.kind == Origin.Kind.SkillsSh }
        item(key = "h-own") { SectionHeader("Your skills", count = own.size.takeIf { it > 0 }?.toString()) }
        item(key = "add") {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton("Write one", { pane = SkillPane.Write(null) }, compact = true, style = PillStyle.Secondary, icon = Icons.Rounded.Add, enabled = app.linux.ready)
                PillButton("From a link", { pane = SkillPane.Link }, compact = true, style = PillStyle.Secondary)
                PillButton("From a file", { runCatching { pick.launch(arrayOf("*/*")) } }, compact = true, style = PillStyle.Secondary)
            }
        }
        if (own.isEmpty()) item(key = "own-none") { Note("Teach every agent how you like something done. Folders you put in ~/.agents/skills show up here too.") }
        items(own, key = { "o-${it.name}" }) { SkillRow(it) { pane = SkillPane.Installed(it.name) } }
        if (listed.isNotEmpty()) {
            item(key = "h-listed") { SectionHeader("From skills.sh", count = listed.size.toString()) }
            items(listed, key = { "i-${it.name}" }) { SkillRow(it) { pane = SkillPane.Installed(it.name) } }
        }
        val recommended = SkillSources.recommended.filter { r -> listed.none { it.origin.ref == r.id } }
        if (recommended.isNotEmpty()) {
            item(key = "h-recommended") { SectionHeader("Recommended") }
            items(recommended, key = { "r-${it.id}" }) { ListedRow(app, it) { review(it) } }
        }
        item(key = "how") {
            Text(
                "Type / and a skill's name to use it. Agents also use one by themselves when it fits.",
                Modifier.padding(horizontal = 20.dp, vertical = 12.dp), style = Dither.type.small, color = colors.textTertiary,
            )
        }
    }

    when (val open = pane) {
        is SkillPane.Installed -> app.skills.get(open.name)?.let { skill -> InstalledSheet(app, skill, { pane = it }) { if (pane == open) pane = null } } ?: run { pane = null }
        is SkillPane.Review -> ReviewSheet(app, open) { if (pane == open) pane = null }
        is SkillPane.Write -> WriteSheet(app, open.editing, drafts.getOrPut(open.editing) { Draft() }, { drafts.remove(open.editing) }) { if (pane == open) pane = null }
        SkillPane.Link -> LinkSheet({ pane = it }) { if (pane == open) pane = null }
        null -> {}
    }
}

@Composable
private fun Note(text: String) = Text(text, Modifier.padding(horizontal = 20.dp, vertical = 4.dp), style = Dither.type.small, color = Dither.colors.textTertiary)

@Composable
private fun SkillRow(skill: Skill, onClick: () -> Unit) =
    ListRow(skill.name, supporting = skill.description.ifEmpty { origin(skill.origin) }, onClick = onClick, leading = { Mark(skill.name, skill.name.uppercase(Locale.ROOT), active = true) })

@Composable
private fun ListedRow(app: DitherApp, item: Listed, onOpen: () -> Unit) {
    val installed = app.skills.all.any { it.origin.kind == Origin.Kind.SkillsSh && it.origin.ref == item.id }
    ListRow(
        item.name,
        supporting = item.about.ifEmpty { listOfNotNull(item.source, item.installs?.let { "${short(it)} installs" }).joinToString(" · ") },
        current = installed,
        onClick = onOpen,
        // Nothing installs from the list: what a skill tells an agent is shown first.
        trailing = { Box(Modifier.padding(end = 12.dp)) { PillButton(if (installed) "Installed" else "View", onOpen, compact = true, style = if (installed) PillStyle.Ghost else PillStyle.Secondary) } },
    )
}

@Composable
private fun InstalledSheet(app: DitherApp, skill: Skill, go: (SkillPane) -> Unit, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val instructions by produceState("", skill) { value = app.skills.instructions(skill.name) }
    var removing by remember { mutableStateOf(false) }
    DitherSheet(onDismiss) { close ->
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Head(skill.name, origin(skill.origin))
            if (skill.description.isNotEmpty()) Text(skill.description, Modifier.padding(horizontal = 20.dp), style = Dither.type.body, color = Dither.colors.textSecondary)
            Row(Modifier.padding(16.dp, 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (skill.origin.kind == Origin.Kind.Written) PillButton("Edit", { go(SkillPane.Write(skill.name)) })
                if (skill.origin.updates) PillButton("Update", {
                    go(SkillPane.Review(skill.name, origin(skill.origin), null, updating = skill) { listOf(app.skillSources.again(skill)) })
                }, style = PillStyle.Secondary)
                PillButton("Remove", { removing = true }, style = PillStyle.Danger)
            }
            Instructions(instructions)
        }
        if (removing) DitherDialog({ removing = false }, "Remove ${skill.name}?", buttons = {
            PillButton("Cancel", { removing = false }, Modifier.weight(1f), style = PillStyle.Secondary)
            PillButton("Remove", {
                removing = false
                app.scope.launch { attempt { app.skills.remove(skill.name) }.onFailure { say(it, "Couldn't remove it") } }
                close {}
            }, Modifier.weight(1f), style = PillStyle.Danger)
        }) {
            Text(
                if (skill.origin.updates) "No agent will have it anymore. You can install it again." else "No agent will have it anymore, and its folder in Ubuntu is deleted. This can't be undone.",
                style = Dither.type.body, color = Dither.colors.textSecondary,
            )
        }
    }
}

@Composable
private fun ReviewSheet(app: DitherApp, pane: SkillPane.Review, onDismiss: () -> Unit) {
    val colors = Dither.colors
    var tries by remember(pane) { mutableStateOf(0) }
    val loaded by produceState<Result<List<SkillFiles>>?>(null, pane, tries) {
        value = null
        value = attempt { pane.load() }
    }
    var chosen by remember(pane) { mutableStateOf<SkillFiles?>(null) }
    var replacing by remember { mutableStateOf<SkillFiles?>(null) }
    var busy by remember { mutableStateOf(false) }
    DitherSheet(onDismiss) { close ->
        fun install(skill: SkillFiles, replace: Boolean) {
            busy = true
            app.scope.launch {
                attempt { app.skills.install(skill, replace) }
                    .onSuccess { UiBus.send(UiEvent.Toast("Every agent has ${skill.name} now")); close {} }
                    .onFailure { say(it, "Couldn't install it") }
                busy = false
            }
        }
        val skills = loaded?.getOrNull()
        val skill = chosen ?: skills?.singleOrNull()
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Head(skill?.name ?: pane.title, listOfNotNull(pane.source, pane.installs?.let { "${short(it)} installs" }).joinToString(" · "))
            when {
                loaded == null -> Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { LoadingIndicator(size = 36.dp) }
                loaded!!.isFailure -> {
                    Text(loaded!!.exceptionOrNull()?.message ?: "It couldn't be fetched.", Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = Dither.type.body, color = colors.textSecondary)
                    PillButton("Try again", { tries++ }, Modifier.padding(16.dp, 8.dp), style = PillStyle.Secondary)
                }
                skill == null -> {
                    Text("${skills!!.size} skills. Pick one to read it.", Modifier.padding(horizontal = 20.dp, vertical = 4.dp), style = Dither.type.body, color = colors.textSecondary)
                    skills.forEach { one -> ListRow(one.name, supporting = one.description.ifEmpty { null }, onClick = { chosen = one }) }
                }
                else -> {
                    if (skill.description.isNotEmpty()) Text(skill.description, Modifier.padding(horizontal = 20.dp), style = Dither.type.body, color = colors.textSecondary)
                    val same by produceState(false, skill) { value = app.skills.get(skill.name) != null && skill.sameAs(app.skills.files(skill.name)) }
                    if (same) Text("You have this version.", Modifier.padding(20.dp, 12.dp), style = Dither.type.bodyStrong, color = colors.text)
                    else {
                        Text(
                            "Read it before you install it. Agents follow it" + if (app.settings.autoApprove) ", and they act in Ubuntu without asking." else ".",
                            Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = Dither.type.small, color = colors.textTertiary,
                        )
                        Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PillButton(if (pane.updating != null) "Update" else "Install", {
                                val there = app.skills.get(skill.name)
                                if (there != null && there.name != pane.updating?.name) replacing = skill else install(skill, replace = there != null)
                            }, icon = Glyphs.Download, enabled = app.linux.ready && !busy)
                            if (skills != null && skills.size > 1) PillButton("Back", { chosen = null }, style = PillStyle.Ghost)
                        }
                        if (!app.linux.ready) Note("Skills install once Ubuntu is set up.")
                    }
                    if (skill.others.isNotEmpty()) {
                        SectionHeader("Files that come with it", count = skill.others.size.toString())
                        Text(
                            skill.others.take(20).joinToString("\n") + if (skill.others.size > 20) "\nand ${skill.others.size - 20} more" else "",
                            Modifier.padding(horizontal = 20.dp), style = Dither.type.mono, color = colors.textSecondary,
                        )
                    }
                    Instructions(skill.instructions)
                }
            }
            Spacer(Modifier.height(16.dp))
        }
        replacing?.let { skill -> ReplaceDialog(app, skill.name, { replacing = null }) { replacing = null; install(skill, replace = true) } }
    }
}

@Composable
private fun ReplaceDialog(app: DitherApp, name: String, onDismiss: () -> Unit, onReplace: () -> Unit) {
    DitherDialog(onDismiss, "Replace $name?", buttons = {
        PillButton("Keep mine", onDismiss, Modifier.weight(1f), style = PillStyle.Secondary)
        PillButton("Replace", onReplace, Modifier.weight(1f), style = PillStyle.Danger)
    }) {
        Text(
            when (app.skills.get(name)?.origin?.kind) {
                Origin.Kind.Written -> "You wrote a skill with this name. Replacing it deletes yours for good."
                else -> "You already have a skill with this name, and agents can only have one. The one you have is deleted."
            },
            style = Dither.type.body, color = Dither.colors.textSecondary,
        )
    }
}

@Composable
private fun WriteSheet(app: DitherApp, editing: String?, draft: Draft, forget: () -> Unit, onDismiss: () -> Unit) {
    var filled by remember(draft) { mutableStateOf(editing == null) }
    var before by remember(draft) { mutableStateOf<Map<String, ByteArray>>(emptyMap()) }
    var replacing by remember { mutableStateOf<SkillFiles?>(null) }
    var leaving by remember { mutableStateOf(false) }
    LaunchedEffect(draft) {
        if (editing == null) return@LaunchedEffect
        before = app.skills.files(editing)
        val text = before[SkillFiles.MAIN]?.decodeToString().orEmpty()
        // A draft from before the skill changed would undo that change.
        if (draft.base != text) {
            draft.base = text
            draft.name = editing
            draft.description = Frontmatter.parse(text)["description"].orEmpty()
            draft.instructions = Frontmatter.body(text)
        }
        filled = true
    }
    DitherSheet(onDismiss) { close ->
        fun save(skill: SkillFiles, replace: Boolean) {
            app.scope.launch {
                attempt { app.skills.install(skill, replace) }
                    .onSuccess { forget(); UiBus.send(UiEvent.Toast(if (editing == null) "Every agent has ${skill.name} now" else "Saved")); close {} }
                    .onFailure { say(it, "Couldn't save it") }
            }
        }
        Column(Modifier.imePadding().verticalScroll(rememberScrollState())) {
            Text(if (editing == null) "Write a skill" else "Edit $editing", Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = Dither.type.headline, color = Dither.colors.text)
            // Its name is its folder, and what people have learned to type.
            if (editing == null) {
                Field("Name", draft.name, { draft.name = it }, "Weekly report")
                SkillFiles.folderName(draft.name)?.let { Note("You'll use it as /$it") }
            }
            Field("When to use it", draft.description, { draft.description = it }, "Use when I ask for my weekly report")
            Field("What to do", draft.instructions, { draft.instructions = it }, "The steps, the tone, what to avoid…", minHeight = 180)
            Row(Modifier.padding(16.dp, 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton("Save", {
                    runCatching { SkillFiles.written(draft.name, draft.description, draft.instructions, before) }.onFailure { say(it, "Couldn't save it") }.onSuccess { skill ->
                        if (editing == null && app.skills.get(skill.name) != null) replacing = skill else save(skill, replace = editing != null)
                    }
                }, enabled = filled && (editing == null || before.isNotEmpty()) && SkillFiles.folderName(draft.name) != null && draft.description.isNotBlank() && draft.instructions.isNotBlank())
                PillButton("Cancel", { if (editing == null && !draft.empty) leaving = true else { forget(); close {} } }, style = PillStyle.Ghost)
            }
        }
        replacing?.let { skill -> ReplaceDialog(app, skill.name, { replacing = null }) { replacing = null; save(skill, replace = true) } }
        if (leaving) DitherDialog({ leaving = false }, "Discard this skill?", buttons = {
            PillButton("Keep writing", { leaving = false }, Modifier.weight(1f), style = PillStyle.Secondary)
            PillButton("Discard", { leaving = false; forget(); close {} }, Modifier.weight(1f), style = PillStyle.Danger)
        }) { Text("What you've written isn't saved.", style = Dither.type.body, color = Dither.colors.textSecondary) }
    }
}

@Composable
private fun LinkSheet(go: (SkillPane) -> Unit, onDismiss: () -> Unit) {
    val app = DitherApp.instance
    var text by rememberSaveable { mutableStateOf("") }
    val link = SkillLink.parse(text)
    DitherSheet(onDismiss) { _ ->
        Column(Modifier.imePadding()) {
            Text("Add from a link", Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = Dither.type.headline, color = Dither.colors.text)
            Field("Link", text, { text = it }, "https://github.com/owner/repo")
            Note(if (text.isBlank() || link != null) "A GitHub repository or a folder in one, or a skill's page on skills.sh." else "That isn't a link to GitHub or to a skill on skills.sh.")
            PillButton("Look", {
                when (link) {
                    // A skill from skills.sh is the same however it was found.
                    is SkillLink.SkillsSh -> go(SkillPane.Review(link.id.substringAfterLast('/'), link.id.substringBeforeLast('/'), null) { app.skillSources.fetch(link) })
                    is SkillLink.GitHub -> go(SkillPane.Review(link.repo, "GitHub · ${link.owner}/${link.repo}", null) { app.skillSources.fetch(link) })
                    null -> {}
                }
            }, Modifier.padding(16.dp, 12.dp), enabled = link != null)
        }
    }
}

@Composable
private fun Field(label: String, value: String, onChange: (String) -> Unit, hint: String, minHeight: Int = 0) {
    val colors = Dither.colors
    val shape = RoundedCornerShape(14.dp)
    Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp)) {
        Text(label, Modifier.padding(horizontal = 4.dp, vertical = 4.dp), style = Dither.type.small, color = colors.textSecondary)
        BasicTextField(
            value, onChange,
            Modifier.fillMaxWidth().heightIn(min = minHeight.dp).clip(shape).background(colors.surface).border(1.dp, colors.hairline, shape).padding(12.dp),
            textStyle = Dither.type.body.copy(color = colors.text),
            cursorBrush = SolidColor(colors.accent),
            decorationBox = { field ->
                Box {
                    if (value.isEmpty()) Text(hint, style = Dither.type.body, color = colors.textTertiary)
                    field()
                }
            },
        )
    }
}

@Composable
private fun Head(name: String, about: String) {
    Row(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Mark(name, name.uppercase(Locale.ROOT), size = 52.dp)
        Column(Modifier.padding(start = 14.dp).weight(1f)) {
            Text(name, style = Dither.type.headline, color = Dither.colors.text)
            Text(about, style = Dither.type.small, color = Dither.colors.textSecondary)
        }
    }
}

/** All of a SKILL.md, word for word. */
@Composable
private fun Instructions(text: String) {
    if (text.isBlank()) return
    SectionHeader("Instructions")
    SelectionContainer {
        Text(
            text.trim(),
            Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Dither.colors.surface).padding(12.dp),
            style = Dither.type.mono, color = Dither.colors.textSecondary,
        )
    }
    Spacer(Modifier.height(16.dp))
}

private fun origin(origin: Origin): String = when (origin.kind) {
    Origin.Kind.SkillsSh -> "skills.sh · ${origin.ref.orEmpty().substringBeforeLast('/')}"
    Origin.Kind.GitHub -> "GitHub · ${origin.ref.orEmpty().substringAfter("github.com/").substringBefore("/tree/")}"
    Origin.Kind.Written -> "Written by you"
    Origin.Kind.Imported -> "From a file"
    Origin.Kind.Found -> "In ~/.agents/skills"
}

/** 1026162 as "1M", 4321 as "4.3K". */
internal fun short(n: Long): String = when {
    n >= 999_500 -> "%.1fM".format(Locale.US, n / 1e6).replace(".0", "")
    n >= 1000 -> (if (n < 9_950) "%.1fK" else "%.0fK").format(Locale.US, n / 1e3).replace(".0", "")
    else -> "$n"
}

private fun fileName(context: Context, uri: Uri): String =
    runCatching { context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } }.getOrNull().orEmpty()

private fun say(e: Throwable, what: String) = UiBus.send(UiEvent.Toast(listOfNotNull(what, e.message).joinToString(": ")))

/** runCatching that leaves cancelling alone. */
private suspend fun <T> attempt(work: suspend () -> T): Result<T> = try {
    Result.success(work())
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Result.failure(e)
}
