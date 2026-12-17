package dev.sifi11.ditherlauncher.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import design.dither.components.EmptyState
import design.dither.components.MenuItem
import design.dither.components.PopupMenu
import design.dither.components.SectionHeader
import design.dither.components.SegmentedTabs
import design.dither.components.DitherTextField
import design.dither.dither.Illustration
import design.dither.dither.ditherScrollEdges
import design.dither.theme.Dither
import dev.sifi11.ditherlauncher.DitherApp
import dev.sifi11.ditherlauncher.apps.AppEntry

@Composable
fun AppsScreen(app: DitherApp, navigator: Navigator) {
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableIntStateOf(0) }
    val grid = rememberLazyGridState()
    val hidden = app.settings.list(app.settings.hidden).toSet()
    val android = app.apps.android.filter { it.key !in hidden }
    val linux = app.apps.linuxApps
    val results = if (query.isBlank()) null else app.apps.search(query).filter {
        when (filter) {
            1 -> it is AppEntry.Android
            2 -> it is AppEntry.Linux
            else -> true
        }
    }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        DitherTextField(
            query,
            { query = it },
            "Search ${android.size + linux.size} apps",
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            leading = Icons.Rounded.Search,
            onSubmit = { (results ?: emptyList()).firstOrNull()?.let { app.openApp(it) } },
        )
        SegmentedTabs(listOf("All", "Android", "Linux"), filter, { filter = it }, badges = if (linux.isNotEmpty()) mapOf(2 to linux.size) else emptyMap())
        LazyVerticalGrid(
            GridCells.Adaptive(84.dp),
            Modifier.fillMaxSize().ditherScrollEdges(grid),
            grid,
            contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 8.dp, bottom = NavClearance + 24.dp),
        ) {
            fun section(title: String, entries: List<AppEntry>) {
                if (entries.isEmpty()) return
                item(key = "h-$title", span = { GridItemSpan(maxLineSpan) }) { SectionHeader(title, count = entries.size.toString()) }
                items(entries, key = { it.key }) { AppTile(app, it) }
            }
            if (results != null) {
                section("Results", results)
                if (results.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                    EmptyState(Illustration.Search, "Nothing called \"$query\"", "Ask an agent to install it, or search the Linux apps you can add.")
                }
            } else {
                if (filter != 2) section("Android", android)
                if (filter != 1) {
                    section("Linux", linux)
                    if (linux.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                        EmptyState(
                            Illustration.Stack, "No Linux apps yet",
                            if (app.linux.ready) "Install some from Agents > Linux apps, or ask an agent to." else "Linux apps appear here once Ubuntu is set up.",
                            actionLabel = if (app.linux.ready) "Get Linux apps" else null,
                            onAction = { navigator.tab(Route.Agents) },
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AppTile(app: DitherApp, entry: AppEntry) {
    var menu by remember { mutableStateOf(false) }
    val pinned = entry.key in app.settings.list(app.settings.dock)
    val items = buildList {
        add(MenuItem(if (pinned) "Remove from dock" else "Add to dock", Icons.Rounded.Star, selected = pinned) {
            val dock = app.settings.list(app.settings.dock)
            app.settings.dock = (if (pinned) dock - entry.key else (dock + entry.key).takeLast(5)).joinToString("\n")
        })
        if (entry is AppEntry.Android) {
            add(MenuItem("App info", Icons.Rounded.Info) { app.apps.appInfo(entry) })
            add(MenuItem("Hide", Icons.Rounded.Delete) { app.settings.hidden = (app.settings.list(app.settings.hidden) + entry.key).joinToString("\n") })
            add(MenuItem("Uninstall", Icons.Rounded.Delete, danger = true) { app.apps.uninstall(entry) })
        }
    }
    PopupMenu(menu, { menu = false }, items) {
        Column(
            Modifier.padding(4.dp).clip(RoundedCornerShape(18.dp))
                .combinedClickable(onClick = { app.openApp(entry) }, onLongClick = { menu = true }, onLongClickLabel = "Options")
                .padding(vertical = 10.dp, horizontal = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            AppIcon(app, entry, size = 52.dp)
            Spacer(Modifier.height(6.dp))
            Text(entry.label, style = Dither.type.small, color = Dither.colors.text, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        }
    }
}
