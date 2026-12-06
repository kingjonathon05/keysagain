package app.keysagain.importer.findnotes

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.keysagain.importer.common.MessageCard
import app.keysagain.importer.common.PrimaryButton
import app.keysagain.importer.common.SecondaryButton
import app.keysagain.importer.common.keyFocus
import app.keysagain.model.PickedSong
import app.keysagain.model.TopRange
import app.keysagain.ui.Spacing

@Composable
fun SpotifyTab(
    vm: SpotifyViewModel,
    tabActions: List<() -> Unit>,
    snack: (String, String?, (() -> Unit)?) -> Unit,
    openStudio: (String) -> Unit,
    onConnect: () -> Unit,
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val preview by vm.preview.state.collectAsStateWithLifecycle()
    val askNotify = rememberNotificationPermission()
    var reviewing by rememberSaveable { mutableStateOf<String?>(null) }
    var showPlaylists by rememberSaveable { mutableStateOf(false) }
    var showAdd by rememberSaveable { mutableStateOf(false) }

    // Poll find-all only while this tab is on screen and resumed.
    LifecycleResumeEffect(Unit) {
        vm.setVisible(true)
        onPauseOrDispose { vm.setVisible(false) }
    }
    LaunchedEffect(ui.message) { ui.message?.let { snack(it, null, null); vm.clearMessage() } }

    val connected = ui.paired && ui.spotifyConnected != false
    val reviewSong = ui.review.firstOrNull { it.spotifyTrackId == reviewing }
    val onSaved: (String?) -> Unit = { id -> snack("Saved to your library", if (id != null) "Open in studio" else null) { id?.let(openStudio) } }

    val own: List<() -> Unit> = when {
        !connected -> listOf(onConnect)
        preview != PreviewState.Idle && reviewSong != null -> previewActions(preview, vm.preview, vm.player, onSaved).take(1) + listOf(
            { (preview as? PreviewState.Ready)?.result?.let { vm.confirm(reviewSong, it) } ?: Unit },
            { vm.preview.close() },
        )
        reviewSong != null -> buildList {
            SpotifyLogic.candidates(reviewSong).forEach { r -> add { vm.listen(reviewSong, r) } }
            add { vm.reject(reviewSong); reviewing = null }
            add { vm.hide(reviewSong); reviewing = null }
            add { reviewing = null }
        }
        else -> buildList {
            add { askNotify(); vm.startFindAll() }
            if (ui.review.isNotEmpty()) add { reviewing = ui.review.first().spotifyTrackId }
            add { vm.loadPlaylists(); showPlaylists = true }
            add { showAdd = true }
            TopRange.entries.forEach { r -> add { vm.setRange(r) } }
            ui.songs.forEach { p -> add { songAction(p, vm) { reviewing = it } } }
        }
    }
    val sel = rememberTabKeyNav(tabActions, own) - tabActions.size

    if (!connected) {
        Column(Modifier.fillMaxSize().padding(Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
            MessageCard(
                if (!ui.paired) "Connect your backend" else "Connect Spotify",
                if (!ui.paired) "The Spotify tab and \"Find all\" run on your Keys Again backend. Pair it in Connections, then sign in to Spotify there."
                else "Sign in with Spotify in Connections. Then pick playlists and songs here; nothing else from Spotify appears.",
            ) { PrimaryButton("Open Connections", sel == 0, onConnect) }
        }
        return
    }

    rememberWide { wide ->
        Row(Modifier.fillMaxSize()) {
            Column(Modifier.weight(1f).fillMaxSize().padding(horizontal = Spacing.m)) {
                if (reviewSong != null && !wide) {
                    Column(Modifier.verticalScroll(rememberScrollState())) { ReviewCard(reviewSong, vm, sel, onClose = { reviewing = null }) }
                } else {
                    Header(ui, vm, sel, onFindAll = { askNotify(); vm.startFindAll() }, onReview = { reviewing = ui.review.firstOrNull()?.spotifyTrackId },
                        onPlaylists = { vm.loadPlaylists(); showPlaylists = true }, onAdd = { showAdd = true })
                    val base = 3 + (if (ui.review.isNotEmpty()) 1 else 0) + TopRange.entries.size
                    if (ui.loading && ui.songs.isEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (ui.songs.isEmpty() && !ui.loading) {
                        MessageCard("No songs picked yet", "Follow a playlist or add single songs. They're sorted by how often you listen, and \"Find all\" looks for notes for each one.")
                    }
                    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                        items(ui.songs.size, key = { ui.songs[it].spotifyTrackId }) { i ->
                            PickedRow(ui.songs[i], ui.searching.contains(ui.songs[i].spotifyTrackId), sel == base + i, vm) { reviewing = it }
                        }
                        item {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked = ui.showHidden, onCheckedChange = vm::setShowHidden)
                                Text("Show hidden songs")
                            }
                        }
                    }
                }
            }
            if (wide && reviewSong != null) {
                Column(Modifier.weight(1f).fillMaxSize().verticalScroll(rememberScrollState()).padding(Spacing.m)) {
                    ReviewCard(reviewSong, vm, sel, onClose = { reviewing = null })
                }
            }
        }
        // Listening to a candidate: the preview sheet with Confirm / close.
        if (reviewSong != null && preview != PreviewState.Idle) {
            PreviewSheet(vm.preview, vm.player, -1, onSaved, showSave = false) {
                val ready = preview as? PreviewState.Ready
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    PrimaryButton("Confirm this one", sel == 1, { ready?.result?.let { vm.confirm(reviewSong, it) } }, enabled = ready != null)
                    SecondaryButton("Back to the list", sel == 2, vm.preview::close)
                }
            }
        }
    }

    if (showPlaylists) PlaylistDialog(vm, onDismiss = { showPlaylists = false })
    if (showAdd) AddSongDialog(vm, onDismiss = { showAdd = false })
}

/** What Confirm does on a song row: review it, open the saved piece, or search again. */
private fun songAction(p: PickedSong, vm: SpotifyViewModel, review: (String) -> Unit) = when (SpotifyLogic.status(p)) {
    PickedStatus.REVIEW -> review(p.spotifyTrackId)
    PickedStatus.HIDDEN -> vm.unhide(p)
    PickedStatus.SAVED -> Unit
    else -> vm.searchAgain(p)
}

@Composable
private fun Header(ui: SpotifyUi, vm: SpotifyViewModel, sel: Int, onFindAll: () -> Unit, onReview: () -> Unit, onPlaylists: () -> Unit, onAdd: () -> Unit) {
    Column(Modifier.padding(vertical = Spacing.s), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
        val fa = ui.findAll
        if (fa?.running == true) {
            Text("Finding notes: ${fa.done} of ${fa.total}" + (fa.currentTitle?.let { " · $it" } ?: ""), style = MaterialTheme.typography.titleSmall)
            LinearProgressIndicator(progress = { if (fa.total == 0) 0f else fa.done.toFloat() / fa.total }, modifier = Modifier.fillMaxWidth())
            Text("${fa.saved} saved · ${fa.review} to review · ${fa.notFound} not found. You'll get a notification when it's done.", style = MaterialTheme.typography.bodySmall)
        } else if (fa?.finishedAtMs != null && fa.total > 0) {
            Text("Last find-all: ${fa.saved} saved, ${fa.review} to review, ${fa.notFound} not found", style = MaterialTheme.typography.bodySmall)
        }
        var i = 0
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            PrimaryButton(if (fa?.running == true) "Finding…" else "Find all", sel == i++, onFindAll, enabled = fa?.running != true)
            if (ui.review.isNotEmpty()) SecondaryButton("Review ${ui.review.size}", sel == i++, onReview)
            SecondaryButton("Playlists", sel == i++, onPlaylists)
            SecondaryButton("Add a song", sel == i++, onAdd)
        }
        Text("Auto-saves matches scoring ${ui.threshold}+; the rest wait for a quick listen.", style = MaterialTheme.typography.bodySmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.xs), verticalArrangement = Arrangement.Center) {
            Text("Most played over", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = Spacing.s, end = Spacing.xs))
            TopRange.entries.forEach { r -> FilterChip(selected = ui.range == r, onClick = { vm.setRange(r) }, label = { Text(r.label()) }, modifier = Modifier.keyFocus(sel == i++)) }
        }
    }
}

@Composable
private fun PickedRow(p: PickedSong, searching: Boolean, focused: Boolean, vm: SpotifyViewModel, review: (String) -> Unit) {
    val status = SpotifyLogic.status(p, searching)
    ListItem(
        headlineContent = { Text(p.title) },
        supportingContent = {
            Text(listOfNotNull(p.artist, p.topRank?.let { "#$it in your top tracks" }, p.match.bestResult?.let { "best match ${it.matchScore}" }).joinToString(" · "))
        },
        trailingContent = {
            Column(horizontalAlignment = Alignment.End) {
                StatusChip(status)
                Row {
                    when (status) {
                        PickedStatus.REVIEW -> TextButton(onClick = { review(p.spotifyTrackId) }) { Text("Review") }
                        PickedStatus.NOT_FOUND, PickedStatus.NOT_SEARCHED -> TextButton(onClick = { vm.searchAgain(p) }) { Text("Search") }
                        PickedStatus.HIDDEN -> TextButton(onClick = { vm.unhide(p) }) { Text("Unhide") }
                        else -> Unit
                    }
                    if (status != PickedStatus.HIDDEN) TextButton(onClick = { vm.hide(p) }) { Text("Hide") }
                    if (p.fromPlaylists.isEmpty()) TextButton(onClick = { vm.unpick(p) }) { Text("Remove") }
                }
            }
        },
        modifier = Modifier.fillMaxWidth().keyFocus(focused),
    )
}

@Composable
private fun ReviewCard(p: PickedSong, vm: SpotifyViewModel, sel: Int, onClose: () -> Unit) {
    val candidates = SpotifyLogic.candidates(p)
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
        Text("Needs a look", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.tertiary)
        Text(p.title, style = MaterialTheme.typography.headlineSmall)
        Text(p.artist, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("Listen to the best match and the alternatives, then confirm the right one.", style = MaterialTheme.typography.bodyMedium)
        var i = 0
        candidates.forEachIndexed { n, r ->
            ListItem(
                headlineContent = { Text((if (n == 0) "Best: " else "") + r.title) },
                supportingContent = { Text(r.summary()) },
                trailingContent = {
                    Row {
                        TextButton(onClick = { vm.listen(p, r) }) { Text("Listen") }
                        TextButton(onClick = { vm.confirm(p, r); onClose() }) { Text("Confirm") }
                    }
                },
                modifier = Modifier.fillMaxWidth().keyFocus(sel == i++),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            SecondaryButton("Not this", sel == i++, { vm.reject(p); onClose() })
            SecondaryButton("Hide", sel == i++, { vm.hide(p); onClose() })
            SecondaryButton("Close", sel == i++, onClose)
        }
    }
}

@Composable
private fun PlaylistDialog(vm: SpotifyViewModel, onDismiss: () -> Unit) {
    val lists by vm.playlists.collectAsStateWithLifecycle()
    var chosen by remember(lists) { mutableStateOf(lists.orEmpty().filter { it.followed }.map { it.id }.toSet()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Follow playlists") },
        text = {
            val l = lists
            when {
                l == null -> CircularProgressIndicator()
                l.isEmpty() -> Text("No playlists found.")
                else -> LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(l, key = { it.id }) { p ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = p.id in chosen, onCheckedChange = { on -> chosen = if (on) chosen + p.id else chosen - p.id })
                            Column {
                                Text(p.name)
                                Text(listOfNotNull(p.owner, "${p.trackCount} songs").joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { vm.follow(chosen.toList()); onDismiss() }, enabled = lists != null) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun AddSongDialog(vm: SpotifyViewModel, onDismiss: () -> Unit) {
    var q by rememberSaveable { mutableStateOf("") }
    val results by vm.trackResults.collectAsStateWithLifecycle()
    var searched by remember { mutableStateOf(false) }
    DisposableEffect(Unit) { onDispose { vm.trackResults.value = null } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add a song") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                OutlinedTextField(q, { q = it }, label = { Text("Search Spotify") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                TextButton(onClick = { searched = true; vm.searchTracks(q) }) { Text("Search") }
                val r = results
                if (searched && r == null) CircularProgressIndicator()
                if (r != null) LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(r, key = { it.id }) { t ->
                        ListItem(
                            headlineContent = { Text(t.title) },
                            supportingContent = { Text("${t.artist} · ${formatDuration((t.durationMs / 1000).toInt())}") },
                            trailingContent = { TextButton(onClick = { vm.pick(t) }) { Text("Add") } },
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}
