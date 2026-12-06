package app.keysagain.importer

import app.keysagain.importer.audio.SongFromAudio
import app.keysagain.importer.audio.TranscribedNote
import app.keysagain.importer.songs.SongRows
import app.keysagain.model.ArrangementLevel
import app.keysagain.model.Piece
import app.keysagain.model.ScoreSource
import app.keysagain.model.Song
import app.keysagain.model.WishlistStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SongsTest {
    @Test fun `skyline keeps the top line`() {
        val notes = listOf(
            TranscribedNote(48, 0.0, 2.0, 0.5f), // bass, below the floor
            TranscribedNote(64, 0.0, 1.0, 0.8f),
            TranscribedNote(60, 0.2, 0.9, 0.6f), // inner voice, dropped
            TranscribedNote(67, 0.5, 1.0, 0.8f), // higher: cuts the 64 short
        )
        val line = SongFromAudio.skyline(notes, polyphonic = true)
        assertEquals(listOf(64 to 0.5, 67 to 1.0), line.map { it.pitch to it.endSec })
    }

    @Test fun `quantise snaps to sixteenths and folds octaves`() {
        val spb = 0.5 // 120 bpm
        val notes = listOf(TranscribedNote(88, 0.01, 0.49, 1f), TranscribedNote(40, 0.52, 0.74, 1f))
        val q = SongFromAudio.quantise(notes, gridStartSec = 0.0, secPerBeat = spb, tpq = 480, shiftTicks = 480)
        assertEquals(listOf(76 to 480L, 52 + 12 to 960L), q.map { it.pitch to it.startTick })
        assertEquals(listOf(480L, 240L), q.map { it.durationTicks })
    }

    @Test fun `song rows join wishlist and arrangements`() {
        val full = Piece("p", "Song", source = ScoreSource.MIDI)
        val easy = Piece("p-easy", "Song (Easy)", source = ScoreSource.MIDI, arrangementLevel = ArrangementLevel.EASY, parentPieceId = "p")
        val songs = listOf(
            Song("t1", "Zebra", "A", WishlistStatus.WANT),
            Song("t2", "Apple", "B", WishlistStatus.LEARNING, linkedPieceId = "p-easy"),
        )
        val rows = SongRows.build(songs, listOf(full, easy))
        assertEquals(listOf("Apple", "Zebra"), rows.map { it.song.title })
        assertEquals("p", rows[0].piece!!.id)
        assertEquals(setOf(ArrangementLevel.FULL, ArrangementLevel.EASY), rows[0].arrangements.keys)
        assertNull(rows[1].piece)
    }
}
