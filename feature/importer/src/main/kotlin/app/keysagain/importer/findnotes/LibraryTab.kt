package app.keysagain.importer.findnotes

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.keysagain.importer.common.MessageCard
import app.keysagain.importer.common.PrimaryButton
import app.keysagain.importer.common.ProgressPanel
import app.keysagain.importer.common.SecondaryButton
import app.keysagain.importer.common.keyFocus
import app.keysagain.importer.importing.DraftState
import app.keysagain.importer.importing.FailedPanel
import app.keysagain.importer.importing.ReviewPanel
import app.keysagain.model.ArrangementLevel
import app.keysagain.model.SongFile
import app.keysagain.model.TrackInfo
import app.keysagain.ui.Spacing
import java.text.DateFormat
import java.util.Date

@Composable
fun LibraryTab(
    vm: LibraryViewModel,
    tabActions: List<() -> Unit>,
    snack: (String, String?, (() -> Unit)?) -> Unit,
    openStudio: (String) -> Unit,
    openListen: (String) -> Unit,
    onSimplify: (String) -> Unit,
    onClassic: () -> Unit,
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val draft by vm.importState.collectAsStateWithLifecycle()
    val openFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let { u -> vm.importFile(u, ui.selected?.song?.id) } }
    val openAudio = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let { u -> vm.importAudio(u, ui.selected?.song?.id) } }
    var editing by remember { mutableStateOf<SongFile?>(null) }
    var renaming by rememberSaveable { mutableStateOf(false) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(ui.message) { ui.message?.let { snack(it, null, null); vm.clearMessage() } }
    LaunchedEffect(draft) {
        if (draft is DraftState.Saved) { snack("Imported \"${(draft as DraftState.Saved).piece.title}\"", "Open in studio") { openStudio((draft as DraftState.Saved).piece.id) }; vm.draft.reset() }
    }

    val selected = ui.selected
    val importing = draft !is DraftState.Idle && draft !is DraftState.Saved
    val rows = ui.sections.flatMap { it.rows }

    val own: List<() -> Unit> = when {
        importing -> when (draft) {
            is DraftState.Working -> listOf(vm.draft::cancel)
            is DraftState.Review -> listOf(vm::saveImport, vm.draft::reset)
            is DraftState.Failed -> listOf(vm.draft::reset)
            else -> emptyList()
        }
        selected != null -> buildList {
            selected.pieceId?.let { id -> add { openStudio(id) }; add { openListen(id) } }
            add { vm.toggleFavourite(selected.song.id) }
            selected.files.forEach { f ->
                add { vm.setPreferred(f) }
                add { f.pieceId?.let(openStudio) ?: vm.reconvert(f) }
                add { editing = f }
                add { vm.arrange(f, ArrangementLevel.EASY) }
                add { vm.arrange(f, ArrangementLevel.MEDIUM) }
                add { vm.deleteFile(f) }
            }
            add { openFile.launch(arrayOf("*/*")) }
            add { openAudio.launch(arrayOf("audio/*")) }
            add { renaming = true }
            add { confirmDelete = true }
        }
        else -> buildList {
            LibraryView.entries.forEach { v -> add { vm.setView(v) } }
            add { openFile.launch(arrayOf("*/*")) }
            add { openAudio.launch(arrayOf("audio/*")) }
            add(onClassic)
            rows.forEach { r -> add { vm.select(r.song.id) } }
        }
    }
    val sel = rememberTabKeyNav(tabActions, own) - tabActions.size

    rememberWide { wide ->
        val showList = wide || (selected == null && !importing)
        Row(Modifier.fillMaxSize()) {
            if (showList) {
                Column(Modifier.weight(if (wide) 0.45f else 1f).fillMaxSize().verticalScroll(rememberScrollState()).padding(Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    LibraryList(ui, rows, if (selected == null && !importing) sel else -1, vm, onImportFile = { openFile.launch(arrayOf("*/*")) }, onImportAudio = { openAudio.launch(arrayOf("audio/*")) }, onClassic = onClassic)
                }
            }
            if (!showList || wide) {
                Column(Modifier.weight(if (wide) 0.55f else 1f).fillMaxSize().verticalScroll(rememberScrollState()).padding(Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    when {
                        importing -> ImportPanel(draft, vm, sel)
                        selected != null -> SongDetail(selected, ui, sel, vm, openStudio, openListen, onSimplify, onEdit = { editing = it }, onImportFile = { openFile.launch(arrayOf("*/*")) },
                            onImportAudio = { openAudio.launch(arrayOf("audio/*")) }, onRename = { renaming = true }, onDelete = { confirmDelete = true })
                        else -> MessageCard("Your library", "Every file you save is kept on this phone and backed up to your backend, ready for the practice studio. Pick a song to see its versions, edit, arrange or practise it.")
                    }
                }
            }
        }
    }

    editing?.let { f -> EditDialog(f, vm, onDismiss = { editing = null }, onSave = { vm.edit(it); editing = null }) }
    if (renaming && selected != null) RenameDialog(selected.song.title, selected.song.artist, onDismiss = { renaming = false }) { t, a -> vm.rename(selected.song.id, t, a); renaming = false }
    if (confirmDelete && selected != null) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("Delete \"${selected.song.title}\"?") },
        text = { Text("Removes the song and all its versions from your library. Pieces already in the practice library stay.") },
        confirmButton = { TextButton(onClick = { vm.deleteSong(selected.song.id); confirmDelete = false }) { Text("Delete") } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
    )
}

@Composable
private fun ColumnScope.LibraryList(
    ui: LibraryUi, rows: List<LibraryRow>, sel: Int, vm: LibraryViewModel,
    onImportFile: () -> Unit, onImportAudio: () -> Unit, onClassic: () -> Unit,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        LibraryView.entries.forEachIndexed { i, v -> FilterChip(selected = ui.view == v, onClick = { vm.setView(v) }, label = { Text(v.label) }, modifier = Modifier.keyFocus(sel == i)) }
    }
    val base = LibraryView.entries.size
    if (ui.total > 8) OutlinedTextField(ui.filter, vm::setFilter, label = { Text("Filter") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
        SecondaryButton("Import MIDI / MusicXML", sel == base, onImportFile)
        SecondaryButton("From audio", sel == base + 1, onImportAudio)
    }
    if (!ui.loaded) { ProgressPanel("Loading your library", null); return }
    if (ui.total == 0) {
        MessageCard("Nothing saved yet", "Search for a song, save a Spotify match, or import a file you already have.")
    }
    var i = base + 3
    ui.sections.forEach { section ->
        section.header?.let { Text(it, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = Spacing.s)) }
        if (section.rows.isEmpty() && ui.total > 0) Text(emptyText(ui.view), style = MaterialTheme.typography.bodyMedium)
        section.rows.forEach { row ->
            val idx = i++
            LibraryRowItem(row, ui.selected?.song?.id == row.song.id, sel == idx) { vm.select(row.song.id) }
        }
    }
    SecondaryButton("Spotify wishlist: other ways to get notes", sel == base + 2, onClassic)
}

private fun emptyText(v: LibraryView) = when (v) {
    LibraryView.FAVOURITES -> "No favourites yet: tap the heart on a song."
    LibraryView.RECENT -> "Nothing practised yet."
    else -> "No songs."
}

@Composable
private fun LibraryRowItem(row: LibraryRow, selected: Boolean, focused: Boolean, onClick: () -> Unit) {
    val details = buildList {
        row.source?.let { add(it.label) }
        row.difficulty?.let { add(it.label()) }
        row.bestScore?.let { add("best ${it.toInt()}") }
        row.lastPractisedMs?.let { add("practised ${DateFormat.getDateInstance(DateFormat.SHORT).format(Date(it))}") }
        if (row.hasEasier) add("easier version")
        if (row.files.size > 1) add("${row.files.size} versions")
        if (row.pieceId == null) add("not converted yet")
    }
    ListItem(
        headlineContent = { Text(row.song.title) },
        overlineContent = row.song.artist?.let { a -> { Text(a) } },
        supportingContent = { Text(details.joinToString(" · ")) },
        trailingContent = if (row.song.favourite) ({ Icon(Icons.Filled.Favorite, contentDescription = "Favourite", tint = MaterialTheme.colorScheme.primary) }) else null,
        colors = androidx.compose.material3.ListItemDefaults.colors(containerColor = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth().keyFocus(focused).clickable(onClick = onClick),
    )
}

@Composable
private fun ImportPanel(draft: DraftState, vm: LibraryViewModel, sel: Int) {
    when (draft) {
        is DraftState.Working -> ProgressPanel(draft.stage, draft.progress, onCancel = vm.draft::cancel)
        is DraftState.Review -> ReviewPanel(draft.draft, vm.draft, sel, onSave = vm::saveImport, onDiscard = vm.draft::reset)
        is DraftState.Saving -> ReviewPanel(draft.draft, vm.draft, -1, {}, {}, saving = true)
        is DraftState.Failed -> FailedPanel(draft.message, false, sel, onRetry = vm.draft::reset, onMusicXml = {})
        else -> Unit
    }
}

@Composable
private fun SongDetail(
    row: LibraryRow, ui: LibraryUi, sel: Int, vm: LibraryViewModel, openStudio: (String) -> Unit, openListen: (String) -> Unit, onSimplify: (String) -> Unit,
    onEdit: (SongFile) -> Unit, onImportFile: () -> Unit, onImportAudio: () -> Unit, onRename: () -> Unit, onDelete: () -> Unit,
) {
    var i = 0
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(row.song.title, style = MaterialTheme.typography.headlineSmall)
            row.song.artist?.let { Text(it, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s), verticalAlignment = Alignment.CenterVertically) {
        row.pieceId?.let { id ->
            PrimaryButton("Open in studio", sel == i++, { openStudio(id) })
            SecondaryButton("Listen", sel == i++, { openListen(id) })
        }
        val favIdx = i++
        IconButton(onClick = { vm.toggleFavourite(row.song.id) }, modifier = Modifier.keyFocus(sel == favIdx)) {
            Icon(if (row.song.favourite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder, contentDescription = if (row.song.favourite) "Remove favourite" else "Favourite")
        }
    }
    Text(
        listOfNotNull(row.bestScore?.let { "Best score ${it.toInt()}" }, row.lastPractisedMs?.let { "last practised ${DateFormat.getDateInstance().format(Date(it))}" }).joinToString(" · ")
            .ifEmpty { "Not practised yet" },
        style = MaterialTheme.typography.bodyMedium,
    )
    ui.busy?.let { ProgressPanel(it, null) }
    Text("Versions", style = MaterialTheme.typography.titleMedium)
    row.files.forEach { f ->
        val preferred = f.id == row.preferred?.id
        Card(colors = CardDefaults.cardColors(containerColor = if (preferred) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (preferred) Icon(Icons.Filled.Star, contentDescription = "Preferred", tint = MaterialTheme.colorScheme.primary)
                    Text(versionTitle(f), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(start = Spacing.xs))
                }
                Text(versionDetails(f), style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    SecondaryButton(if (preferred) "Preferred" else "Prefer", sel == i++, { vm.setPreferred(f) }, enabled = !preferred)
                    SecondaryButton(if (f.pieceId != null) "Practise" else "Convert", sel == i++, { f.pieceId?.let(openStudio) ?: vm.reconvert(f) })
                    SecondaryButton("Edit", sel == i++, { onEdit(f) })
                    SecondaryButton("Easy", sel == i++, { vm.arrange(f, ArrangementLevel.EASY) }, enabled = ui.busy == null)
                    SecondaryButton("Medium", sel == i++, { vm.arrange(f, ArrangementLevel.MEDIUM) }, enabled = ui.busy == null)
                    SecondaryButton("Delete", sel == i++, { vm.deleteFile(f) })
                    f.pieceId?.let { id -> TextButton(onClick = { onSimplify(id) }) { Text("Fine-tune") } }
                }
            }
        }
    }
    Text("Add a version", style = MaterialTheme.typography.titleMedium)
    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
        SecondaryButton("Import MIDI / MusicXML", sel == i++, onImportFile)
        SecondaryButton("From audio", sel == i++, onImportAudio)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
        SecondaryButton("Rename", sel == i++, onRename)
        SecondaryButton("Delete song", sel == i++, onDelete)
    }
}

private fun versionTitle(f: SongFile) = buildString {
    append(f.displayName ?: f.source.label)
    if (f.arrangementLevel != ArrangementLevel.FULL) append(" · ${f.arrangementLevel.name.lowercase()}")
}

private fun versionDetails(f: SongFile) = buildList {
    add(f.source.label)
    f.difficulty?.let { add(it.label()) }
    f.matchScore?.let { add("match $it") }
    f.durationSec?.let { add(formatDuration(it)) }
    if (f.transposeSemitones != 0) add("key ${if (f.transposeSemitones > 0) "+" else ""}${f.transposeSemitones}")
    if (f.tempoPercent != 100) add("tempo ${f.tempoPercent}%")
    if (f.trimStartMs != null || f.trimEndMs != null) add("trimmed")
    if (f.localPath == null) add("downloads on next sync")
}.joinToString(" · ")

@Composable
private fun RenameDialog(title: String, artist: String?, onDismiss: () -> Unit, onSave: (String, String?) -> Unit) {
    var t by rememberSaveable { mutableStateOf(title) }
    var a by rememberSaveable { mutableStateOf(artist.orEmpty()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                OutlinedTextField(t, { t = it }, label = { Text("Title") }, singleLine = true)
                OutlinedTextField(a, { a = it }, label = { Text("Artist") }, singleLine = true)
            }
        },
        confirmButton = { TextButton(onClick = { onSave(t, a) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Edit a version: name, piano tracks, key, tempo and section. Saving re-converts the practice piece. */
@Composable
private fun EditDialog(file: SongFile, vm: LibraryViewModel, onDismiss: () -> Unit, onSave: (SongFile) -> Unit) {
    var name by remember { mutableStateOf(file.displayName.orEmpty()) }
    var tracks by remember { mutableStateOf(file.pianoTracks) }
    var transpose by remember { mutableStateOf(file.transposeSemitones) }
    var tempo by remember { mutableStateOf(file.tempoPercent) }
    var start by remember { mutableStateOf(file.trimStartMs?.let { (it / 1000).toString() }.orEmpty()) }
    var end by remember { mutableStateOf(file.trimEndMs?.let { (it / 1000).toString() }.orEmpty()) }
    var available by remember { mutableStateOf<List<TrackInfo>?>(null) }
    LaunchedEffect(file.id) { available = vm.tracks(file) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit version") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true)
                Text("Piano part", style = MaterialTheme.typography.titleSmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = tracks.isEmpty(), onCheckedChange = { if (it) tracks = emptyList() })
                    Text("Let the app pick melody and chords")
                }
                available?.filter { !it.isDrums && it.noteCount > 0 }?.forEach { t ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = t.index in tracks, onCheckedChange = { on -> tracks = if (on) (tracks + t.index).sorted() else tracks - t.index })
                        Text((t.name?.takeIf { it.isNotBlank() } ?: "Track ${t.index + 1}") + " · ${t.role} · ${t.noteCount} notes")
                    }
                } ?: Text("Reading tracks…", style = MaterialTheme.typography.bodySmall)
                Stepper("Key", "${if (transpose > 0) "+" else ""}$transpose semitones", { transpose = (transpose - 1).coerceAtLeast(-12) }, { transpose = (transpose + 1).coerceAtMost(12) })
                Stepper("Tempo", "$tempo%", { tempo = (tempo - 5).coerceAtLeast(40) }, { tempo = (tempo + 5).coerceAtMost(150) })
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    OutlinedTextField(start, { start = it.filter(Char::isDigit) }, label = { Text("Start (s)") }, singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField(end, { end = it.filter(Char::isDigit) }, label = { Text("End (s)") }, singleLine = true, modifier = Modifier.weight(1f))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onSave(file.copy(
                    displayName = name.trim().ifBlank { null }, pianoTracks = tracks, transposeSemitones = transpose, tempoPercent = tempo,
                    trimStartMs = start.toLongOrNull()?.times(1000), trimEndMs = end.toLongOrNull()?.times(1000)?.takeIf { e -> e > (start.toLongOrNull() ?: 0) * 1000 },
                ))
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun Stepper(label: String, value: String, onMinus: () -> Unit, onPlus: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
        Text(label, modifier = Modifier.weight(1f))
        TextButton(onClick = onMinus) { Text("−") }
        Text(value)
        TextButton(onClick = onPlus) { Text("+") }
    }
}
