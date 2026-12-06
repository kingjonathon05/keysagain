package app.keysagain.content

import app.keysagain.content.curriculum.ContentCurriculum
import app.keysagain.content.exercise.ContentExerciseGenerator
import app.keysagain.content.exercise.ExerciseRefs
import app.keysagain.content.library.BuiltInPieces
import app.keysagain.content.placement.MuscleMemoryProbe
import app.keysagain.content.placement.PlacementDomain
import app.keysagain.content.placement.PlacementItemBank
import app.keysagain.content.placement.PlacementItemResult
import app.keysagain.content.placement.PlacementTest
import app.keysagain.content.theory.ChordQuality
import app.keysagain.content.theory.ScaleType
import app.keysagain.model.Hand
import app.keysagain.model.NoteEvent
import app.keysagain.model.Score
import app.keysagain.model.SkillAxis
import app.keysagain.model.Stage
import app.keysagain.testing.PerformanceFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class PlacementAndProbeTest {
    private val curriculum = ContentCurriculum()
    private val gen = ContentExerciseGenerator()

    /** Runs a full test with a simulated player who passes every item up to [ceiling] in each domain. */
    private fun run(ceiling: (PlacementDomain) -> Int): Pair<PlacementTest, Map<PlacementDomain, List<Int>>> {
        val test = PlacementTest(curriculum)
        val levels = HashMap<PlacementDomain, MutableList<Int>>()
        var guard = 0
        while (guard++ < 200) {
            val item = test.next() ?: break
            levels.getOrPut(item.domain) { ArrayList() } += item.level
            val pass = item.level <= ceiling(item.domain)
            test.submit(PlacementItemResult(if (pass) 0.95 else 0.4, if (pass) 0.9 else 0.3))
        }
        assertTrue(test.isFinished)
        return test to levels
    }

    @Test fun `strong player climbs to the top quickly`() {
        val (test, levels) = run { 10 }
        val r = test.result()
        assertEquals(Stage.BEYOND, r.recommendedStage)
        for ((d, seq) in levels) {
            assertEquals("$d climbs", seq.sorted(), seq)
            assertEquals(10, seq.last())
        }
        assertTrue("about 15 minutes (${r.estimatedMinutes})", r.estimatedMinutes in 5.0..20.0)
        assertEquals(SkillAxis.entries.toSet(), r.skills.keys)
        assertEquals(100.0, r.skills.getValue(SkillAxis.TREBLE_READING), 0.01)
    }

    @Test fun `test gets harder until you miss, then brackets the level`() {
        val (test, levels) = run { d -> if (d == PlacementDomain.EAR) 3 else 4 }
        val treble = levels.getValue(PlacementDomain.TREBLE_READING)
        assertEquals(listOf(2, 4, 6, 5), treble)
        val r = test.result()
        assertEquals(4, r.domains.getValue(PlacementDomain.TREBLE_READING).highestPassed)
        assertEquals(5, r.domains.getValue(PlacementDomain.TREBLE_READING).lowestFailed)
        assertEquals(Stage.REBUILD, r.recommendedStage)
        assertTrue(r.skills.getValue(SkillAxis.TREBLE_READING) in 40.0..46.0)
        // Ear is the weakest axis, so the recommended lesson trains it (or it is the stage's first lesson).
        val lesson = curriculum.lesson(r.recommendedLessonId)!!
        assertEquals(Stage.REBUILD, lesson.stage)
    }

    @Test fun `weak player is placed at the start`() {
        val (test, _) = run { 0 }
        val r = test.result()
        assertEquals(Stage.REAWAKEN, r.recommendedStage)
        assertTrue(r.skills.getValue(SkillAxis.TECHNIQUE) <= 5.0)
        assertTrue(r.itemsTaken <= 12)
    }

    @Test fun `items exist for every domain and level and judge real performances`() {
        for (d in PlacementDomain.entries) for (level in 1..10) {
            val item = PlacementItemBank.item(d, level)
            assertEquals(level, item.level)
            assertTrue(item.estimatedSeconds in 5..120)
            assertTrue(item.prompt.isNotBlank())
            val perfect = when {
                item.theory != null || item.ear != null -> item.score.notes.flatMap { listOf(NoteEvent.NoteOn(it.pitch, 80, item.score.tempoMap.tickToMs(it.startTick).toLong() * 1_000_000)) }
                else -> PerformanceFactory.perform(item.score)
            }
            val ok = item.judge(perfect)
            if (item.ear?.kind?.name != "PROGRESSION") assertTrue("$d L$level perfect passes: $ok", ok.isPass(d))
        }
        val sr = PlacementItemBank.item(PlacementDomain.TREBLE_READING, 6)
        val sloppy = PerformanceFactory.perform(sr.score, mistakes = PerformanceFactory.Mistakes(wrongNoteEvery = 2))
        assertFalse(sr.judge(sloppy).isPass(PlacementDomain.TREBLE_READING))
        val late = PerformanceFactory.perform(sr.score, mistakes = PerformanceFactory.Mistakes(timingJitterMs = 220.0))
        assertTrue(sr.judge(late).timing < sr.judge(PerformanceFactory.perform(sr.score)).timing)
    }

    private val probe = MuscleMemoryProbe()

    private fun play(score: Score, transpose: Int = 0, offset: Long = 0, hand: Hand? = null): List<NoteEvent> =
        PerformanceFactory.perform(if (hand == null) score else score.copy(notes = score.notesFor(hand)), startNanos = offset).map {
            when (it) {
                is NoteEvent.NoteOn -> it.copy(note = it.note + transpose)
                is NoteEvent.NoteOff -> it.copy(note = it.note + transpose)
                else -> it
            }
        }

    @Test fun `probe names scales and arpeggios`() {
        val c = gen.generate(ExerciseRefs.spec("scale", mapOf("key" to "C", "hands" to "right")))
        val r1 = probe.analyze(play(c))
        assertTrue(r1.summary.toString(), r1.scales.any { it.key.tonicName == "C" && it.type == ScaleType.MAJOR })
        val am = gen.generate(ExerciseRefs.spec("scale", mapOf("key" to "Am", "hands" to "both")))
        val r2 = probe.analyze(play(am))
        assertTrue(r2.summary.toString(), r2.scales.any { it.key.tonicName == "A" && it.type == ScaleType.HARMONIC_MINOR })
        val arp = gen.generate(ExerciseRefs.spec("arpeggio", mapOf("key" to "G", "hands" to "right")))
        val r3 = probe.analyze(play(arp))
        assertTrue(r3.summary.toString(), r3.arpeggios.any { it.chord.root == 7 && it.chord.quality == ChordQuality.MAJOR })
        assertTrue(r3.pieces.isEmpty())
        val chrom = gen.generate(ExerciseRefs.spec("chromatic", mapOf("hands" to "right")))
        assertTrue(probe.analyze(play(chrom)).scales.any { it.chromatic })
    }

    @Test fun `probe finds chord progressions`() {
        val prog = gen.generate(ExerciseRefs.spec("chord-progression", mapOf("key" to "D", "progression" to "I-V-vi-IV")))
        val r = probe.analyze(play(prog))
        assertEquals(listOf("D", "A", "Bm", "G"), r.chords.map { it.chord.copy(bass = it.chord.root).symbol() })
        assertTrue(r.summary.toString(), r.progressions.any { it.name == "I-V-vi-IV" && it.key.tonicName == "D" })
    }

    @Test fun `probe recognises remembered pieces in any key, with slips`() {
        val ode = BuiltInPieces.get("ode-to-joy")!!.score
        val events = play(ode, transpose = 7, hand = Hand.RIGHT).toMutableList()
        // One wrong note in the middle.
        val i = events.indexOfFirst { it is NoteEvent.NoteOn && it.timeNanos > 3_000_000_000 }
        events[i] = (events[i] as NoteEvent.NoteOn).let { it.copy(note = it.note + 2) }
        val r = probe.analyze(events)
        assertEquals("ode-to-joy", r.pieces.first().pieceId)
        assertEquals(7, r.pieces.first().transposition)

        val greens = BuiltInPieces.get("greensleeves")!!.score
        val g = probe.analyze(play(greens))
        assertEquals("greensleeves", g.pieces.first().pieceId)
        assertEquals(0, g.pieces.first().transposition)

        val minuet = BuiltInPieces.get("minuet-in-g")!!.score
        val partial = play(minuet.copy(notes = minuet.notes.filter { it.measureIndex < 4 }), transpose = -2)
        assertEquals("minuet-in-g", probe.analyze(partial).pieces.first().pieceId)
    }

    @Test fun `probe ignores noodling`() {
        val rnd = Random(3)
        val events = ArrayList<NoteEvent>()
        var t = 0L
        var p = 60
        repeat(60) {
            p = (p + listOf(-7, -5, 4, 9, -3, 6, 11, -8)[rnd.nextInt(8)]).coerceIn(48, 84)
            events += NoteEvent.NoteOn(p, 70, t); events += NoteEvent.NoteOff(p, t + 200_000_000); t += 300_000_000
        }
        assertTrue(probe.analyze(events).pieces.isEmpty())
    }

    @Test fun `probe feeds the repertoire axis`() {
        val test = PlacementTest(curriculum)
        while (true) { test.next() ?: break; test.submit(PlacementItemResult(0.9)) }
        val greens = probe.analyze(play(BuiltInPieces.get("greensleeves")!!.score))
        val r = test.result(greens)
        assertTrue(r.repertoireMeasured)
        assertTrue(r.skills.getValue(SkillAxis.REPERTOIRE) >= 40.0)
    }
}
