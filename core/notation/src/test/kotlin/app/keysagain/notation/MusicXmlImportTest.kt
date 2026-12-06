package app.keysagain.notation

import app.keysagain.model.Hand
import app.keysagain.model.Mode
import app.keysagain.model.ScoreSource
import app.keysagain.model.TimeSignature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class MusicXmlImportTest {

    @Test
    fun `grand staff with chords, backup, harmony, dynamics and fingering`() {
        val s = Fixtures.load("grand_staff_chords.musicxml")
        assertEquals("Chords and Backup", s.title)
        assertEquals("Test Composer", s.composer)
        assertEquals(ScoreSource.MUSICXML, s.source)
        assertNotNull(s.musicXml)
        assertEquals(480, s.ticksPerQuarter)
        assertEquals(2, s.measures.size)
        assertEquals(listOf(0L, 1920L), s.measures.map { it.startTick })
        assertTrue(s.measures.all { it.lengthTicks == 1920L && it.timeSignature == TimeSignature(4, 4) })

        val rh = s.notes.filter { it.hand == Hand.RIGHT }
        val lh = s.notes.filter { it.hand == Hand.LEFT }
        assertEquals(listOf(72, 76, 79, 74, 78, 76), rh.map { it.pitch })
        assertEquals(listOf(0L, 0L, 0L, 480L, 720L, 1920L), rh.map { it.startTick })
        assertEquals(listOf(480L, 480L, 480L, 240L, 240L, 1920L), rh.map { it.durationTicks })
        assertEquals(listOf(48, 43, 48), lh.map { it.pitch })
        assertEquals(listOf(0L, 960L, 2880L), lh.map { it.startTick })
        assertTrue(lh.all { it.staff == 2 })
        assertEquals("F#5", rh.first { it.pitch == 78 }.spelling)

        // fingering on the chord's C and E only
        assertEquals(1, rh.first { it.pitch == 72 }.finger)
        assertEquals(3, rh.first { it.pitch == 76 && it.startTick == 0L }.finger)
        assertNull(rh.first { it.pitch == 79 }.finger)

        // ids are 0..n-1 in (start, pitch) order
        assertEquals(s.notes.indices.toList(), s.notes.map { it.id })
        assertEquals(s.notes.sortedWith(compareBy({ it.startTick }, { it.pitch })), s.notes)

        assertEquals(90.0, s.tempoMap.bpmAt(0), 1e-9)
        assertEquals(listOf("C", "G7/B"), s.chordSymbols.map { it.symbol })
        assertEquals(listOf(0L, 960L), s.chordSymbols.map { it.tick })
        assertEquals("mf", s.dynamics.single().mark)
        assertTrue(s.notes.all { it.velocity == 80 })
        assertEquals(listOf(0, 0, 0, 0, 0, 0, 0, 1, 1), s.notes.map { it.measureIndex })
    }

    @Test
    fun `ties pickups key time divisions and tempo changes`() {
        val s = Fixtures.load("ties_and_changes.musicxml")
        assertEquals("Ties and Changes", s.title)
        assertEquals(listOf(0, 1, 2), s.measures.map { it.number })
        assertEquals(listOf(480L, 1440L, 1440L), s.measures.map { it.lengthTicks })
        assertEquals(TimeSignature(6, 8), s.measures[2].timeSignature)
        assertEquals(listOf(0L to 2, 1920L to -3), s.keySignatures.map { it.tick to it.fifths })
        assertEquals(Mode.MINOR, s.keySignatures.last().mode)
        assertEquals(72.0, s.tempoMap.bpmAt(2000), 1e-9)
        assertEquals("cresc.", s.dynamics.single().mark)
        assertEquals(1920L, s.dynamics.single().tick)

        // the grace note is dropped; the tied F# continues across the barline
        assertEquals(listOf(69, 74, 78, 78, 75, 72, 72), s.notes.map { it.pitch })
        val tied = s.notes.filter { it.pitch == 78 }
        assertFalse(tied[0].tiedFromPrevious)
        assertTrue(tied[1].tiedFromPrevious)
        assertEquals(1920L, tied[1].startTick)
        assertEquals(240L, tied[1].durationTicks)
        assertEquals(720L, s.notes.last().durationTicks)
        assertEquals("Eb5", s.notes.first { it.pitch == 75 }.spelling)
        assertTrue(s.notes.all { it.hand == Hand.RIGHT })
    }

    @Test
    fun `two single-staff parts become right and left hands, with divisions per part`() {
        val s = Fixtures.load("two_parts.musicxml")
        assertEquals(960L, s.measures.single().lengthTicks)
        val rh = s.notes.filter { it.hand == Hand.RIGHT }
        val lh = s.notes.filter { it.hand == Hand.LEFT }
        assertEquals(listOf(64 to 0L, 67 to 480L), rh.map { it.pitch to it.startTick })
        assertEquals(listOf(48 to 0L, 50 to 160L, 52 to 320L), lh.map { it.pitch to it.startTick })
        assertTrue(lh.all { it.durationTicks == 160L && it.staff == 2 })
    }

    @Test
    fun `voices on one staff and forward elements`() {
        val s = Fixtures.load("voices.musicxml")
        val rh = s.notes.filter { it.hand == Hand.RIGHT }
        assertEquals(listOf(62, 67, 69, 71, 72), rh.map { it.pitch })
        assertEquals(2, rh.first { it.pitch == 62 }.voice)
        assertEquals(1920L, rh.first { it.pitch == 62 }.durationTicks)
        assertEquals(listOf(43, 48), s.notes.filter { it.hand == Hand.LEFT }.map { it.pitch })
        // p is at beat 3 (after a backup of 8 sixteenths); earlier notes carry no velocity
        assertEquals(960L, s.dynamics.single().tick)
        assertNull(rh.first { it.pitch == 67 }.velocity)
        assertEquals(49, rh.first { it.pitch == 71 }.velocity)
    }

    @Test
    fun `mxl container is unpacked via META-INF container`() {
        val xml = Fixtures.text("grand_staff_chords.musicxml")
        val bytes = ByteArrayOutputStream().also { bos ->
            ZipOutputStream(bos).use { z ->
                z.putNextEntry(ZipEntry("META-INF/container.xml"))
                z.write(
                    """<?xml version="1.0" encoding="UTF-8"?>
                    <container><rootfiles><rootfile full-path="score/main.xml" media-type="application/vnd.recordare.musicxml+xml"/></rootfiles></container>""".toByteArray(),
                )
                z.closeEntry()
                z.putNextEntry(ZipEntry("score/decoy.xml"))
                z.write("<nothing/>".toByteArray())
                z.closeEntry()
                z.putNextEntry(ZipEntry("score/main.xml"))
                z.write(xml.toByteArray())
                z.closeEntry()
            }
        }.toByteArray()
        val s = ScoreImport.fromMxl(bytes, "mxl")
        assertEquals("Chords and Backup", s.title)
        assertEquals(9, s.notes.size)
        // Uncompressed bytes are accepted too, and UTF-8 BOMs are tolerated.
        val plain = ScoreImport.fromMxl(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + xml.toByteArray(), "plain")
        assertEquals(9, plain.notes.size)
    }

    @Test
    fun `timewise scores are read`() {
        val xml = """<?xml version="1.0"?>
            <score-timewise version="3.1">
              <part-list><score-part id="P1"><part-name>Piano</part-name></score-part></part-list>
              <measure number="1">
                <part id="P1">
                  <attributes><divisions>1</divisions><time><beats>2</beats><beat-type>4</beat-type></time></attributes>
                  <note><pitch><step>C</step><octave>4</octave></pitch><duration>2</duration></note>
                </part>
              </measure>
              <measure number="2">
                <part id="P1"><note><pitch><step>D</step><octave>4</octave></pitch><duration>2</duration></note></part>
              </measure>
            </score-timewise>"""
        val s = ScoreImport.fromMusicXml(xml, "tw")
        assertEquals(listOf(60 to 0L, 62 to 960L), s.notes.map { it.pitch to it.startTick })
    }

    @Test(expected = IllegalArgumentException::class)
    fun `non musicxml is rejected`() {
        ScoreImport.fromMusicXml("<html><body/></html>", "x")
    }
}
