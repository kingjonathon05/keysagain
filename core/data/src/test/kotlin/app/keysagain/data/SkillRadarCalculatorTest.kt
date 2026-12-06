package app.keysagain.data

import app.keysagain.data.progress.SkillRadarCalculator
import app.keysagain.model.Hand
import app.keysagain.model.HandsSetting
import app.keysagain.model.ScoredNote
import app.keysagain.model.Session
import app.keysagain.model.SessionMode
import app.keysagain.model.SessionSummary
import app.keysagain.model.SkillAxis
import app.keysagain.model.Verdict
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SkillRadarCalculatorTest {
    private val calc = SkillRadarCalculator(alpha = 0.25, placementAlpha = 0.7)

    private fun summary(acc: Double, timing: Double = acc, notes: Int = 40, tempo: Int = 100, hands: HandsSetting = HandsSetting.BOTH, spread: Double = 20.0) =
        SessionSummary(notes, (notes * acc).toInt(), 0, 0, 0, 0.0, spread, acc, timing, 1.0, tempoPercent = tempo, hands = hands)

    private fun notes(right: Int, rightWrong: Int, left: Int, leftWrong: Int): List<ScoredNote> {
        val out = ArrayList<ScoredNote>()
        fun add(hand: Hand, n: Int, wrong: Int) = repeat(n) { i ->
            out += ScoredNote("s", out.size, 60, 60, 0.0, 80, 80, 100.0, 100.0, hand, 1, 0, if (i < wrong) setOf(Verdict.WRONG_NOTE) else emptySet(), 0)
        }
        add(Hand.RIGHT, right, rightWrong); add(Hand.LEFT, left, leftWrong)
        out += ScoredNote("s", null, null, 61, null, 80, null, null, null, null, null, null, setOf(Verdict.EXTRA), 0) // extra: ignored
        return out
    }

    @Test fun `piece practice maps hands to treble and bass reading`() {
        val s = Session("s", 0, 600_000, SessionMode.PRACTICE_FLOW, pieceId = "p", summary = summary(0.8, timing = 0.6))
        val obs = calc.observations(s, notes(20, 2, 20, 10), learnedPieces = 2)
        assertEquals(90.0, obs.getValue(SkillAxis.TREBLE_READING).first, 1e-6)
        assertEquals(50.0, obs.getValue(SkillAxis.BASS_READING).first, 1e-6)
        assertEquals(60.0, obs.getValue(SkillAxis.RHYTHM).first, 1e-6)
        assertTrue(SkillAxis.HAND_INDEPENDENCE in obs)
        assertTrue(SkillAxis.REPERTOIRE in obs)
        assertFalse(SkillAxis.EAR in obs)
    }

    @Test fun `wait mode does not judge rhythm`() {
        val s = Session("s", 0, 600_000, SessionMode.PRACTICE_WAIT, summary = summary(0.9))
        assertFalse(SkillAxis.RHYTHM in calc.observations(s, emptyList(), 0))
    }

    @Test fun `theory and ear go to their axes`() {
        val theory = calc.observations(Session("t", 0, 300_000, SessionMode.THEORY, summary = summary(0.7)), emptyList(), 0)
        assertEquals(setOf(SkillAxis.HARMONY), theory.keys)
        val ear = calc.observations(Session("e", 0, 300_000, SessionMode.EAR, overallScore = 64.0), emptyList(), 0)
        assertEquals(64.0, ear.getValue(SkillAxis.EAR).first, 1e-6)
    }

    @Test fun `slow tempo is discounted`() {
        val full = calc.observations(Session("a", 0, 0, SessionMode.TECHNIQUE, summary = summary(0.9, tempo = 100)), emptyList(), 0)
        val half = calc.observations(Session("b", 0, 0, SessionMode.TECHNIQUE, summary = summary(0.9, tempo = 50)), emptyList(), 0)
        assertTrue(half.getValue(SkillAxis.TECHNIQUE).first < full.getValue(SkillAxis.TECHNIQUE).first)
    }

    @Test fun `smoothing moves part of the way and first observation is taken directly`() {
        val s = Session("s", 0, 600_000, SessionMode.EAR, summary = summary(0.8))
        val first = calc.apply(emptyMap(), s, emptyList(), 0)
        assertEquals(80.0, first.getValue(SkillAxis.EAR), 1e-6)
        val second = calc.apply(first, Session("s2", 1, 600_000, SessionMode.EAR, summary = summary(0.4)), emptyList(), 0)
        assertEquals(80.0 + 0.25 * (40.0 - 80.0), second.getValue(SkillAxis.EAR), 1e-6)
        // Untouched axes are kept.
        val withOther = calc.apply(mapOf(SkillAxis.HARMONY to 55.0), s, emptyList(), 0)
        assertEquals(55.0, withOther.getValue(SkillAxis.HARMONY), 1e-9)
    }

    @Test fun `placement moves faster than practice`() {
        val start = mapOf(SkillAxis.TREBLE_READING to 20.0)
        val placement = calc.apply(start, Session("p", 0, 900_000, SessionMode.PLACEMENT, summary = summary(1.0, hands = HandsSetting.RIGHT)), emptyList(), 0)
        val practice = calc.apply(start, Session("q", 0, 900_000, SessionMode.SIGHT_READING, summary = summary(1.0, hands = HandsSetting.RIGHT)), emptyList(), 0)
        assertTrue(placement.getValue(SkillAxis.TREBLE_READING) > practice.getValue(SkillAxis.TREBLE_READING))
    }

    @Test fun `free play changes nothing`() {
        val m = mapOf(SkillAxis.RHYTHM to 50.0)
        assertEquals(m, calc.apply(m, Session("f", 0, 600_000, SessionMode.FREE_PLAY), emptyList(), 0))
    }

    @Test fun `rebuild produces one snapshot per changed day`() = runTest {
        val sessions = listOf(
            Session("a", 1_000, 600_000, SessionMode.EAR, summary = summary(0.5)),
            Session("b", 2_000, 600_000, SessionMode.EAR, summary = summary(0.9)),
            Session("c", 90_000_000, 600_000, SessionMode.THEORY, summary = summary(0.6)),
        )
        val snaps = calc.rebuild(sessions, { emptyList() }, { it.startEpochMs / 86_400_000 }, { 0 })
        assertEquals(listOf(0L, 1L), snaps.map { it.epochDay })
        assertEquals(60.0, snaps[1].scores.getValue(SkillAxis.HARMONY), 1e-6)
        assertEquals(snaps[0].scores[SkillAxis.EAR], snaps[1].scores[SkillAxis.EAR])
    }
}
