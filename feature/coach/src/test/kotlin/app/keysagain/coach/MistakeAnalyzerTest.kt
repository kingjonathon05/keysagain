package app.keysagain.coach

import app.keysagain.coach.analysis.BarRange
import app.keysagain.coach.analysis.Finding
import app.keysagain.coach.analysis.LoudnessDirection
import app.keysagain.coach.analysis.MistakeAnalyzer
import app.keysagain.coach.analysis.MistakePhrasing
import app.keysagain.coach.analysis.NotePositions
import app.keysagain.coach.analysis.TimingDirection
import app.keysagain.model.Hand
import app.keysagain.model.Measure
import app.keysagain.model.Score
import app.keysagain.model.ScoreNote
import app.keysagain.model.TimeSignature
import app.keysagain.model.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MistakeAnalyzerTest {
    private val analyzer = MistakeAnalyzer()
    private val positions = NotePositions(TestPerformances.sixteenBars)

    @Test
    fun `finds left hand rushing on beat 3 in bars 9 to 12`() {
        val a = analyzer.analyze(TestPerformances.lhRushesBeat3(), positions)
        val top = a.findings.first()
        assertTrue("top finding was $top", top is Finding.BeatTiming)
        top as Finding.BeatTiming
        assertEquals(Hand.LEFT, top.hand)
        assertEquals(3, top.beat)
        assertEquals(TimingDirection.EARLY, top.direction)
        assertEquals(BarRange(9, 12), top.bars)
        assertTrue("mean ${top.meanMs}", TestPerformances.isClose(top.meanMs, 60, 6))
        // No whole-hand finding: the problem is specific to one beat.
        assertFalse(a.findings.any { it is Finding.HandTiming })
        val text = MistakePhrasing.observation(top)
        assertTrue(text, text.startsWith("Your left hand rushes on beat 3 in bars 9–12"))
    }

    @Test
    fun `whole right hand dragging throughout is a hand finding without bars`() {
        val notes = TestPerformances.perform(timing = { h, _, _ -> if (h == Hand.RIGHT) 40.0 else 0.0 })
        val a = analyzer.analyze(notes, positions)
        val hand = a.findings.filterIsInstance<Finding.HandTiming>().single()
        assertEquals(Hand.RIGHT, hand.hand)
        assertEquals(TimingDirection.LATE, hand.direction)
        assertNull(hand.bars)
        assertFalse("no per-beat findings when every beat leans equally", a.findings.any { it is Finding.BeatTiming })
        assertTrue(MistakePhrasing.observation(hand).contains("behind the beat"))
    }

    @Test
    fun `wrong notes cluster into trouble bars attributed to one hand`() {
        val notes = TestPerformances.perform(wrong = { h, bar, _ -> h == Hand.RIGHT && bar in 4..5 })
        val a = analyzer.analyze(notes, positions)
        assertEquals(8, a.wrong)
        val trouble = a.findings.filterIsInstance<Finding.TroubleBars>().single()
        assertEquals(BarRange(5, 6), trouble.bars)
        assertEquals(Hand.RIGHT, trouble.hand)
        assertEquals(8, trouble.wrong)
        assertEquals(120, a.correct)
    }

    @Test
    fun `works without a score using stored measure indices`() {
        val a = analyzer.analyze(TestPerformances.perform(timing = { h, bar, _ -> if (h == Hand.LEFT && bar in 2..5) -50.0 else 0.0 }), positions = null)
        val f = a.findings.filterIsInstance<Finding.HandTiming>().single()
        assertEquals(Hand.LEFT, f.hand)
        assertEquals(BarRange(3, 6), f.bars)
        assertFalse(a.findings.any { it is Finding.BeatTiming })
    }

    @Test
    fun `loud left hand produces balance and dynamics findings`() {
        val a = analyzer.analyze(TestPerformances.perform(velocity = { if (it == Hand.LEFT) 92 else 62 }), positions)
        val balance = a.findings.filterIsInstance<Finding.Balance>().single()
        assertEquals(Hand.LEFT, balance.louderHand)
        assertTrue(balance.velocityGap >= 25)
        val dyn = a.findings.filterIsInstance<Finding.Dynamics>().single()
        assertEquals(LoudnessDirection.LOUD, dyn.direction)
        assertEquals(Hand.LEFT, dyn.hand)
    }

    @Test
    fun `tempo drift detected when the player speeds up`() {
        val notes = TestPerformances.perform(timing = { _, bar, _ -> -bar * 6.0 })
        val a = analyzer.analyze(notes, positions)
        val drift = a.findings.filterIsInstance<Finding.TempoDrift>().single()
        assertTrue(drift.speedingUp)
    }

    @Test
    fun `clean performance has no findings and an encouraging explanation`() {
        val a = analyzer.analyze(TestPerformances.perform(), positions)
        assertTrue(a.findings.toString(), a.findings.isEmpty())
        assertEquals(100, a.accuracyPercent)
        val text = MistakePhrasing.explanation(a, "Sixteen", 80)
        assertTrue(text, text.contains("Nothing stood out"))
        assertTrue(text, text.contains("80% tempo"))
    }

    @Test
    fun `missed and extra notes are counted`() {
        val base = TestPerformances.perform()
        val missed = base.take(10).map { it.copy(playedPitch = null, timingErrorMs = null, verdicts = setOf(Verdict.MISSED)) }
        val extras = List(20) { base[0].copy(expectedNoteId = null, expectedPitch = null, verdicts = setOf(Verdict.EXTRA)) }
        val a = analyzer.analyze(missed + base.drop(10) + extras, positions)
        assertEquals(10, a.missed)
        assertEquals(20, a.extra)
        assertTrue(a.findings.any { it is Finding.ExtraNotes })
    }

    @Test
    fun `explanation names the passage and gives a fix`() {
        val a = analyzer.analyze(TestPerformances.lhRushesBeat3(), positions)
        val text = MistakePhrasing.explanation(a, "Sixteen", null)
        assertTrue(text, text.contains("left hand rushes on beat 3 in bars 9–12"))
        assertTrue(text, text.contains("Try this: loop bars 9–12"))
    }

    @Test
    fun `compound meter counts dotted quarter beats`() {
        val m = Measure(0, 1, 0, 1440, TimeSignature(6, 8))
        val score = Score("c", "c", notes = listOf(ScoreNote(0, 60, 0, 240, Hand.RIGHT, measureIndex = 0), ScoreNote(1, 62, 720, 240, Hand.RIGHT, measureIndex = 0), ScoreNote(2, 64, 1200, 240, Hand.RIGHT, measureIndex = 0)), measures = listOf(m))
        val p = NotePositions(score)
        assertEquals(1, p.beat(0))
        assertEquals(2, p.beat(1))
        assertEquals(2, p.beat(2))
        assertEquals(1, p.barNumber(0))
    }
}
