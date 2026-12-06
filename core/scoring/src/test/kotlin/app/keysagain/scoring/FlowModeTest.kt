package app.keysagain.scoring

import app.keysagain.model.DynamicMark
import app.keysagain.model.Hand
import app.keysagain.model.HandsSetting
import app.keysagain.model.Measure
import app.keysagain.model.Score
import app.keysagain.model.ScoreNote
import app.keysagain.model.ScoringOptions
import app.keysagain.model.TempoChange
import app.keysagain.model.TimeSignature
import app.keysagain.model.Verdict
import app.keysagain.testing.PerformanceFactory
import app.keysagain.testing.ScoringTestScores
import app.keysagain.testing.TestScores
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class FlowModeTest {
    private val harnesses = ArrayList<Harness>()
    private fun harness(score: Score, options: ScoringOptions = ScoringOptions()) = Harness(score, options).also { harnesses += it }

    @After fun tearDown() = harnesses.forEach { it.results.stop(); it.feedback.stop(); it.passes.stop() }

    private val scale = TestScores.cMajorScale // quarter notes at 100 bpm = 600 ms apart, ids 0..7

    @Test fun perfectPerformanceScoresFullMarks() {
        val h = harness(scale)
        h.play(PerformanceFactory.perform(scale, startNanos = T0))
        val s = h.finish(6000.0)
        assertEquals(8, s.notesExpected)
        assertEquals(8, s.notesCorrect)
        assertEquals(0, s.wrongNotes + s.missedNotes + s.extraNotes)
        assertEquals(1.0, s.accuracy, 1e-9)
        assertEquals(1.0, s.timingScore, 1e-9)
        assertEquals(0.0, s.meanTimingErrorMs, 0.5)
        assertEquals(8, h.results.items.size)
        assertTrue(h.results.items.all { it.isPerfect })
        assertTrue(s.weakMeasures.isEmpty())
    }

    @Test fun earlyAndLateAreFlaggedWithMilliseconds() {
        val h = harness(scale)
        h.on(60, 100.0); h.off(60, 650.0)
        h.on(62, 600.0 - 90); h.off(62, 1150.0)
        h.on(64, 1200.0 + 40); h.off(64, 1750.0)
        val r = h.results.items
        assertEquals(setOf(Verdict.CORRECT, Verdict.LATE), r[0].verdicts)
        assertEquals(100.0, r[0].timingErrorMs!!, 0.01)
        assertEquals(setOf(Verdict.CORRECT, Verdict.EARLY), r[1].verdicts)
        assertEquals(-90.0, r[1].timingErrorMs!!, 0.01)
        assertTrue("inside the on-time window is perfect", r[2].isPerfect)
        assertEquals(40.0, r[2].timingErrorMs!!, 0.01)
    }

    @Test fun missedNoteFlaggedOnlyAfterTheWindowPasses() {
        val h = harness(scale)
        h.on(60, 0.0); h.off(60, 500.0)
        h.tick(600.0 + 249)
        assertTrue(h.byId(1).isEmpty())
        h.tick(600.0 + 251)
        val missed = h.byId(1).single()
        assertEquals(setOf(Verdict.MISSED), missed.verdicts)
        assertNull(missed.playedPitch)
        assertEquals(62, missed.expectedPitch)
    }

    @Test fun wrongNoteIsJudgedWhenTheWindowPasses() {
        val h = harness(scale)
        h.on(60, 0.0); h.off(60, 550.0)
        h.on(61, 600.0); h.off(61, 700.0)
        assertTrue("not final while the right key could still follow", h.byId(1).isEmpty())
        assertEquals(setOf(Verdict.WRONG_NOTE), h.feedback.items.last().verdicts)
        h.tick(600.0 + 251)
        val wrong = h.byId(1).single()
        assertEquals(setOf(Verdict.WRONG_NOTE), wrong.verdicts)
        assertEquals(61, wrong.playedPitch)
        assertEquals(62, wrong.expectedPitch)
        assertEquals(0.0, wrong.timingErrorMs!!, 0.01)
        val s = h.finish(1100.0)
        assertEquals(1, s.wrongNotes)
        assertEquals(0, s.extraNotes)
        assertEquals(0, s.missedNotes)
        assertEquals(2, s.notesExpected)
    }

    @Test fun quickCorrectionTurnsTheWrongPressIntoAnExtra() {
        val h = harness(scale)
        h.on(60, 0.0); h.off(60, 550.0)
        h.on(61, 600.0); h.off(61, 640.0)
        h.on(62, 650.0); h.off(62, 1150.0)
        val extra = h.results.items.first { Verdict.EXTRA in it.verdicts }
        assertEquals(61, extra.playedPitch)
        assertTrue(h.byId(1).single().isPerfect)
        val s = h.finish(1100.0)
        assertEquals(0, s.wrongNotes)
        assertEquals(1, s.extraNotes)
        assertEquals(2, s.notesCorrect)
    }

    @Test fun graceNoteBeforeTheBeatIsAnOrnament() {
        val h = harness(scale)
        h.on(64, -60.0); h.off(64, -20.0) // grace note a tone above
        h.on(60, 0.0); h.off(60, 560.0)
        assertTrue(h.byId(0).single().isPerfect)
        assertEquals(1, h.results.items.count { Verdict.EXTRA in it.verdicts })
    }

    @Test fun strayNotesAreExtra() {
        val h = harness(scale)
        h.on(60, 0.0); h.off(60, 550.0)
        h.on(90, 100.0); h.off(90, 150.0) // far pitch
        h.on(63, 300.0); h.off(63, 350.0) // between notes, too far in time from any pending note
        val extras = h.results.items.filter { Verdict.EXTRA in it.verdicts }
        assertEquals(listOf(90, 63), extras.map { it.playedPitch })
        assertTrue(extras.all { it.expectedNoteId == null && it.measureIndex == 0 })
    }

    @Test fun chordNotesInAnyOrderAllMatch() {
        val score = ScoringTestScores.chordProgression // 90 bpm, half-note chords every 1333 ms
        val h = harness(score)
        val chord0 = score.notes.filter { it.startTick == 0L }
        val order = chord0.map { it.pitch }.shuffled(java.util.Random(3))
        order.forEachIndexed { i, p -> h.on(p, i * 12.0, 80) }
        order.forEach { h.off(it, 1250.0) }
        assertEquals(chord0.map { it.id }.toSet(), h.results.items.map { it.expectedNoteId }.toSet())
        assertTrue(h.results.items.all { it.isPitchCorrect })
    }

    @Test fun chordWithOneNoteLeftOutMissesOnlyThatNote() {
        val score = ScoringTestScores.chordProgression
        val h = harness(score)
        val chord0 = score.notes.filter { it.startTick == 0L }
        val left = chord0.last()
        chord0.filter { it != left }.forEach { h.on(it.pitch, 0.0) }
        h.tick(400.0)
        assertEquals(setOf(Verdict.MISSED), h.byId(left.id).single().verdicts)
    }

    @Test fun fastRepeatedNotesPlayedLateStayInOrder() {
        val score = TestScores.fromPitches("rep", List(8) { 60 }, bpm = 400.0) // 150 ms apart
        val h = harness(score)
        for (i in 0 until 8) { h.on(60, i * 150.0 + 100); h.off(60, i * 150.0 + 200) }
        val s = h.finish(2000.0)
        assertEquals(8, s.notesCorrect)
        assertEquals(0, s.missedNotes)
        assertEquals(0, s.extraNotes)
        assertEquals(100.0, s.meanTimingErrorMs, 0.5)
    }

    @Test fun skippedRepeatedNoteLetsTheNextOneMatchOnTime() {
        val score = TestScores.fromPitches("rep", List(4) { 60 }, bpm = 400.0)
        val h = harness(score)
        h.on(60, 150.0); h.off(60, 250.0) // note 0 skipped, note 1 on time
        h.tick(600.0)
        assertEquals(setOf(Verdict.MISSED), h.byId(0).single().verdicts)
        assertTrue(h.byId(1).single().isPerfect)
    }

    @Test fun handsFilterIgnoresTheOtherHand() {
        val ode = TestScores.odeToJoy
        val h = harness(ode, ScoringOptions(hands = HandsSetting.RIGHT))
        h.play(PerformanceFactory.perform(ode, startNanos = T0))
        val s = h.finish(10_000.0)
        val rh = ode.notes.count { it.hand == Hand.RIGHT }
        assertEquals(rh, s.notesExpected)
        assertEquals(rh, s.notesCorrect)
        assertEquals(0, s.extraNotes)
        assertTrue(h.results.items.all { it.hand == Hand.RIGHT })
    }

    @Test fun tempoScalingStretchesTheClock() {
        val h = harness(scale, ScoringOptions(tempoPercent = 50))
        h.play(PerformanceFactory.perform(scale, startNanos = T0, tempoPercent = 50))
        val s = h.finish(10_000.0)
        assertEquals(8, s.notesCorrect)
        assertEquals(0.0, s.meanTimingErrorMs, 0.5)
        assertEquals(50, s.tempoPercent)
        assertEquals(1200.0, h.results.items[0].expectedDurationMs!!, 0.01)
    }

    @Test fun positionFollowsTheClockAtTempo() {
        val h = harness(scale)
        h.tick(300.0)
        assertEquals(240L, h.run.position.value)
        val slow = harness(scale, ScoringOptions(tempoPercent = 50))
        slow.tick(300.0)
        assertEquals(120L, slow.run.position.value)
        h.tick(100_000.0)
        assertEquals(scale.endTick, h.run.position.value)
    }

    @Test fun durationTooShortAndTooLong() {
        val h = harness(scale)
        h.on(60, 0.0); h.off(60, 100.0)
        h.on(62, 600.0); h.off(62, 600.0 + 1500)
        assertEquals(setOf(Verdict.CORRECT, Verdict.TOO_SHORT), h.byId(0).single().verdicts)
        assertEquals(100.0, h.byId(0).single().durationMs!!, 0.01)
        assertEquals(setOf(Verdict.CORRECT, Verdict.TOO_LONG), h.byId(1).single().verdicts)
    }

    @Test fun sustainPedalExtendsReleasedNotes() {
        val h = harness(scale)
        h.pedal(true, 0.0)
        h.on(60, 0.0); h.off(60, 100.0)
        assertTrue("judged when the pedal lifts", h.byId(0).isEmpty())
        h.pedal(false, 590.0)
        val n = h.byId(0).single()
        assertTrue(n.isPerfect)
        assertEquals(590.0, n.durationMs!!, 0.01)

        // Pedal lifted early: still too short.
        h.pedal(true, 600.0)
        h.on(62, 600.0); h.off(62, 650.0)
        h.pedal(false, 700.0)
        assertEquals(setOf(Verdict.CORRECT, Verdict.TOO_SHORT), h.byId(1).single().verdicts)

        // Held through the pedal far too long: not judged as too long (pedalling choice).
        h.pedal(true, 1200.0)
        h.on(64, 1200.0); h.off(64, 1300.0)
        h.pedal(false, 4000.0)
        assertTrue(h.byId(2).single().isPerfect)
    }

    @Test fun restrikeWhileSustainedEndsTheFirstNote() {
        val score = TestScores.fromPitches("rep", listOf(60, 60))
        val h = harness(score)
        h.pedal(true, 0.0)
        h.on(60, 0.0); h.off(60, 300.0)
        h.on(60, 600.0)
        assertEquals(600.0, h.byId(0).single().durationMs!!, 0.01)
    }

    @Test fun dynamicsJudgedAgainstMarks() {
        val score = ScoringTestScores.chordProgression // mf = 80 for bars 1-2
        val h = harness(score)
        val chord0 = score.notes.filter { it.startTick == 0L }
        h.on(chord0[0].pitch, 0.0, velocity = 125)
        h.on(chord0[1].pitch, 0.0, velocity = 40)
        h.on(chord0[2].pitch, 0.0, velocity = 82)
        chord0.take(3).forEach { h.off(it.pitch, 1300.0) }
        assertEquals(setOf(Verdict.CORRECT, Verdict.TOO_LOUD), h.byId(chord0[0].id).single().verdicts)
        assertEquals(setOf(Verdict.CORRECT, Verdict.TOO_SOFT), h.byId(chord0[1].id).single().verdicts)
        assertTrue(h.byId(chord0[2].id).single().isPerfect)
        assertEquals(80, h.byId(chord0[2].id).single().expectedVelocity)
        val s = h.finish(1300.0)
        assertTrue(s.dynamicsScore < 0.8)
    }

    @Test fun unmarkedScoreDoesNotJudgeDynamics() {
        val h = harness(scale)
        h.on(60, 0.0, velocity = 127); h.off(60, 570.0)
        assertTrue(h.byId(0).single().isPerfect)
        assertNull(h.byId(0).single().expectedVelocity)
        assertEquals(1.0, h.finish(600.0).dynamicsScore, 0.0)
    }

    @Test fun feedbackGetsProvisionalResultAtNoteOn() {
        val h = harness(scale)
        h.on(60, 70.0)
        assertTrue(h.results.items.isEmpty())
        val provisional = h.feedback.items.single()
        assertEquals(setOf(Verdict.CORRECT, Verdict.LATE), provisional.verdicts)
        assertNull(provisional.durationMs)
        h.off(60, 600.0)
        assertEquals(1, h.results.items.size)
        assertEquals(2, h.feedback.items.size)
    }

    @Test fun withoutDurationJudgingResultsAreFinalAtNoteOn() {
        val h = harness(scale, ScoringOptions(judgeDuration = false))
        h.on(60, 0.0)
        assertEquals(1, h.results.items.size)
        h.off(60, 50.0)
        assertEquals(1, h.results.items.size)
    }

    @Test fun nextExpectedTracksTheUpcomingChord() {
        val score = ScoringTestScores.chordProgression
        val h = harness(score)
        val chord0 = score.notes.filter { it.startTick == 0L }
        val chord1 = score.notes.filter { it.startTick == 960L }
        assertEquals(chord0.map { it.id }.toSet(), h.run.nextExpected.value)
        h.on(chord0[0].pitch, 0.0)
        h.tick(1.0)
        assertEquals(chord0.drop(1).map { it.id }.toSet(), h.run.nextExpected.value)
        chord0.drop(1).forEach { h.on(it.pitch, 5.0) }
        h.tick(10.0)
        assertEquals(chord1.map { it.id }.toSet(), h.run.nextExpected.value)
    }

    @Test fun weakMeasuresPointAtTheMistakes() {
        val h = harness(scale) // measure 0 = notes 0..3, measure 1 = notes 4..7
        val events = PerformanceFactory.perform(scale, startNanos = T0).filterNot { e ->
            (e is app.keysagain.model.NoteEvent.NoteOn && e.note in setOf(67, 69)) || (e is app.keysagain.model.NoteEvent.NoteOff && e.note in setOf(67, 69))
        }
        h.play(events)
        val s = h.finish(6000.0)
        assertEquals(listOf(1), s.weakMeasures)
        assertEquals(0.5f, h.run.measureErrorRates()[1]!!, 1e-6f)
        assertEquals(0f, h.run.measureErrorRates()[0]!!, 1e-6f)
    }

    @Test fun tiedNotesAreOnePress() {
        val notes = listOf(
            ScoreNote(0, 60, 0, 480, Hand.RIGHT, measureIndex = 0),
            ScoreNote(1, 60, 480, 480, Hand.RIGHT, measureIndex = 0, tiedFromPrevious = true),
            ScoreNote(2, 62, 960, 480, Hand.RIGHT, measureIndex = 0),
        )
        val score = Score("tie", "tie", notes = notes, measures = listOf(Measure(0, 1, 0, 1920, TimeSignature(4, 4))), tempos = listOf(TempoChange(0, 100.0)))
        val h = harness(score)
        h.on(60, 0.0); h.off(60, 1150.0)
        h.on(62, 1200.0); h.off(62, 1750.0)
        val s = h.finish(3000.0)
        assertEquals(2, s.notesExpected)
        assertEquals(2, s.notesCorrect)
        assertEquals(1200.0, h.byId(0).single().expectedDurationMs!!, 0.01)
        assertTrue(h.byId(0).single().isPerfect)
    }

    @Test fun finishIsIdempotentAndStopsScoring() {
        val h = harness(scale)
        h.on(60, 0.0); h.off(60, 500.0)
        val a = h.finish(700.0)
        h.on(62, 800.0)
        val b = h.finish(5000.0)
        assertEquals(a, b)
        assertEquals("note 1 was due at finish and becomes missed", 1, a.missedNotes)
        assertEquals("notes after the finish are not counted", 2, a.notesExpected)
    }

    @Test fun timingStatisticsAreComputed() {
        val h = harness(scale)
        val errs = listOf(10.0, -10.0, 30.0, -30.0, 0.0, 0.0, 20.0, -20.0)
        errs.forEachIndexed { i, e -> h.on(scale.notes[i].pitch, i * 600.0 + e); h.off(scale.notes[i].pitch, i * 600.0 + 500) }
        val s = h.finish(6000.0)
        assertEquals(0.0, s.meanTimingErrorMs, 0.01)
        val std = kotlin.math.sqrt(errs.sumOf { it * it } / errs.size)
        assertEquals(std, s.timingStdDevMs, 0.01)
    }

    @Test fun timingScoreDropsOutsideTheOnTimeWindow() {
        val h = harness(scale)
        scale.notes.forEachIndexed { i, n -> h.on(n.pitch, i * 600.0 + 155); h.off(n.pitch, i * 600.0 + 500) }
        val s = h.finish(6000.0)
        assertEquals(8, s.notesCorrect)
        // 155 ms late with a 60..250 ms ramp -> 0.5
        assertEquals(0.5, s.timingScore, 0.01)
        assertTrue(abs(s.meanTimingErrorMs - 155) < 0.5)
    }

    @Test fun extraNotesCostALittleAccuracy() {
        val h = harness(scale)
        h.play(PerformanceFactory.perform(scale, startNanos = T0))
        h.on(100, 300.0); h.off(100, 320.0)
        val s = h.finish(6000.0)
        assertEquals(1, s.extraNotes)
        assertEquals(8 / 8.25, s.accuracy, 1e-9)
    }

    @Test fun loopsRearmEachPassAndReportPasses() {
        // Loop the first bar (4 notes, 2400 ms) three times.
        val h = harness(scale, ScoringOptions(loopStartTick = 0, loopEndTick = 1920))
        for (pass in 0 until 3) for (i in 0 until 4) {
            val t = pass * 2400.0 + i * 600.0
            h.on(scale.notes[i].pitch, t); h.off(scale.notes[i].pitch, t + 550)
        }
        h.tick(3 * 2400.0 + 1)
        val passes = h.passes.items
        assertEquals(listOf(0, 1, 2), passes.map { it.passIndex })
        assertTrue(passes.all { it.isClean() && it.notesCorrect == 4 })
        assertEquals(3, h.run.passIndex.value)
        val s = h.finish(3 * 2400.0 - 1) // before pass 3's first note is due
        assertEquals(12, s.notesCorrect)
        assertEquals(12, s.notesExpected)
        assertEquals(12, h.results.items.size)
    }

    @Test fun loopPositionWrapsAndEarlyFirstNoteGoesToTheNextPass() {
        val h = harness(scale, ScoringOptions(loopStartTick = 0, loopEndTick = 1920))
        for (i in 0 until 4) { h.on(scale.notes[i].pitch, i * 600.0); h.off(scale.notes[i].pitch, i * 600.0 + 550) }
        h.on(60, 2400.0 - 30) // pass 1's first note, slightly early
        h.tick(2400.0 + 300)
        assertEquals(240L, h.run.position.value)
        h.off(60, 2900.0)
        val second = h.results.items.last()
        assertEquals(0, second.expectedNoteId)
        assertEquals(-30.0, second.timingErrorMs!!, 0.01)
        assertTrue(second.isPerfect)
    }

    @Test fun loopPassesWithMistakesAreNotClean() {
        val h = harness(scale, ScoringOptions(loopStartTick = 0, loopEndTick = 1920))
        for (i in 0 until 3) { h.on(scale.notes[i].pitch, i * 600.0); h.off(scale.notes[i].pitch, i * 600.0 + 550) }
        h.tick(2400.0 + 1)
        val p = h.passes.items.single()
        assertEquals(1, p.missedNotes)
        assertFalse(p.isClean())
    }

    @Test fun tempoChangeMidPassAppliesFromTheNextPass() {
        val h = harness(scale, ScoringOptions(loopStartTick = 0, loopEndTick = 1920))
        // Pass 0 at 100 %; tempo changed after two notes have been judged.
        for (i in 0 until 2) { h.on(scale.notes[i].pitch, i * 600.0); h.off(scale.notes[i].pitch, i * 600.0 + 550) }
        h.run.setTempoPercent(50, ms(1190.0))
        assertEquals(50, h.run.tempoPercent.value)
        for (i in 2 until 4) { h.on(scale.notes[i].pitch, i * 600.0); h.off(scale.notes[i].pitch, i * 600.0 + 550) }
        // Pass 1 at 50 %: starts at 2400, notes every 1200 ms.
        for (i in 0 until 4) { val t = 2400.0 + i * 1200.0; h.on(scale.notes[i].pitch, t); h.off(scale.notes[i].pitch, t + 1100) }
        h.tick(2400.0 + 4800 + 1)
        val passes = h.passes.items
        assertEquals(listOf(100, 50), passes.map { it.tempoPercent })
        assertTrue(passes.all { it.isClean() })
        assertEquals(50, h.finish(7300.0).tempoPercent)
    }

    @Test fun tempoChangeRightAfterAPassEndsAppliesToTheNewPass() {
        val h = harness(scale, ScoringOptions(loopStartTick = 0, loopEndTick = 1920))
        for (i in 0 until 4) { h.on(scale.notes[i].pitch, i * 600.0); h.off(scale.notes[i].pitch, i * 600.0 + 550) }
        h.tick(2405.0)
        assertEquals(1, h.passes.items.size)
        h.run.setTempoPercent(80, ms(2406.0))
        // Pass 1 starts at 2400 at 80 %: notes 750 ms apart.
        for (i in 0 until 4) { val t = 2400.0 + i * 750.0; h.on(scale.notes[i].pitch, t); h.off(scale.notes[i].pitch, t + 700) }
        h.tick(2400.0 + 3000 + 1)
        assertEquals(80, h.passes.items[1].tempoPercent)
        assertTrue(h.passes.items[1].isClean())
    }

    @Test fun tempoChangeWithoutLoopAppliesImmediately() {
        val h = harness(scale)
        h.on(60, 0.0); h.off(60, 550.0)
        h.run.setTempoPercent(50, ms(600.0)) // position: tick 480 at t=600
        // Next note (tick 480) is due now; the one after (tick 960) 1200 ms later.
        h.on(62, 600.0); h.off(62, 1700.0)
        h.on(64, 1800.0); h.off(64, 2900.0)
        assertTrue(h.byId(1).single().isPerfect)
        assertTrue(h.byId(2).single().isPerfect)
    }

    @Test fun loopRangeStartsLaterInThePiece() {
        // Loop bar 2 (notes 4..7, ticks 1920..3840).
        val h = harness(scale, ScoringOptions(loopStartTick = 1920, loopEndTick = 3840))
        assertEquals(setOf(4), h.run.nextExpected.value)
        for (i in 4 until 8) { val t = (i - 4) * 600.0; h.on(scale.notes[i].pitch, t); h.off(scale.notes[i].pitch, t + 550) }
        h.tick(300.0)
        h.tick(2401.0)
        assertEquals(1, h.passes.items.size)
        assertEquals(4, h.passes.items[0].notesCorrect)
    }

    @Test fun manyEventsAreCheap() {
        val pitches = List(20_000) { 48 + (it * 7) % 36 }
        val score = TestScores.fromPitches("long", pitches, quarterTicks = 120, bpm = 120.0)
        val events = PerformanceFactory.perform(score, startNanos = T0, mistakes = PerformanceFactory.Mistakes(timingJitterMs = 20.0, wrongNoteEvery = 13, skipEvery = 17))
        val run = DefaultScoringEngine().start(score, ScoringOptions(), "perf", T0)
        val start = System.nanoTime()
        var clock = T0
        for (e in events) {
            while (clock + 8_000_000 <= e.timeNanos) { clock += 8_000_000; run.tick(clock) }
            run.onEvent(e)
        }
        val s = run.finish(events.last().timeNanos + 1_000_000_000)
        val elapsedMs = (System.nanoTime() - start) / 1e6
        assertEquals(20_000, s.notesExpected)
        assertTrue("took $elapsedMs ms", elapsedMs < 3000)
    }

    @Test fun emptyScoreMakesEverythingExtra() {
        val empty = Score("e", "e", notes = emptyList(), measures = emptyList())
        val h = harness(empty)
        h.on(60, 0.0); h.off(60, 10.0)
        val s = h.finish(100.0)
        assertEquals(1, s.extraNotes)
        assertEquals(0.0, s.accuracy, 0.0)
    }

    @Test fun dynamicsFromMarksChangeAcrossTheScore() {
        val notes = listOf(ScoreNote(0, 60, 0, 480, Hand.RIGHT, measureIndex = 0), ScoreNote(1, 62, 480, 480, Hand.RIGHT, measureIndex = 0))
        val score = Score("d", "d", notes = notes, measures = listOf(Measure(0, 1, 0, 1920, TimeSignature(4, 4))), dynamics = listOf(DynamicMark(0, "pp"), DynamicMark(480, "ff")))
        val h = harness(score, ScoringOptions(judgeDuration = false))
        h.on(60, 0.0, velocity = 33)
        h.on(62, 600.0, velocity = 33)
        assertTrue(h.byId(0).single().isPerfect)
        assertEquals(setOf(Verdict.CORRECT, Verdict.TOO_SOFT), h.byId(1).single().verdicts)
    }
}
