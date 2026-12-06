package app.keysagain.midi.mic

import kotlin.math.roundToInt

/**
 * Turns per-hop YIN results into note on/off events: a pitch must hold for [confirmFrames] hops to start a
 * note (timestamped at the energy rise that started it), a different stable pitch ends it legato, a level drop
 * ends it, and a sharp level jump on the same pitch re-strikes it. Allocation free.
 */
class MonophonicNoteTracker(
    private val sink: DetectedNoteSink,
    private val gateDb: Double = -50.0,
    private val minClarity: Double = 0.8,
    private val confirmFrames: Int = 2,
    private val changeFrames: Int = 3,
    private val releaseFrames: Int = 3,
    private val retriggerDb: Double = 8.0,
    private val lowestNote: Int = 21,
    private val highestNote: Int = 108,
) {
    private var current = -1
    private var currentSince = 0
    private var candidate = -1
    private var candidateCount = 0
    private var candidateTime = 0L
    private var candidatePeakDb = -180.0
    private var quietCount = 0
    private var quietStart = 0L
    private val history = DoubleArray(3) { -180.0 }
    private var historyPos = 0
    private var riseTime = Long.MIN_VALUE
    private var framesSinceRise = Int.MAX_VALUE / 2

    val currentNote get() = current

    fun reset(timeNanos: Long) {
        if (current >= 0) sink.noteOff(current, timeNanos)
        current = -1; candidate = -1; candidateCount = 0; quietCount = 0
        history.fill(-180.0)
    }

    fun onFrame(pitchHz: Double, clarity: Double, rmsDb: Double, timeNanos: Long) {
        var minRecent = history[0]
        for (h in history) if (h < minRecent) minRecent = h
        val rising = rmsDb - minRecent >= retriggerDb && rmsDb > gateDb
        if (rising) { riseTime = timeNanos; framesSinceRise = 0 } else framesSinceRise++
        history[historyPos] = rmsDb
        historyPos = (historyPos + 1) % history.size

        val voiced = pitchHz > 0 && clarity >= minClarity && rmsDb > gateDb
        val midi = if (voiced) YinPitchDetector.midiFromHz(pitchHz).roundToInt().takeIf { it in lowestNote..highestNote } ?: -1 else -1

        if (current < 0) {
            track(midi, rmsDb, timeNanos)
            if (candidate >= 0 && candidateCount >= confirmFrames) start(candidate, candidatePeakDb, onsetTime())
            return
        }

        currentSince++
        // Release: level fell under the gate for a few hops.
        if (rmsDb < gateDb - 4 || (!voiced && rmsDb < gateDb)) {
            if (quietCount == 0) quietStart = timeNanos
            quietCount++
            if (quietCount >= releaseFrames) {
                sink.noteOff(current, quietStart)
                current = -1
                candidate = -1
                candidateCount = 0
            }
            return
        }
        quietCount = 0

        if (midi >= 0 && midi != current) {
            track(midi, rmsDb, timeNanos)
            if (candidateCount >= changeFrames) {
                val t = onsetTime()
                sink.noteOff(current, t)
                start(candidate, candidatePeakDb, t)
            }
        } else {
            candidate = -1
            candidateCount = 0
            if (midi == current && rising && currentSince >= 4) {
                // Same key struck again.
                sink.noteOff(current, timeNanos)
                start(current, rmsDb, timeNanos)
            }
        }
    }

    private fun track(midi: Int, db: Double, t: Long) {
        if (midi < 0) { candidate = -1; candidateCount = 0; return }
        if (midi == candidate) {
            candidateCount++
            if (db > candidatePeakDb) candidatePeakDb = db
        } else {
            candidate = midi
            candidateCount = 1
            candidateTime = t
            candidatePeakDb = db
        }
    }

    /** The energy rise that preceded the candidate is a better onset than the first stable pitch frame. */
    private fun onsetTime(): Long =
        if (riseTime != Long.MIN_VALUE && riseTime <= candidateTime && framesSinceRise <= confirmFrames + changeFrames + 2) riseTime else candidateTime

    private fun start(note: Int, db: Double, t: Long) {
        sink.noteOn(note, velocityFromDb(db), t)
        current = note
        currentSince = 0
        candidate = -1
        candidateCount = 0
        quietCount = 0
    }
}
