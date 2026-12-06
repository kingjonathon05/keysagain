package app.keysagain.importer

import app.keysagain.importer.audio.BasicPitchNotes
import app.keysagain.importer.audio.BasicPitchNotes.N_PITCHES
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BasicPitchNotesTest {
    private fun grid(frames: Int) = FloatArray(frames * N_PITCHES)
    private fun FloatArray.set(t: Int, midi: Int, v: Float) { this[t * N_PITCHES + midi - BasicPitchNotes.MIDI_OFFSET] = v }

    @Test fun `onset plus sustained frames make a note`() {
        val n = 200
        val frames = grid(n); val onsets = grid(n)
        for (t in 20 until 80) frames.set(t, 60, 0.8f)
        onsets.set(20, 60, 0.9f); onsets.set(19, 60, 0.3f); onsets.set(21, 60, 0.4f)
        val notes = BasicPitchNotes.toNotes(frames, onsets, n, inferOnsets = false, melodiaTrick = false)
        assertEquals(1, notes.size)
        val note = notes.single()
        assertEquals(60, note.pitch)
        assertEquals(BasicPitchNotes.frameToSeconds(20), note.startSec, 1e-9)
        assertEquals(BasicPitchNotes.frameToSeconds(80), note.endSec, 1e-9)
        assertEquals(0.8f, note.amplitude, 1e-4f)
    }

    @Test fun `short blips are dropped and gaps within tolerance are bridged`() {
        val n = 200
        val frames = grid(n); val onsets = grid(n)
        for (t in 10 until 15) frames.set(t, 64, 0.9f) // too short
        onsets.set(10, 64, 0.9f)
        for (t in 50 until 70) frames.set(t, 67, 0.7f)
        for (t in 75 until 100) frames.set(t, 67, 0.7f) // 5-frame gap < tolerance 11
        onsets.set(50, 67, 0.95f)
        val notes = BasicPitchNotes.toNotes(frames, onsets, n, inferOnsets = false, melodiaTrick = false)
        assertEquals(listOf(67), notes.map { it.pitch })
        assertEquals(BasicPitchNotes.frameToSeconds(100), notes.single().endSec, 1e-9)
    }

    @Test fun `melodia trick recovers notes without onsets`() {
        val n = 120
        val frames = grid(n); val onsets = grid(n)
        for (t in 30 until 70) frames.set(t, 72, 0.6f)
        val without = BasicPitchNotes.toNotes(frames, onsets, n, inferOnsets = false, melodiaTrick = false)
        assertTrue(without.isEmpty())
        val with = BasicPitchNotes.toNotes(frames, onsets, n, inferOnsets = false, melodiaTrick = true)
        assertEquals(listOf(72), with.map { it.pitch })
    }

    @Test fun `windowing covers the whole signal`() {
        val samples = 22050 * 10
        val windows = BasicPitchNotes.windowCount(samples)
        val kept = windows * BasicPitchNotes.KEPT_PER_WINDOW
        assertTrue(kept >= BasicPitchNotes.outputFrames(samples))
        val audio = FloatArray(samples) { 1f }
        val w = FloatArray(BasicPitchNotes.AUDIO_N_SAMPLES)
        BasicPitchNotes.fillWindow(audio, 0, w)
        // First window starts with half an overlap of zero padding.
        assertEquals(0f, w[BasicPitchNotes.OVERLAP_LEN / 2 - 1], 0f)
        assertEquals(1f, w[BasicPitchNotes.OVERLAP_LEN / 2], 0f)
    }
}
