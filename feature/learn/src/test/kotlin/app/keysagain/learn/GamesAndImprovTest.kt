package app.keysagain.learn

import app.keysagain.learn.games.Arcade
import app.keysagain.learn.games.DailyChallenge
import app.keysagain.learn.games.Judgement
import app.keysagain.learn.games.RhythmRound
import app.keysagain.learn.improv.BackingStyle
import app.keysagain.learn.improv.BackingTracks
import app.keysagain.learn.improv.Compositions
import app.keysagain.learn.improv.LeadSheets
import app.keysagain.learn.improv.Quantizer
import app.keysagain.learn.improv.ScoreMidi
import app.keysagain.learn.music.Key
import app.keysagain.model.Hand
import app.keysagain.model.Mode
import app.keysagain.model.NoteEvent
import app.keysagain.model.midi.SmfFile
import app.keysagain.testing.TestScores
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GamesAndImprovTest {
    @Test fun dailyChallengeIsSameAllDayAndChangesDaily() {
        val a = DailyChallenge.questions(20_000).map { it.prompt to it.answer }
        val b = DailyChallenge.questions(20_000).map { it.prompt to it.answer }
        val c = DailyChallenge.questions(20_001).map { it.prompt to it.answer }
        assertEquals(DailyChallenge.SIZE, a.size)
        assertEquals(a, b)
        assertNotEquals(a, c)
        assertEquals(150, DailyChallenge.points(true, 1_000))
        assertEquals(100, DailyChallenge.points(true, 20_000))
        assertEquals(0, DailyChallenge.points(false, 1_000))
    }

    @Test fun arcadeGetsFaster() {
        assertTrue(Arcade.timeLimitMs(0) > Arcade.timeLimitMs(10))
        assertEquals(1_200L, Arcade.timeLimitMs(1_000))
        assertTrue(Arcade.points(10, 100, 3000) > Arcade.points(0, 100, 3000))
    }

    @Test fun rhythmRoundJudgesHits() {
        val r = RhythmRound(120.0, doubleArrayOf(0.0, 1.0, 2.0, 3.0), startNanos = 1_000_000_000L)
        val beat = 500_000_000L
        assertEquals(Judgement.PERFECT, r.onHit(1_000_000_000L + 20_000_000))
        assertEquals(Judgement.GOOD, r.onHit(1_000_000_000L + beat - 90_000_000))
        assertNull(r.onHit(1_000_000_000L + beat + 250_000_000)) // stray
        r.tick(1_000_000_000L + 4 * beat)
        assertEquals(Judgement.MISS, r.judged[2])
        assertEquals(Judgement.MISS, r.judged[3])
        assertTrue(r.finished)
        assertEquals(0.5, r.accuracy, 1e-9)
        assertEquals(1, r.extras)
    }

    @Test fun backingTracksStayInsideTheLoop() {
        for (style in BackingStyle.entries) {
            val t = BackingTracks.generate(style, Key(7, Mode.MAJOR))
            assertEquals(BackingTracks.progression(style).size, t.bars)
            assertTrue(t.notes.all { it.startMs in 0 until t.lengthMs && it.pitch in 0..127 })
            assertTrue(t.notes.any { it.channel == BackingTracks.CH_BASS })
            assertEquals(t.chart.first(), t.chordAt(0.0))
            assertEquals(t.chart[1], t.chordAt(t.beatMs * 4 + 1))
        }
        val blues = BackingTracks.generate(BackingStyle.BLUES, Key(0, Mode.MAJOR))
        assertEquals(listOf("C7", "F7", "C7", "C7"), blues.chart.take(4).map { it.symbol })
        val lead = LeadSheets.fromBacking(blues, 3)
        assertEquals(12, lead.chordSymbols.size)
        assertTrue(lead.notes.all { it.hand == Hand.RIGHT })
    }

    @Test fun quantiseAndAppend() {
        // 120 bpm: a quarter is 500 ms. Slightly sloppy eighths.
        val ms = 1_000_000L
        val start = 10_000 * ms
        val ev = listOf(
            NoteEvent.NoteOn(60, 80, start + 10 * ms), NoteEvent.NoteOff(60, start + 240 * ms),
            NoteEvent.NoteOn(64, 80, start + 260 * ms), NoteEvent.NoteOff(64, start + 480 * ms),
            NoteEvent.NoteOn(48, 70, start + 990 * ms), NoteEvent.NoteOff(48, start + 1990 * ms),
        )
        val s = Quantizer.toScore(ev, start, 120.0, 2, "c", "Test")
        assertEquals(listOf(0L, 240L, 960L), s.notes.map { it.startTick })
        assertEquals(listOf(240L, 240L, 960L), s.notes.map { it.durationTicks })
        assertEquals(Hand.LEFT, s.notes.last().hand)
        val both = Compositions.append(s, s)
        assertEquals(6, both.notes.size)
        assertEquals(1920L, both.notes[3].startTick)
        assertEquals(both.notes.map { it.id }.toSet().size, 6)
        val layer = Quantizer.toLayer(ev, start, 2000, 3)
        assertEquals(3, layer.size)
        assertEquals(10L, layer.first().startMs)
    }

    @Test fun scoreToMidiRoundTrip() {
        val score = TestScores.odeToJoy
        val smf = SmfFile.parse(ScoreMidi.toSmf(score).toBytes())
        assertEquals(score.notes.size, smf.events.count { it.isNoteOn })
        assertEquals(100.0, smf.tempos.first().bpm, 0.01)
    }
}
