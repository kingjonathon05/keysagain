package app.keysagain.learn.practice

import app.keysagain.learn.common.Sound
import app.keysagain.model.Hand
import app.keysagain.model.HandsSetting
import app.keysagain.model.MetronomeSettings
import app.keysagain.model.NoteEvent
import app.keysagain.model.NoteInput
import app.keysagain.model.ScoreNote
import app.keysagain.model.ScoredNote
import app.keysagain.model.ScoringEngine
import app.keysagain.model.ScoringOptions
import app.keysagain.model.ScoringRun
import app.keysagain.model.Verdict
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Runs one practice take: NoteInput -> ScoringEngine run(s) -> live state, with count-in, metronome,
 * A–B loop passes, auto speed-up hook, duet accompaniment and a full MIDI recording of the take.
 * Shared by the practice studio, technique gym and sight-reading trainer.
 *
 * [positionTick] is allocation-free and safe to call every frame.
 */
class PracticeController(
    private val input: NoteInput,
    private val engine: ScoringEngine,
    private val sound: Sound,
    private val nanoTime: () -> Long,
    private val epochMs: () -> Long,
    private val scope: CoroutineScope,
    private val inputDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val tickIntervalMs: Long = 8,
) {
    private val _state = MutableStateFlow(LiveState())
    val state: StateFlow<LiveState> = _state.asStateFlow()

    /** Called after each loop pass; return a new tempo percent to change speed (auto speed-up), or null. */
    var onPassComplete: ((PassResult) -> Int?)? = null
    /** Called once the take ends by itself (end of piece, or stop()). */
    var onTakeComplete: ((TakeResult) -> Unit)? = null

    private var config: PracticeConfig? = null
    private var sessionId = ""
    @Volatile private var run: ScoringRun? = null
    private var jobs = ArrayList<Job>()
    private var passJobs = ArrayList<Job>()
    private val resultJobs = ArrayList<Job>()
    private var passResults = 0
    private var passNoteCount = 0
    private val recorded = ArrayList<NoteEvent>(1024)
    private val allNotes = ArrayList<ScoredNote>(512)
    private val passes = ArrayList<PassResult>()
    private var takeStartEpochMs = 0L
    private var takeStartNanos = 0L
    private var feedbackSeq = 0L

    // Per-frame position state (primitive fields only).
    private var clock: TickClock? = null
    @Volatile private var passStartNanos = 0L
    @Volatile private var loopStartMs = 0.0
    @Volatile private var loopStartTick = 0L
    @Volatile private var loopEndTick = 0L
    @Volatile private var speed = 1.0
    @Volatile private var waitMode = false
    @Volatile private var beatNanos = 600_000_000L
    @Volatile private var countInEndNanos = 0L
    private var smoothedWaitTick = 0.0

    val isRunning: Boolean get() = _state.value.phase == Phase.COUNT_IN || _state.value.phase == Phase.PLAYING

    fun start(config: PracticeConfig, sessionId: String) {
        stopJobs()
        this.config = config
        this.sessionId = sessionId
        synchronized(recorded) { recorded.clear() }
        allNotes.clear(); passes.clear()
        feedbackSeq = 0
        takeStartEpochMs = epochMs()
        takeStartNanos = nanoTime()
        clock = TickClock(config.score)
        val notes = config.score.notes
        loopStartTick = config.loopStartTick ?: 0L
        loopEndTick = config.loopEndTick ?: config.score.endTick.coerceAtLeast(notes.maxOfOrNull { it.endTick } ?: 0L)
        _state.value = LiveState(phase = Phase.COUNT_IN, tempoPercent = config.tempoPercent)

        jobs += scope.launch(inputDispatcher) {
            input.events.collect { e ->
                synchronized(recorded) { if (recorded.size < MAX_RECORDED) recorded += e }
                run?.onEvent(e)
            }
        }
        startPass(config.tempoPercent, firstPass = true)
        jobs += scope.launch { tickLoop() }
    }

    private fun startPass(tempoPercent: Int, firstPass: Boolean) {
        val cfg = config ?: return
        val clk = clock ?: return
        passJobs.forEach { it.cancel() }; passJobs.clear()
        speed = tempoPercent.coerceIn(10, 400) / 100.0
        waitMode = cfg.mode == PracticeMode.WAIT
        loopStartMs = clk.tickToMs(loopStartTick)
        val bpm = clk.bpmAt(loopStartTick) * speed
        val ts = cfg.score.measureAt(loopStartTick)?.timeSignature
        val beatsPerBar = ts?.numerator ?: 4
        // Metronome beats follow the time-signature denominator (quarter-note bpm scaled).
        val beatScale = (ts?.denominator ?: 4) / 4.0
        beatNanos = (60_000_000_000.0 / (bpm * beatScale)).toLong()
        val now = nanoTime()
        val countInBars = if (waitMode) 0 else cfg.metronome.countInBars.coerceIn(0, 4)
        val countIn = if (countInBars > 0) countInBars * beatsPerBar * beatNanos else if (waitMode) 0L else LEAD_IN_NANOS
        val start = now + countIn
        countInEndNanos = start
        passStartNanos = start
        smoothedWaitTick = loopStartTick.toDouble()
        val options = ScoringOptions(
            mode = cfg.sessionMode, hands = cfg.hands, tempoPercent = tempoPercent,
            loopStartTick = cfg.loopStartTick, loopEndTick = cfg.loopEndTick,
            judgeDynamics = cfg.judgeDynamics, judgeDuration = cfg.judgeDuration,
        )
        val r = engine.start(cfg.score, options, sessionId, start)
        run = r
        _state.update {
            it.copy(
                phase = if (countIn > 0) Phase.COUNT_IN else Phase.PLAYING, pass = passes.size + 1, tempoPercent = tempoPercent,
                results = emptyMap(), nextExpected = r.nextExpected.value, message = null,
            )
        }
        passResults = 0
        passNoteCount = cfg.score.notes.count { n ->
            n.startTick >= loopStartTick && n.startTick < loopEndTick &&
                (cfg.hands == HandsSetting.BOTH || (cfg.hands == HandsSetting.LEFT) == (n.hand == Hand.LEFT))
        }
        // Result collectors outlive their pass so judgements emitted by finish() are not lost.
        resultJobs += scope.launch { r.results.collect { if (run === r) passResults++; onResult(it) } }
        passJobs += scope.launch { r.nextExpected.collect { ids -> _state.update { s -> s.copy(nextExpected = ids) } } }
        if (!waitMode && cfg.metronome.enabled) {
            val settings = MetronomeSettings(
                bpm = bpm, beatsPerBar = beatsPerBar, subdivision = cfg.metronome.subdivision.coerceIn(1, 4),
                swing = cfg.metronome.swing, accents = cfg.metronome.accents, countInBars = countInBars, volume = cfg.metronome.volume,
            )
            if (!sound.metronome(settings)) passJobs += sound.launchClicks(scope, start - countIn, beatNanos, beatsPerBar, cfg.metronome.accents, cfg.metronome.volume)
        } else if (firstPass) sound.metronome(null)
        if (cfg.accompany && cfg.hands != HandsSetting.BOTH) passJobs += scope.launch { accompany(cfg, r, start) }
    }

    private fun onResult(n: ScoredNote) {
        allNotes += n
        val item = Feedback.describe(n, feedbackSeq++)
        _state.update { s ->
            val id = n.expectedNoteId
            val results = if (id != null) HashMap(s.results).apply { put(id, n.verdicts.ifEmpty { CORRECT_SET }) } else s.results
            val clean = n.expectedNoteId != null && n.playedPitch == n.expectedPitch && n.verdicts.none { it == Verdict.EARLY || it == Verdict.LATE || it == Verdict.MISSED || it == Verdict.WRONG_NOTE }
            val pitchOk = n.expectedNoteId != null && n.playedPitch != null && n.playedPitch == n.expectedPitch
            val streak = if (clean) s.streak + 1 else if (item.kind == FeedbackKind.GOOD || item.kind == FeedbackKind.LOUD || item.kind == FeedbackKind.SOFT || item.kind == FeedbackKind.SHORT || item.kind == FeedbackKind.LONG) s.streak else 0
            val timing = n.timingErrorMs?.takeIf { pitchOk }
            s.copy(
                results = results,
                feedback = if (item.kind == FeedbackKind.GOOD) s.feedback else (listOf(item) + s.feedback).take(MAX_FEEDBACK),
                correct = s.correct + if (pitchOk) 1 else 0,
                wrong = s.wrong + if (Verdict.WRONG_NOTE in n.verdicts) 1 else 0,
                missed = s.missed + if (Verdict.MISSED in n.verdicts) 1 else 0,
                early = s.early + if (Verdict.EARLY in n.verdicts) 1 else 0,
                late = s.late + if (Verdict.LATE in n.verdicts) 1 else 0,
                streak = streak, bestStreak = maxOf(s.bestStreak, streak),
                recentTimingMs = if (timing != null) (s.recentTimingMs + timing).takeLast(MAX_TIMING) else s.recentTimingMs,
            )
        }
    }

    private suspend fun tickLoop() {
        while (scope.isActive) {
            val now = nanoTime()
            val r = run
            val cfg = config
            if (r != null && cfg != null) {
                r.tick(now)
                val s = _state.value
                if (s.phase == Phase.COUNT_IN && now >= countInEndNanos) _state.update { it.copy(phase = Phase.PLAYING) }
                if (s.phase == Phase.PLAYING && passComplete(r, now)) {
                    val summary = r.finish(now)
                    run = null
                    val result = PassResult(passes.size + 1, summary, s.tempoPercent)
                    passes += result
                    _state.update { it.copy(lastPass = result) }
                    val newTempo = onPassComplete?.invoke(result)
                    if (cfg.repeat) {
                        startPass((newTempo ?: s.tempoPercent).coerceIn(MIN_TEMPO, MAX_TEMPO), firstPass = false)
                    } else {
                        finishTake(now)
                        return
                    }
                }
            }
            delay(tickIntervalMs)
        }
    }

    private fun passComplete(r: ScoringRun, now: Long): Boolean {
        val clk = clock ?: return false
        return if (waitMode) {
            r.nextExpected.value.isEmpty() && (passResults > 0 || passNoteCount == 0)
        } else {
            val endMs = clk.tickToMs(loopEndTick)
            now >= passStartNanos + ((endMs - loopStartMs) / speed * 1e6).toLong() + PASS_TAIL_NANOS
        }
    }

    /** Duet: plays the other hand's notes through MIDI out / synth, in time (flow) or following the player (wait). */
    private suspend fun accompany(cfg: PracticeConfig, r: ScoringRun, startNanos: Long) {
        val other = when (cfg.hands) { HandsSetting.LEFT -> Hand.RIGHT; HandsSetting.RIGHT -> Hand.LEFT; HandsSetting.BOTH -> return }
        val notes: List<ScoreNote> = cfg.score.notes.filter { it.hand == other && it.startTick >= loopStartTick && it.startTick < loopEndTick && !it.tiedFromPrevious }
        if (notes.isEmpty()) return
        val clk = clock ?: return
        val channel = ACCOMPANIMENT_CHANNEL
        try {
            if (!waitMode) {
                val sched = ArrayList<Triple<Long, Boolean, ScoreNote>>(notes.size * 2)
                for (n in notes) {
                    val on = startNanos + ((clk.tickToMs(n.startTick) - loopStartMs) / speed * 1e6).toLong()
                    val off = startNanos + ((clk.tickToMs(n.endTick) - loopStartMs) / speed * 1e6).toLong() - 5_000_000
                    sched += Triple(on, true, n); sched += Triple(off, false, n)
                }
                sched.sortWith(compareBy<Triple<Long, Boolean, ScoreNote>>({ it.first }, { if (it.second) 1 else 0 }))
                for ((at, on, n) in sched) {
                    val wait = (at - nanoTime()) / 1_000_000
                    if (wait > 0) delay(wait)
                    if (on) sound.noteOn(n.pitch, n.velocity ?: 70, channel) else sound.noteOff(n.pitch, channel)
                }
            } else {
                // Wait mode: when the player completes a chord and the position advances, sound every
                // other-hand note that starts before the new position.
                var idx = 0
                var first = true
                var lastPos = r.position.value
                r.position.collect { pos ->
                    if (first) { first = false; lastPos = pos; return@collect }
                    if (pos <= lastPos) return@collect
                    val upTo = if (r.nextExpected.value.isEmpty()) Long.MAX_VALUE else pos
                    while (idx < notes.size && notes[idx].startTick < upTo) {
                        val n = notes[idx++]
                        val durMs = ((clk.tickToMs(n.endTick) - clk.tickToMs(n.startTick)) / speed).toLong().coerceIn(80, 4000)
                        sound.noteOn(n.pitch, n.velocity ?: 70, channel)
                        scope.launch { delay(durMs); sound.noteOff(n.pitch, channel) }
                    }
                    lastPos = pos
                }
            }
        } finally {
            notes.forEach { sound.noteOff(it.pitch, channel) }
        }
    }

    /** Current position in score ticks, interpolated from the clock in flow mode. Allocation-free. */
    fun positionTick(): Long {
        val clk = clock ?: return 0L
        val r = run ?: return loopStartTick
        if (waitMode) {
            val target = r.position.value.toDouble()
            smoothedWaitTick += (target - smoothedWaitTick) * 0.25
            if (kotlin.math.abs(target - smoothedWaitTick) < 1.0) smoothedWaitTick = target
            return smoothedWaitTick.toLong()
        }
        if (_state.value.phase == Phase.DONE || _state.value.phase == Phase.IDLE) return r.position.value
        val ms = loopStartMs + (nanoTime() - passStartNanos) / 1e6 * speed
        return clk.msToTick(ms)
    }

    /** Beat number (fractional) since the pass's beat zero; negative during count-in. NaN when idle. */
    fun beatPosition(): Double {
        if (!isRunning || waitMode) return Double.NaN
        return (nanoTime() - passStartNanos).toDouble() / beatNanos
    }

    /** Beats left in the count-in, or 0. */
    fun countInBeatsLeft(): Int {
        val left = countInEndNanos - nanoTime()
        return if (left <= 0) 0 else ((left + beatNanos - 1) / beatNanos).toInt()
    }

    /** Stops the take; the result arrives via [onTakeComplete] once late judgements have drained. */
    fun stop() {
        if (config == null) return
        val p = _state.value.phase
        if (p == Phase.DONE || p == Phase.IDLE) return
        finishTake(nanoTime())
    }

    private fun finishTake(now: Long) {
        val cfg = config ?: return
        val r = run
        run = null
        if (r != null) {
            val summary = r.finish(now)
            val judged = summary.notesCorrect + summary.wrongNotes + summary.extraNotes
            if (judged > 0 || passes.isEmpty()) passes += PassResult(passes.size + 1, summary, _state.value.tempoPercent)
        }
        passJobs.forEach { it.cancel() }; passJobs.clear()
        sound.metronome(null)
        sound.allNotesOff()
        _state.update { it.copy(phase = Phase.DONE, nextExpected = emptySet()) }
        scope.launch {
            // Let the result collectors drain the judgements emitted by finish() (missed notes etc.).
            delay(DRAIN_MS)
            resultJobs.forEach { it.cancel() }; resultJobs.clear()
            jobs.forEach { it.cancel() }; jobs.clear()
            val events = synchronized(recorded) { ArrayList(recorded) }
            val take = TakeResult(
                sessionId = sessionId, startEpochMs = takeStartEpochMs, durationMs = (now - takeStartNanos) / 1_000_000,
                summary = SummaryMath.combine(passes.map { it.summary }), passes = passes.toList(), notes = allNotes.toList(),
                events = events, config = cfg,
            )
            onTakeComplete?.invoke(take)
        }
    }

    fun reset() {
        stopJobs()
        run = null
        sound.metronome(null)
        _state.value = LiveState()
    }

    private fun stopJobs() {
        passJobs.forEach { it.cancel() }; passJobs.clear()
        resultJobs.forEach { it.cancel() }; resultJobs.clear()
        jobs.forEach { it.cancel() }; jobs.clear()
    }

    companion object {
        const val MIN_TEMPO = 40
        const val MAX_TEMPO = 150
        const val ACCOMPANIMENT_CHANNEL = 1
        private const val MAX_RECORDED = 200_000
        private const val MAX_FEEDBACK = 6
        private const val MAX_TIMING = 32
        private const val LEAD_IN_NANOS = 2_000_000_000L
        private const val PASS_TAIL_NANOS = 400_000_000L
        private const val DRAIN_MS = 60L
        private val CORRECT_SET = setOf(Verdict.CORRECT)
    }
}
