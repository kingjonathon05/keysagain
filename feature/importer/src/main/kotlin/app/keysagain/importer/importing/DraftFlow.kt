package app.keysagain.importer.importing

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Modifier
import app.keysagain.importer.common.MessageCard
import app.keysagain.importer.common.PrimaryButton
import app.keysagain.importer.common.ScorePreview
import app.keysagain.importer.common.SecondaryButton
import app.keysagain.model.Piece
import app.keysagain.ui.Spacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface DraftState {
    data object Idle : DraftState
    data class Working(val stage: String, val progress: Float?) : DraftState
    data class Review(val draft: ImportDraft) : DraftState
    data class Saving(val draft: ImportDraft) : DraftState
    data class Saved(val piece: Piece) : DraftState
    data class Failed(val message: String, val offerMusicXml: Boolean) : DraftState
}

/** Shared "work → review → save" state machine for the import, scan and songs screens. */
class DraftController(private val scope: CoroutineScope, private val service: ImportService) {
    private val _state = MutableStateFlow<DraftState>(DraftState.Idle)
    val state: StateFlow<DraftState> = _state.asStateFlow()
    /** Title being edited in the review panel; used by [save] (so the keyboard's Confirm saves the edited title). */
    val title = MutableStateFlow("")
    private var job: Job? = null

    fun run(firstStage: String, block: suspend (progress: (String, Float) -> Unit) -> ImportDraft) {
        job?.cancel()
        _state.value = DraftState.Working(firstStage, null)
        job = scope.launch {
            try {
                val draft = block { stage, p -> _state.value = DraftState.Working(stage, p) }
                title.value = draft.suggestedTitle
                _state.value = DraftState.Review(draft)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ImportException) {
                _state.value = DraftState.Failed(e.message ?: "Import failed", e.offerMusicXml)
            } catch (e: OutOfMemoryError) {
                _state.value = DraftState.Failed("That file is too big to process on this device.", false)
            } catch (e: Exception) {
                _state.value = DraftState.Failed(e.message ?: "Something went wrong (${e::class.simpleName})", false)
            }
        }
    }

    /** Saves the reviewed draft; [after] runs with the stored piece (e.g. to link a song). */
    fun save(tags: List<String> = emptyList(), after: suspend (Piece) -> Unit = {}) {
        val draft = (state.value as? DraftState.Review)?.draft ?: return
        val name = title.value.trim().ifBlank { draft.suggestedTitle }
        _state.value = DraftState.Saving(draft)
        job = scope.launch {
            try {
                val piece = service.save(draft, name, tags)
                after(piece)
                _state.value = DraftState.Saved(piece)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = DraftState.Failed("Couldn't save: ${e.message}", false)
            }
        }
    }

    fun cancel() { job?.cancel(); _state.value = DraftState.Idle }
    fun reset() { job?.cancel(); _state.value = DraftState.Idle }
    fun fail(message: String, offerMusicXml: Boolean = false) { _state.value = DraftState.Failed(message, offerMusicXml) }
}

/** Review panel: preview, notes, editable title, Save / Discard. Indices 0 and 1 are the keyboard actions. */
@Composable
fun ReviewPanel(draft: ImportDraft, controller: DraftController, selected: Int, onSave: () -> Unit, onDiscard: () -> Unit, saving: Boolean = false) {
    val title by controller.title.collectAsState()
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
        Text("Check it, then save", style = MaterialTheme.typography.titleLarge)
        OutlinedTextField(value = title, onValueChange = { controller.title.value = it }, label = { Text("Title") }, singleLine = true, enabled = !saving, modifier = Modifier.fillMaxWidth())
        draft.notes.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        ScorePreview(draft.score)
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            PrimaryButton(if (saving) "Saving…" else "Save to library", selected == 0, onSave, enabled = !saving)
            SecondaryButton("Discard", selected == 1, onDiscard, enabled = !saving)
        }
    }
}

/** After saving: practise, simplify, or start again. Keyboard indices 0..2. */
@Composable
fun SavedPanel(piece: Piece, selected: Int, onPractice: () -> Unit, onSimplify: () -> Unit, onAnother: () -> Unit) {
    MessageCard("Saved", "\"${piece.title}\" is in your library (difficulty ${piece.difficulty}/10).") {
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            PrimaryButton("Practise", selected == 0, onPractice)
            SecondaryButton("Make easier", selected == 1, onSimplify)
            SecondaryButton("Another", selected == 2, onAnother)
        }
    }
}

@Composable
fun FailedPanel(message: String, offerMusicXml: Boolean, selected: Int, onRetry: () -> Unit, onMusicXml: () -> Unit) {
    MessageCard("That didn't work", message, isError = true) {
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            PrimaryButton("Try again", selected == 0, onRetry)
            if (offerMusicXml) SecondaryButton("Import MusicXML instead", selected == 1, onMusicXml)
        }
    }
}
