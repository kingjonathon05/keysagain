package app.keysagain.importer

import app.keysagain.importer.audio.MelodyPitchTracker
import app.keysagain.importer.audio.Midi
import app.keysagain.importer.audio.SongFromAudio
import app.keysagain.model.Hand
import app.keysagain.model.ScoreSource
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class SongFromAudioTest {
    private val sr = 22050

    private fun tone(out: FloatArray, start: Int, len: Int, midi: Int, amp: Double) {
        val f = Midi.hz(midi.toDouble())
        for (i in 0 until len) {
            val j = start + i
            if (j >= out.size) break
            val env = minOf(1.0, i / 100.0) * Math.exp(-i / (sr * 0.6))
            var v = 0.0
            for (h in 1..4) v += sin(2 * PI * f * h * i / sr) / h
            out[j] += (amp * env * v).toFloat()
        }
    }

    @Test fun `synthetic song becomes a lead sheet with the right chords and tempo`() = runBlocking {
        val bpm = 120.0
        val beat = (60.0 / bpm * sr).toInt()
        val chords = listOf(intArrayOf(48, 55, 64), intArrayOf(45, 52, 60), intArrayOf(41, 48, 57), intArrayOf(43, 50, 59))
        val melody = listOf(72, 76, 79, 76, 72, 76, 81, 76, 72, 77, 81, 77, 74, 79, 83, 79)
        val bars = 8 // progression twice
        val audio = FloatArray(beat * 4 * bars + sr)
        for (bar in 0 until bars) {
            val c = chords[bar % 4]
            for (b in 0 until 4) {
                val start = (bar * 4 + b) * beat
                for (p in c) tone(audio, start, beat, p, 0.08)
                tone(audio, start, beat, melody[(bar % 4) * 4 + b], 0.15)
            }
        }
        val result = SongFromAudio(MelodyPitchTracker()).build(audio, "song", "Synth song")
        assertEquals(ScoreSource.AUDIO_TRANSCRIPTION, result.score.source)
        assertEquals(bpm, result.bpm, 3.0)
        val symbols = result.score.chordSymbols.map { it.symbol }.filter { it != "N.C." }
        // Allow one extra/missed symbol at the edges, but the core progression must be there in order.
        val core = symbols.windowed(4).any { it == listOf("C", "Am", "F", "G") }
        assertTrue("chords were $symbols", core)
        val rh = result.score.notes.filter { it.hand == Hand.RIGHT }
        assertTrue("melody notes ${rh.size}", rh.size >= melody.size)
        assertTrue(rh.all { it.pitch in 55..84 })
        assertTrue(result.score.notes.any { it.hand == Hand.LEFT })
        assertEquals(0, result.score.keySignatures.first().fifths)
    }
}
