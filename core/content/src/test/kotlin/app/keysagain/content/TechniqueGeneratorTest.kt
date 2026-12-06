package app.keysagain.content

import app.keysagain.content.exercise.ContentExerciseGenerator
import app.keysagain.content.exercise.ExerciseRefs
import app.keysagain.content.theory.MusicKey
import app.keysagain.content.theory.ScaleType
import app.keysagain.model.ExerciseSpec
import app.keysagain.model.Hand
import app.keysagain.model.Pitch
import app.keysagain.model.Score
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TechniqueGeneratorTest {
    private val gen = ContentExerciseGenerator()

    private fun spec(generator: String, vararg params: Pair<String, Any>, seed: Long = 0): ExerciseSpec =
        ExerciseRefs.spec(generator, params.associate { it.first to it.second.toString() }, seed)

    private fun fingers(score: Score, hand: Hand) = score.notes.filter { it.hand == hand }.joinToString("") { it.finger.toString() }
    private fun pitches(score: Score, hand: Hand) = score.notes.filter { it.hand == hand }.map { it.pitch }

    @Test fun `standard two-octave scale fingerings`() {
        fun f(key: String, hand: Hand, mode: String = "major") = fingers(gen.generate(spec("scale", "key" to key, "mode" to mode, "hands" to if (hand == Hand.RIGHT) "right" else "left")), hand)
        // Ascending part (15 notes) of each run.
        assertEquals("123123412312345", f("C", Hand.RIGHT).take(15))
        assertEquals("543213214321321", f("C", Hand.LEFT).take(15))
        assertEquals("212312341231234", f("Bb", Hand.RIGHT).take(15))
        assertEquals("321432132143213", f("Bb", Hand.LEFT).take(15))
        assertEquals("123412312341234", f("F", Hand.RIGHT).take(15))
        assertEquals("234123123412312", f("F#", Hand.RIGHT).take(15))
        assertEquals("432132143213214", f("F#", Hand.LEFT).take(15))
        assertEquals("231234123123412", f("Db", Hand.RIGHT).take(15))
        assertEquals("432143213214321", f("B", Hand.LEFT).take(15))
        assertEquals("214321321432132", f("Ebm", Hand.LEFT, "harmonic").take(15))
        assertEquals("341231234123123", f("C#m", Hand.RIGHT, "harmonic").take(15))
        // Descending mirrors ascending.
        val c = f("C", Hand.RIGHT)
        assertEquals(c.take(15), c.drop(14).reversed())
    }

    @Test fun `every key and both hands - correct pitches, thumbs on white keys, valid crossings`() {
        for (key in MusicKey.ALL24) for (mode in if (key.isMajor) listOf("major") else listOf("harmonic", "natural")) {
            val type = when (mode) { "major" -> ScaleType.MAJOR; "natural" -> ScaleType.NATURAL_MINOR; else -> ScaleType.HARMONIC_MINOR }
            val pcs = key.scalePitchClasses(type).toSet()
            val score = gen.generate(spec("scale", "key" to key.code, "mode" to mode, "octaves" to 2, "hands" to "both"))
            ScoreAssertions.assertWellFormed(score)
            for (hand in Hand.entries) {
                val notes = score.notes.filter { it.hand == hand }
                assertEquals("$key $mode $hand note count", 29, notes.size)
                assertTrue("$key $mode $hand pitches in scale", notes.all { Math.floorMod(it.pitch, 12) in pcs })
                assertEquals("$key starts on tonic", key.tonic, Math.floorMod(notes.first().pitch, 12))
                assertEquals("$key two octaves", 24, notes.maxOf { it.pitch } - notes.minOf { it.pitch })
                assertTrue("$key $mode $hand thumb on white", notes.filter { it.finger == 1 }.none { Pitch.isBlack(it.pitch) })
                // Ascending: RH fingers go up by one or the thumb passes under after 3 or 4; LH goes down by one or 3/4 crosses over the thumb.
                val asc = notes.take(15).map { it.finger!! }
                for (i in 1..14) {
                    val (a, b) = asc[i - 1] to asc[i]
                    val ok = if (hand == Hand.RIGHT) b == a + 1 || (b == 1 && a in 3..4) || (i == 1 && a == 2 && b == 1)
                    else b == a - 1 || (a == 1 && b in 3..4)
                    assertTrue("$key $mode $hand crossing at $i: $asc", ok)
                }
                assertTrue("$key $hand spelled", notes.all { it.spelling != null && Pitch.parse(it.spelling!!) == it.pitch })
            }
        }
    }

    @Test fun `contrary, tenths and sixths`() {
        val contrary = gen.generate(spec("scale", "key" to "G", "motion" to "contrary", "octaves" to 1))
        val rh = pitches(contrary, Hand.RIGHT); val lh = pitches(contrary, Hand.LEFT)
        assertEquals(rh.first(), lh.first())
        for (i in 1..7) assertTrue("contrary at $i", rh[i] > rh[i - 1] && lh[i] < lh[i - 1])
        assertEquals(rh.first(), rh.last())
        assertTrue(rh.zip(lh).drop(1).dropLast(1).all { (r, l) -> r > l })
        val tenths = gen.generate(spec("scale", "key" to "C", "motion" to "thirds"))
        assertTrue(pitches(tenths, Hand.RIGHT).zip(pitches(tenths, Hand.LEFT)).all { (r, l) -> r - l in 15..16 })
        val sixths = gen.generate(spec("scale", "key" to "C", "motion" to "sixths"))
        assertTrue(pitches(sixths, Hand.RIGHT).zip(pitches(sixths, Hand.LEFT)).all { (r, l) -> r - l in 8..9 })
    }

    @Test fun `scales fit a 61-key keyboard`() {
        for (key in MusicKey.ALL24) {
            val s = gen.generate(spec("scale", "key" to key.code, "octaves" to 3, "hands" to "both"))
            assertTrue("$key in range", s.notes.all { it.pitch in 36..96 })
        }
    }

    @Test fun `arpeggios in all keys`() {
        for (key in MusicKey.ALL24) {
            val s = gen.generate(spec("arpeggio", "key" to key.code, "octaves" to 2, "hands" to "both"))
            ScoreAssertions.assertWellFormed(s)
            val third = if (key.isMajor) 4 else 3
            val pcs = setOf(key.tonic, (key.tonic + third) % 12, (key.tonic + 7) % 12)
            for (hand in Hand.entries) {
                val n = s.notes.filter { it.hand == hand }
                assertEquals(13, n.size)
                assertTrue("$key chord tones", n.all { Math.floorMod(it.pitch, 12) in pcs })
                val allBlack = pcs.all { Pitch.isBlack(60 + it) }
                if (!allBlack) assertFalse("$key $hand thumb on black", n.any { it.finger == 1 && Pitch.isBlack(it.pitch) })
            }
        }
        val c = gen.generate(spec("arpeggio", "key" to "C", "hands" to "both"))
        assertEquals("1231235", fingers(c, Hand.RIGHT).take(7))
        assertEquals("5421421", fingers(c, Hand.LEFT).take(7))
        val eb = gen.generate(spec("arpeggio", "key" to "Eb", "hands" to "right"))
        assertEquals("2124124", fingers(eb, Hand.RIGHT).take(7))
        val first = gen.generate(spec("arpeggio", "key" to "C", "inversion" to 1, "hands" to "both"))
        assertEquals("1241245", fingers(first, Hand.RIGHT).take(7))
        assertEquals(4, first.notes.first { it.hand == Hand.RIGHT }.pitch % 12)
        val dom = gen.generate(spec("arpeggio", "key" to "C", "chord" to "dominant_7", "hands" to "right"))
        assertEquals(setOf(7, 11, 2, 5), dom.notes.map { it.pitch % 12 }.toSet())
    }

    @Test fun `chromatic, five-finger and hanon`() {
        val chrom = gen.generate(spec("chromatic", "start" to "C", "octaves" to 1, "hands" to "right"))
        val p = pitches(chrom, Hand.RIGHT)
        assertEquals((60..72).toList() + (71 downTo 60).toList(), p)
        assertTrue(chrom.notes.all { (Pitch.isBlack(it.pitch) && it.finger == 3) || !Pitch.isBlack(it.pitch) })
        val ff = gen.generate(spec("fivefinger", "key" to "D", "hands" to "both"))
        assertEquals(listOf(62, 64, 66, 67, 69), pitches(ff, Hand.RIGHT).distinct().sorted())
        assertTrue(ff.notes.filter { it.hand == Hand.LEFT }.all { it.finger == 5 - (listOf(50, 52, 54, 55, 57).indexOf(it.pitch)) })
        val circle = gen.generate(spec("fivefinger", "key" to "C", "circle" to true, "hands" to "right"))
        assertEquals(12, circle.notes.filter { it.finger == 1 }.map { it.pitch % 12 }.toSet().size)
        val hanon = gen.generate(spec("hanon", "number" to 1, "hands" to "both"))
        ScoreAssertions.assertWellFormed(hanon)
        assertEquals(listOf(36, 40, 41, 43, 45, 43, 41, 40), pitches(hanon, Hand.LEFT).take(8))
        assertEquals("12345432", fingers(hanon, Hand.RIGHT).take(8))
        assertEquals(36, pitches(hanon, Hand.LEFT).last())
    }

    @Test fun `chord drills voice-lead and spell`() {
        val inv = gen.generate(spec("chord-inversions", "key" to "F", "hands" to "both"))
        ScoreAssertions.assertWellFormed(inv)
        val rhChords = inv.notes.filter { it.hand == Hand.RIGHT }.groupBy { it.startTick }.values.toList()
        assertEquals(7, rhChords.size)
        assertTrue(rhChords.all { c -> c.map { it.pitch % 12 }.toSet() == setOf(5, 9, 0) })
        assertEquals(listOf("135", "125", "135"), rhChords.take(3).map { c -> c.sortedBy { it.pitch }.joinToString("") { it.finger.toString() } })

        for (key in MusicKey.CIRCLE_MAJORS) {
            val prog = gen.generate(spec("chord-progression", "key" to key.code, "progression" to "I-IV-V-I"))
            val chords = prog.notes.filter { it.hand == Hand.RIGHT }.groupBy { it.startTick }.toSortedMap().values.map { c -> c.map { it.pitch }.sorted() }
            assertEquals(4, chords.size)
            for (i in 1 until chords.size) {
                val moved = chords[i].zip(chords[i - 1]).sumOf { (a, b) -> kotlin.math.abs(a - b) }
                assertTrue("$key smooth voice leading ($moved)", moved <= 6)
            }
            assertEquals(4, prog.chordSymbols.size)
        }
        val all = gen.generate(spec("chord-progression", "key" to "C", "progression" to "ii-V-I", "voicing" to "shell", "allKeys" to true))
        ScoreAssertions.assertWellFormed(all)
        assertEquals(36, all.chordSymbols.size)
        val alberti = gen.generate(spec("chord-progression", "key" to "C", "style" to "alberti", "beats" to 4))
        assertEquals(32, alberti.notes.count { it.hand == Hand.LEFT })
    }

    @Test fun `every generator id produces a well-formed, deterministic score`() {
        val samples = listOf(
            spec("scale", "key" to "E"), spec("arpeggio", "key" to "Bbm"), spec("chromatic"), spec("fivefinger", "pattern" to "thirds"),
            spec("hanon", "number" to 3, "key" to "G"), spec("chord-inversions", "key" to "D", "quality" to "dominant_7"),
            spec("chord-progression", "progression" to "12-bar-blues", "key" to "F"), spec("sightread", "level" to 5, seed = 9),
            spec("notereading", "clef" to "grand", "level" to 3, seed = 4), spec("rhythm", "level" to 6, seed = 2),
            spec("ear-interval", "level" to 3, seed = 1), spec("ear-chord", "level" to 5, seed = 1), spec("ear-progression", "level" to 4, seed = 1),
            spec("ear-melody", "level" to 5, seed = 1), spec("theory", "topic" to "cadences", "level" to 3, seed = 2),
            spec("backing", "style" to "jazz", "key" to "Bb"), spec("backing", "style" to "blues", "key" to "G"),
        )
        assertEquals(gen.generators, samples.map { it.generator }.toSet())
        for (s in samples) {
            val a = gen.generate(s)
            ScoreAssertions.assertWellFormed(a)
            assertEquals(s.id, a.id)
            assertEquals("${s.generator} deterministic", a, gen.generate(s))
        }
    }

    @Test fun `exercise refs round-trip`() {
        val s = spec("scale", "key" to "F#", "octaves" to 2, seed = 42)
        val ref = ExerciseRefs.format(s)
        assertEquals(s, ExerciseRefs.parse(ref))
        assertTrue(ref.startsWith("exercise:scale?"))
    }
}
