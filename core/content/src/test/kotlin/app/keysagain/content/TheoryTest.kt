package app.keysagain.content

import app.keysagain.content.theory.Chord
import app.keysagain.content.theory.ChordIdentifier
import app.keysagain.content.theory.ChordQuality
import app.keysagain.content.theory.KeyFinder
import app.keysagain.content.theory.MusicKey
import app.keysagain.content.theory.RomanNumerals
import app.keysagain.content.theory.ScaleType
import app.keysagain.content.theory.spellWithLetter
import app.keysagain.model.Mode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TheoryTest {
    @Test fun `24 distinct keys with conventional names`() {
        assertEquals(24, MusicKey.ALL24.size)
        assertEquals(24, MusicKey.ALL24.map { it.tonic to it.mode }.toSet().size)
        assertEquals(
            listOf("Db", "Ab", "Eb", "Bb", "F", "C", "G", "D", "A", "E", "B", "F#"),
            MusicKey.MAJORS.map { it.tonicName },
        )
        assertEquals(
            listOf("Eb", "Bb", "F", "C", "G", "D", "A", "E", "B", "F#", "C#", "G#"),
            MusicKey.MINORS.map { it.tonicName },
        )
    }

    @Test fun `parse accepts many spellings`() {
        assertEquals(MusicKey(-2, Mode.MAJOR), MusicKey.parse("Bb"))
        assertEquals(MusicKey(3, Mode.MINOR), MusicKey.parse("F#m"))
        assertEquals(MusicKey(-6, Mode.MAJOR), MusicKey.parse("Gb"))
        assertEquals(MusicKey(4, Mode.MINOR), MusicKey.parse("c#m"))
        assertEquals(MusicKey(0, Mode.MINOR), MusicKey.parse("A minor"))
        assertEquals(MusicKey(-6, Mode.MINOR), MusicKey.parse("Ebm"))
    }

    @Test fun `scales are spelled with one letter per degree`() {
        for (key in MusicKey.ALL24) {
            val names = (0..6).map { key.spell(60 + key.tonic + key.defaultScale.offset(it)) }
            assertEquals("$key letters", 7, names.map { it[0] }.toSet().size)
        }
        val fSharp = MusicKey.parse("F#")
        assertEquals("E#5", fSharp.spell(spellPitch("F5")))
        assertEquals("F##4", MusicKey.parse("G#m").spell(67, ScaleType.HARMONIC_MINOR))
        assertEquals("Cb5", MusicKey.parse("Ebm").spell(71))
        assertEquals("B#3", spellWithLetter(60, 6))
    }

    private fun spellPitch(s: String) = app.keysagain.model.Pitch.parse(s)

    @Test fun `chord identification`() {
        assertEquals(Chord(0, ChordQuality.MAJOR), ChordIdentifier.identify(listOf(48, 64, 67, 72)))
        assertEquals(Chord(9, ChordQuality.MINOR, bass = 0), ChordIdentifier.identify(listOf(48, 57, 64)))
        assertEquals(Chord(7, ChordQuality.DOMINANT_7, bass = 11), ChordIdentifier.identify(listOf(59, 62, 65, 67)))
        assertEquals(Chord(7, ChordQuality.DOMINANT_7), ChordIdentifier.identify(listOf(43, 59, 65))) // no 5th
        assertEquals(ChordQuality.MAJOR_6, ChordIdentifier.identify(listOf(48, 52, 55, 57))!!.quality)
        assertEquals(ChordQuality.MINOR_7, ChordIdentifier.identify(listOf(45, 48, 52, 55))!!.quality)
        assertNull(ChordIdentifier.identify(listOf(60, 64)))
        assertEquals("F#m/A", Chord(6, ChordQuality.MINOR, 9).symbol(MusicKey.parse("D")))
    }

    @Test fun `roman numerals both ways`() {
        val c = MusicKey.C_MAJOR
        assertEquals(Chord(7, ChordQuality.DOMINANT_7), RomanNumerals.chord("V7", c))
        assertEquals(Chord(2, ChordQuality.MINOR, bass = 5), RomanNumerals.chord("ii6", c))
        assertEquals(Chord(0, ChordQuality.MAJOR, bass = 7), RomanNumerals.chord("I64", c))
        assertEquals(Chord(11, ChordQuality.DIMINISHED), RomanNumerals.chord("vii°", c))
        val am = MusicKey.A_MINOR
        assertEquals(Chord(4, ChordQuality.MAJOR), RomanNumerals.chord("V", am))
        assertEquals(Chord(7, ChordQuality.MAJOR), RomanNumerals.chord("VII", am))
        assertEquals(Chord(8, ChordQuality.DIMINISHED_7), RomanNumerals.chord("vii°7", am))
        assertEquals("V65", RomanNumerals.numeral(Chord(7, ChordQuality.DOMINANT_7, 11), c))
        assertEquals("vi", RomanNumerals.numeral(Chord(9, ChordQuality.MINOR), c))
        assertEquals("iv", RomanNumerals.numeral(Chord(2, ChordQuality.MINOR), am))
        for (key in MusicKey.ALL24) for (d in 0..6) {
            val numeral = RomanNumerals.diatonicNumeral(key, d)
            assertEquals("$key $numeral", numeral, RomanNumerals.numeral(RomanNumerals.chord(numeral, key), key))
        }
    }

    @Test fun `key finder recognises scales`() {
        val d = MusicKey.parse("D")
        val notes = (0..7).map { 62 + ScaleType.MAJOR.offset(it) } + listOf(62, 66, 69, 62, 69)
        assertEquals(d, KeyFinder.estimate(notes))
    }
}
