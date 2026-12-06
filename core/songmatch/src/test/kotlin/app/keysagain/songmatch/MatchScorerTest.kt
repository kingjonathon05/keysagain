package app.keysagain.songmatch

import app.keysagain.model.NotesSource
import app.keysagain.songmatch.SynthMidi.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MatchScorerTest {
    private val pianoFile = MidiAnalyzer.analyze(SynthMidi.bytes(listOf(Track(0, SynthMidi.melody(400), program = 0), Track(1, SynthMidi.chords(400, 48), program = 0))))
    private val bandFile = MidiAnalyzer.analyze(
        SynthMidi.bytes(listOf(Track(0, SynthMidi.melody(400), program = 73), Track(1, SynthMidi.chords(400), program = 48), Track(9, SynthMidi.drums(400)))),
    )

    @Test
    fun `normalisation strips the extras`() {
        assertEquals("clocks", MatchScorer.normalizeTitle("Clocks - Remastered 2008"))
        assertEquals("song", MatchScorer.normalizeTitle("Song (feat. Somebody)"))
        assertEquals("song", MatchScorer.normalizeTitle("Song feat. Somebody"))
        assertEquals("scientist", MatchScorer.normalizeTitle("The Scientist"))
        assertEquals("yellow", MatchScorer.normalizeTitle("Yellow - Live in Buenos Aires"))
        assertEquals("dont stop me now", MatchScorer.normalizeTitle("Don't Stop Me Now [2011 Mix]"))
        assertEquals("gymnopedie no 1", MatchScorer.normalizeTitle("Gymnopédie No. 1"))
        assertEquals("rock and roll", MatchScorer.normalizeTitle("Rock & Roll"))
        assertEquals("coldplay clocks", MatchScorer.normalizeTitle("coldplay-clocks.mid"))
        assertEquals("stay with me", MatchScorer.normalizeTitle("Stay With Me"))
    }

    @Test
    fun `exact match with artist and length scores high`() {
        val b = MatchScorer.score("Clocks - Remastered 2008", "Coldplay", 200_000, "Clocks", "Coldplay", "Clocks.mid", pianoFile, NotesSource.FREEMIDI, 8)
        assertEquals(40, b.title); assertEquals(20, b.artist); assertEquals(15, b.length); assertEquals(15, b.piano); assertEquals(8, b.source)
        assertEquals(98, b.total)
    }

    @Test
    fun `artist found in a file name`() {
        val b = MatchScorer.score("Clocks", "Coldplay", null, "coldplay-clocks.mid", null, "coldplay-clocks.mid", pianoFile, NotesSource.BITMIDI, 9)
        assertEquals(40, b.title)
        assertEquals(20, b.artist)
        val glued = MatchScorer.score("Wish You Were Here", "Pink Floyd", null, "pinkfloyd_wishyouwerehere.mid", null, null, pianoFile, NotesSource.BITMIDI, 9)
        assertTrue("${glued.artist}", glued.artist >= 17)
    }

    @Test
    fun `different song or artist scores low`() {
        val wrongSong = MatchScorer.score("Clocks", "Coldplay", 300_000, "The Scientist", "Coldplay", null, pianoFile, NotesSource.FREEMIDI, 8)
        assertTrue("${wrongSong.title}", wrongSong.title < 20)
        assertTrue(wrongSong.total < 85)
        val wrongArtist = MatchScorer.score("Yesterday", "The Beatles", null, "Yesterday", "Boyz 2 Men", null, pianoFile, NotesSource.MIDIWORLD, 8)
        assertTrue("${wrongArtist.artist}", wrongArtist.artist <= 6)
        val partial = MatchScorer.score("Yesterday", "The Beatles", null, "Only Yesterday", "The Carpenters", null, pianoFile, NotesSource.MIDIWORLD, 8)
        val exact = MatchScorer.score("Yesterday", "The Beatles", null, "Yesterday", "The Beatles", null, pianoFile, NotesSource.MIDIWORLD, 8)
        assertTrue(partial.title < exact.title)
        assertTrue(exact.total >= 85)
    }

    @Test
    fun `a different piece with a similar name stays under the auto-save threshold`() {
        // Seen live on Mutopia: "Minuet in G" by Bach matched "Minuet in A minor".
        val b = MatchScorer.score("Minuet in G", "Bach", null, "Minuet in A minor (for Piano)", "J. S. Bach", null, pianoFile, NotesSource.MUTOPIA, 10)
        assertTrue("${b.total}", b.total < 85)
    }

    @Test
    fun `typos still match`() {
        val b = MatchScorer.score("Bohemian Rhapsody", "Queen", null, "Bohemian Rapsody", "Queen", null, pianoFile, NotesSource.FREEMIDI, 8)
        assertTrue("${b.title}", b.title >= 34)
    }

    @Test
    fun `length scoring and the unknown-length rule`() {
        assertEquals(15, MatchScorer.lengthPoints(200_000, 210_000))
        assertEquals(0, MatchScorer.lengthPoints(200_000, 60_000))
        assertEquals(8, MatchScorer.lengthPoints(200_000, 130_000)) // 35 % off
        val known = MatchScorer.score("Clocks", "Coldplay", 200_000, "Clocks", "Coldplay", null, pianoFile, NotesSource.FREEMIDI, 8)
        val unknown = MatchScorer.score("Clocks", "Coldplay", null, "Clocks", "Coldplay", null, pianoFile, NotesSource.FREEMIDI, 8)
        // Unknown length takes the known parts' share: (40+20+15+8)/85 * 15 = 14.6 -> 15.
        assertEquals(15, unknown.length)
        assertEquals(known.total, unknown.total)
        // No artist given: artist part follows the title share.
        val noArtist = MatchScorer.score("Clocks", null, null, "Clocks", null, null, pianoFile, NotesSource.FREEMIDI, 8)
        assertEquals(20, noArtist.artist)
    }

    @Test
    fun `piano-friendly and source parts`() {
        assertEquals(15, MatchScorer.pianoPoints(pianoFile))
        assertEquals(10, MatchScorer.pianoPoints(bandFile))
        assertEquals(10, MatchScorer.score("x", null, null, "x", null, null, pianoFile, NotesSource.MUTOPIA, 14).source)
        assertEquals(0, MatchScorer.score("x", null, null, "x", null, null, pianoFile, NotesSource.MUTOPIA, -3).source)
    }

    @Test
    fun `jaro winkler and levenshtein`() {
        assertEquals(0.961, TextMatch.jaroWinkler("martha", "marhta"), 0.001)
        assertEquals(3, TextMatch.levenshtein("kitten", "sitting"))
        assertEquals(1.0, TextMatch.levenshteinRatio("", ""), 0.0)
    }
}
