package app.keysagain.learn.improv

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.keysagain.learn.common.LearnServices
import app.keysagain.learn.common.PromptNote
import app.keysagain.learn.music.ChordIdentifier
import app.keysagain.learn.music.Key
import app.keysagain.model.ArrangementLevel
import app.keysagain.model.MetronomeSettings
import app.keysagain.model.Mode
import app.keysagain.model.NoteEvent
import app.keysagain.model.Piece
import app.keysagain.model.Score
import app.keysagain.model.ScoreSource
import app.keysagain.model.Session
import app.keysagain.model.SessionMode
import app.keysagain.notation.ScoreExport
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class ImprovTab(val label: String) { BACKING("Backing"), LEAD_SHEET("Lead sheet"), LOOPER("Looper"), COMPOSER("Composer") }
enum class ExportFormat(val mime: String, val ext: String) { MIDI("audio/midi", "mid"), MUSICXML("application/vnd.recordare.musicxml+xml", "musicxml") }

data class ImprovState(
    val tab: ImprovTab = ImprovTab.BACKING,
    val style: BackingStyle = BackingStyle.BLUES,
    val key: Key = Key(0, Mode.MAJOR),
    val bpm: Int = BackingStyle.BLUES.defaultBpm,
    val drums: Boolean = true,
    val track: BackingTrack = BackingTracks.generate(BackingStyle.BLUES, Key(0, Mode.MAJOR)),
    val playing: Boolean = false,
    val currentSlot: Int = -1,
    val heldChord: String? = null,
    val lhMatches: Boolean? = null,
    val leadSheet: Score? = null,
    val leadSheetPieces: List<Piece> = emptyList(),
    val layers: List<List<PromptNote>> = emptyList(),
    val looperArmed: Boolean = false,
    val looperRecording: Boolean = false,
    val composing: Boolean = false,
    val composeCountIn: Boolean = false,
    val composition: Score? = null,
    val grid: Int = 2,
    val message: String? = null,
)

@HiltViewModel
class ImprovViewModel @Inject constructor(private val s: LearnServices) : ViewModel() {
    private val _state = MutableStateFlow(ImprovState())
    val state: StateFlow<ImprovState> = _state.asStateFlow()
    private val player = LoopPlayer(viewModelScope, s.sound, s.clock::nanoTime)

    private val capture = ArrayList<NoteEvent>()
    @Volatile private var capturing = false
    private var captureStart = 0L
    private var composeStart = 0L
    private var composeClicks: Job? = null
    private var notesPlayed = 0
    private var sessionStartMs = 0L

    init {
        viewModelScope.launch {
            s.input.events.catch { }.collect { e ->
                if (e is NoteEvent.NoteOn) notesPlayed++
                if (capturing) synchronized(capture) { capture += e }
            }
        }
        viewModelScope.launch {
            s.input.heldNotes.collect { held -> updateHeldChord(held) }
        }
        viewModelScope.launch {
            s.pieces.observePieces().catch { emit(emptyList()) }.collect { list -> _state.update { it.copy(leadSheetPieces = list) } }
        }
        player.onLoop = { _, start -> onLoopBoundary(start) }
        // Chord-chart follower: updates only when the slot changes.
        viewModelScope.launch {
            while (isActive) {
                if (player.playing) {
                    val st = _state.value
                    val slot = st.track.chordAt(player.positionMs())
                    val idx = slot?.let { st.track.chart.indexOf(it) } ?: -1
                    if (idx != st.currentSlot) { _state.update { it.copy(currentSlot = idx) }; updateHeldChord(s.input.heldNotes.value) }
                }
                delay(25)
            }
        }
    }

    fun setTab(tab: ImprovTab) = _state.update { it.copy(tab = tab) }

    fun configure(style: BackingStyle = _state.value.style, key: Key = _state.value.key, bpm: Int? = null, drums: Boolean = _state.value.drums) {
        val newBpm = bpm ?: if (style != _state.value.style) style.defaultBpm else _state.value.bpm
        val track = BackingTracks.generate(style, key, newBpm.coerceIn(40, 220), drums)
        val wasPlaying = player.playing
        _state.update { it.copy(style = style, key = key, bpm = track.bpm, drums = drums, track = track, layers = if (track.lengthMs != it.track.lengthMs) emptyList() else it.layers, leadSheet = null) }
        if (wasPlaying) player.start(track, { _state.value.layers.flatten() })
    }

    fun togglePlay() {
        if (player.playing) stopBacking() else {
            sessionStartMs = s.clock.epochMs(); notesPlayed = 0
            player.start(_state.value.track, { _state.value.layers.flatten() })
            _state.update { it.copy(playing = true, message = null) }
        }
    }

    private fun stopBacking() {
        player.stop()
        s.sound.allNotesOff()
        capturing = false
        _state.update { it.copy(playing = false, currentSlot = -1, looperArmed = false, looperRecording = false) }
        val dur = s.clock.epochMs() - sessionStartMs
        if (dur >= 20_000 && notesPlayed > 0) viewModelScope.launch {
            runCatching { s.sessions.save(Session(s.newId("improv"), sessionStartMs, dur, SessionMode.IMPROV, exerciseId = "backing:${_state.value.style.name.lowercase()}:${_state.value.key.id()}"), emptyList()) }
        }
    }

    private fun updateHeldChord(held: Set<Int>) {
        val st = _state.value
        val left = held.filter { it < 60 }.ifEmpty { held.toList() }
        val id = ChordIdentifier.identify(left)
        val slot = st.track.chart.getOrNull(st.currentSlot)
        val matches = if (id == null || slot == null) null else {
            val target = slot.chord.quality.intervals.map { (slot.chord.root + it).mod(12) }.toSet()
            val played = left.map { it.mod(12) }.toSet()
            target.containsAll(played) && played.contains(slot.chord.root)
        }
        _state.update { it.copy(heldChord = id?.chord?.symbol(st.key.preferFlats), lhMatches = matches) }
    }

    // ---------- Lead sheet ----------

    fun leadSheetFromBacking() {
        val st = _state.value
        _state.update { it.copy(leadSheet = LeadSheets.fromBacking(st.track, s.clock.nanoTime()), message = null) }
    }

    fun loadLeadSheet(piece: Piece) {
        viewModelScope.launch {
            val score = runCatching { s.pieces.score(piece.id) }.getOrNull()
            if (score == null) { _state.update { it.copy(message = "Couldn't load ${piece.title}.") }; return@launch }
            if (score.chordSymbols.isEmpty()) _state.update { it.copy(message = "${piece.title} has no chord symbols — showing the melody only.") }
            // Backing follows the piece's chords when it has them.
            _state.update { it.copy(leadSheet = score) }
        }
    }

    /** Cursor for the lead sheet, following the backing's clock. Allocation-free. */
    fun leadSheetTick(): Long {
        val sc = _state.value.leadSheet ?: return 0L
        if (!player.playing) return 0L
        val bpm = _state.value.bpm
        return (player.positionMs() * bpm / 60_000.0 * sc.ticksPerQuarter).toLong()
    }

    // ---------- Looper ----------

    fun armLooper() {
        if (!player.playing) togglePlay()
        _state.update { it.copy(looperArmed = true, message = "Recording starts at the next loop") }
    }

    private fun onLoopBoundary(start: Long) {
        val st = _state.value
        if (capturing) {
            capturing = false
            val events = synchronized(capture) { ArrayList(capture).also { capture.clear() } }
            val layer = Quantizer.toLayer(events, captureStart, player.lengthMs, LOOP_CHANNEL_BASE + st.layers.size.coerceAtMost(3))
            _state.update { it.copy(layers = if (layer.isEmpty()) it.layers else (it.layers + listOf(layer)).takeLast(MAX_LAYERS), looperRecording = false, message = if (layer.isEmpty()) "Nothing recorded" else "Layer ${it.layers.size + 1} looping") }
        }
        if (st.looperArmed) {
            synchronized(capture) { capture.clear() }
            captureStart = start
            capturing = true
            _state.update { it.copy(looperArmed = false, looperRecording = true, message = "Recording layer…") }
        }
    }

    fun undoLayer() = _state.update { it.copy(layers = it.layers.dropLast(1)) }
    fun clearLayers() = _state.update { it.copy(layers = emptyList()) }

    // ---------- Composer ----------

    fun setGrid(perQuarter: Int) = _state.update { it.copy(grid = perQuarter) }

    fun toggleCompose() {
        val st = _state.value
        if (st.composing) { finishCompose(); return }
        if (player.playing) stopBacking() // the composer records against its own click
        val beatNanos = (60_000_000_000.0 / st.bpm).toLong()
        composeStart = s.clock.nanoTime() + 4 * beatNanos
        synchronized(capture) { capture.clear() }
        capturing = true
        val settings = MetronomeSettings(bpm = st.bpm.toDouble(), beatsPerBar = 4, countInBars = 1)
        if (!s.sound.metronome(settings)) composeClicks = s.sound.launchClicks(viewModelScope, composeStart - 4 * beatNanos, beatNanos, 4, listOf(true), 0.8f)
        _state.update { it.copy(composing = true, composeCountIn = true, message = "Count-in… then play") }
        viewModelScope.launch { delay(4 * beatNanos / 1_000_000); _state.update { it.copy(composeCountIn = false, message = "Recording — tap stop when done") } }
    }

    private fun finishCompose() {
        val st = _state.value
        capturing = false
        s.sound.metronome(null)
        composeClicks?.cancel(); composeClicks = null
        val events = synchronized(capture) { ArrayList(capture).also { capture.clear() } }
        val phrase = Quantizer.toScore(events, composeStart, st.bpm.toDouble(), st.grid, s.newId("composition"), "My composition", st.key, s.clock.nanoTime())
        val merged = Compositions.append(st.composition, phrase)
        _state.update { it.copy(composing = false, composeCountIn = false, composition = merged, message = if (phrase.notes.isEmpty()) "Nothing recorded" else "Added ${phrase.measures.size} bar(s)") }
    }

    fun clearComposition() = _state.update { it.copy(composition = null) }

    fun playComposition() {
        val sc = _state.value.composition ?: return
        val clk = app.keysagain.learn.practice.TickClock(sc)
        val notes = sc.notes.map { n -> PromptNote(n.pitch, clk.tickToMs(n.startTick).toLong(), (clk.tickToMs(n.endTick) - clk.tickToMs(n.startTick)).toLong(), n.velocity ?: 80) }
        s.sound.launchPlay(viewModelScope, notes)
    }

    fun saveComposition(title: String) {
        val sc = _state.value.composition ?: return
        viewModelScope.launch {
            val id = sc.id
            val named = sc.copy(title = title.ifBlank { "My composition" })
            runCatching { s.pieces.add(Piece(id, named.title, composer = "Me", difficulty = 2, arrangementLevel = ArrangementLevel.FULL, source = ScoreSource.GENERATED, tags = listOf("composition")), named) }
                .onSuccess { _state.update { it.copy(composition = named, message = "Saved to your library") } }
                .onFailure { e -> _state.update { it.copy(message = "Couldn't save: ${e.message}") } }
        }
    }

    /** Bytes for exporting the composition (or lead sheet) in [format], or null with a message set. */
    fun exportBytes(format: ExportFormat): ByteArray? {
        val sc = _state.value.composition ?: _state.value.leadSheet ?: return null
        return when (format) {
            ExportFormat.MIDI -> runCatching { ScoreExport.toMidi(sc) }.recoverCatching { ScoreMidi.toSmf(sc) }.getOrNull()?.toBytes()
            ExportFormat.MUSICXML -> try { ScoreExport.toMusicXml(sc).toByteArray() } catch (e: NotImplementedError) {
                _state.update { it.copy(message = "MusicXML export arrives with the notation module; MIDI export works now.") }; null
            } catch (e: Exception) { _state.update { it.copy(message = "MusicXML export failed: ${e.message}") }; null }
        }
    }

    fun exportName(format: ExportFormat): String {
        val title = (_state.value.composition ?: _state.value.leadSheet)?.title ?: "keys-again"
        return title.replace(Regex("[^A-Za-z0-9 _-]"), "").trim().replace(' ', '_').ifBlank { "keys-again" } + "." + format.ext
    }

    fun setMessage(m: String?) = _state.update { it.copy(message = m) }

    override fun onCleared() {
        player.stop(); s.sound.metronome(null); composeClicks?.cancel(); s.sound.allNotesOff()
        super.onCleared()
    }

    companion object {
        const val LOOP_CHANNEL_BASE = 3
        const val MAX_LAYERS = 4
    }
}

object Compositions {
    /** Appends [phrase] after [existing], starting on the next bar line. */
    fun append(existing: Score?, phrase: Score): Score {
        if (existing == null || existing.notes.isEmpty()) return phrase
        if (phrase.notes.isEmpty()) return existing
        val offset = existing.endTick
        val bar = existing.measures.firstOrNull()?.lengthTicks ?: (existing.ticksPerQuarter * 4L)
        val shift = ((offset + bar - 1) / bar) * bar
        val baseId = existing.notes.maxOf { it.id } + 1
        val moved = phrase.notes.mapIndexed { i, n -> n.copy(id = baseId + i, startTick = n.startTick + shift, measureIndex = ((n.startTick + shift) / bar).toInt()) }
        val notes = (existing.notes + moved).sortedWith(compareBy({ it.startTick }, { it.pitch }))
        val bars = ((notes.maxOf { it.endTick } + bar - 1) / bar).toInt()
        val ts = existing.measures.first().timeSignature
        return existing.copy(notes = notes, measures = (0 until bars).map { app.keysagain.model.Measure(it, it + 1, it * bar, bar, ts) })
    }
}
