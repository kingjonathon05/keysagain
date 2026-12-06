package app.keysagain.scoring.engine

import app.keysagain.model.NoteEvent
import app.keysagain.model.ScoredNote
import app.keysagain.model.ScoringOptions
import app.keysagain.model.SessionSummary
import app.keysagain.scoring.LoopPassResult
import app.keysagain.scoring.PracticeScoringRun
import app.keysagain.scoring.ScoringTolerances
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Shared plumbing for flow and wait runs: flows, locking, tallies, sustain pedal state and the summary.
 * Subclasses implement [handleNoteOn], [handleNoteOff], [handlePedalUp], [advance] and [flush].
 *
 * Threading: every public entry point takes [lock]; contention is limited to the input thread and the
 * frame/tick thread, so an uncontended monitor is the cheapest correct choice.
 */
internal abstract class BaseScoringRun(
    protected val track: ExpectedTrack,
    protected val options: ScoringOptions,
    protected val tolerances: ScoringTolerances,
    protected val sessionId: String,
    protected val startNanos: Long,
) : PracticeScoringRun {
    protected val lock = Any()

    private val _results = MutableSharedFlow<ScoredNote>(extraBufferCapacity = 512, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val results: Flow<ScoredNote> = _results.asSharedFlow()
    private val _feedback = MutableSharedFlow<ScoredNote>(extraBufferCapacity = 512, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val feedback: Flow<ScoredNote> = _feedback.asSharedFlow()
    private val _passResults = MutableSharedFlow<LoopPassResult>(replay = 1, extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val passResults: Flow<LoopPassResult> = _passResults.asSharedFlow()

    protected val _position = MutableStateFlow(track.rangeStartTick)
    override val position: StateFlow<Long> = _position.asStateFlow()
    protected val _nextExpected = MutableStateFlow<Set<Int>>(emptySet())
    override val nextExpected: StateFlow<Set<Int>> = _nextExpected.asStateFlow()
    protected val _passIndex = MutableStateFlow(0)
    override val passIndex: StateFlow<Int> = _passIndex.asStateFlow()
    protected val _tempoPercent = MutableStateFlow(clampTempo(options.tempoPercent))
    override val tempoPercent: StateFlow<Int> = _tempoPercent.asStateFlow()

    protected val total = Tally().also { it.startNanos = startNanos }
    protected val measures = MeasureTally(track.measureSlots)
    private val judged = ArrayList<ScoredNote>(track.size * 2 + 16)

    protected var sustainDown = false
    private var finished: SessionSummary? = null

    protected val onTimeNs = (options.onTimeWindowMs * 1e6).toLong()
    protected val windowNs = (maxOf(options.matchWindowMs, options.onTimeWindowMs) * 1e6).toLong()
    protected val matchWindowMs = maxOf(options.matchWindowMs, options.onTimeWindowMs)

    final override fun onEvent(event: NoteEvent) = synchronized(lock) {
        if (finished != null) return
        val t = event.timeNanos
        advance(t, force = false)
        when (event) {
            is NoteEvent.NoteOn -> if (event.velocity > 0) handleNoteOn(event.note and 0x7F, event.velocity, t) else handleNoteOff(event.note and 0x7F, t)
            is NoteEvent.NoteOff -> handleNoteOff(event.note and 0x7F, t)
            is NoteEvent.Control -> if (event.isSustain) {
                val down = event.isDown
                if (sustainDown && !down) handlePedalUp(t)
                sustainDown = down
            }
            is NoteEvent.PitchBend -> Unit
        }
        updatePosition(t)
    }

    final override fun tick(nowNanos: Long) = synchronized(lock) {
        if (finished != null) return
        advance(nowNanos, force = false)
        updatePosition(nowNanos)
    }

    final override fun finish(nowNanos: Long): SessionSummary = synchronized(lock) {
        finished?.let { return it }
        advance(nowNanos, force = true)
        flush(nowNanos)
        total.endNanos = nowNanos
        updatePosition(nowNanos)
        val s = buildSummary(total, measures, tolerances, _tempoPercent.value, options.hands, isWaitMode)
        finished = s
        s
    }

    override fun judgedNotes(): List<ScoredNote> = synchronized(lock) { ArrayList(judged) }

    override fun measureErrorRates(): Map<Int, Float> = synchronized(lock) { measures.errorRates() }

    override fun setTempoPercent(percent: Int, nowNanos: Long) = synchronized(lock) {
        val p = clampTempo(percent)
        if (p == _tempoPercent.value || finished != null) return
        advance(nowNanos, force = false)
        applyTempo(p, nowNanos)
        _tempoPercent.value = p
        updatePosition(nowNanos)
    }

    protected abstract fun handleNoteOn(pitch: Int, velocity: Int, t: Long)
    protected abstract fun handleNoteOff(pitch: Int, t: Long)
    protected abstract fun handlePedalUp(t: Long)
    /** Finalises whatever the clock has passed. With [force], also everything already due at [now]. */
    protected abstract fun advance(now: Long, force: Boolean)
    /** Closes held/sustained notes at the end of the run. */
    protected abstract fun flush(now: Long)
    protected abstract fun updatePosition(now: Long)
    protected abstract fun applyTempo(percent: Int, now: Long)

    /** A final judgement: recorded, sent to [results] and [feedback]. */
    protected fun emitFinal(note: ScoredNote) {
        judged += note
        _results.tryEmit(note)
        _feedback.tryEmit(note)
    }

    /** True when someone listens for provisional feedback (so we skip building it otherwise). */
    protected val wantsFeedback: Boolean get() = _feedback.subscriptionCount.value > 0

    protected fun emitProvisional(note: ScoredNote) {
        _feedback.tryEmit(note)
    }

    protected fun emitPass(result: LoopPassResult) {
        _passResults.tryEmit(result)
    }

    protected fun setPosition(tick: Long) {
        if (_position.value != tick) _position.value = tick
    }

    protected fun setNextExpected(ids: Set<Int>) {
        if (_nextExpected.value !== ids && _nextExpected.value != ids) _nextExpected.value = ids
    }

    protected fun scoredNote(
        j: Int,
        playedPitch: Int?,
        timingErrorMs: Double?,
        velocity: Int?,
        durationMs: Double?,
        expectedDurationMs: Double?,
        verdictMask: Int,
        playedAt: Long?,
        matched: Boolean,
    ) = ScoredNote(
        sessionId = sessionId,
        expectedNoteId = track.ids[j],
        expectedPitch = track.pitch[j],
        playedPitch = playedPitch,
        timingErrorMs = timingErrorMs,
        velocity = velocity,
        expectedVelocity = track.expVelocity[j].takeIf { it > 0 },
        durationMs = durationMs,
        expectedDurationMs = expectedDurationMs,
        hand = track.hand[j],
        finger = track.finger[j].takeIf { it > 0 },
        measureIndex = track.measure[j],
        verdicts = if (matched) VerdictBits.matched(verdictMask) else VerdictBits.toSet(verdictMask),
        playedAtNanos = playedAt,
    )

    protected fun extraNote(pitch: Int, velocity: Int, t: Long, measure: Int) = ScoredNote(
        sessionId = sessionId,
        expectedNoteId = null,
        expectedPitch = null,
        playedPitch = pitch,
        timingErrorMs = null,
        velocity = velocity,
        expectedVelocity = null,
        durationMs = null,
        expectedDurationMs = null,
        hand = null,
        finger = null,
        measureIndex = measure.takeIf { it >= 0 },
        verdicts = VerdictBits.toSet(VerdictBits.EXTRA),
        playedAtNanos = t,
    )

    /** Velocity verdict bits; also feeds the dynamics tallies. */
    protected fun judgeVelocity(j: Int, velocity: Int, a: Tally, b: Tally?): Int {
        val exp = track.expVelocity[j]
        if (!options.judgeDynamics || exp <= 0) return 0
        val diff = velocity - exp
        a.addDynamics(diff, tolerances.velocityTolerance)
        b?.addDynamics(diff, tolerances.velocityTolerance)
        return when {
            diff > tolerances.velocityTolerance -> VerdictBits.TOO_LOUD
            diff < -tolerances.velocityTolerance -> VerdictBits.TOO_SOFT
            else -> 0
        }
    }

    /** Duration verdict bits. [underPedal]: the sound was extended by the sustain pedal, so "too long" is not judged. */
    protected fun judgeDuration(heldMs: Double, expectedMs: Double, underPedal: Boolean, complete: Boolean = true): Int {
        if (!options.judgeDuration || expectedMs <= 0.0) return 0
        val diff = heldMs - expectedMs
        if (complete && heldMs < expectedMs * tolerances.tooShortFraction && -diff >= tolerances.minDurationErrorMs) return VerdictBits.TOO_SHORT
        if (!underPedal && heldMs > expectedMs * tolerances.tooLongFactor && diff >= tolerances.minDurationErrorMs) return VerdictBits.TOO_LONG
        return 0
    }

    companion object {
        const val MIN_TEMPO = 10
        const val MAX_TEMPO = 400
        fun clampTempo(p: Int) = p.coerceIn(MIN_TEMPO, MAX_TEMPO)
    }
}
