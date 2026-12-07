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
    fun `free text naming the artist scores like title plus artist`() {
        // "let it be beatles" typed in the search box, the listing has title and artist apart.
        val endsWithArtist = MatchScorer.textScore("let it be beatles", null, "Let it Be Beatles", "Beatles", null)
        assertEquals(60, endsWithArtist.total)
        val startsWithArtist = MatchScorer.textScore("ed sheeran shape of you", null, "Shape of You Ed Sheeran", "Ed Sheeran", null)
        assertEquals(60, startsWithArtist.total)
        // Composer initials on Mutopia: still a clear match.
        val mutopia = MatchScorer.textScore("fur elise beethoven", null, "Für Elise (for Piano) L. V. Beethoven", "L. V. Beethoven", null)
        assertTrue("$mutopia", mutopia.total >= 48)
        // The same title by someone else stays well below.
        val other = MatchScorer.textScore("let it be beatles", null, "Let It Be Me Everly Brothers", "Everly Brothers", null)
        assertTrue("$other", other.total < endsWithArtist.total - 15)
        assertEquals("let it be" to "beatles", TextMatch.splitTitleArtist("Let It Be Beatles", "The Beatles"))
        assertEquals("shape of you" to "ed sheeran", TextMatch.splitTitleArtist("Ed Sheeran - Shape of You", "Ed Sheeran"))
        assertEquals(null, TextMatch.splitTitleArtist("Clocks", "Coldplay"))
        // Short words never count as artist words ("all of me" by "Me First").
        assertEquals(null, TextMatch.splitTitleArtist("all of me", "Me First"))
    }

    @Test
    fun `glued file names are split into the query's words`() {
        assertEquals(listOf("let", "it", "be"), TextMatch.unglue("letitbe", setOf("let", "it", "be", "beatles")))
        assertEquals(listOf("beatles", "let", "it", "be"), TextMatch.unglue("beatlesletitbe", setOf("let", "it", "be", "beatles")))
        assertEquals(listOf("let", "it", "be", "2"), TextMatch.unglue("letitbe2", setOf("let", "it", "be")))
        assertEquals(listOf("getback"), TextMatch.unglue("getback", setOf("let", "it", "be")))
        // midis101-style names: "Beatlesletitbe", "Beatles Letitbe".
        val glued = MatchScorer.textScore("Let It Be", "The Beatles", "Beatlesletitbe", null, "beatlesletitbe")
        assertEquals(40, glued.title)
        assertTrue("$glued", glued.artist >= 17)
        val freeGlued = MatchScorer.textScore("let it be beatles", null, "Beatles Letitbe", null, "beatles letitbe")
        assertTrue("$freeGlued", freeGlued.total >= 48)
        val album = MatchScorer.textScore("Let It Be", "The Beatles", "Beatles Letitbe Acrosstheuniverse", null, null)
        assertTrue("$album", album.title < glued.title)
    }

    @Test
    fun `a game's name doesn't make a different song match`() {
        // Seen live on VGMusic: "Clocks" matched "Clock Tower - Don't Cry, Jennifer" with 39 of 40 title points.
        val b = MatchScorer.textScore("Clocks", "Coldplay", "Don't Cry, Jennifer Clock Tower", "Clock Tower", null)
        assertTrue("$b", b.title < 16)
        val zelda = MatchScorer.textScore("zeldas lullaby", null, "Zelda's Lullaby The Legend of Zelda: Ocarina of Time", "The Legend of Zelda: Ocarina of Time", null)
        assertEquals(60, zelda.total)
    }

    @Test
    fun `search box text`() {
        assertEquals("Dont Stop Believin", TextMatch.siteQuery("Don't Stop Believin'"))
        assertEquals("Fur Elise", TextMatch.siteQuery("Für Elise"))
        assertEquals("Gymnopedie No. 1", TextMatch.siteQuery("Gymnopédie No. 1"))
        assertEquals("Queen Bohemian Rhapsody", TextMatch.siteQuery("Queen - Bohemian Rhapsody"))
        assertEquals("Clocks", TextMatch.siteQuery("Clocks - Remastered 2008"))
        assertEquals("Rock & Roll", TextMatch.siteQuery("Rock & Roll!"))
        assertEquals("Spider-Man", TextMatch.siteQuery("Spider-Man"))
    }

    @Test
    fun `jaro winkler and levenshtein`() {
        assertEquals(0.961, TextMatch.jaroWinkler("martha", "marhta"), 0.001)
        assertEquals(3, TextMatch.levenshtein("kitten", "sitting"))
        assertEquals(1.0, TextMatch.levenshteinRatio("", ""), 0.0)
    }
}
