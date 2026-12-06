package app.keysagain.scoring.engine

import app.keysagain.model.ScoringOptions
import app.keysagain.scoring.ScoringTolerances
import kotlin.math.abs

/**
 * Wait mode: the position moves at tempo towards the next expected chord and halts there until every note
 * of that chord has been played (in any order, not necessarily together). Wrong notes are flagged but do not
 * advance. When the chord is complete the position jumps to it (if the player was ahead) and moves on.
 *
 * Timing and duration are not judged (the player sets the pace); loudness is. A note's record is CORRECT
 * only if no wrong key was pressed while it was awaited; wrong presses are their own WRONG_NOTE records
 * carrying the id of the note being waited for. Nothing is ever MISSED. With an A–B loop the chord after the
 * last one is the first one again, and each completed pass is reported.
 */
internal class WaitScoringRun(
    track: ExpectedTrack,
    options: ScoringOptions,
    tolerances: ScoringTolerances,
    sessionId: String,
    startNanos: Long,
) : BaseScoringRun(track, options, tolerances, sessionId, startNanos) {

    override val isWaitMode: Boolean get() = true

    private val n = track.size
    private val groups = track.groupCount
    private var group = 0
    private var matchedInGroup = 0
    private val matched = BooleanArray(n)
    private val hadWrong = BooleanArray(n)
    private var done = groups == 0 && !track.isLoop

    private var anchorWall = startNanos
    private var anchorMs = 0.0
    private var speed = _tempoPercent.value / 100.0

    private var pass = 0
    private val passTally = Tally().also { it.startNanos = startNanos }
    private var nextDirty = true

    init {
        updatePosition(startNanos)
    }

    private fun groupFrom() = track.groupStart[group]
    private fun groupTo() = track.groupStart[group + 1]

    override fun handleNoteOn(pitch: Int, velocity: Int, t: Long) {
        if (done || groups == 0) {
            recordExtra(pitch, velocity, t)
            return
        }
        val from = groupFrom()
        val to = groupTo()
        for (j in from until to) {
            if (!matched[j] && track.pitch[j] == pitch) {
                match(j, pitch, velocity, t)
                return
            }
        }
        // Re-striking a key of this chord or the previous one, or playing along with the other hand: ignore.
        for (j in from until to) if (track.pitch[j] == pitch) return
        if (group > 0) {
            for (j in track.groupStart[group - 1] until from) if (track.pitch[j] == pitch) return
        }
        if (track.excludedSize > 0) {
            val rel = track.relMs[from]
            var i = track.excludedLowerBound(rel - 1.0)
            while (i < track.excludedSize && track.excludedRelMs[i] <= rel + 1.0) {
                if (track.excludedPitch[i] == pitch) return
                i++
            }
        }
        // Wrong note: attribute to the nearest awaited pitch.
        var best = -1
        var bestDist = Int.MAX_VALUE
        for (j in from until to) {
            if (matched[j]) continue
            val d = abs(track.pitch[j] - pitch)
            if (d < bestDist) { bestDist = d; best = j }
        }
        if (best < 0 || bestDist > WRONG_NOTE_MAX_SEMITONES) {
            recordExtra(pitch, velocity, t)
            return
        }
        hadWrong[best] = true
        total.wrong++
        passTally.wrong++
        emitFinal(scoredNote(best, pitch, null, velocity, null, null, VerdictBits.WRONG_NOTE, t, matched = false))
    }

    private fun match(j: Int, pitch: Int, velocity: Int, t: Long) {
        matched[j] = true
        matchedInGroup++
        nextDirty = true
        total.expected++
        passTally.expected++
        if (!hadWrong[j]) {
            total.correct++
            passTally.correct++
        }
        val bits = judgeVelocity(j, velocity, total, passTally)
        measures.note(track.measure[j], isError = hadWrong[j])
        emitFinal(scoredNote(j, pitch, null, velocity, null, null, bits, t, matched = true))
        if (matchedInGroup == groupTo() - groupFrom()) completeGroup(t)
    }

    private fun completeGroup(t: Long) {
        anchorMs = maxOf(positionMs(t), track.relMs[groupFrom()])
        anchorWall = t
        group++
        if (group >= groups) {
            passTally.endNanos = t
            emitPass(passTally.toPassResult(pass, _tempoPercent.value, waitMode = true))
            if (track.isLoop) {
                pass++
                _passIndex.value = pass
                passTally.reset()
                passTally.startNanos = t
                group = 0
                anchorMs = 0.0
            } else {
                done = true
                group = groups - 1
                return
            }
        }
        matchedInGroup = 0
        for (j in groupFrom() until groupTo()) {
            matched[j] = false
            hadWrong[j] = false
        }
    }

    private fun recordExtra(pitch: Int, velocity: Int, t: Long) {
        total.extra++
        passTally.extra++
        val m = track.measureAt(track.msToTick(positionMs(t)))
        measures.extra(m)
        emitFinal(extraNote(pitch, velocity, t, m))
    }

    override fun handleNoteOff(pitch: Int, t: Long) = Unit
    override fun handlePedalUp(t: Long) = Unit
    override fun advance(now: Long, force: Boolean) = Unit
    override fun flush(now: Long) = Unit

    private fun positionMs(now: Long): Double {
        val moving = anchorMs + (now - anchorWall) / 1e6 * speed
        val stop = if (done || groups == 0) track.rangeLengthMs else track.relMs[groupFrom()]
        return minOf(moving, maxOf(stop, anchorMs))
    }

    override fun updatePosition(now: Long) {
        setPosition(track.msToTick(positionMs(now)))
        if (nextDirty) {
            nextDirty = false
            if (done || groups == 0) {
                setNextExpected(emptySet())
            } else if (matchedInGroup == 0) {
                setNextExpected(track.groupIdSets[group])
            } else {
                val ids = HashSet<Int>()
                for (j in groupFrom() until groupTo()) if (!matched[j]) ids += track.ids[j]
                setNextExpected(ids)
            }
        }
    }

    override fun applyTempo(percent: Int, now: Long) {
        anchorMs = positionMs(now)
        anchorWall = now
        speed = percent / 100.0
    }

    private companion object {
        const val WRONG_NOTE_MAX_SEMITONES = 12
    }
}
