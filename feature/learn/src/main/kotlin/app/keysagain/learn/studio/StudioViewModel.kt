package app.keysagain.learn.studio

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.keysagain.learn.common.LearnRoutes
import app.keysagain.learn.common.LearnServices
import app.keysagain.learn.practice.LiveState
import app.keysagain.learn.practice.MetronomeConfig
import app.keysagain.learn.practice.PassResult
import app.keysagain.learn.practice.PracticeConfig
import app.keysagain.learn.practice.PracticeController
import app.keysagain.learn.practice.PracticeMode
import app.keysagain.learn.practice.SummaryMath
import app.keysagain.learn.practice.TakeResult
import app.keysagain.learn.practice.TickClock
import app.keysagain.model.ExerciseSpec
import app.keysagain.model.HandsSetting
import app.keysagain.model.KeyboardProfile
import app.keysagain.model.NoteEvent
import app.keysagain.model.Recording
import app.keysagain.model.Score
import app.keysagain.model.ScoredNote
import app.keysagain.model.Session
import app.keysagain.model.SessionMode
import app.keysagain.model.SessionSummary
import app.keysagain.model.midi.SmfFile
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class StudioView { FALLING, SHEET }

data class StudioSettings(
    val view: StudioView = StudioView.FALLING,
    val mode: PracticeMode = PracticeMode.WAIT,
    val tempoPercent: Int = 100,
    val hands: HandsSetting = HandsSetting.BOTH,
    /** A–B loop as measure indices (inclusive). */
    val loopA: Int? = null,
    val loopB: Int? = null,
    val autoSpeedUp: Boolean = false,
    val autoSpeedStep: Int = 5,
    val autoSpeedTarget: Int = 100,
    val metronome: MetronomeConfig = MetronomeConfig(),
    val showFingering: Boolean = true,
    val duet: Boolean = false,
) {
    val hasLoop: Boolean get() = loopA != null && loopB != null
}

data class TakeSummary(
    val sessionId: String,
    val score: Double,
    val summary: SessionSummary,
    val passes: List<PassResult>,
    val saved: Boolean,
    val heatmap: Map<Int, Float>,
)

data class PlaybackState(
    val sessionId: String,
    val notes: List<ScoredNote>,
    val heatmap: Map<Int, Float>,
    val summary: SessionSummary?,
    val recording: SmfFile?,
    val playing: Boolean = false,
    val explanation: String? = null,
)

/** Listen mode: the app plays the score (hands, loop and tempo applied) with the notation following along. */
data class ListenUi(
    val playing: Boolean = false,
    /** Range being played in ticks (the A–B loop when set); end is exclusive. */
    val startTick: Long = 0L,
    val endTick: Long = 0L,
    val noteCount: Int = 0,
    val looping: Boolean = false,
    /** True after a run to the end (not looping); Play starts again from the top. */
    val finished: Boolean = false,
)

data class StudioState(
    val loading: Boolean = true,
    val error: String? = null,
    val title: String = "Practice studio",
    val score: Score? = null,
    val settings: StudioSettings = StudioSettings(),
    val lowestNote: Int = 36,
    val highestNote: Int = 96,
    val lastTake: TakeSummary? = null,
    val takes: List<TakeSummary> = emptyList(),
    val playback: PlaybackState? = null,
    val listen: ListenUi? = null,
    val fallbackScoring: Boolean = false,
    val canPlaySound: Boolean = false,
    val lessonId: String? = null,
    val message: String? = null,
)

@HiltViewModel
class StudioViewModel @Inject constructor(
    private val s: LearnServices,
    savedState: SavedStateHandle,
) : ViewModel() {
    private val pieceId: String? = savedState.get<String>(LearnRoutes.ARG_PIECE)?.takeIf { it.isNotBlank() }
    private val exercise: ExerciseSpec? = LearnRoutes.decodeExercise(savedState.get<String>(LearnRoutes.ARG_EXERCISE))
    private val modeArg: String? = savedState.get<String>(LearnRoutes.ARG_MODE)
    private val lessonId: String? = savedState.get<String>(LearnRoutes.ARG_LESSON)?.takeIf { it.isNotBlank() }
    /** Repertoire review (Routes.studio(mode = "REVIEW") from the repertoire screen and the coach). */
    private val isReview: Boolean = modeArg.equals(SessionMode.REVIEW.name, ignoreCase = true)
    private var keepAlive: AutoCloseable? = null

    val controller = PracticeController(s.input, s.scoring, s.sound, s.clock::nanoTime, s.clock::epochMs, viewModelScope, s.inputDispatcher)

    private val _state = MutableStateFlow(StudioState(fallbackScoring = s.usingFallbackScoring, lessonId = lessonId))
    val state: StateFlow<StudioState> = _state.asStateFlow()
    val live: StateFlow<LiveState> = controller.state
    val heldNotes: StateFlow<Set<Int>> = s.input.heldNotes

    private var keyboard: KeyboardProfile? = null
    private var playbackJob: Job? = null
    private var playbackStartNanos = 0L
    private var playbackClock: TickClock? = null
    private var playbackSpeed = 1.0

    private val listener = ListenPlayer(viewModelScope, s.sound, s.clock::nanoTime).also { p ->
        p.onFinished = { _state.update { it.copy(listen = it.listen?.copy(playing = false, finished = true)) } }
    }
    /** Pitches the app is sounding in Listen mode (lit on the keyboard strip). */
    val listenSounding: StateFlow<Set<Int>> = listener.sounding

    init {
        controller.onPassComplete = ::onPass
        controller.onTakeComplete = { take -> releaseKeepAlive(); viewModelScope.launch { saveTake(take) } }
        s.hooks.warmUp()
        viewModelScope.launch { load() }
    }

    private suspend fun load() {
        keyboard = runCatching {
            val p = s.profiles.profile.first()
            val list = s.profiles.keyboardProfiles.first()
            list.find { it.id == p.activeKeyboardProfileId } ?: list.firstOrNull()
        }.getOrNull()
        val playbackSession = modeArg?.takeIf { it.startsWith(LearnRoutes.MODE_PLAYBACK) }?.substringAfter(':', "")?.takeIf { it.isNotBlank() }
        if (playbackSession != null) { loadPlayback(playbackSession); return }
        val score = runCatching {
            when {
                pieceId != null -> s.pieces.score(pieceId) ?: error("This piece has no notes yet.")
                exercise != null -> s.generate(exercise)
                else -> null
            }
        }
        score.onFailure { e -> _state.update { it.copy(loading = false, error = e.message ?: "Couldn't load the music.") } }
        val sc = score.getOrNull()
        if (sc == null) {
            if (score.isSuccess) _state.update { it.copy(loading = false, error = null, title = "Practice studio", score = null) }
            return
        }
        applyScore(sc)
        if (modeArg == LearnRoutes.MODE_LISTEN) startListening()
    }

    private fun applyScore(raw: Score) {
        val sc = s.withFingering(raw)
        val (low, high) = rangeFor(sc)
        val mode = when {
            modeArg == LearnRoutes.MODE_FLOW || isReview -> PracticeMode.FLOW // a review is a run-through
            else -> PracticeMode.WAIT
        }
        val duet = modeArg == LearnRoutes.MODE_DUET
        val hasLeft = sc.notes.any { it.hand == app.keysagain.model.Hand.LEFT }
        _state.update {
            it.copy(
                loading = false, error = null, title = sc.title, score = sc, lowestNote = low, highestNote = high,
                canPlaySound = s.sound.canPlay,
                settings = it.settings.copy(
                    mode = mode, duet = duet && hasLeft,
                    hands = if (duet && hasLeft) HandsSetting.RIGHT else HandsSetting.BOTH,
                    metronome = it.settings.metronome.copy(enabled = mode == PracticeMode.FLOW),
                ),
            )
        }
    }

    /** Keyboard range from the active keyboard profile, widened to fit the score. */
    private fun rangeFor(score: Score): Pair<Int, Int> {
        val kb = keyboard
        val minP = score.notes.minOfOrNull { it.pitch } ?: 60
        val maxP = score.notes.maxOfOrNull { it.pitch } ?: 72
        if (kb != null && minP >= kb.lowestNote && maxP <= kb.highestNote) return kb.lowestNote to kb.highestNote
        val low = (minOf(minP - 2, 48) / 12) * 12
        val high = ((maxOf(maxP + 2, 84) + 11) / 12) * 12
        return low.coerceAtLeast(21) to high.coerceAtMost(108)
    }

    /** True when the lowest C of the active keyboard is used by the score (then Back is ignored mid-take). */
    fun scoreUsesBackKey(): Boolean {
        val low = keyboard?.lowestNote ?: 36
        val lowC = low + (12 - low % 12) % 12
        return _state.value.score?.notes?.any { it.pitch == lowC } == true
    }

    // ---------- Settings ----------

    fun update(transform: (StudioSettings) -> StudioSettings) {
        val before = _state.value.settings
        val after = transform(before).let { it.copy(tempoPercent = it.tempoPercent.coerceIn(PracticeController.MIN_TEMPO, PracticeController.MAX_TEMPO)) }
        _state.update { it.copy(settings = after) }
        if (_state.value.listen != null) {
            if (before.hands != after.hands || before.loopA != after.loopA || before.loopB != after.loopB) configureListen()
            else if (before.tempoPercent != after.tempoPercent) listener.setSpeed(after.tempoPercent / 100.0)
        }
        // Changing anything that affects judging restarts a running take.
        val structural = before.mode != after.mode || before.hands != after.hands || before.loopA != after.loopA || before.loopB != after.loopB ||
            before.duet != after.duet || before.tempoPercent != after.tempoPercent || before.metronome != after.metronome
        if (structural && controller.isRunning) { controller.reset(); start() }
    }

    private var viewChosen = false

    fun toggleView() {
        viewChosen = true
        update { it.copy(view = if (it.view == StudioView.FALLING) StudioView.SHEET else StudioView.FALLING) }
    }

    /** Tablets open on sheet music (two-pane: sheet + feedback) until the player picks a view. */
    fun applyLayoutDefault(twoPane: Boolean) {
        if (viewChosen) return
        val want = if (twoPane) StudioView.SHEET else StudioView.FALLING
        if (_state.value.settings.view != want) _state.update { it.copy(settings = it.settings.copy(view = want)) }
    }

    /** Tap measures to set A, then B; a third tap clears the loop. */
    fun onMeasureTap(index: Int) = update { st ->
        when {
            st.loopA == null -> st.copy(loopA = index, loopB = null)
            st.loopB == null -> if (index >= st.loopA) st.copy(loopB = index) else st.copy(loopA = index, loopB = st.loopA)
            else -> st.copy(loopA = null, loopB = null)
        }
    }

    fun setLoop(a: Int?, b: Int?) = update { it.copy(loopA = a, loopB = b) }

    fun loopWeakBars() {
        val weak = _state.value.lastTake?.summary?.weakMeasures ?: _state.value.playback?.summary?.weakMeasures ?: return
        if (weak.isEmpty()) return
        closePlayback()
        update { it.copy(loopA = weak.first(), loopB = weak.last()) }
    }

    // ---------- Takes ----------

    fun start() {
        val st = _state.value
        val score = st.score ?: return
        if (st.playback != null) closePlayback()
        if (st.listen != null) stopListening()
        val set = st.settings
        val loopStart = set.loopA?.let { score.measures.getOrNull(it)?.startTick }
        val loopEnd = set.loopB?.let { b -> score.measures.getOrNull(b)?.let { it.startTick + it.lengthTicks } }
        val config = PracticeConfig(
            score = score, mode = set.mode, hands = set.hands, tempoPercent = set.tempoPercent,
            loopStartTick = if (set.hasLoop) loopStart else null, loopEndTick = if (set.hasLoop) loopEnd else null,
            metronome = set.metronome, accompany = set.duet, repeat = set.hasLoop || set.autoSpeedUp,
        )
        _state.update { it.copy(message = null) }
        releaseKeepAlive()
        keepAlive = runCatching { s.hooks.keepAlive("Practising ${score.title}") }.getOrNull()
        controller.start(config, s.newId("take"))
    }

    private fun releaseKeepAlive() {
        keepAlive?.let { runCatching { it.close() } }
        keepAlive = null
    }

    fun stop() = controller.stop()

    private fun onPass(pass: PassResult): Int? {
        val set = _state.value.settings
        if (!set.autoSpeedUp) return null
        if (!SummaryMath.isClean(pass.summary, set.mode)) return null
        val next = AutoSpeed.next(pass.tempoPercent, set.autoSpeedStep, set.autoSpeedTarget) ?: return null
        _state.update { it.copy(settings = it.settings.copy(tempoPercent = next), message = "Clean pass — tempo up to $next%") }
        return next
    }

    private suspend fun saveTake(take: TakeResult) {
        val score = _state.value.score ?: return
        val judged = take.notes.any { it.playedPitch != null }
        val summary = take.summary
        val heat = SummaryMath.heatmap(take.notes)
        val overall = take.overallScore
        var saved = false
        if (judged) {
            runCatching {
                val smf = SmfFile.fromNoteEvents(take.events, ticksPerQuarter = score.ticksPerQuarter, bpm = TickClock(score).initialBpm * take.config.tempoPercent / 100.0)
                val path = if (take.events.any { it is NoteEvent.NoteOn }) s.recordings.write(take.sessionId, smf) else null
                val session = Session(
                    id = take.sessionId, startEpochMs = take.startEpochMs, durationMs = take.durationMs,
                    mode = when {
                        lessonId != null -> SessionMode.LESSON
                        isReview -> SessionMode.REVIEW
                        else -> take.config.sessionMode
                    },
                    lessonId = lessonId, pieceId = pieceId,
                    exerciseId = exercise?.let { LearnRoutes.json.encodeToString(ExerciseSpec.serializer(), it) },
                    keyboardProfileId = keyboard?.id, overallScore = overall, summary = summary,
                )
                s.sessions.save(session, take.notes, path?.let { Recording(take.sessionId, it) })
                saved = true
            }.onFailure { e -> _state.update { it.copy(message = "Couldn't save this take: ${e.message}") } }
        }
        val ts = TakeSummary(take.sessionId, overall, summary, take.passes, saved, heat)
        _state.update { it.copy(lastTake = ts, takes = (listOf(ts) + it.takes).take(20)) }
    }

    fun dismissResult() = _state.update { it.copy(lastTake = null) }

    // ---------- Playback ----------

    // ---------- Listen ----------

    /** Plays the score with the app's piano (no scoring, no recording), from the start of the range with a short lead-in. */
    fun startListening() {
        val st = _state.value
        if (st.score == null) return
        if (controller.isRunning) controller.reset()
        releaseKeepAlive()
        if (st.playback != null) closePlayback()
        _state.update { it.copy(lastTake = null, message = null) }
        configureListen()
        listener.stop()
        listener.play(LISTEN_LEAD_IN_MS)
        syncListen(finished = false)
    }

    /** Play/pause; starts Listen mode when it isn't open. */
    fun toggleListen() {
        val l = _state.value.listen ?: return startListening()
        when {
            listener.isPlaying -> listener.pause()
            l.finished -> listener.play(LISTEN_LEAD_IN_MS)
            else -> listener.play()
        }
        syncListen(finished = false)
    }

    /** Back to the start of the range, playing. */
    fun restartListening() {
        if (_state.value.listen == null) return startListening()
        val wasPlaying = listener.isPlaying
        listener.stop()
        listener.play(if (wasPlaying) 0.0 else LISTEN_LEAD_IN_MS)
        syncListen(finished = false)
    }

    fun seekListen(tick: Long) {
        if (_state.value.listen == null) return
        listener.seek(tick)
        syncListen(finished = false)
    }

    /** Jumps [delta] bars from the bar at the current position (keyboard Next/Previous). */
    fun seekListenBars(delta: Int) {
        val score = _state.value.score ?: return
        if (_state.value.listen == null || score.measures.isEmpty()) return
        val pos = listener.positionTick()
        val cur = score.measures.indexOfLast { it.startTick <= pos }.coerceAtLeast(0)
        val target = score.measures[(cur + delta).coerceIn(0, score.measures.lastIndex)]
        seekListen(target.startTick)
    }

    /** Leaves Listen mode, back to the ready state. */
    fun stopListening() {
        listener.stop()
        _state.update { it.copy(listen = null) }
    }

    /** Cursor while listening (allocation-free; called every frame). */
    fun listenPositionTick(): Long = listener.positionTick()

    private fun configureListen() {
        val st = _state.value
        val score = st.score ?: return
        val set = st.settings
        val (from, to) = ListenPlan.range(score, set.loopA, set.loopB)
        val notes = ListenPlan.notes(score, set.hands, from, to)
        listener.configure(TickClock(score), notes, from, to, loop = set.hasLoop, speed = set.tempoPercent / 100.0)
        _state.update {
            it.copy(listen = (it.listen ?: ListenUi()).copy(
                startTick = from, endTick = to, noteCount = notes.size, looping = set.hasLoop, playing = listener.isPlaying,
            ))
        }
    }

    private fun syncListen(finished: Boolean) {
        _state.update { it.copy(listen = it.listen?.copy(playing = listener.isPlaying, finished = finished)) }
    }

    // ---------- Playback ----------

    fun openPlayback(sessionId: String) {
        if (_state.value.listen != null) stopListening()
        viewModelScope.launch { loadPlayback(sessionId) }
    }

    private suspend fun loadPlayback(sessionId: String) {
        val session = runCatching { s.sessions.session(sessionId) }.getOrNull()
        val notes = runCatching { s.sessions.notes(sessionId) }.getOrDefault(emptyList())
        val rec = runCatching { s.sessions.recording(sessionId) }.getOrNull()?.let { s.recordings.read(it.midiPath) }
        if (_state.value.score == null && session != null) {
            val sc = runCatching {
                session.pieceId?.let { s.pieces.score(it) }
                    ?: session.exerciseId?.let { LearnRoutes.decodeExercise(it) }?.let { s.generate(it) }
            }.getOrNull()
            if (sc != null) applyScore(sc)
        }
        val summary = session?.summary ?: if (notes.isNotEmpty()) SummaryMath.fromNotes(notes) else null
        _state.update {
            it.copy(
                loading = false,
                error = if (it.score == null && notes.isEmpty()) "This recording couldn't be found." else it.error,
                title = if (it.score == null) "Recording" else it.title,
                playback = PlaybackState(sessionId, notes, SummaryMath.heatmap(notes), summary, rec),
            )
        }
    }

    fun togglePlaybackAudio() {
        val pb = _state.value.playback ?: return
        if (pb.playing) { stopPlaybackAudio(); return }
        val rec = pb.recording ?: return
        val score = _state.value.score
        playbackClock = score?.let { TickClock(it) }
        playbackSpeed = (pb.summary?.tempoPercent ?: 100) / 100.0
        val notes = rec.toNoteEvents(0)
        playbackStartNanos = s.clock.nanoTime()
        _state.update { it.copy(playback = it.playback?.copy(playing = true)) }
        playbackJob = viewModelScope.launch {
            try {
                s.sound.play(SmfPlayback.toPrompt(notes))
            } finally {
                _state.update { it.copy(playback = it.playback?.copy(playing = false)) }
            }
        }
    }

    private fun stopPlaybackAudio() {
        playbackJob?.cancel(); playbackJob = null
        s.sound.allNotesOff()
        _state.update { it.copy(playback = it.playback?.copy(playing = false)) }
    }

    /** Cursor for playback: follows the recording at the take's tempo. Allocation-free. */
    fun playbackPositionTick(): Long {
        val clk = playbackClock ?: return 0L
        if (_state.value.playback?.playing != true) return 0L
        val ms = (s.clock.nanoTime() - playbackStartNanos) / 1e6 * playbackSpeed
        return clk.msToTick(ms)
    }

    fun explainPlayback() {
        val pb = _state.value.playback ?: return
        viewModelScope.launch {
            val text = runCatching { s.coach.explain(pb.sessionId) }.getOrElse { "The coach couldn't explain this take right now." }
            _state.update { it.copy(playback = it.playback?.copy(explanation = text)) }
        }
    }

    fun closePlayback() {
        stopPlaybackAudio()
        _state.update { it.copy(playback = null) }
    }

    override fun onCleared() {
        listener.stop()
        releaseKeepAlive()
        controller.reset()
        s.sound.allNotesOff()
        super.onCleared()
    }
}

/** Real-time lead-in before the first note when Listen starts, so the first falling notes are seen arriving. */
const val LISTEN_LEAD_IN_MS = 1_500.0

/** Auto speed-up after clean loop passes. */
object AutoSpeed {
    /** Next tempo after a clean pass, or null when already at the target. */
    fun next(current: Int, step: Int, target: Int): Int? {
        if (current >= target) return null
        return minOf(target, current + step.coerceAtLeast(1)).coerceIn(PracticeController.MIN_TEMPO, PracticeController.MAX_TEMPO)
    }
}

/** Converts recorded NoteEvents to a playable prompt sequence. */
object SmfPlayback {
    fun toPrompt(events: List<NoteEvent>): List<app.keysagain.learn.common.PromptNote> {
        val open = HashMap<Int, NoteEvent.NoteOn>()
        val out = ArrayList<app.keysagain.learn.common.PromptNote>()
        val t0 = events.minOfOrNull { it.timeNanos } ?: return emptyList()
        for (e in events.sortedBy { it.timeNanos }) when (e) {
            is NoteEvent.NoteOn -> { open.remove(e.note)?.let { out += close(it, e.timeNanos, t0) }; open[e.note] = e }
            is NoteEvent.NoteOff -> open.remove(e.note)?.let { out += close(it, e.timeNanos, t0) }
            else -> Unit
        }
        val end = events.maxOf { it.timeNanos }
        open.values.forEach { out += close(it, end + 300_000_000, t0) }
        return out.sortedBy { it.startMs }
    }

    private fun close(on: NoteEvent.NoteOn, offNanos: Long, t0: Long) =
        app.keysagain.learn.common.PromptNote(on.note, (on.timeNanos - t0) / 1_000_000, ((offNanos - on.timeNanos) / 1_000_000).coerceAtLeast(30), on.velocity)
}

