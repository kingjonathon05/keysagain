package app.keysagain.notation

import app.keysagain.model.TimeSignature
import app.keysagain.notation.notate.NotatedNote
import app.keysagain.notation.notate.Notator
import app.keysagain.notation.notate.NoteType
import app.keysagain.notation.notate.Spelling
import app.keysagain.testing.TestScores
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NotatorTest {
    private fun pieces(offset: Long, dur: Long, n: Int = 4, d: Int = 4) =
        Notator.decompose(offset, dur, Notator.Meter(TimeSignature(n, d), 480L * 4 * n / d, 480)).map { Triple(it.type, it.dots, it.tuplet) }

    @Test
    fun `note values respect beats and the half-bar`() {
        assertEquals(listOf(Triple(NoteType.HALF, 1, false)), pieces(0, 1440))
        assertEquals(listOf(Triple(NoteType.WHOLE, 0, false)), pieces(0, 1920))
        // a half note on beat 2 would hide beat 3
        assertEquals(listOf(Triple(NoteType.QUARTER, 0, false), Triple(NoteType.QUARTER, 0, false)), pieces(480, 960))
        // syncopated eighth inside a beat stays one note
        assertEquals(listOf(Triple(NoteType.N16, 0, false), Triple(NoteType.EIGHTH, 0, false), Triple(NoteType.N16, 0, false)),
            pieces(0, 120) + pieces(120, 240) + pieces(360, 120))
        // an eighth across a beat is split and tied
        assertEquals(listOf(Triple(NoteType.N16, 0, false), Triple(NoteType.N16, 0, false)), pieces(360, 240))
    }

    @Test
    fun `compound meter groups in dotted quarters`() {
        assertEquals(listOf(Triple(NoteType.HALF, 1, false)), pieces(0, 1440, 6, 8))
        assertEquals(listOf(Triple(NoteType.QUARTER, 1, false), Triple(NoteType.EIGHTH, 0, false)), pieces(0, 960, 6, 8))
        assertEquals(480L * 3 / 2, Notator.Meter(TimeSignature(6, 8), 1440, 480).beat)
    }

    @Test
    fun `triplets are detected`() {
        assertEquals(listOf(Triple(NoteType.EIGHTH, 0, true)), pieces(160, 160))
        assertEquals(listOf(Triple(NoteType.QUARTER, 0, true)), pieces(0, 320))
    }

    @Test
    fun `pitch spelling follows the key`() {
        assertEquals("C#4", Spelling.spell(61, 0).toString())
        assertEquals("Bb4", Spelling.spell(70, 0).toString())
        assertEquals("Db4", Spelling.spell(61, -3).toString())
        assertEquals("E#4", Spelling.spell(65, 6).toString())
        assertEquals("Cb5", Spelling.spell(71, -6).toString())
        assertEquals("B#3", Spelling.spell(60, 7).toString())
        assertEquals("F#4", Spelling.spell(66, -1, "F#4").toString())
        assertEquals("Gb4", Spelling.spell(66, 0, "Gb4").toString())
        // inconsistent written spelling is ignored
        assertEquals("F#4", Spelling.spell(66, 0, "G4").toString())
    }

    @Test
    fun `accidentals carry through the bar and reset at the barline`() {
        val s = TestScores.fromPitches("acc", listOf(66, 65, 66, 66, 66))
        val ns = Notator.notate(s)
        val m1 = ns.measures[0].staves[0].voices[0].events.flatMap { it.notes }
        assertEquals(listOf(1, 0, 1, NotatedNote.NONE), m1.map { it.accidental })
        val m2 = ns.measures[1].staves[0].voices[0].events.flatMap { it.notes }
        assertEquals(listOf(1), m2.map { it.accidental })
    }

    @Test
    fun `voices split when notes overlap and measures fill with rests`() {
        val base = TestScores.fromPitches("v", listOf(72, 74, 76, 77))
        val held = base.notes + app.keysagain.model.ScoreNote(99, 60, 0, 1920, app.keysagain.model.Hand.RIGHT, measureIndex = 0)
        val ns = Notator.notate(base.copy(notes = held))
        val voices = ns.measures[0].staves[0].voices
        assertEquals(2, voices.size)
        assertEquals(listOf(72, 74, 76, 77), voices[0].events.flatMap { it.notes }.map { it.pitch })
        assertEquals(listOf(60), voices[1].events.flatMap { it.notes }.map { it.pitch })
        // right hand only: a single treble staff, and an empty bar gets a whole-measure rest
        assertEquals(1, ns.staves.size)
        val withEmptyBar = Notator.notate(base.copy(notes = held, measures = base.measures + app.keysagain.model.Measure(1, 2, 1920, 1920, TimeSignature(4, 4))))
        assertTrue(withEmptyBar.measures[1].staves[0].voices[0].events.single().measureRest)
        // every voice covers the full measure
        for (st in ns.measures[0].staves) for (v in st.voices) assertEquals(1920L, v.events.sumOf { it.duration })
    }

    @Test
    fun `eighths are beamed per beat`() {
        val s = TestScores.fromPitches("b", (0 until 8).map { 60 + it }, quarterTicks = 240)
        // fromPitches spaces notes by quarterTicks with measures of 4*quarterTicks; rebuild as 4/4 eighths
        val eighths = s.copy(ticksPerQuarter = 480, measures = listOf(app.keysagain.model.Measure(0, 1, 0, 1920, TimeSignature(4, 4))))
        val ev = Notator.notate(eighths).measures[0].staves[0].voices[0].events
        assertTrue(ev.all { it.type == NoteType.EIGHTH })
        assertEquals(listOf(0, 0, 1, 1, 2, 2, 3, 3), ev.map { it.beamGroup })
    }
}
