package app.keysagain.midi

import app.keysagain.midi.mic.DetectedNoteSink
import app.keysagain.midi.mic.MonophonicNoteTracker
import app.keysagain.midi.mic.PolyphonicNoteTracker
import app.keysagain.midi.mic.StreamResampler
import app.keysagain.midi.mic.YinPitchDetector
import app.keysagain.midi.mic.velocityFromDb
import app.keysagain.model.Pitch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

private const val SR = 22050

private fun sine(freq: Double, samples: Int, amp: Double = 0.5, sr: Int = SR, phase: Double = 0.0) =
    FloatArray(samples) { (amp * sin(2 * PI * freq * it / sr + phase)).toFloat() }

/** A piano-ish tone: harmonics with falling amplitude and a decay. */
private fun pianoTone(freq: Double, samples: Int, amp: Double = 0.4): FloatArray = FloatArray(samples) { i ->
    val t = i.toDouble() / SR
    var s = 0.0
    for (k in 1..6) s += sin(2 * PI * freq * k * t) / (k * k)
    (amp * s * exp(-t * 1.5)).toFloat()
}

class YinPitchDetectorTest {
    private fun detect(signal: FloatArray): YinPitchDetector {
        val yin = YinPitchDetector(SR)
        yin.process(signal, 0)
        return yin
    }

    @Test fun detectsSinesAcrossThePianoRange() {
        // E2 (bass), A3, A4, C6, A7 (near the top of the piano).
        for (note in listOf(40, 57, 69, 84, 105)) {
            val f = Pitch.frequency(note)
            val yin = detect(sine(f, YinPitchDetector(SR).bufferSize))
            assertTrue("note $note voiced", yin.pitchHz > 0)
            val cents = 1200 * Math.log(yin.pitchHz / f) / Math.log(2.0)
            assertTrue("note $note off by $cents cents", abs(cents) < 15)
            assertEquals(note, YinPitchDetector.midiFromHz(yin.pitchHz).roundToInt())
            assertTrue(yin.clarity > 0.9)
        }
    }

    @Test fun detectsFundamentalOfHarmonicTone() {
        val f = Pitch.frequency(48)  // C3, strong harmonics
        val yin = detect(pianoTone(f, YinPitchDetector(SR).bufferSize))
        assertEquals(48, YinPitchDetector.midiFromHz(yin.pitchHz).roundToInt())
    }

    @Test fun noiseAndSilenceAreUnvoiced() {
        val n = YinPitchDetector(SR).bufferSize
        val rnd = Random(1)
        val noise = FloatArray(n) { (rnd.nextDouble() * 2 - 1).toFloat() * 0.3f }
        val yin = detect(noise)
        assertTrue(yin.pitchHz < 0 || yin.clarity < 0.8)
        val silent = detect(FloatArray(n))
        assertTrue(silent.pitchHz < 0)
        assertTrue(silent.rmsDb < -100)
    }

    @Test fun levelIsMeasured() {
        val yin = detect(sine(440.0, YinPitchDetector(SR).bufferSize, amp = 0.5))
        // RMS of a 0.5 sine = 0.354 -> -9 dBFS
        assertEquals(-9.03, yin.rmsDb, 0.3)
        assertTrue(velocityFromDb(yin.rmsDb) > 100)
        assertEquals(8, velocityFromDb(-80.0))
    }
}

class StreamResamplerTest {
    @Test fun downsampled48kSineKeepsItsPitch() {
        val r = StreamResampler(48000, SR)
        val input = sine(440.0, 48000, sr = 48000)
        val out = FloatArray(30000)
        var produced = 0
        val chunk = FloatArray(480)
        val buf = FloatArray(400)
        for (start in 0 until input.size step 480) {
            System.arraycopy(input, start, chunk, 0, 480)
            val n = r.process(chunk, 480, buf)
            System.arraycopy(buf, 0, out, produced, n)
            produced += n
        }
        assertEquals(SR.toDouble(), produced.toDouble(), 3.0)
        val yin = YinPitchDetector(SR)
        yin.process(out, 4000)
        assertEquals(440.0, yin.pitchHz, 2.0)
        assertEquals(48000L, r.inputFrameFor(SR.toLong()), 3)
    }

    @Test fun identityCopies() {
        val r = StreamResampler(SR, SR)
        val out = FloatArray(4)
        assertEquals(4, r.process(floatArrayOf(1f, 2f, 3f, 4f), 4, out))
        assertEquals(3f, out[2])
    }

    private fun assertEquals(expected: Long, actual: Long, tolerance: Long) = assertTrue("$actual vs $expected", abs(expected - actual) <= tolerance)
}

private class Notes : DetectedNoteSink {
    data class E(val on: Boolean, val note: Int, val velocity: Int, val t: Long)
    val events = ArrayList<E>()
    override fun noteOn(note: Int, velocity: Int, timeNanos: Long) { events += E(true, note, velocity, timeNanos) }
    override fun noteOff(note: Int, timeNanos: Long) { events += E(false, note, 0, timeNanos) }
}

class MonophonicNoteTrackerTest {
    private val hop = 256
    private fun nanos(sample: Long) = sample * 1_000_000_000L / SR

    /** Runs audio through YIN + tracker exactly as the mic thread does. */
    private fun transcribe(audio: FloatArray): List<Notes.E> {
        val yin = YinPitchDetector(SR)
        val sink = Notes()
        val tracker = MonophonicNoteTracker(sink)
        var end = yin.bufferSize
        while (end <= audio.size) {
            yin.process(audio, end - yin.bufferSize)
            tracker.onFrame(yin.pitchHz, yin.clarity, yin.rmsDb, nanos(end.toLong() - 256))
            end += hop
        }
        tracker.reset(nanos(audio.size.toLong()))
        return sink.events
    }

    @Test fun melodyIsTranscribedWithTiming() {
        // C4 D4 E4 with short gaps, each 0.4 s, starting at 0.2 s.
        val notes = listOf(60, 62, 64)
        val audio = FloatArray(SR * 2)
        val starts = notes.indices.map { (0.2 * SR + it * 0.5 * SR).toInt() }
        notes.forEachIndexed { i, n ->
            val tone = pianoTone(Pitch.frequency(n), (0.4 * SR).toInt())
            System.arraycopy(tone, 0, audio, starts[i], tone.size)
        }
        val ev = transcribe(audio)
        val ons = ev.filter { it.on }
        assertEquals(notes, ons.map { it.note })
        ons.forEachIndexed { i, e ->
            val errMs = (e.t - nanos(starts[i].toLong())) / 1e6
            assertTrue("onset ${notes[i]} error $errMs ms", abs(errMs) <= 35)
        }
        assertEquals(3, ev.count { !it.on })
        // Every note-off follows its note-on.
        for (n in notes) assertTrue(ev.indexOfFirst { !it.on && it.note == n } > ev.indexOfFirst { it.on && it.note == n })
    }

    @Test fun louderNotesGetHigherVelocity() {
        val audio = FloatArray(SR)
        val soft = pianoTone(440.0, SR / 3, amp = 0.03)
        val loud = pianoTone(440.0, SR / 3, amp = 0.6)
        System.arraycopy(soft, 0, audio, 1000, soft.size)
        System.arraycopy(loud, 0, audio, 1000 + SR / 2, loud.size)
        val ons = transcribe(audio).filter { it.on }
        assertEquals(2, ons.size)
        assertTrue(ons[1].velocity > ons[0].velocity + 30)
    }

    @Test fun silenceProducesNothing() {
        assertTrue(transcribe(FloatArray(SR)).isEmpty())
    }
}

class PolyphonicNoteTrackerTest {
    private fun frame(vararg active: Pair<Int, Float>): FloatArray = FloatArray(88).also { a -> active.forEach { (n, v) -> a[n - 21] = v } }

    @Test fun chordOnsetsAndOffsets() {
        val sink = Notes()
        val t = PolyphonicNoteTracker(sink)
        val quiet = FloatArray(88)
        val chord = frame(60 to 0.9f, 64 to 0.9f, 67 to 0.9f)
        val onsetPeak = frame(60 to 0.95f, 64 to 0.8f, 67 to 0.7f)
        val onsetTail = frame(60 to 0.3f, 64 to 0.2f, 67 to 0.2f)
        var time = 0L
        fun step(on: FloatArray, n: FloatArray) { t.onFrame(on, n, time, 80); time += 11_600_000 }
        step(quiet, quiet)
        step(onsetPeak, chord)     // frame 1: onset peak
        step(onsetTail, chord)
        repeat(20) { step(quiet, chord) }
        step(quiet, quiet)         // release
        step(quiet, quiet)
        step(quiet, quiet)
        step(quiet, quiet)
        val ons = sink.events.filter { it.on }
        assertEquals(listOf(60, 64, 67), ons.map { it.note }.sorted())
        assertTrue(ons.all { it.t == 11_600_000L })
        assertEquals(3, sink.events.count { !it.on })
        assertTrue(ons.first { it.note == 60 }.velocity >= ons.first { it.note == 67 }.velocity)
    }

    @Test fun sustainedActivationWithoutOnsetIsInferred() {
        val sink = Notes()
        val t = PolyphonicNoteTracker(sink)
        val quiet = FloatArray(88)
        val held = frame(45 to 0.85f)
        var time = 0L
        repeat(6) { t.onFrame(quiet, held, time, 60); time += 10 }
        assertEquals(listOf(45), sink.events.filter { it.on }.map { it.note })
    }

    @Test fun lowOnsetDoesNotTrigger() {
        val sink = Notes()
        val t = PolyphonicNoteTracker(sink)
        val weak = frame(70 to 0.3f)
        repeat(5) { t.onFrame(weak, weak, it.toLong(), 60) }
        assertFalse(sink.events.any { it.on })
    }

    @Test fun repeatedNoteIsRestruck() {
        val sink = Notes()
        val t = PolyphonicNoteTracker(sink)
        val quiet = FloatArray(88)
        val note = frame(72 to 0.9f)
        val onset = frame(72 to 0.9f)
        var time = 0L
        fun step(on: FloatArray) { t.onFrame(on, note, time, 70); time += 1 }
        step(quiet); step(onset); repeat(8) { step(quiet) }; step(onset); step(quiet); step(quiet)
        assertEquals(2, sink.events.count { it.on && it.note == 72 })
        assertEquals(1, sink.events.count { !it.on })
    }
}
