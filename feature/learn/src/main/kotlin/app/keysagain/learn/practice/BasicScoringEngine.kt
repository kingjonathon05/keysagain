package app.keysagain.learn.practice

import app.keysagain.model.Hand
import app.keysagain.model.HandsSetting
import app.keysagain.model.NoteEvent
import app.keysagain.model.Score
import app.keysagain.model.ScoreNote
import app.keysagain.model.ScoredNote
import app.keysagain.model.ScoringEngine
import app.keysagain.model.ScoringOptions
import app.keysagain.model.ScoringRun
import app.keysagain.model.SessionMode
import app.keysagain.model.SessionSummary
import app.keysagain.model.Verdict
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Local fallback [ScoringEngine], used only while :core:scoring's binding is absent (it is injected as
 * an Optional). Matches by pitch inside a timing window (flow mode) or chord by chord (wait mode), and
 * judges timing, duration and loudness. :core:scoring's engine replaces it automatically when bound.
 */
class BasicScoringEngine : ScoringEngine {
    override fun start(score: Score, options: ScoringOptions, sessionId: String, startNanos: Long): ScoringRun =
        BasicScoringRun(score, options, sessionId, startNanos)
}

internal class BasicScoringRun(
    score: Score,
    private val options: ScoringOptions,
    private val sessionId: String,
    private val startNanos: Long,
) : ScoringRun {
    private val lock = Any()
    private val clock = TickClock(score)
    private val speed = options.tempoPercent.coerceIn(10, 400) / 100.0
    private val waitMode = options.mode == SessionMode.PRACTICE_WAIT
    private val loopStart = options.loopStartTick ?: 0L
    private val loopEnd = options.loopEndTick ?: Long.MAX_VALUE
    private val loopStartMs = clock.tickToMs(loopStart)

    private val notes: Array<ScoreNote> = score.notes.asSequence()
        .filter { n -> !n.tiedFromPrevious && n.startTick >= loopStart && n.startTick < loopEnd }
        .filter { n -> when (options.hands) { HandsSetting.BOTH -> true; HandsSetting.LEFT -> n.hand == Hand.LEFT; HandsSetting.RIGHT -> n.hand == Hand.RIGHT } }
        .sortedWith(compareBy<ScoreNote>({ it.startTick }, { it.pitch }))
        .toList().toTypedArray()
    private val n = notes.size
    private val expectedNanos = LongArray(n) { startNanos + ((clock.tickToMs(notes[it].startTick) - loopStartMs) / speed * 1e6).toLong() }
    private val expectedDurMs = DoubleArray(n) { (clock.tickToMs(notes[it].endTick) - clock.tickToMs(notes[it].startTick)) / speed }

    private companion object { const val PENDING = 0; const val SOUNDING = 1; const val DONE = 2 }
    private val state = IntArray(n)
    private val hadWrong = BooleanArray(n)
    private val onsetNanos = LongArray(n)
    private val onsetVelocity = IntArray(n)
    private val heldIndex = IntArray(128) { -1 }

    /** Chord groups: indices into [notes] where a new start tick begins. */
    private val chordStart: IntArray = run {
        val starts = ArrayList<Int>()
        for (i in 0 until n) if (i == 0 || notes[i].startTick != notes[i - 1].startTick) starts += i
        starts.toIntArray()
    }
    private var chord = 0
    private var scanFrom = 0

    // Summary accumulators.
    private var correct = 0
    private var wrong = 0
    private var missed = 0
    private var extra = 0
    private var timingCount = 0
    private var timingSum = 0.0
    private var timingSqSum = 0.0
    private var onTimeCount = 0
    private var dynamicsJudged = 0
    private var dynamicsOk = 0
    private val measureNotes = HashMap<Int, IntArray>() // measure -> [notes, errors]
    private var finished = false

    private val _results = MutableSharedFlow<ScoredNote>(extraBufferCapacity = 4096, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val results: Flow<ScoredNote> = _results.asSharedFlow()
    private val _position = MutableStateFlow(if (n > 0 && waitMode) notes[0].startTick else loopStart)
    override val position: StateFlow<Long> = _position.asStateFlow()
    private val _next = MutableStateFlow(if (n > 0) chordIds(0) else emptySet())
    override val nextExpected: StateFlow<Set<Int>> = _next.asStateFlow()
    private var nextTickShown = if (n > 0) notes[0].startTick else -1L

    init {
        for (note in notes) measureNotes.getOrPut(note.measureIndex) { IntArray(2) }[0]++
    }

    private fun chordIds(c: Int): Set<Int> {
        if (c >= chordStart.size) return emptySet()
        val from = chordStart[c]
        val to = if (c + 1 < chordStart.size) chordStart[c + 1] else n
        val out = HashSet<Int>(to - from)
        for (i in from until to) if (state[i] == PENDING) out += notes[i].id
        return out
    }

    override fun onEvent(event: NoteEvent) = synchronized(lock) {
        if (finished) return@synchronized
        when (event) {
            is NoteEvent.NoteOn -> if (waitMode) onWaitNoteOn(event) else onFlowNoteOn(event)
            is NoteEvent.NoteOff -> onNoteOff(event.note, event.timeNanos)
            else -> Unit
        }
    }

    private fun onWaitNoteOn(e: NoteEvent.NoteOn) {
        if (chord >= chordStart.size) { emitExtra(e); return }
        val from = chordStart[chord]
        val to = if (chord + 1 < chordStart.size) chordStart[chord + 1] else n
        var firstPending = -1
        for (i in from until to) {
            if (state[i] != PENDING) continue
            if (firstPending < 0) firstPending = i
            if (notes[i].pitch == e.note) {
                state[i] = DONE
                onsetNanos[i] = e.timeNanos
                onsetVelocity[i] = e.velocity
                correct++
                emit(i, e.note, null, e.velocity, null, dynamicsVerdicts(i, e.velocity))
                advanceWaitIfComplete(from, to)
                return
            }
        }
        if (firstPending >= 0) {
            wrong++
            markError(firstPending)
            _results.tryEmit(scored(firstPending, e.note, null, e.velocity, null, setOf(Verdict.WRONG_NOTE), e.timeNanos))
        } else emitExtra(e)
    }

    private fun advanceWaitIfComplete(from: Int, to: Int) {
        for (i in from until to) if (state[i] == PENDING) { _next.value = chordIds(chord); return }
        chord++
        if (chord < chordStart.size) {
            _position.value = notes[chordStart[chord]].startTick
            _next.value = chordIds(chord)
        } else {
            _position.value = notes[n - 1].endTick
            _next.value = emptySet()
        }
    }

    private fun onFlowNoteOn(e: NoteEvent.NoteOn) {
        val window = (options.matchWindowMs * 1e6).toLong()
        var best = -1
        var bestDist = Long.MAX_VALUE
        var nearestAny = -1
        var nearestAnyDist = Long.MAX_VALUE
        var i = scanFrom
        while (i < n) {
            val d = e.timeNanos - expectedNanos[i]
            if (d < -window) break
            if (state[i] == PENDING && d <= window) {
                val ad = abs(d)
                if (notes[i].pitch == e.note && ad < bestDist) { best = i; bestDist = ad }
                if (ad < nearestAnyDist) { nearestAny = i; nearestAnyDist = ad }
            }
            i++
        }
        if (best >= 0) {
            state[best] = SOUNDING
            onsetNanos[best] = e.timeNanos
            onsetVelocity[best] = e.velocity
            correct++
            val prev = heldIndex[e.note]
            if (prev >= 0 && state[prev] == SOUNDING) completeSounding(prev, null)
            heldIndex[e.note] = best
            if (!options.judgeDuration) completeSounding(best, null)
            return
        }
        if (nearestAny >= 0 && nearestAnyDist <= (options.onTimeWindowMs * 2e6).toLong() && !hadWrong[nearestAny]) {
            hadWrong[nearestAny] = true
            wrong++
            markError(nearestAny)
            val err = (e.timeNanos - expectedNanos[nearestAny]) / 1e6
            _results.tryEmit(scored(nearestAny, e.note, err, e.velocity, null, setOf(Verdict.WRONG_NOTE), e.timeNanos))
            return
        }
        emitExtra(e)
    }

    private fun onNoteOff(note: Int, t: Long) {
        if (note !in 0..127) return
        val i = heldIndex[note]
        heldIndex[note] = -1
        if (i >= 0 && state[i] == SOUNDING) completeSounding(i, (t - onsetNanos[i]) / 1e6)
    }

    /** Judges a matched flow-mode note once its duration is known (or unknown at timeout). */
    private fun completeSounding(i: Int, durationMs: Double?) {
        state[i] = DONE
        val err = (onsetNanos[i] - expectedNanos[i]) / 1e6
        val verdicts = HashSet<Verdict>(4)
        val absErr = abs(err)
        if (absErr > options.onTimeWindowMs) verdicts += if (err < 0) Verdict.EARLY else Verdict.LATE else onTimeCount++
        timingCount++; timingSum += err; timingSqSum += err * err
        verdicts += dynamicsVerdicts(i, onsetVelocity[i])
        if (options.judgeDuration && durationMs != null) {
            val exp = expectedDurMs[i]
            if (durationMs < exp * 0.5 && exp - durationMs > 80) verdicts += Verdict.TOO_SHORT
            else if (durationMs > exp * 1.75 && durationMs - exp > 250) verdicts += Verdict.TOO_LONG
        }
        if (verdicts.isNotEmpty()) markError(i)
        emit(i, notes[i].pitch, err, onsetVelocity[i], durationMs, verdicts)
    }

    private fun dynamicsVerdicts(i: Int, velocity: Int): Set<Verdict> {
        val expected = notes[i].velocity ?: return emptySet()
        if (!options.judgeDynamics) return emptySet()
        dynamicsJudged++
        return when {
            velocity - expected > 24 -> setOf(Verdict.TOO_LOUD)
            expected - velocity > 24 -> setOf(Verdict.TOO_SOFT)
            else -> { dynamicsOk++; emptySet() }
        }
    }

    private fun markError(i: Int) { measureNotes[notes[i].measureIndex]?.let { it[1]++ } }

    private fun emitExtra(e: NoteEvent.NoteOn) {
        extra++
        _results.tryEmit(ScoredNote(sessionId, null, null, e.note, null, e.velocity, null, null, null, null, null, null, setOf(Verdict.EXTRA), e.timeNanos))
    }

    private fun emit(i: Int, played: Int, err: Double?, vel: Int?, dur: Double?, verdicts: Set<Verdict>) {
        _results.tryEmit(scored(i, played, err, vel, dur, verdicts, onsetNanos[i]))
    }

    private fun scored(i: Int, played: Int?, err: Double?, vel: Int?, dur: Double?, verdicts: Set<Verdict>, at: Long?): ScoredNote {
        val note = notes[i]
        return ScoredNote(
            sessionId = sessionId, expectedNoteId = note.id, expectedPitch = note.pitch, playedPitch = played,
            timingErrorMs = err, velocity = vel, expectedVelocity = note.velocity, durationMs = dur,
            expectedDurationMs = expectedDurMs[i], hand = note.hand, finger = note.finger, measureIndex = note.measureIndex,
            verdicts = verdicts, playedAtNanos = at,
        )
    }

    override fun tick(nowNanos: Long) = synchronized(lock) {
        if (finished || waitMode) return@synchronized
        val window = (options.matchWindowMs * 1e6).toLong()
        var i = scanFrom
        var advanced = true
        while (i < n && expectedNanos[i] + window < nowNanos) {
            when (state[i]) {
                PENDING -> {
                    state[i] = DONE
                    if (!hadWrong[i]) { missed++; markError(i); _results.tryEmit(scored(i, null, null, null, null, setOf(Verdict.MISSED), null)) }
                }
                SOUNDING -> if (nowNanos - onsetNanos[i] > (expectedDurMs[i] * 1e6).toLong() + 1_500_000_000L) {
                    heldIndex[notes[i].pitch] = -1
                    completeSounding(i, null)
                }
            }
            if (advanced && state[i] == DONE) scanFrom = i + 1 else advanced = false
            i++
        }
        val ms = loopStartMs + (nowNanos - startNanos) / 1e6 * speed
        val tick = clock.msToTick(ms)
        _position.value = if (tick < loopStart) loopStart else tick
        // Next expected = first pending chord at or after now.
        var k = scanFrom
        while (k < n && state[k] != PENDING) k++
        val nextTick = if (k < n) notes[k].startTick else -1L
        if (nextTick != nextTickShown) {
            nextTickShown = nextTick
            if (nextTick < 0) _next.value = emptySet() else {
                val ids = HashSet<Int>()
                var j = k
                while (j < n && notes[j].startTick == nextTick) { if (state[j] == PENDING) ids += notes[j].id; j++ }
                _next.value = ids
            }
        }
    }

    override fun finish(nowNanos: Long): SessionSummary = synchronized(lock) {
        if (!finished) {
            for (i in 0 until n) when (state[i]) {
                PENDING -> if (!hadWrong[i]) { missed++; markError(i); _results.tryEmit(scored(i, null, null, null, null, setOf(Verdict.MISSED), null)) }
                SOUNDING -> completeSounding(i, (nowNanos - onsetNanos[i]) / 1e6)
            }
            for (i in 0 until n) state[i] = DONE
            finished = true
            _next.value = emptySet()
        }
        val mean = if (timingCount > 0) timingSum / timingCount else 0.0
        val variance = if (timingCount > 1) (timingSqSum - timingCount * mean * mean) / (timingCount - 1) else 0.0
        val weak = measureNotes.entries.filter { (_, v) -> v[0] > 0 && v[1].toDouble() / v[0] >= 0.34 }.map { it.key }.sorted()
        SessionSummary(
            notesExpected = n,
            notesCorrect = correct,
            wrongNotes = wrong,
            missedNotes = missed,
            extraNotes = extra,
            meanTimingErrorMs = mean,
            timingStdDevMs = sqrt(variance.coerceAtLeast(0.0)),
            accuracy = if (n == 0) 1.0 else (correct.toDouble() / n).coerceIn(0.0, 1.0),
            timingScore = when {
                waitMode -> 1.0
                timingCount == 0 -> 0.0
                else -> onTimeCount.toDouble() / timingCount
            },
            dynamicsScore = if (dynamicsJudged == 0) 1.0 else dynamicsOk.toDouble() / dynamicsJudged,
            weakMeasures = weak,
            tempoPercent = options.tempoPercent,
            hands = options.hands,
        )
    }
}
