package app.keysagain.importer.songs

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Link
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.keysagain.importer.common.ActionCard
import app.keysagain.importer.common.AdaptivePanes
import app.keysagain.importer.common.MessageCard
import app.keysagain.importer.common.PrimaryButton
import app.keysagain.importer.common.ProgressPanel
import app.keysagain.importer.common.SecondaryButton
import app.keysagain.importer.common.keyFocus
import app.keysagain.importer.common.rememberKeyNavActions
import app.keysagain.importer.importing.ChartForm
import app.keysagain.importer.importing.ChordChartEditor
import app.keysagain.importer.importing.DraftController
import app.keysagain.importer.importing.DraftState
import app.keysagain.importer.importing.FailedPanel
import app.keysagain.importer.importing.ImportService
import app.keysagain.importer.importing.ReviewPanel
import app.keysagain.importer.leadsheet.LeadSheetOptions
import app.keysagain.model.ArrangementLevel
import app.keysagain.model.Piece
import app.keysagain.model.PieceLibrary
import app.keysagain.model.Song
import app.keysagain.model.SongRepository
import app.keysagain.model.WishlistStatus
import app.keysagain.ui.AppNavigator
import app.keysagain.ui.AppScreen
import app.keysagain.ui.Routes
import app.keysagain.ui.Spacing
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class SongRow(val song: Song, val piece: Piece?, val arrangements: Map<ArrangementLevel, Piece>)

data class SongsUi(val loaded: Boolean = false, val rows: List<SongRow> = emptyList(), val selected: SongRow? = null, val arranging: Boolean = false, val message: String? = null)

/** Joins the Spotify wishlist with the library: which song has notes, and which arrangements exist. */
object SongRows {
    fun build(songs: List<Song>, pieces: List<Piece>): List<SongRow> {
        val byId = pieces.associateBy { it.id }
        val children = pieces.filter { it.parentPieceId != null }.groupBy { it.parentPieceId!! }
        val rank = mapOf(WishlistStatus.LEARNING to 0, WishlistStatus.HAVE_NOTES to 1, WishlistStatus.WANT to 2, WishlistStatus.LEARNED to 3)
        return songs.map { s ->
            val piece = s.linkedPieceId?.let { byId[it] }
            // If the linked piece is itself an arrangement, use its parent as the full version.
            val full = piece?.parentPieceId?.let { byId[it] } ?: piece
            val arr = HashMap<ArrangementLevel, Piece>()
            if (full != null) {
                arr[ArrangementLevel.FULL] = full
                children[full.id].orEmpty().forEach { c -> if (c.arrangementLevel != ArrangementLevel.FULL) arr.putIfAbsent(c.arrangementLevel, c) }
            }
            SongRow(s, full, arr)
        }.sortedWith(compareBy<SongRow>({ rank[it.song.wishlistStatus] ?: 9 }, { it.song.title.lowercase() }))
    }
}

@HiltViewModel
class SongsViewModel @Inject constructor(
    private val songs: SongRepository,
    private val library: PieceLibrary,
    private val service: ImportService,
    private val findNotes: app.keysagain.importer.findnotes.FindNotesService,
) : ViewModel() {
    val draft = DraftController(viewModelScope, service)
    private val selectedId = MutableStateFlow<String?>(null)
    private val arranging = MutableStateFlow(false)
    private val message = MutableStateFlow<String?>(null)

    val ui: StateFlow<SongsUi> = combine(songs.observeWishlist(), library.observePieces(), selectedId, arranging, message) { s, p, sel, arr, msg ->
        val rows = SongRows.build(s, p)
        SongsUi(true, rows, rows.firstOrNull { it.song.spotifyTrackId == sel }, arr, msg)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SongsUi())

    fun select(id: String?) { selectedId.value = id; draft.reset(); message.value = null }

    private fun current(): Song? = ui.value.selected?.song

    fun importFile(uri: Uri) { val song = current() ?: return; draft.run("Opening file") { p -> service.importFile(uri, p).forSong(song) } }
    fun importAudio(uri: Uri) { val song = current() ?: return; draft.run("Decoding audio") { p -> service.songFromAudio(uri, song.title, p).forSong(song) } }
    fun chords(text: String, options: LeadSheetOptions) { val song = current() ?: return; draft.run("Building lead sheet") { service.leadSheet(text, song.title, options).forSong(song) } }

    private fun app.keysagain.importer.importing.ImportDraft.forSong(song: Song) =
        copy(score = score.copy(composer = score.composer ?: song.artist), suggestedTitle = song.title)

    fun save() {
        val song = current() ?: return
        draft.save(tags = listOf("song", "spotify:${song.spotifyTrackId}")) { piece ->
            songs.link(song.spotifyTrackId, piece.id)
            // Also a Find Notes library entry (a version of this song), so it shows in Library and syncs.
            runCatching {
                library.score(piece.id)?.let { score ->
                    findNotes.saveImportedPiece(piece, score, app.keysagain.importer.findnotes.SongRef(song.title, song.artist, song.spotifyTrackId))
                }
            }
            if (song.wishlistStatus == WishlistStatus.WANT) songs.setStatus(song.spotifyTrackId, WishlistStatus.HAVE_NOTES)
        }
    }

    fun setStatus(status: WishlistStatus) { val song = current() ?: return; viewModelScope.launch { songs.setStatus(song.spotifyTrackId, status) } }

    /** Makes the missing easy and medium versions of the selected song. */
    fun makeArrangements() {
        val row = ui.value.selected ?: return
        val full = row.piece ?: return
        arranging.value = true
        viewModelScope.launch {
            try {
                val score = library.score(full.id) ?: error("The notes for this song are missing")
                for (level in listOf(ArrangementLevel.EASY, ArrangementLevel.MEDIUM)) {
                    if (row.arrangements[level] == null) service.saveArrangement(full, score, level)
                }
                message.value = "Easy and medium versions are ready."
            } catch (e: Exception) {
                message.value = "Couldn't arrange: ${e.message}"
            } finally { arranging.value = false }
        }
    }
}

private enum class NotesMode { NONE, CHORDS }

@Composable
fun SongsScreen(nav: AppNavigator, vm: SongsViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val draft by vm.draft.state.collectAsStateWithLifecycle()
    var mode by rememberSaveable { mutableStateOf(NotesMode.NONE) }
    val chart = rememberSaveable { mutableStateOf(ChartForm()) }
    val openFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::importFile) }
    val openAudio = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::importAudio) }
    val selected = ui.selected

    val detailActions: List<() -> Unit> = selected?.let { row ->
        when (val d = draft) {
            is DraftState.Working -> listOf(vm.draft::cancel)
            is DraftState.Review -> listOf(vm::save, vm.draft::reset)
            is DraftState.Failed -> listOf({ vm.draft.reset() })
            is DraftState.Saving -> emptyList()
            DraftState.Idle, is DraftState.Saved -> if (mode == NotesMode.CHORDS) {
                listOf({ vm.chords(chart.value.text, chart.value.options()); mode = NotesMode.NONE }, { mode = NotesMode.NONE })
            } else buildList {
                ArrangementLevel.entries.reversed().forEach { level -> row.arrangements[level]?.let { p -> add { nav.go(Routes.studio(pieceId = p.id)) } } }
                if (row.piece != null && (row.arrangements[ArrangementLevel.EASY] == null || row.arrangements[ArrangementLevel.MEDIUM] == null)) add(vm::makeArrangements)
                add { openFile.launch(arrayOf("*/*")) }
                add { openAudio.launch(arrayOf("audio/*")) }
                add { mode = NotesMode.CHORDS }
            }
        }
    } ?: emptyList()
    val listActions: List<() -> Unit> = if (ui.rows.isEmpty()) listOf({ nav.go(Routes.CONNECTIONS) }) else ui.rows.map { r -> { vm.select(r.song.spotifyTrackId) } }
    val actions = if (selected != null) detailActions else listActions
    val sel = rememberKeyNavActions(actions.size, onConfirm = { actions[it]() })

    AppScreen(
        "Your songs",
        onBack = { if (selected != null) { vm.select(null); mode = NotesMode.NONE } else nav.back() },
        actions = { IconButton(onClick = { nav.go(Routes.CONNECTIONS) }) { Icon(Icons.Filled.Link, contentDescription = "Connections") } },
    ) { pad ->
        AdaptivePanes(
            modifier = Modifier.padding(pad),
            primaryWeight = 0.42f,
            compactShowsSecondaryOnly = selected != null,
            primary = { SongList(ui, if (selected == null) sel else -1, vm::select, onConnect = { nav.go(Routes.CONNECTIONS) }) },
            secondary = {
                if (selected == null) {
                    if (ui.rows.isNotEmpty()) MessageCard("Get the notes", "Pick a song, then bring its notes in one of three ways: a MIDI or MusicXML arrangement you've downloaded, a recording you own, or just its chord chart.")
                } else SongDetail(selected, ui, draft, mode, sel, chart, vm, nav,
                    onImportFile = { openFile.launch(arrayOf("*/*")) },
                    onImportAudio = { openAudio.launch(arrayOf("audio/*")) },
                    onChords = { mode = NotesMode.CHORDS },
                    onChordsDone = { mode = NotesMode.NONE })
            },
        )
    }
}

@Composable
private fun ColumnScope.SongList(ui: SongsUi, sel: Int, onSelect: (String) -> Unit, onConnect: () -> Unit) {
    if (!ui.loaded) { ProgressPanel("Loading your wishlist", null); return }
    if (ui.rows.isEmpty()) {
        MessageCard(
            "Connect Spotify",
            "Sign in with Spotify to pull your liked songs and playlists into a \"want to learn\" list. Spotify supplies the list; the notes come from files you bring.",
        ) { PrimaryButton("Open Connections", sel == 0, onConnect) }
        return
    }
    Text("Want to learn", style = MaterialTheme.typography.titleLarge)
    ui.rows.forEachIndexed { i, row ->
        val isSelected = ui.selected?.song?.spotifyTrackId == row.song.spotifyTrackId
        ListItem(
            headlineContent = { Text(row.song.title) },
            supportingContent = { Text(row.song.artist) },
            leadingContent = {
                Box(Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
                    Text(row.song.title.take(1).uppercase(), style = MaterialTheme.typography.titleMedium)
                }
            },
            trailingContent = { StatusLabel(row.song.wishlistStatus) },
            colors = ListItemDefaults.colors(containerColor = if (isSelected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth().keyFocus(sel == i).clickable { onSelect(row.song.spotifyTrackId) },
        )
    }
}

@Composable
private fun StatusLabel(status: WishlistStatus) {
    val text = when (status) { WishlistStatus.WANT -> "Want"; WishlistStatus.HAVE_NOTES -> "Has notes"; WishlistStatus.LEARNING -> "Learning"; WishlistStatus.LEARNED -> "Learned" }
    AssistChip(onClick = {}, label = { Text(text) })
}

@Composable
private fun ColumnScope.SongDetail(
    row: SongRow,
    ui: SongsUi,
    draft: DraftState,
    mode: NotesMode,
    sel: Int,
    chart: MutableState<ChartForm>,
    vm: SongsViewModel,
    nav: AppNavigator,
    onImportFile: () -> Unit,
    onImportAudio: () -> Unit,
    onChords: () -> Unit,
    onChordsDone: () -> Unit,
) {
    Text(row.song.title, style = MaterialTheme.typography.headlineSmall)
    Text(row.song.artist, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
        WishlistStatus.entries.forEach { st ->
            FilterChip(selected = row.song.wishlistStatus == st, onClick = { vm.setStatus(st) }, label = {
                Text(when (st) { WishlistStatus.WANT -> "Want"; WishlistStatus.HAVE_NOTES -> "Has notes"; WishlistStatus.LEARNING -> "Learning"; WishlistStatus.LEARNED -> "Learned" })
            })
        }
    }
    when (draft) {
        is DraftState.Working -> { ProgressPanel(draft.stage, draft.progress, onCancel = vm.draft::cancel); return }
        is DraftState.Review -> { ReviewPanel(draft.draft, vm.draft, sel, onSave = vm::save, onDiscard = vm.draft::reset); return }
        is DraftState.Saving -> { ReviewPanel(draft.draft, vm.draft, -1, {}, {}, saving = true); return }
        is DraftState.Failed -> { FailedPanel(draft.message, false, sel, onRetry = vm.draft::reset, onMusicXml = {}); return }
        is DraftState.Saved, DraftState.Idle -> Unit
    }
    if (mode == NotesMode.CHORDS) {
        ChordChartEditor(chart, sel, onBuild = { vm.chords(chart.value.text, chart.value.options()); onChordsDone() }, onCancel = onChordsDone)
        return
    }
    var idx = 0
    if (row.piece != null) {
        Text("Practise", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            ArrangementLevel.entries.reversed().forEach { level ->
                val p = row.arrangements[level]
                if (p != null) {
                    val i = idx++
                    val label = level.name.lowercase().replaceFirstChar { it.uppercase() }
                    if (level == ArrangementLevel.FULL) PrimaryButton(label, sel == i, { nav.go(Routes.studio(pieceId = p.id)) })
                    else SecondaryButton(label, sel == i, { nav.go(Routes.studio(pieceId = p.id)) })
                }
            }
        }
        if (row.arrangements[ArrangementLevel.EASY] == null || row.arrangements[ArrangementLevel.MEDIUM] == null) {
            val i = idx++
            SecondaryButton(if (ui.arranging) "Arranging…" else "Make easy and medium versions", sel == i, vm::makeArrangements, enabled = !ui.arranging)
        }
        SecondaryButton("Fine-tune in the simplifier", false, { nav.go(Routes.simplify(row.piece.id)) })
        ui.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        Text("Replace the notes", style = MaterialTheme.typography.titleMedium)
    } else {
        Text("Get the notes", style = MaterialTheme.typography.titleMedium)
    }
    ActionCard("Import MIDI or MusicXML", "An arrangement you've downloaded, e.g. from MuseScore.", null, sel == idx, onImportFile); idx++
    ActionCard("From a recording you own", "On-device transcription turns audio into a melody and chords.", null, sel == idx, onImportAudio); idx++
    ActionCard("Chords only", "Type or paste the chord chart; the app builds a lead sheet.", null, sel == idx, onChords)
}
