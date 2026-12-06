package app.keysagain.importer.findnotes

import app.keysagain.model.NotesSearchResult
import app.keysagain.model.Score
import app.keysagain.model.SongFile
import app.keysagain.model.TrackInfo
import app.keysagain.model.midi.SmfFile
import app.keysagain.notation.ScoreImport
import app.keysagain.remote.notes.NotesClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface PreviewState {
    data object Idle : PreviewState
    data class Loading(val result: NotesSearchResult) : PreviewState
    data class Ready(
        val result: NotesSearchResult,
        val tracks: List<TrackInfo>,
        /** Track indexes used as the piano part. */
        val chosen: List<Int>,
        /** "Let the app pick melody and chords": save with no fixed tracks. */
        val autoPick: Boolean,
        /** First 30 s of the chosen tracks, for the falling-notes view. */
        val score: Score?,
        val saving: Boolean = false,
        val saved: SongFile? = null,
        val error: String? = null,
    ) : PreviewState {
        val needsTrackPick get() = tracks.count { !it.isDrums && it.noteCount > 0 } > 1
    }
    data class Failed(val result: NotesSearchResult, val message: String) : PreviewState
}

/**
 * Preview sheet logic shared by Search and the Spotify review queue: download the candidate through the backend,
 * analyse its tracks, pre-select the piano part, play 30 s, and save with the chosen tracks.
 */
class PreviewController(
    private val scope: CoroutineScope,
    private val client: NotesClient,
    private val service: FindNotesService,
    private val player: PreviewPlayer?,
) {
    private val _state = MutableStateFlow<PreviewState>(PreviewState.Idle)
    val state: StateFlow<PreviewState> = _state.asStateFlow()
    private var bytes: ByteArray? = null
    private var ref: SongRef? = null
    private var job: Job? = null

    fun open(result: NotesSearchResult, ref: SongRef) {
        close()
        this.ref = ref
        _state.value = PreviewState.Loading(result)
        job = scope.launch {
            try {
                val data = client.resultFile(result.id)
                bytes = data
                val (tracks, pick) = withContext(Dispatchers.Default) {
                    val analysis = runCatching { SongMatchSafe.analyze(data) }.getOrNull()
                    val tracks = analysis?.tracks?.ifEmpty { null } ?: result.tracks
                    val pick = analysis?.let { runCatching { SongMatchSafe.choosePianoTracks(it) }.getOrNull() } ?: SearchLogic.defaultTracks(tracks)
                    tracks to pick
                }
                _state.value = PreviewState.Ready(result, tracks, pick, autoPick = false, score = previewScore(data, pick, result))
                play()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = PreviewState.Failed(result, e.message ?: "Couldn't download that file")
            }
        }
    }

    private suspend fun previewScore(data: ByteArray, tracks: List<Int>, result: NotesSearchResult): Score? = withContext(Dispatchers.Default) {
        runCatching {
            val smf = SmfFile.parse(data)
            ScoreImport.fromMidi(SongMatchSafe.extract(smf, tracks, trimEndMs = PreviewPlayer.PREVIEW_MS), "preview-${result.id}", result.title)
        }.getOrNull()
    }

    fun toggleTrack(index: Int) {
        val s = _state.value as? PreviewState.Ready ?: return
        val chosen = if (index in s.chosen) s.chosen - index else (s.chosen + index).sorted()
        updateTracks(s, chosen.ifEmpty { s.chosen }, autoPick = false)
    }

    fun setAutoPick(auto: Boolean) {
        val s = _state.value as? PreviewState.Ready ?: return
        val data = bytes ?: return
        val pick = if (auto) runCatching { SongMatchSafe.choosePianoTracks(SongMatchSafe.analyze(data)) }.getOrElse { SearchLogic.defaultTracks(s.tracks) } else s.chosen
        updateTracks(s, pick, auto)
    }

    private fun updateTracks(s: PreviewState.Ready, chosen: List<Int>, autoPick: Boolean) {
        val data = bytes ?: return
        val wasPlaying = player?.playing?.value == true
        _state.value = s.copy(chosen = chosen, autoPick = autoPick)
        scope.launch {
            val score = previewScore(data, chosen, s.result)
            (_state.value as? PreviewState.Ready)?.let { _state.value = it.copy(score = score) }
            if (wasPlaying) play()
        }
    }

    fun play() {
        val s = _state.value as? PreviewState.Ready ?: return
        val data = bytes ?: return
        val p = player ?: return
        runCatching { p.play(scope, SongMatchSafe.extract(SmfFile.parse(data), s.chosen, trimEndMs = PreviewPlayer.PREVIEW_MS)) }
    }

    fun stop() { player?.stop() }

    /** Saves with the chosen tracks (empty when the app picks). [onSaved] runs with the converted file. */
    fun save(onSaved: (SongFile) -> Unit = {}) {
        val s = _state.value as? PreviewState.Ready ?: return
        if (s.saving) return
        val r = ref ?: return
        stop()
        _state.value = s.copy(saving = true, error = null)
        scope.launch {
            try {
                val file = service.saveResult(s.result, if (s.autoPick) emptyList() else s.chosen, r, bytes)
                _state.value = (_state.value as? PreviewState.Ready ?: s).copy(saving = false, saved = file)
                onSaved(file)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = (_state.value as? PreviewState.Ready ?: s).copy(saving = false, error = "Couldn't save: ${e.message}")
            }
        }
    }

    fun close() {
        job?.cancel()
        stop()
        bytes = null
        _state.value = PreviewState.Idle
    }
}
