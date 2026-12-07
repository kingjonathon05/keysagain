package app.keysagain.learn.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material3.FilledTonalButton
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.keysagain.learn.common.Adaptive
import app.keysagain.learn.common.EmptyState
import app.keysagain.learn.common.LearnRoutes
import app.keysagain.learn.common.LearnScreen
import app.keysagain.learn.common.LearnServices
import app.keysagain.model.ArrangementLevel
import app.keysagain.model.Piece
import app.keysagain.model.ScoreSource
import app.keysagain.model.Session
import app.keysagain.ui.AppNavigator
import app.keysagain.ui.KeyNav
import app.keysagain.ui.OnKeyNav
import app.keysagain.ui.Routes
import app.keysagain.ui.Spacing
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject
import kotlin.math.roundToInt

enum class LibraryFilter(val label: String) { ALL("All"), BUILT_IN("Built-in"), MINE("My imports"), EASY("Easy"), PRACTISED("Practised") }

data class PieceRow(val piece: Piece, val bestScore: Double?, val takes: Int)

data class LibraryState(
    val loading: Boolean = true,
    val query: String = "",
    val filter: LibraryFilter = LibraryFilter.ALL,
    val rows: List<PieceRow> = emptyList(),
    val selectedId: String? = null,
) {
    val selected: PieceRow? get() = rows.find { it.piece.id == selectedId }
}

/** Filtering / sorting logic, separate for unit tests. */
object LibraryLogic {
    fun rows(pieces: List<Piece>, sessions: List<Session>, query: String, filter: LibraryFilter): List<PieceRow> {
        val byPiece = sessions.filter { it.pieceId != null }.groupBy { it.pieceId!! }
        val q = query.trim().lowercase()
        return pieces.asSequence()
            .filter { q.isEmpty() || it.title.lowercase().contains(q) || it.composer?.lowercase()?.contains(q) == true || it.tags.any { t -> t.lowercase().contains(q) } }
            .filter {
                when (filter) {
                    LibraryFilter.ALL -> true
                    LibraryFilter.BUILT_IN -> it.source == ScoreSource.BUILT_IN
                    LibraryFilter.MINE -> it.source != ScoreSource.BUILT_IN && it.source != ScoreSource.GENERATED
                    LibraryFilter.EASY -> it.difficulty <= 3 || it.arrangementLevel == ArrangementLevel.EASY
                    LibraryFilter.PRACTISED -> byPiece.containsKey(it.id)
                }
            }
            .map { p -> val s = byPiece[p.id].orEmpty(); PieceRow(p, s.mapNotNull { it.overallScore }.maxOrNull(), s.size) }
            .sortedWith(compareBy<PieceRow>({ it.piece.amebGrade ?: (it.piece.difficulty / 1.5) }, { it.piece.title.lowercase() }))
            .toList()
    }
}

@HiltViewModel
class LibraryViewModel @Inject constructor(s: LearnServices) : ViewModel() {
    private val query = MutableStateFlow("")
    private val filter = MutableStateFlow(LibraryFilter.ALL)
    private val selected = MutableStateFlow<String?>(null)

    val state: StateFlow<LibraryState> = combine(
        s.pieces.observePieces().catch { emit(emptyList()) },
        s.sessions.observeSessions(0).catch { emit(emptyList()) },
        query, filter, selected,
    ) { pieces, sessions, q, f, sel ->
        LibraryState(false, q, f, LibraryLogic.rows(pieces, sessions, q, f), sel)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LibraryState())

    fun setQuery(q: String) { query.value = q }
    fun setFilter(f: LibraryFilter) { filter.value = f }
    fun select(id: String?) { selected.value = id }
    fun move(delta: Int) {
        val rows = state.value.rows
        if (rows.isEmpty()) return
        val i = rows.indexOfFirst { it.piece.id == selected.value }
        selected.value = rows[(if (i < 0) 0 else i + delta).mod(rows.size)].piece.id
    }
}

@Composable
fun LibraryRoute(nav: AppNavigator, vm: LibraryViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    OnKeyNav { k ->
        when (k) {
            KeyNav.Next -> vm.move(1)
            KeyNav.Previous -> vm.move(-1)
            KeyNav.Confirm -> state.selected?.let { nav.go(LearnRoutes.studio(pieceId = it.piece.id, mode = LearnRoutes.MODE_WAIT)) }
            else -> Unit
        }
    }
    LearnScreen("Library", onBack = nav::back, actions = {
        IconButton(onClick = { nav.go(Routes.IMPORT) }) { Icon(Icons.Filled.Download, contentDescription = "Import MusicXML or MIDI") }
        IconButton(onClick = { nav.go(Routes.SCAN) }) { Icon(Icons.Filled.CameraAlt, contentDescription = "Scan sheet music") }
        IconButton(onClick = { nav.go(Routes.SONGS) }) { Icon(Icons.Filled.MusicNote, contentDescription = "Find Notes") }
    }) { pad ->
        Adaptive(Modifier.padding(pad)) { layout ->
            if (layout.twoPane) {
                Row(Modifier.fillMaxSize()) {
                    PieceList(state, vm, Modifier.weight(1f).fillMaxHeight(), onListen = { nav.go(LearnRoutes.listen(it)) })
                    Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(Spacing.m)) {
                        state.selected?.let { PieceDetail(it, nav) } ?: EmptyState("Pick a piece", "Its details and practice options appear here.")
                    }
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    state.selected?.let { Card(Modifier.padding(Spacing.m)) { Column(Modifier.padding(Spacing.m)) { PieceDetail(it, nav) } } }
                    PieceList(state, vm, Modifier.weight(1f), onListen = { nav.go(LearnRoutes.listen(it)) })
                }
            }
        }
    }
}

@Composable
private fun PieceList(state: LibraryState, vm: LibraryViewModel, modifier: Modifier, onListen: (String) -> Unit) {
    Column(modifier) {
        OutlinedTextField(
            value = state.query, onValueChange = vm::setQuery, modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.m),
            leadingIcon = { Icon(Icons.Filled.Search, null) }, placeholder = { Text("Search title, composer, tag") }, singleLine = true,
        )
        LazyRow(contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = Spacing.m), horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            items(LibraryFilter.entries) { f -> FilterChip(selected = state.filter == f, onClick = { vm.setFilter(f) }, label = { Text(f.label) }) }
        }
        if (!state.loading && state.rows.isEmpty()) {
            EmptyState("No pieces here yet", "Import MusicXML or MIDI, scan a page, or clear the filter.")
        }
        LazyColumn(Modifier.fillMaxSize()) {
            items(state.rows, key = { it.piece.id }) { row ->
                val p = row.piece
                ListItem(
                    headlineContent = { Text(p.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = { Text(listOfNotNull(p.composer, p.amebGrade?.let { "Grade ${trimGrade(it)}" }, p.arrangementLevel.takeIf { it != ArrangementLevel.FULL }?.name?.lowercase()).joinToString(" · ")) },
                    trailingContent = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            row.bestScore?.let { Text("${it.roundToInt()}%") }
                            IconButton(onClick = { onListen(p.id) }) { Icon(Icons.Filled.Headphones, contentDescription = "Listen to ${p.title}") }
                        }
                    },
                    colors = if (row.piece.id == state.selectedId) ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.secondaryContainer) else ListItemDefaults.colors(),
                    modifier = Modifier.clickable { vm.select(p.id) },
                )
            }
        }
    }
}

private fun trimGrade(g: Double) = if (g % 1.0 == 0.0) g.toInt().toString() else g.toString()

@Composable
private fun PieceDetail(row: PieceRow, nav: AppNavigator) {
    val p = row.piece
    Text(p.title, style = MaterialTheme.typography.headlineSmall)
    p.composer?.let { Text(it, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    Text(
        listOfNotNull(p.amebGrade?.let { "AMEB grade ${trimGrade(it)}" }, "difficulty ${p.difficulty}/10", "${row.takes} take${if (row.takes == 1) "" else "s"}", row.bestScore?.let { "best ${it.roundToInt()}%" }).joinToString(" · "),
        style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = Spacing.s),
    )
    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s), verticalAlignment = Alignment.CenterVertically) {
        Button(onClick = { nav.go(LearnRoutes.studio(pieceId = p.id, mode = LearnRoutes.MODE_WAIT)) }) { Text("Learn (wait)") }
        OutlinedButton(onClick = { nav.go(LearnRoutes.studio(pieceId = p.id, mode = LearnRoutes.MODE_FLOW)) }) { Text("Play (flow)") }
    }
    Spacer(Modifier.height(Spacing.s))
    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
        FilledTonalButton(onClick = { nav.go(LearnRoutes.listen(p.id)) }) {
            Icon(Icons.Filled.Headphones, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(Spacing.xs))
            Text("Listen")
        }
        OutlinedButton(onClick = { nav.go(LearnRoutes.studio(pieceId = p.id, mode = LearnRoutes.MODE_DUET)) }) { Text("Duet") }
        OutlinedButton(onClick = { nav.go(Routes.simplify(p.id)) }) { Text("Simplify") }
    }
    Spacer(Modifier.width(Spacing.s))
}

