package app.keysagain.importer.findnotes

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.keysagain.importer.common.MessageCard
import app.keysagain.importer.common.PrimaryButton
import app.keysagain.importer.common.SecondaryButton
import app.keysagain.importer.common.keyFocus
import app.keysagain.model.Difficulty
import app.keysagain.model.NotesSource
import app.keysagain.ui.Spacing

@Composable
fun SearchTab(
    vm: SearchViewModel,
    tabActions: List<() -> Unit>,
    snack: (String, String?, (() -> Unit)?) -> Unit,
    openStudio: (String) -> Unit,
    openUrl: (String) -> Unit,
    onTranscribe: () -> Unit,
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val preview by vm.preview.state.collectAsStateWithLifecycle()
    var showFilters by rememberSaveable { mutableStateOf(false) }
    val onSaved: (String?) -> Unit = { pieceId ->
        snack("Saved to your library", if (pieceId != null) "Open in studio" else null) { pieceId?.let(openStudio) }
    }
    val p = ui.progress
    val nothingFound = p.done && ui.results.isEmpty()

    // Keyboard actions: tabs, search, filters toggle, then results (or the preview's controls while it's open).
    val own: List<() -> Unit> = if (preview != PreviewState.Idle) previewActions(preview, vm.preview, vm.player, onSaved) else buildList {
        add { vm.search() }
        add { showFilters = !showFilters }
        if (nothingFound) { p.museScoreUrl?.let { u -> add { openUrl(u) } }; add(onTranscribe) }
        ui.results.forEach { r -> add { vm.open(r) } }
    }
    val sel = rememberTabKeyNav(tabActions, own) - tabActions.size

    rememberWide { wide ->
        Row(Modifier.fillMaxSize()) {
            Column(Modifier.weight(1f).fillMaxSize().padding(horizontal = Spacing.m)) {
                SearchBox(ui, vm, focused = preview == PreviewState.Idle && sel == 0, filterSel = preview == PreviewState.Idle && sel == 1, onToggleFilters = { showFilters = !showFilters })
                if (showFilters) Filters(ui, vm)
                if (!ui.paired) {
                    MessageCard("Search needs your backend", "Searching the free MIDI sites runs on your Keys Again backend. Your Library works offline; pair the backend in Connections to search.")
                }
                if (p.sources.isNotEmpty()) SourceProgressRow(p)
                p.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                val base = if (nothingFound) 2 + (if (p.museScoreUrl != null) 2 else 1) else 2
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    if (nothingFound) item {
                        MessageCard("Nothing found", "None of the free sources had a file for \"${p.query}\" that passed the checks.") {
                            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                                p.museScoreUrl?.let { u -> PrimaryButton("Search MuseScore", preview == PreviewState.Idle && sel == 2, { openUrl(u) }) }
                                SecondaryButton("Transcribe an audio file", preview == PreviewState.Idle && sel == (if (p.museScoreUrl != null) 3 else 2), onTranscribe)
                            }
                        }
                    }
                    itemsIndexed(ui.results, key = { _, r -> r.id }) { i, r ->
                        ListItem(
                            headlineContent = { Text(r.title) },
                            overlineContent = r.artist?.let { a -> { Text(a) } },
                            supportingContent = { Text(r.summary()) },
                            trailingContent = { ScoreBadge(r.matchScore) },
                            modifier = Modifier.fillMaxWidth().keyFocus(preview == PreviewState.Idle && sel == base + i).clickable { vm.open(r) },
                        )
                    }
                    if (p.done && ui.results.isNotEmpty()) item {
                        p.museScoreUrl?.let { u -> SecondaryButton("Not what you want? Search MuseScore", false, { openUrl(u) }) }
                    }
                }
            }
            if (wide && preview != PreviewState.Idle) {
                Column(Modifier.weight(1f).fillMaxSize().padding(Spacing.m)) {
                    PreviewPanel(preview, vm.preview, vm.player, sel, onSaved, extraActions = {
                        SecondaryButton("Close preview", false, vm.preview::close)
                    })
                }
            }
        }
        if (!wide) PreviewSheet(vm.preview, vm.player, sel, onSaved)
    }
}

@Composable
private fun SearchBox(ui: SearchUi, vm: SearchViewModel, focused: Boolean, filterSel: Boolean, onToggleFilters: () -> Unit) {
    Column(Modifier.padding(top = Spacing.s), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        Row {
            OutlinedTextField(
                value = ui.query, onValueChange = vm::setQuery, singleLine = true,
                label = { Text("Song, artist or both") },
                trailingIcon = { IconButton(onClick = { vm.search() }) { Icon(Icons.Filled.Search, contentDescription = "Search") } },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { vm.search() }),
                modifier = Modifier.weight(1f).keyFocus(focused),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            FilterChip(selected = ui.filters != SearchFilters(), onClick = onToggleFilters, label = { Text("Filters") }, modifier = Modifier.keyFocus(filterSel))
            if (!ui.progress.running) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    ui.suggestions.take(if (ui.query.isBlank()) 6 else 4).forEach { s -> SuggestionChip(onClick = { vm.search(s) }, label = { Text(s, maxLines = 1) }) }
                }
            }
        }
    }
}

@Composable
private fun Filters(ui: SearchUi, vm: SearchViewModel) {
    val f = ui.filters
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        Text("Sources", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            NotesSource.entries.filter { it.automatic }.forEach { s ->
                FilterChip(selected = s in f.sources, onClick = { vm.setFilters(f.copy(sources = if (s in f.sources) f.sources - s else f.sources + s)) }, label = { Text(s.label) })
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            FilterChip(selected = f.pianoOnly, onClick = { vm.setFilters(f.copy(pianoOnly = !f.pianoOnly)) }, label = { Text("Piano only") })
            FilterChip(selected = f.bothHands, onClick = { vm.setFilters(f.copy(bothHands = !f.bothHands)) }, label = { Text("Both hands") })
            Difficulty.entries.forEach { d ->
                FilterChip(selected = f.difficulty == d, onClick = { vm.setFilters(f.copy(difficulty = if (f.difficulty == d) null else d)) }, label = { Text(d.label()) })
            }
        }
        Text("Source and difficulty filters also narrow the next search; the others filter what's shown.", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun SourceProgressRow(p: SearchProgress) {
    Column(Modifier.padding(vertical = Spacing.xs)) {
        if (p.running) LinearProgressIndicator(Modifier.fillMaxWidth())
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            p.sources.values.sortedBy { it.source.ordinal }.forEach { s ->
                AssistChip(
                    onClick = {},
                    label = {
                        Text(when (s.phase) {
                            SourcePhase.WAITING -> s.source.label
                            SourcePhase.DONE -> "${s.source.label} · ${s.count}"
                            SourcePhase.FAILED -> "${s.source.label} · failed"
                        })
                    },
                    leadingIcon = when (s.phase) {
                        SourcePhase.WAITING -> ({ CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp) })
                        SourcePhase.FAILED -> ({ Icon(Icons.Filled.Error, contentDescription = s.error, tint = MaterialTheme.colorScheme.error) })
                        SourcePhase.DONE -> null
                    },
                )
            }
        }
        p.sources.values.filter { it.phase == SourcePhase.FAILED && it.error != null }.forEach {
            Text("${it.source.label}: ${it.error}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (p.done && p.fromCache) Text("From the backend's cache (30 days).", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
fun ScoreBadge(score: Int) {
    val c = when { score >= 85 -> MaterialTheme.colorScheme.primary; score >= 60 -> MaterialTheme.colorScheme.tertiary; else -> MaterialTheme.colorScheme.outline }
    Text("$score", style = MaterialTheme.typography.titleMedium, color = c)
}
