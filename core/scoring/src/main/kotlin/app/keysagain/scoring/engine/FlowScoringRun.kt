package app.keysagain.scoring.engine

import app.keysagain.model.ScoringOptions
import app.keysagain.scoring.ScoringTolerances
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Flow mode: the clock runs at the chosen tempo and played notes are matched to expected notes inside a
 * time window.
 *
 * Model
 * - The run is an "unrolled" sequence of note instances `u = pass * N + j` (one pass when not looping). Each
 *   pass has an anchor (wall time, relative ms, speed), so tempo can change between passes (auto-speed-up) or,
 *   when not looping, at any moment.
 * - Instance state lives in a ring buffer that re-arms lazily: a slot whose owner is not `u` is reset on first
 *   touch. That is how every loop pass starts fresh without any per-pass work.
 * - A NoteOn takes the not-yet-matched instance of the same pitch inside the match window whose error is
 *   closest to the player's current drift (an exponential average of recent errors). Using drift rather than
 *   raw distance keeps a consistently late player's repeated notes paired in order, while an on-tempo player
 *   who skips a note still has the next one matched correctly. Chords need nothing special: each chord note is
 *   its own instance.
 * - An unmatched NoteOn near a pending note (within an octave) is tentatively that note's wrong press. If the
 *   right key follows inside the window the press was a grace note or a quick correction and becomes EXTRA;
 *   otherwise, when the window passes, the note is judged WRONG_NOTE (one final result per note). Anything else
 *   unmatched is EXTRA (ornaments, stray keys). Playing along with a hand that is not being practised is ignored.
 * - [tick]/[onEvent] advance a cursor: instances whose window has passed while still pending become MISSED.
 * - Duration is judged at NoteOff, or at pedal release when the key came up with the sustain pedal down.
 *
 * Everything on the event path uses primitive arrays; the only allocations are the [app.keysagain.model.ScoredNote]s
 * the contract requires (and a small id set when a chord is partially played).
 */
internal class FlowScoringRun(
    track: ExpectedTrack,
    options: ScoringOptions,
    tolerances: ScoringTolerances,
    sessionId: String,
    startNanos: Long,
) : BaseScoringRun(track, options, tolerances, sessionId, startNanos) {

    override val isWaitMode: Boolean get() = false

    private val n = track.size
    private val loop = track.isLoop
    private val passLenMs = track.rangeLengthMs
    private val ring: Int = if (!loop) 1 else (ceil(2.0 * (matchWindowMs + 100.0) * MAX_SPEED / passLenMs).toInt() + 3).coerceIn(3, 4096)
    private val limit: Long = if (loop) Long.MAX_VALUE else n.toLong()

    // Instance ring.
    private val slotOwner = LongArray(maxOf(1, n * ring)) { -1L }
    private val slotState = ByteArray(maxOf(1, n * ring))
    // A tentative wrong press per instance (see TENTATIVE).
    private val slotWrongPitch = IntArray(slotOwner.size)
    private val slotWrongVel = IntArray(slotOwner.size)
    private val slotWrongTime = LongArray(slotOwner.size)
    private val slotWrongErr = DoubleArray(slotOwner.size)

    // Pass anchors ring.
    private val passKey = LongArray(ring) { -1L }
    private val passWall = LongArray(ring)
    private val passRel = DoubleArray(ring)
    private val passSpeed = DoubleArray(ring)
    private var maxPass = 0L
    private var pendingSpeed = _tempoPercent.value / 100.0

    // Pass tallies ring.
    private val passTally = Array(ring) { Tally() }
    private val passTallyKey = LongArray(ring) { -1L }
    private var completedPasses = 0L
    private val passLimit: Long = if (loop) Long.MAX_VALUE else 1L

    private var cursor = 0L
    private var currentPass = 0L
    private var drift = 0.0
    private val maxDrift = matchWindowMs * 0.6
    private val skipPenaltyMs = options.onTimeWindowMs.coerceAtLeast(20.0)

    // Held keys (one physical key per pitch can be down at a time).
    private val heldKind = ByteArray(128)
    private val heldJ = IntArray(128)
    private val heldOn = LongArray(128)
    private val heldErr = DoubleArray(128)
    private val heldVel = IntArray(128)
    private val heldBits = IntArray(128)
    private val heldExpDur = DoubleArray(128)

    // Keys released while the sustain pedal was down; judged when the pedal comes up or the key is struck again.
    private val sustKind = ByteArray(128)
    private val sustJ = IntArray(128)
    private val sustOn = LongArray(128)
    private val sustErr = DoubleArray(128)
    private val sustVel = IntArray(128)
    private val sustBits = IntArray(128)
    private val sustExpDur = DoubleArray(128)

    // nextExpected cache.
    private var stateVersion = 0
    private var nextCacheCursor = -1L
    private var nextCacheVersion = -1

    init {
        passKey[0] = 0
        passWall[0] = startNanos
        passRel[0] = 0.0
        passSpeed[0] = pendingSpeed
        updatePosition(startNanos)
    }

    // ---------------------------------------------------------------- pass geometry

    private fun ps(k: Long): Int = (k % ring).toInt()

    private fun ensurePass(k: Long) {
        while (maxPass < k) {
            val prev = ps(maxPass)
            val nextWall = passWall[prev] + ((passLenMs - passRel[prev]) / passSpeed[prev] * 1e6).toLong()
            maxPass++
            val s = ps(maxPass)
            passKey[s] = maxPass
            passWall[s] = nextWall
            passRel[s] = 0.0
            passSpeed[s] = pendingSpeed
        }
    }

    private fun wall(k: Long, j: Int): Long {
        val s = ps(k)
        return passWall[s] + ((track.relMs[j] - passRel[s]) / passSpeed[s] * 1e6).toLong()
    }

    /** Wall time the pass ends (loop) or the range ends (no loop). */
    private fun passEndWall(k: Long): Long {
        val s = ps(k)
        return passWall[s] + ((passLenMs - passRel[s]) / passSpeed[s] * 1e6).toLong()
    }

    private fun lowestAvailablePass(): Long = maxOf(0L, maxPass - ring + 1)

    private fun passFor(t: Long): Long {
        if (!loop) return 0L
        var k = currentPass.coerceAtLeast(lowestAvailablePass())
        ensurePass(k)
        while (t >= passEndWall(k)) {
            k++
            ensurePass(k)
        }
        val low = lowestAvailablePass()
        while (k > low && t < passWall[ps(k)]) k--
        return k
    }

    private fun relAt(k: Long, t: Long): Double {
        val s = ps(k)
        return passRel[s] + (t - passWall[s]) / 1e6 * passSpeed[s]
    }

    private fun tallyFor(k: Long): Tally {
        val s = ps(k)
        val tally = passTally[s]
        if (passTallyKey[s] != k) {
            tally.reset()
            passTallyKey[s] = k
            ensurePass(k)
            tally.startNanos = passWall[ps(k)]
        }
        return tally
    }

    // ---------------------------------------------------------------- instance state

    private fun stateOf(u: Long): Int {
        val s = (u % slotOwner.size).toInt()
        if (slotOwner[s] != u) {
            slotOwner[s] = u
            slotState[s] = PENDING
        }
        return slotState[s].toInt()
    }

    /** Still waiting for its key (possibly after a tentative wrong press). */
    private fun isOpen(state: Int) = state == PENDING.toInt() || state == TENTATIVE.toInt()

    private fun setState(u: Long, state: Byte) {
        val s = (u % slotOwner.size).toInt()
        slotOwner[s] = u
        slotState[s] = state
        stateVersion++
    }

    // ---------------------------------------------------------------- events

    override fun handleNoteOn(pitch: Int, velocity: Int, t: Long) {
        if (sustKind[pitch].toInt() != 0) finalizeSustained(pitch, t, complete = true)
        if (heldKind[pitch].toInt() != 0) handleNoteOff(pitch, t)
        if (n == 0) {
            recordExtra(pitch, velocity, t)
            return
        }

        val kLo = passFor(t - windowNs)
        val kHi = passFor(t + windowNs)

        // 1. Same pitch, pending, inside the window: closest to the player's drift wins; ties go to the earlier note.
        var bestU = -1L
        var bestK = 0L
        var bestJ = 0
        var bestErr = 0.0
        var bestCost = Double.MAX_VALUE
        var earlierCandidates = 0
        var k = kLo
        while (k <= kHi) {
            if ((k + 1) * n > cursor) {
                val relLo = relAt(k, t - windowNs)
                val relHi = relAt(k, t + windowNs)
                var j = track.lowerBound(relLo)
                while (j < n && track.relMs[j] <= relHi) {
                    if (track.pitch[j] == pitch) {
                        val u = k * n + j
                        if (u >= cursor && isOpen(stateOf(u))) {
                            val err = (t - wall(k, j)) / 1e6
                            if (abs(err) <= matchWindowMs) {
                                // Skipping an earlier pending note of the same pitch (which would then be missed)
                                // costs an on-time window: repeated notes stay in order unless the later one is clearly closer.
                                val cost = abs(err - drift) + skipPenaltyMs * earlierCandidates
                                if (cost < bestCost) {
                                    bestCost = cost; bestU = u; bestK = k; bestJ = j; bestErr = err
                                }
                                earlierCandidates++
                            }
                        }
                    }
                    j++
                }
            }
            k++
        }
        if (bestU >= 0) {
            match(bestU, bestK, bestJ, bestErr, pitch, velocity, t)
            return
        }

        // 2. Playing along with the hand that is not being practised: ignore.
        if (track.excludedSize > 0 && matchesExcluded(pitch, t, kLo, kHi)) {
            heldKind[pitch] = IGNORED
            return
        }

        // 3. Near a pending note: tentatively that note played wrong. It becomes WRONG_NOTE when its window passes;
        //    if the right key follows in time, this press was a grace note / slip and becomes EXTRA instead.
        bestCost = Double.MAX_VALUE
        bestU = -1L
        val attributeLimit = matchWindowMs * 0.6
        k = kLo
        while (k <= kHi) {
            if ((k + 1) * n > cursor) {
                val relLo = relAt(k, t - windowNs)
                val relHi = relAt(k, t + windowNs)
                var j = track.lowerBound(relLo)
                while (j < n && track.relMs[j] <= relHi) {
                    val dp = abs(track.pitch[j] - pitch)
                    if (dp <= WRONG_NOTE_MAX_SEMITONES) {
                        val u = k * n + j
                        if (u >= cursor && stateOf(u) == PENDING.toInt()) {
                            val err = (t - wall(k, j)) / 1e6
                            val dt = abs(err - drift)
                            if (dt <= attributeLimit) {
                                val cost = dt + WRONG_NOTE_MS_PER_SEMITONE * dp
                                if (cost < bestCost) {
                                    bestCost = cost; bestU = u; bestK = k; bestJ = j; bestErr = err
                                }
                            }
                        }
                    }
                    j++
                }
            }
            k++
        }
        if (bestU >= 0) {
            setState(bestU, TENTATIVE)
            val slot = (bestU % slotOwner.size).toInt()
            slotWrongPitch[slot] = pitch
            slotWrongVel[slot] = velocity
            slotWrongTime[slot] = t
            slotWrongErr[slot] = bestErr
            heldKind[pitch] = IGNORED
            if (wantsFeedback) emitProvisional(scoredNote(bestJ, pitch, bestErr, velocity, null, null, VerdictBits.WRONG_NOTE, t, matched = false))
            return
        }

        // 4. Extra note.
        recordExtra(pitch, velocity, t)
    }

    private fun recordExtra(pitch: Int, velocity: Int, t: Long) {
        heldKind[pitch] = IGNORED
        val k = passFor(t)
        total.extra++
        tallyFor(k).extra++
        val m = track.measureAt(track.msToTick(relAt(k, t)))
        measures.extra(m)
        emitFinal(extraNote(pitch, velocity, t, m))
    }

    private fun matchesExcluded(pitch: Int, t: Long, kLo: Long, kHi: Long): Boolean {
        var k = kLo
        while (k <= kHi) {
            val relLo = relAt(k, t - windowNs)
            val relHi = relAt(k, t + windowNs)
            var i = track.excludedLowerBound(relLo)
            while (i < track.excludedSize && track.excludedRelMs[i] <= relHi) {
                if (track.excludedPitch[i] == pitch) return true
                i++
            }
            k++
        }
        return false
    }

    private fun match(u: Long, k: Long, j: Int, errMs: Double, pitch: Int, velocity: Int, t: Long) {
        if (stateOf(u) == TENTATIVE.toInt()) {
            // The earlier wrong press was corrected in time: it is just an extra note.
            val slot = (u % slotOwner.size).toInt()
            total.extra++
            tallyFor(k).extra++
            measures.extra(track.measure[j])
            emitFinal(extraNote(slotWrongPitch[slot], slotWrongVel[slot], slotWrongTime[slot], track.measure[j]))
        }
        setState(u, MATCHED)
        drift = (drift * (1 - DRIFT_ALPHA) + errMs * DRIFT_ALPHA).coerceIn(-maxDrift, maxDrift)

        val pt = tallyFor(k)
        total.expected++; total.correct++
        pt.expected++; pt.correct++
        total.addTiming(errMs, options.onTimeWindowMs, matchWindowMs)
        pt.addTiming(errMs, options.onTimeWindowMs, matchWindowMs)

        var bits = 0
        if (errMs < -options.onTimeWindowMs) bits = bits or VerdictBits.EARLY
        else if (errMs > options.onTimeWindowMs) bits = bits or VerdictBits.LATE
        bits = bits or judgeVelocity(j, velocity, total, pt)
        measures.note(track.measure[j], isError = bits and (VerdictBits.EARLY or VerdictBits.LATE) != 0)

        val expDur = track.durMs[j] / passSpeed[ps(k)]
        if (options.judgeDuration && expDur > 0.0) {
            heldKind[pitch] = MATCHED
            heldJ[pitch] = j
            heldOn[pitch] = t
            heldErr[pitch] = errMs
            heldVel[pitch] = velocity
            heldBits[pitch] = bits
            heldExpDur[pitch] = expDur
            if (wantsFeedback) emitProvisional(scoredNote(j, pitch, errMs, velocity, null, expDur, bits, t, matched = true))
        } else {
            heldKind[pitch] = IGNORED
            emitFinal(scoredNote(j, pitch, errMs, velocity, null, expDur.takeIf { it > 0 }, bits, t, matched = true))
        }
    }

    override fun handleNoteOff(pitch: Int, t: Long) {
        val kind = heldKind[pitch]
        heldKind[pitch] = 0
        if (kind != MATCHED) return
        if (sustainDown) {
            sustKind[pitch] = MATCHED
            sustJ[pitch] = heldJ[pitch]
            sustOn[pitch] = heldOn[pitch]
            sustErr[pitch] = heldErr[pitch]
            sustVel[pitch] = heldVel[pitch]
            sustBits[pitch] = heldBits[pitch]
            sustExpDur[pitch] = heldExpDur[pitch]
        } else {
            val held = (t - heldOn[pitch]) / 1e6
            val bits = heldBits[pitch] or judgeDuration(held, heldExpDur[pitch], underPedal = false)
            emitFinal(scoredNote(heldJ[pitch], pitch, heldErr[pitch], heldVel[pitch], held, heldExpDur[pitch], bits, heldOn[pitch], matched = true))
        }
    }

    override fun handlePedalUp(t: Long) {
        for (p in 0 until 128) if (sustKind[p].toInt() != 0) finalizeSustained(p, t, complete = true)
    }

    private fun finalizeSustained(pitch: Int, t: Long, complete: Boolean) {
        sustKind[pitch] = 0
        val sounded = (t - sustOn[pitch]) / 1e6
        val bits = sustBits[pitch] or judgeDuration(sounded, sustExpDur[pitch], underPedal = true, complete = complete)
        emitFinal(scoredNote(sustJ[pitch], pitch, sustErr[pitch], sustVel[pitch], sounded, sustExpDur[pitch], bits, sustOn[pitch], matched = true))
    }

    // ---------------------------------------------------------------- clock

    override fun advance(now: Long, force: Boolean) {
        if (n > 0) {
            while (cursor < limit) {
                val k = cursor / n
                val j = (cursor % n).toInt()
                ensurePass(k)
                val w = wall(k, j)
                val due = if (force) w <= now else w + windowNs < now
                if (!due) break
                when (stateOf(cursor)) {
                    PENDING.toInt() -> {
                        total.expected++; total.missed++
                        val pt = tallyFor(k)
                        pt.expected++; pt.missed++
                        measures.note(track.measure[j], isError = true)
                        emitFinal(scoredNote(j, null, null, null, null, null, VerdictBits.MISSED, null, matched = false))
                    }
                    TENTATIVE.toInt() -> {
                        val slot = (cursor % slotOwner.size).toInt()
                        total.expected++; total.wrong++
                        val pt = tallyFor(k)
                        pt.expected++; pt.wrong++
                        measures.note(track.measure[j], isError = true)
                        emitFinal(
                            scoredNote(
                                j, slotWrongPitch[slot], slotWrongErr[slot], slotWrongVel[slot], null, null,
                                VerdictBits.WRONG_NOTE, slotWrongTime[slot], matched = false,
                            ),
                        )
                    }
                }
                cursor++
            }
        }
        while (completedPasses < passLimit) {
            val k = completedPasses
            val instancesDone = n == 0 || cursor >= (k + 1) * n
            ensurePass(k)
            val end = passEndWall(k) + if (loop) 0L else windowNs
            if (!instancesDone || now < end) break
            val tally = tallyFor(k)
            tally.endNanos = passEndWall(k)
            emitPass(tally.toPassResult(k.toInt(), (passSpeed[ps(k)] * 100).roundToInt(), waitMode = false))
            completedPasses++
            if (loop) _passIndex.value = (k + 1).toInt()
        }
    }

    override fun flush(now: Long) {
        for (p in 0 until 128) {
            if (heldKind[p] == MATCHED) {
                heldKind[p] = 0
                val held = (now - heldOn[p]) / 1e6
                val bits = heldBits[p] or judgeDuration(held, heldExpDur[p], underPedal = sustainDown, complete = false)
                emitFinal(scoredNote(heldJ[p], p, heldErr[p], heldVel[p], held, heldExpDur[p], bits, heldOn[p], matched = true))
            }
            if (sustKind[p].toInt() != 0) finalizeSustained(p, now, complete = false)
        }
    }

    override fun updatePosition(now: Long) {
        val k = passFor(now)
        currentPass = k
        var rel = relAt(k, now)
        if (loop) {
            if (rel >= passLenMs) rel = passLenMs
            if (_passIndex.value.toLong() < k && completedPasses >= k) _passIndex.value = k.toInt()
        } else if (rel > passLenMs) {
            rel = passLenMs
        }
        setPosition(track.msToTick(rel))
        updateNextExpected()
    }

    private fun updateNextExpected() {
        if (nextCacheCursor == cursor && nextCacheVersion == stateVersion) return
        nextCacheCursor = cursor
        nextCacheVersion = stateVersion
        if (n == 0) {
            setNextExpected(emptySet())
            return
        }
        var u = cursor
        val scanLimit = minOf(limit, cursor + MAX_NEXT_SCAN)
        while (u < scanLimit) {
            val k = u / n
            ensurePass(k)
            if (isOpen(stateOf(u))) break
            u++
        }
        if (u >= scanLimit) {
            setNextExpected(emptySet())
            return
        }
        val k = u / n
        val g = track.groupOf[(u % n).toInt()]
        val from = track.groupStart[g]
        val to = track.groupStart[g + 1]
        var pending = 0
        for (j in from until to) if (k * n + j >= cursor && isOpen(stateOf(k * n + j))) pending++
        if (pending == to - from) {
            setNextExpected(track.groupIdSets[g])
        } else {
            val ids = HashSet<Int>(pending * 2)
            for (j in from until to) if (k * n + j >= cursor && isOpen(stateOf(k * n + j))) ids += track.ids[j]
            setNextExpected(ids)
        }
    }

    override fun applyTempo(percent: Int, now: Long) {
        val speed = percent / 100.0
        pendingSpeed = speed
        if (!loop) {
            val s = ps(0)
            val rel = relAt(0, now)
            if (now >= passWall[s]) {
                passRel[s] = rel
                passWall[s] = now
            }
            passSpeed[s] = speed
            return
        }
        // Looping: a pass in which nothing has been judged yet (it just started, or the count-in is running)
        // takes the new speed from its start; otherwise the pass in progress keeps its speed. Later passes
        // (already computed) are re-timed either way.
        val cur = passFor(now)
        if (now < passWall[ps(cur)] || nothingJudgedIn(cur)) passSpeed[ps(cur)] = speed
        var k = cur + 1
        while (k <= maxPass) {
            val prev = ps(k - 1)
            val s = ps(k)
            passWall[s] = passWall[prev] + ((passLenMs - passRel[prev]) / passSpeed[prev] * 1e6).toLong()
            passRel[s] = 0.0
            passSpeed[s] = speed
            k++
        }
    }

    private fun nothingJudgedIn(k: Long): Boolean {
        if (cursor > k * n) return false
        for (j in 0 until n) {
            val u = k * n + j
            val slot = (u % slotOwner.size).toInt()
            if (slotOwner[slot] == u && slotState[slot] != PENDING) return false
        }
        return true
    }

    private companion object {
        const val PENDING: Byte = 0
        const val MATCHED: Byte = 1
        /** A wrong key was pressed near this note; final WRONG_NOTE unless the right key follows inside the window. */
        const val TENTATIVE: Byte = 2
        const val IGNORED: Byte = 3

        const val MAX_SPEED = BaseScoringRun.MAX_TEMPO / 100.0
        const val DRIFT_ALPHA = 0.3
        const val WRONG_NOTE_MAX_SEMITONES = 12
        const val WRONG_NOTE_MS_PER_SEMITONE = 20.0
        const val MAX_NEXT_SCAN = 256L
    }
}
