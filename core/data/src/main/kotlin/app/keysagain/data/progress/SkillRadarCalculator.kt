package app.keysagain.data.progress

import app.keysagain.model.Hand
import app.keysagain.model.HandsSetting
import app.keysagain.model.ScoredNote
import app.keysagain.model.Session
import app.keysagain.model.SessionMode
import app.keysagain.model.SkillAxis
import app.keysagain.model.SkillSnapshot
import app.keysagain.model.Verdict
import kotlin.math.exp
import kotlin.math.min

/**
 * Maps sessions to the eight skill-radar axes and smooths them over time.
 *
 * Each session produces per-axis observations (0..100) with a weight (0..1) that says how much the
 * session tells us about that axis. Values are blended with an exponential moving average:
 * `new = old + alpha x weight x (observation - old)`. The first observation of an axis is taken as-is.
 * Placement sessions are designed to measure, so they use [placementAlpha].
 *
 * Mode mapping:
 * - Piece practice (LESSON, PRACTICE_*, REVIEW, SIGHT_READING, GAME, PLACEMENT): right-hand accuracy -> treble
 *   reading, left-hand accuracy -> bass reading, timing -> rhythm (not in wait mode, where the music waits),
 *   both hands together -> hand independence, piece sessions -> repertoire.
 * - TECHNIQUE: evenness (timing spread) and accuracy -> technique; timing -> rhythm.
 * - THEORY -> harmony; EAR -> ear; IMPROV -> harmony and rhythm (light); FREE_PLAY carries no judgement.
 *
 * Performance is discounted when played slowly: x (0.5 + 0.5 x tempo%), capped at 1.1.
 */
class SkillRadarCalculator(
    private val alpha: Double = 0.25,
    private val placementAlpha: Double = 0.7,
) {
    private val axes = SkillAxis.entries
    private val obsValue = DoubleArray(axes.size)
    private val obsWeight = DoubleArray(axes.size)

    /** Per-hand counts over judged notes, computed without allocating. */
    private class HandStats {
        var rightExpected = 0; var rightCorrect = 0
        var leftExpected = 0; var leftCorrect = 0
        fun reset() { rightExpected = 0; rightCorrect = 0; leftExpected = 0; leftCorrect = 0 }
    }
    private val hands = HandStats()

    /**
     * Folds one session into [current] and returns the updated axis values. Not thread-safe (reuses
     * scratch arrays); callers serialise access.
     */
    fun apply(current: Map<SkillAxis, Double>, session: Session, notes: List<ScoredNote>, learnedPieces: Int): Map<SkillAxis, Double> {
        observe(session, notes, learnedPieces)
        val a = if (session.mode == SessionMode.PLACEMENT) placementAlpha else alpha
        val out = HashMap<SkillAxis, Double>(current)
        for (i in axes.indices) {
            val w = obsWeight[i]
            if (w <= 0.0) continue
            val axis = axes[i]
            val old = current[axis]
            out[axis] = if (old == null) obsValue[i] else (old + a * w * (obsValue[i] - old)).coerceIn(0.0, 100.0)
        }
        return out
    }

    /** Replays [sessions] (any order) and returns one end-of-day snapshot per local day with practice. */
    suspend fun rebuild(
        sessions: List<Session>,
        notesFor: suspend (String) -> List<ScoredNote>,
        epochDayOf: (Session) -> Long,
        learnedPiecesAsOf: suspend (Long) -> Int,
    ): List<SkillSnapshot> {
        var skills: Map<SkillAxis, Double> = emptyMap()
        val byDay = LinkedHashMap<Long, Map<SkillAxis, Double>>()
        for (s in sessions.sortedBy { it.startEpochMs }) {
            val day = epochDayOf(s)
            skills = apply(skills, s, notesFor(s.id), learnedPiecesAsOf(day))
            if (skills.isNotEmpty()) byDay[day] = skills
        }
        return byDay.map { (d, m) -> SkillSnapshot(d, m) }
    }

    /** Fills [obsValue]/[obsWeight] for [session]. Visible for tests via [observations]. */
    private fun observe(session: Session, notes: List<ScoredNote>, learnedPieces: Int) {
        obsValue.fill(0.0); obsWeight.fill(0.0)
        val summary = session.summary
        val tempo = summary?.tempoPercent ?: 100
        val tempoFactor = min(1.1, 0.5 + 0.5 * tempo / 100.0)
        val accuracy = summary?.accuracy ?: session.overallScore?.div(100.0) ?: return
        val timing = summary?.timingScore ?: accuracy
        val dynamics = summary?.dynamicsScore ?: accuracy
        val overall = (session.overallScore ?: (100 * (0.6 * accuracy + 0.3 * timing + 0.1 * dynamics))) * tempoFactor
        val evidence = evidenceWeight(summary?.notesExpected ?: 0, session.durationMs)

        countHands(notes)
        val rightAcc = if (hands.rightExpected > 0) hands.rightCorrect.toDouble() / hands.rightExpected else null
        val leftAcc = if (hands.leftExpected > 0) hands.leftCorrect.toDouble() / hands.leftExpected else null
        val handsSetting = summary?.hands ?: HandsSetting.BOTH

        fun put(axis: SkillAxis, value: Double, weight: Double) {
            val i = axis.ordinal
            // Several observations for one axis: weighted mean.
            val w = weight * evidence
            if (w <= 0) return
            val total = obsWeight[i] + w
            obsValue[i] = (obsValue[i] * obsWeight[i] + value.coerceIn(0.0, 100.0) * w) / total
            obsWeight[i] = min(1.0, total)
        }

        when (session.mode) {
            SessionMode.THEORY -> put(SkillAxis.HARMONY, 100 * accuracy, 1.0)
            SessionMode.EAR -> put(SkillAxis.EAR, 100 * accuracy, 1.0)
            SessionMode.TECHNIQUE -> {
                val spread = summary?.timingStdDevMs ?: 40.0
                val evenness = 100 * exp(-spread / 60.0)           // 0 ms spread = 100, 60 ms = 37
                put(SkillAxis.TECHNIQUE, (0.5 * 100 * accuracy + 0.5 * evenness) * tempoFactor, 1.0)
                put(SkillAxis.RHYTHM, 100 * timing * tempoFactor, 0.4)
            }
            SessionMode.IMPROV -> {
                put(SkillAxis.HARMONY, overall, 0.3)
                put(SkillAxis.RHYTHM, 100 * timing, 0.3)
            }
            SessionMode.FREE_PLAY -> Unit
            SessionMode.PLACEMENT, SessionMode.LESSON, SessionMode.PRACTICE_WAIT, SessionMode.PRACTICE_FLOW,
            SessionMode.REVIEW, SessionMode.SIGHT_READING, SessionMode.GAME -> {
                val readingWeight = when (session.mode) {
                    SessionMode.SIGHT_READING, SessionMode.PLACEMENT -> 1.0
                    SessionMode.GAME -> 0.5
                    else -> 0.6
                }
                val r = rightAcc ?: if (handsSetting != HandsSetting.LEFT) accuracy else null
                val l = leftAcc ?: if (handsSetting == HandsSetting.LEFT) accuracy else null
                r?.let { put(SkillAxis.TREBLE_READING, 100 * it * tempoFactor, readingWeight) }
                l?.let { put(SkillAxis.BASS_READING, 100 * it * tempoFactor, readingWeight) }
                if (session.mode != SessionMode.PRACTICE_WAIT) put(SkillAxis.RHYTHM, 100 * timing * tempoFactor, 0.8)
                if (handsSetting == HandsSetting.BOTH && rightAcc != null && leftAcc != null) {
                    put(SkillAxis.HAND_INDEPENDENCE, 100 * min(rightAcc, leftAcc) * (0.7 + 0.3 * timing) * tempoFactor, 0.8)
                }
                if (session.pieceId != null && session.mode != SessionMode.SIGHT_READING && session.mode != SessionMode.GAME) {
                    val breadth = min(100.0, 20.0 + 10.0 * learnedPieces)
                    put(SkillAxis.REPERTOIRE, 0.7 * overall + 0.3 * breadth, if (session.mode == SessionMode.REVIEW) 1.0 else 0.6)
                }
                if (session.mode == SessionMode.PLACEMENT && summary != null) put(SkillAxis.TECHNIQUE, overall, 0.4)
            }
        }
    }

    /** Sessions with few notes say less: weight ramps up to 1 at 40 judged notes (or 5 minutes without note data). */
    private fun evidenceWeight(notesExpected: Int, durationMs: Long): Double =
        if (notesExpected > 0) min(1.0, 0.25 + notesExpected / 40.0 * 0.75)
        else min(1.0, 0.25 + durationMs / 300_000.0 * 0.75)

    private fun countHands(notes: List<ScoredNote>) {
        hands.reset()
        for (i in notes.indices) {
            val n = notes[i]
            if (n.expectedNoteId == null) continue  // extra notes don't belong to a hand
            val ok = Verdict.WRONG_NOTE !in n.verdicts && Verdict.MISSED !in n.verdicts
            when (n.hand) {
                Hand.LEFT -> { hands.leftExpected++; if (ok) hands.leftCorrect++ }
                Hand.RIGHT -> { hands.rightExpected++; if (ok) hands.rightCorrect++ }
                null -> Unit
            }
        }
    }

    /** Raw observations for [session] (value, weight) per axis; for tests and the coach. */
    fun observations(session: Session, notes: List<ScoredNote>, learnedPieces: Int): Map<SkillAxis, Pair<Double, Double>> {
        observe(session, notes, learnedPieces)
        return axes.filter { obsWeight[it.ordinal] > 0 }.associateWith { obsValue[it.ordinal] to obsWeight[it.ordinal] }
    }
}
