package app.keysagain.importer.audio

import app.keysagain.importer.common.DraftNote
import app.keysagain.importer.leadsheet.LeadSheetBuilder
import app.keysagain.importer.leadsheet.LeadSheetOptions
import app.keysagain.importer.leadsheet.LeftHandStyle
import app.keysagain.importer.leadsheet.TimedChord
import app.keysagain.model.Hand
import app.keysagain.model.Score
import app.keysagain.model.ScoreSource
import app.keysagain.model.TimeSignature
import kotlin.math.roundToLong

data class AudioLeadSheet(
    val score: Score,
    val engine: String,
    val bpm: Double,
    val key: KeyEstimate?,
    val melodyNotes: Int,
    val chordChanges: Int,
)

/**
 * "Song from audio": transcribes a recording into a lead sheet — quantised melody in the right hand,
 * beat-synchronous chord symbols from chroma template matching, and a simple root/fifth left hand.
 */
class SongFromAudio(
    private val transcriber: NoteTranscriber,
    private val sampleRate: Int = NoteTranscriber.SAMPLE_RATE,
) {
    suspend fun build(audio: FloatArray, id: String, title: String, progress: (stage: String, Float) -> Unit = { _, _ -> }): AudioLeadSheet {
        progress("Finding the beat", 0f)
        val tempo = TempoEstimator(sampleRate).estimate(audio)?.takeIf { it.confidence > 0.02 }
            ?: TempoEstimate(100.0, 0.0, 0.0)
        val durationSec = audio.size.toDouble() / sampleRate
        val beats = tempo.beatTimes(durationSec)

        progress("Hearing the chords", 0.1f)
        val chromaX = ChromaExtractor(sampleRate)
        val chroma = chromaX.extract(audio)
        val boundaries = IntArray(beats.size) { (beats[it] / chroma.hopSeconds).roundToLong().toInt().coerceIn(0, chroma.frames) }
        val (beatChroma, beatEnergy) = ChromaExtractor.segment(chroma, boundaries)
        val profile = DoubleArray(12)
        for (f in 0 until chroma.frames) for (pc in 0 until 12) profile[pc] += chroma.get(f, pc).toDouble()
        val key = KeyEstimator.estimate(profile)
        val recognizer = ChordRecognizer()
        val states = recognizer.decode(beatChroma, beatEnergy)
        val preferFlats = (key?.fifths ?: 0) < 0

        progress("Transcribing notes (${transcriber.name})", 0.2f)
        val notes = transcriber.transcribe(audio) { p -> progress("Transcribing notes (${transcriber.name})", 0.2f + 0.7f * p) }

        progress("Writing the lead sheet", 0.92f)
        val tpq = LeadSheetBuilder.TPQ
        val gridStart = beats.first()
        val spb = tempo.secondsPerBeat
        // Bar phase: put as many chord changes as possible on downbeats.
        val changes = states.indices.filter { it == 0 || states[it] != states[it - 1] }
        val phase = (0 until 4).maxByOrNull { p -> changes.count { (it - p).mod(4) == 0 } } ?: 0
        val shiftBeats = (4 - phase) % 4
        val shiftTicks = shiftBeats.toLong() * tpq

        val chords = ArrayList<TimedChord>()
        var i = 0
        while (i < states.size) {
            var j = i
            while (j + 1 < states.size && states[j + 1] == states[i]) j++
            val chord = recognizer.stateChord(states[i], preferFlats)
            // Split at bar lines so left-hand notes never cross a bar.
            var startBeat = i + shiftBeats
            val endBeat = j + 1 + shiftBeats
            while (startBeat < endBeat) {
                val barEnd = (startBeat / 4 + 1) * 4
                val stop = minOf(barEnd, endBeat)
                chords += TimedChord(startBeat.toLong() * tpq, (stop - startBeat).toLong() * tpq, chord)
                startBeat = stop
            }
            i = j + 1
        }

        val melody = quantise(skyline(notes, transcriber.polyphonic), gridStart, spb, tpq, shiftTicks)
        val score = LeadSheetBuilder.build(
            id = id,
            title = title,
            timeSignature = TimeSignature(4, 4),
            bpm = (tempo.bpm * 10).roundToLong() / 10.0,
            chords = chords,
            melody = melody,
            key = key,
            source = ScoreSource.AUDIO_TRANSCRIPTION,
            options = LeadSheetOptions(leftHand = LeftHandStyle.ROOT_FIFTH),
            endTick = (states.size + shiftBeats).toLong() * tpq,
        )
        progress("Done", 1f)
        return AudioLeadSheet(score, transcriber.name, tempo.bpm, key, melody.size, chords.count { it.chord != null })
    }

    companion object {
        /** Highest-sounding line: a later, higher note cuts the current one short; lower overlapping notes are dropped. */
        fun skyline(notes: List<TranscribedNote>, polyphonic: Boolean): List<TranscribedNote> {
            if (notes.isEmpty()) return notes
            val floor = if (polyphonic && notes.any { it.pitch >= 60 }) 52 else 0
            val sorted = notes.filter { it.pitch >= floor && it.durationSec > 0.04 }.sortedWith(compareBy({ it.startSec }, { -it.pitch }))
            val out = ArrayList<TranscribedNote>()
            for (n in sorted) {
                val last = out.lastOrNull()
                if (last == null || n.startSec >= last.endSec - 0.03) { out += n; continue }
                if (n.pitch > last.pitch) {
                    val cut = last.copy(endSec = n.startSec)
                    out.removeAt(out.size - 1)
                    if (cut.durationSec >= 0.06) out += cut
                    out += n
                }
            }
            return out
        }

        /** Snaps to a 16th-note grid and folds the line into a comfortable right-hand range (G3..C6). */
        fun quantise(notes: List<TranscribedNote>, gridStartSec: Double, secPerBeat: Double, tpq: Int, shiftTicks: Long): List<DraftNote> {
            val grid = (tpq / 4).toLong()
            val out = ArrayList<DraftNote>()
            for (n in notes) {
                val s = ((n.startSec - gridStartSec) / secPerBeat * tpq / grid).roundToLong() * grid + shiftTicks
                val e = ((n.endSec - gridStartSec) / secPerBeat * tpq / grid).roundToLong() * grid + shiftTicks
                if (s < 0) continue
                var p = n.pitch
                while (p < 55) p += 12
                while (p > 84) p -= 12
                val dur = (e - s).coerceAtLeast(grid)
                val prev = out.lastOrNull()
                if (prev != null && prev.startTick == s) {
                    // Two notes snapped to the same slot: keep the higher (melody) one.
                    if (p > prev.pitch) out[out.size - 1] = prev.copy(pitch = p)
                    continue
                }
                if (prev != null && prev.startTick + prev.durationTicks > s) out[out.size - 1] = prev.copy(durationTicks = s - prev.startTick)
                out += DraftNote(p, s, dur, Hand.RIGHT, velocity = (40 + n.amplitude * 80).toInt().coerceIn(30, 120))
            }
            return out
        }
    }
}
