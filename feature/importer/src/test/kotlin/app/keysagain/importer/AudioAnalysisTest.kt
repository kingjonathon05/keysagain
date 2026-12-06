package app.keysagain.importer

import app.keysagain.importer.audio.ChordRecognizer
import app.keysagain.importer.audio.ChromaExtractor
import app.keysagain.importer.audio.KeyEstimator
import app.keysagain.importer.audio.MelodyPitchTracker
import app.keysagain.importer.audio.Midi
import app.keysagain.importer.audio.Resampler
import app.keysagain.importer.audio.TempoEstimator
import app.keysagain.model.Mode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random

class AudioAnalysisTest {
    private val sr = 22050

    /** Piano-ish tone: fundamental plus decaying harmonics with an attack/decay envelope. */
    private fun tone(out: FloatArray, start: Int, len: Int, midi: Int, amp: Float = 0.2f) {
        val f = Midi.hz(midi.toDouble())
        for (i in 0 until len) {
            val j = start + i
            if (j >= out.size) break
            val env = minOf(1.0, i / 200.0) * Math.exp(-i / (sr * 1.5))
            var v = 0.0
            for (h in 1..5) v += sin(2 * PI * f * h * i / sr) / h
            out[j] += (amp * env * v).toFloat()
        }
    }

    private fun chordAudio(chords: List<IntArray>, secondsEach: Double): FloatArray {
        val n = (secondsEach * sr).toInt()
        val out = FloatArray(n * chords.size)
        chords.forEachIndexed { i, notes -> for (p in notes) tone(out, i * n, n, p, 0.12f) }
        return out
    }

    @Test fun `template matching names clean chroma`() {
        val r = ChordRecognizer()
        fun chroma(vararg pcs: Int) = FloatArray(12).also { v -> pcs.forEach { v[it] = 1f }; ChromaExtractor.normalise(v, 0) }
        fun best(v: FloatArray): String? {
            var b = 0
            for (s in 0 until 12 * r.qualities.size) if (r.similarity(v, 0, s) > r.similarity(v, 0, b)) b = s
            return r.stateChord(b)?.symbol
        }
        assertEquals("C", best(chroma(0, 4, 7)))
        assertEquals("A" + "m", best(chroma(9, 0, 4)))
        assertEquals("G7", best(chroma(7, 11, 2, 5)))
        assertEquals("D" + "m7", best(chroma(2, 5, 9, 0)))
        assertEquals("F" + "maj7", best(chroma(5, 9, 0, 4)))
    }

    @Test fun `viterbi smooths noisy chroma into the progression`() {
        val r = ChordRecognizer()
        val prog = listOf(intArrayOf(0, 4, 7), intArrayOf(9, 0, 4), intArrayOf(5, 9, 0), intArrayOf(7, 11, 2))
        val beatsEach = 4
        val n = prog.size * beatsEach
        val chroma = FloatArray(n * 12)
        val rnd = Random(3)
        for (t in 0 until n) {
            for (pc in 0 until 12) chroma[t * 12 + pc] = rnd.nextFloat() * 0.35f
            for (pc in prog[t / beatsEach]) chroma[t * 12 + pc] += 1f
            ChromaExtractor.normalise(chroma, t * 12)
        }
        // One beat where a passing D-major sound outweighs the C chord must not flip the chord.
        for (pc in 0 until 12) chroma[1 * 12 + pc] = 0f
        for (pc in intArrayOf(0, 4, 7)) chroma[1 * 12 + pc] = 0.7f
        for (pc in intArrayOf(2, 6, 9)) chroma[1 * 12 + pc] = 1f
        ChromaExtractor.normalise(chroma, 12)
        val states = r.decode(chroma, FloatArray(n) { 1f })
        val names = states.map { r.stateChord(it)?.symbol }
        assertEquals(List(4) { "C" } + List(4) { "Am" } + List(4) { "F" } + List(4) { "G" }, names)
    }

    @Test fun `silence decodes as no chord`() {
        val r = ChordRecognizer()
        val energy = floatArrayOf(1f, 1f, 0f, 0f, 1f)
        val chroma = FloatArray(5 * 12)
        for (t in listOf(0, 1, 4)) { chroma[t * 12] = 1f; chroma[t * 12 + 4] = 1f; chroma[t * 12 + 7] = 1f; ChromaExtractor.normalise(chroma, t * 12) }
        val states = r.decode(chroma, energy)
        assertEquals(r.noChordState, states[2]); assertEquals(r.noChordState, states[3])
        assertEquals("C", r.stateChord(states[0])?.symbol)
    }

    @Test fun `chords are recognised from synthesised audio`() {
        val prog = listOf(intArrayOf(48, 60, 64, 67), intArrayOf(45, 60, 64, 69), intArrayOf(41, 60, 65, 69), intArrayOf(43, 59, 62, 67))
        val audio = chordAudio(prog, 2.0)
        val chroma = ChromaExtractor(sr).extract(audio)
        val segFrames = (2.0 / chroma.hopSeconds).toInt()
        val bounds = IntArray(prog.size + 1) { minOf(it * segFrames, chroma.frames) }
        val (seg, energy) = ChromaExtractor.segment(chroma, bounds)
        val r = ChordRecognizer()
        val names = r.decode(seg, energy).map { r.stateChord(it)?.symbol }
        assertEquals(listOf("C", "Am", "F", "G"), names)
    }

    @Test fun `key estimation`() {
        val cMajor = DoubleArray(12).also { for (pc in intArrayOf(0, 2, 4, 5, 7, 9, 11)) it[pc] = 1.0; it[0] = 2.0; it[7] = 1.5; it[4] = 1.3 }
        val k = KeyEstimator.estimate(cMajor)!!
        assertEquals(0, k.tonic); assertEquals(Mode.MAJOR, k.mode); assertEquals(0, k.fifths)
        assertEquals(-3, KeyEstimator.parseKey("Cm")!!.fifths)
        assertEquals(3, KeyEstimator.parseKey("F# minor")!!.fifths)
        assertEquals(-2, KeyEstimator.parseKey("Bb")!!.fifths)
    }

    @Test fun `tempo from a click track`() {
        for (bpm in listOf(90.0, 120.0)) {
            val secs = 12
            val audio = FloatArray(sr * secs)
            val period = 60.0 / bpm
            var t = 0.25
            while (t < secs - 0.1) {
                val s = (t * sr).toInt()
                for (i in 0 until 600) if (s + i < audio.size) audio[s + i] += (sin(2 * PI * 1000 * i / sr) * Math.exp(-i / 120.0)).toFloat()
                t += period
            }
            val est = TempoEstimator(sr).estimate(audio)!!
            assertEquals(bpm, est.bpm, bpm * 0.03)
            val phase = (est.firstBeatSec - 0.25).mod(period)
            assertTrue("phase off by $phase", phase < 0.05 || period - phase < 0.05)
        }
    }

    @Test fun `melody tracker finds a three-note tune`() {
        val audio = FloatArray(sr * 2)
        val notes = listOf(60, 64, 67)
        notes.forEachIndexed { i, p -> tone(audio, (i * 0.6 * sr).toInt() + 2000, (0.5 * sr).toInt(), p) }
        val found = MelodyPitchTracker().track(audio)
        assertEquals(notes, found.map { it.pitch })
        found.forEachIndexed { i, n -> assertEquals(i * 0.6 + 2000.0 / sr, n.startSec, 0.06) }
    }

    @Test fun `resampler halves the rate and keeps a sine`() {
        val src = 44100
        val input = FloatArray(src) { sin(2 * PI * 1000 * it / src).toFloat() * 0.5f }
        val out = Resampler.resample(input, src, 22050)
        assertEquals(22050.0, out.size.toDouble(), 64.0)
        // Zero crossings ~ 2000 per second, amplitude preserved in the steady part.
        var crossings = 0
        for (i in 1000 until 21000) if ((out[i - 1] < 0) != (out[i] < 0)) crossings++
        assertEquals(2000.0 * 20000 / 22050, crossings.toDouble(), 8.0)
        val peak = (1000 until 21000).maxOf { abs(out[it]) }
        assertEquals(0.5, peak.toDouble(), 0.05)
        // Content above the new Nyquist is removed.
        val high = FloatArray(src) { sin(2 * PI * 15000 * it / src).toFloat() }
        val hOut = Resampler.resample(high, src, 22050)
        assertTrue((1000 until 21000).maxOf { abs(hOut[it]) } < 0.05f)
    }
}
