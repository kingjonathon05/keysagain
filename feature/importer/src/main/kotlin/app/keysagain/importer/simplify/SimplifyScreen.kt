package app.keysagain.importer.simplify

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.keysagain.importer.common.AdaptivePanes
import app.keysagain.importer.common.MessageCard
import app.keysagain.importer.common.PrimaryButton
import app.keysagain.importer.common.ProgressPanel
import app.keysagain.importer.common.ScorePreview
import app.keysagain.importer.common.SecondaryButton
import app.keysagain.importer.common.rememberKeyNavActions
import app.keysagain.importer.importing.Difficulty
import app.keysagain.importer.importing.ImportService
import app.keysagain.model.ArrangementLevel
import app.keysagain.model.Hand
import app.keysagain.model.Piece
import app.keysagain.model.PieceLibrary
import app.keysagain.model.Score
import app.keysagain.ui.AppNavigator
import app.keysagain.ui.AppScreen
import app.keysagain.ui.KeyNav
import app.keysagain.ui.OnKeyNav
import app.keysagain.ui.Routes
import app.keysagain.ui.Spacing
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URLDecoder
import javax.inject.Inject

data class ArrangementStats(val notes: Int, val maxChord: Int, val leftHandNotes: Int, val difficulty: Int) {
    companion object {
        fun of(score: Score) = ArrangementStats(
            notes = score.notes.size,
            maxChord = score.notes.groupBy { it.startTick to it.hand }.maxOfOrNull { it.value.size } ?: 0,
            leftHandNotes = score.notes.count { it.hand == Hand.LEFT },
            difficulty = Difficulty.estimate(score),
        )
    }
}

sealed interface SimplifyState {
    data object Loading : SimplifyState
    data class NotFound(val pieceId: String) : SimplifyState
    data class Ready(
        val piece: Piece,
        val original: Score,
        val level: ArrangementLevel,
        val arranged: Score,
        val stats: ArrangementStats,
        val originalStats: ArrangementStats,
        val saving: Boolean = false,
        val saved: Piece? = null,
        val error: String? = null,
    ) : SimplifyState
}

@HiltViewModel
class SimplifyViewModel @Inject constructor(
    savedState: SavedStateHandle,
    private val library: PieceLibrary,
    private val service: ImportService,
) : ViewModel() {
    val pieceId: String = savedState.get<String>("pieceId")?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }.orEmpty()
    private val _state = MutableStateFlow<SimplifyState>(SimplifyState.Loading)
    val state = _state.asStateFlow()
    private var job: Job? = null

    init {
        viewModelScope.launch {
            val piece = library.piece(pieceId)
            val score = library.score(pieceId)
            if (piece == null || score == null) { _state.value = SimplifyState.NotFound(pieceId); return@launch }
            // Arrangements are made from the full version: if this is already an arrangement, start from its parent.
            val (basePiece, baseScore) = piece.parentPieceId?.let { pid ->
                val pp = library.piece(pid); val ps = library.score(pid)
                if (pp != null && ps != null) pp to ps else null
            } ?: (piece to score)
            val start = if (piece.arrangementLevel == ArrangementLevel.FULL) ArrangementLevel.EASY else piece.arrangementLevel
            val stats = ArrangementStats.of(baseScore)
            val arranged = withContext(Dispatchers.Default) { service.simplify(baseScore, start) }
            _state.value = SimplifyState.Ready(basePiece, baseScore, start, arranged, ArrangementStats.of(arranged), stats)
        }
    }

    fun setLevel(level: ArrangementLevel) {
        val s = _state.value as? SimplifyState.Ready ?: return
        if (s.level == level && s.saved == null) return
        job?.cancel()
        job = viewModelScope.launch {
            val arranged = withContext(Dispatchers.Default) { service.simplify(s.original, level) }
            _state.value = s.copy(level = level, arranged = arranged, stats = ArrangementStats.of(arranged), saved = null, error = null)
        }
    }

    fun step(delta: Int) {
        val s = _state.value as? SimplifyState.Ready ?: return
        val levels = ArrangementLevel.entries
        setLevel(levels[(s.level.ordinal + delta).coerceIn(0, levels.size - 1)])
    }

    fun save() {
        val s = _state.value as? SimplifyState.Ready ?: return
        if (s.level == ArrangementLevel.FULL) { _state.value = s.copy(saved = s.piece); return }
        _state.value = s.copy(saving = true, error = null)
        viewModelScope.launch {
            _state.value = try {
                val piece = service.saveArrangement(s.piece, s.original, s.level, s.arranged)
                s.copy(saving = false, saved = piece)
            } catch (e: Exception) {
                s.copy(saving = false, error = "Couldn't save: ${e.message}")
            }
        }
    }
}

@Composable
fun SimplifyScreen(nav: AppNavigator, vm: SimplifyViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val ready = state as? SimplifyState.Ready
    val actions: List<() -> Unit> = when {
        ready == null -> emptyList()
        ready.saved != null -> listOf({ nav.go(Routes.studio(pieceId = ready.saved.id)) }, { vm.setLevel(ready.level) })
        else -> listOf(vm::save)
    }
    val sel = rememberKeyNavActions(actions.size, onConfirm = { actions[it]() })
    // Left/right on the keys: Previous = easier, Next = harder (in addition to Confirm = save).
    OnKeyNav { if (ready?.saved == null) when (it) { KeyNav.Previous -> vm.step(-1); KeyNav.Next -> vm.step(1); else -> Unit } }

    AppScreen("Arrange to your level", onBack = nav::back) { pad ->
        when (val s = state) {
            SimplifyState.Loading -> AdaptivePanes(Modifier.padding(pad), primary = { ProgressPanel("Loading the piece…", null) }, secondary = null)
            is SimplifyState.NotFound -> AdaptivePanes(Modifier.padding(pad), primary = {
                MessageCard("Piece not found", "This piece is no longer in your library. It may have been deleted.", isError = true) {
                    SecondaryButton("Open the library", false, { nav.go(Routes.LIBRARY) })
                }
            }, secondary = null)
            is SimplifyState.Ready -> AdaptivePanes(
                Modifier.padding(pad),
                primaryWeight = 0.38f,
                primary = {
                    Text(s.piece.title, style = MaterialTheme.typography.headlineSmall)
                    Text("Pick a level. Easy keeps the tune and a simple bass; Medium thins the chords; Full is as written.", style = MaterialTheme.typography.bodyMedium)
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        ArrangementLevel.entries.forEachIndexed { i, level ->
                            SegmentedButton(
                                selected = s.level == level,
                                onClick = { vm.setLevel(level) },
                                shape = SegmentedButtonDefaults.itemShape(i, ArrangementLevel.entries.size),
                                label = { Text(level.name.lowercase().replaceFirstChar { it.uppercase() }) },
                            )
                        }
                    }
                    Text("On the keyboard: the key just above the lowest C makes it easier, the key below the highest C harder.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    StatsRow("Notes", s.originalStats.notes, s.stats.notes)
                    StatsRow("Biggest chord", s.originalStats.maxChord, s.stats.maxChord)
                    StatsRow("Left-hand notes", s.originalStats.leftHandNotes, s.stats.leftHandNotes)
                    StatsRow("Difficulty (1–10)", s.originalStats.difficulty, s.stats.difficulty)
                    s.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    if (s.saved != null) {
                        MessageCard("Saved", "\"${s.saved.title}\" is in your library.") {
                            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                                PrimaryButton("Practise it", sel == 0, { nav.go(Routes.studio(pieceId = s.saved.id)) })
                                SecondaryButton("Make another", sel == 1, { vm.setLevel(s.level) })
                            }
                        }
                    } else {
                        PrimaryButton(
                            when { s.saving -> "Saving…"; s.level == ArrangementLevel.FULL -> "Use the full version"; else -> "Save ${s.level.name.lowercase()} arrangement" },
                            sel == 0, vm::save, enabled = !s.saving,
                        )
                    }
                },
                secondary = { ScorePreview(s.arranged, lines = 3) },
            )
        }
    }
}

@Composable
private fun StatsRow(label: String, before: Int, after: Int) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Text(if (before == after) "$after" else "$before → $after", style = app.keysagain.ui.NumericStyle)
    }
}
