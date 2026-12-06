package app.keysagain.learn.improv

import app.keysagain.learn.common.PromptNote
import app.keysagain.learn.music.Chord
import app.keysagain.learn.music.ChordQuality
import app.keysagain.learn.music.Key
import app.keysagain.learn.music.RomanNumerals
import app.keysagain.learn.music.Voicing
import app.keysagain.model.Mode

enum class BackingStyle(val label: String, val defaultBpm: Int, val swing: Boolean) {
    BALLAD("Ballad", 72, false),
    BLUES("Blues", 96, true),
    JAZZ("Jazz", 132, true),
    POP("Pop", 104, false),
}

data class ChordSlot(val bar: Int, val beat: Int, val chord: Chord, val symbol: String)

/** One loop of a backing track: timed notes per channel plus the chord chart. */
data class BackingTrack(
    val style: BackingStyle,
    val key: Key,
    val bpm: Int,
    val bars: Int,
    val beatsPerBar: Int,
    val notes: List<PromptNote>,
    val chart: List<ChordSlot>,
) {
    val beatMs: Double get() = 60_000.0 / bpm
    val lengthMs: Long get() = (bars * beatsPerBar * beatMs).toLong()

    /** Chord slot sounding at [ms] into the loop. */
    fun chordAt(ms: Double): ChordSlot? {
        val beatsIn = ((ms.mod(lengthMs.toDouble())) / beatMs).toInt()
        val bar = beatsIn / beatsPerBar
        val beat = beatsIn % beatsPerBar
        return chart.lastOrNull { it.bar < bar || (it.bar == bar && it.beat <= beat) } ?: chart.lastOrNull()
    }
}

/**
 * Generates backing tracks as MIDI-style note patterns (bass, chords, drums) for the improvisation
 * module. Deterministic for a given style, key and tempo; played through NoteOutput or the Synth.
 */
object BackingTracks {
    const val CH_CHORDS = 1
    const val CH_BASS = 2
    const val CH_DRUMS = 9
    /** General MIDI programs used per channel (acoustic grand, acoustic bass). */
    val PROGRAMS = mapOf(CH_CHORDS to 0, CH_BASS to 32)

    private const val KICK = 36
    private const val SNARE = 38
    private const val HAT = 42
    private const val RIDE = 51

    fun progression(style: BackingStyle): List<String> = when (style) {
        BackingStyle.BALLAD -> listOf("I", "vi", "IV", "V")
        BackingStyle.BLUES -> listOf("I7", "IV7", "I7", "I7", "IV7", "IV7", "I7", "I7", "V7", "IV7", "I7", "V7")
        BackingStyle.JAZZ -> listOf("ii7", "V7", "Imaj7", "VI7")
        BackingStyle.POP -> listOf("I", "V", "vi", "IV")
    }

    fun generate(style: BackingStyle, key: Key, bpm: Int = style.defaultBpm, drums: Boolean = true, customProgression: List<String>? = null): BackingTrack {
        val numerals = customProgression?.takeIf { it.isNotEmpty() } ?: progression(style)
        val chords = numerals.map { rn -> RomanNumerals.parse(rn, key) ?: Chord(key.tonic, if (key.mode == Mode.MAJOR) ChordQuality.MAJOR else ChordQuality.MINOR) }
        val beat = 60_000.0 / bpm
        val bars = chords.size
        val out = ArrayList<PromptNote>()
        val chart = chords.mapIndexed { i, c -> ChordSlot(i, 0, c, c.symbol(key.preferFlats)) }
        var prevVoicing: List<Int>? = null
        fun t(bar: Int, beats: Double): Long = ((bar * 4 + beats) * beat).toLong()
        fun swung(b: Double): Double = if (!style.swing) b else { val whole = Math.floor(b); val frac = b - whole; whole + if (frac >= 0.49 && frac <= 0.51) 0.66 else frac }
        chords.forEachIndexed { bar, chord ->
            val root = 36 + (chord.root - 36).mod(12) // bass around C2..B2
            val voicing = Voicing.nearest(chord, prevVoicing, around = 62).also { prevVoicing = it }
            val tones = chord.quality.intervals
            when (style) {
                BackingStyle.BALLAD -> {
                    out += PromptNote(root, t(bar, 0.0), (beat * 3.9).toLong(), 72, CH_BASS)
                    // Broken-chord eighths in the right hand.
                    val pattern = listOf(0, 1, 2, 1, 0, 1, 2, 1)
                    pattern.forEachIndexed { i, idx -> out += PromptNote(voicing[idx.coerceAtMost(voicing.lastIndex)], t(bar, i * 0.5), (beat * 0.9).toLong(), if (i % 4 == 0) 64 else 52, CH_CHORDS) }
                }
                BackingStyle.BLUES -> {
                    // Boogie bass: root, 3rd, 5th, 6th, b7, 6th, 5th, 3rd in swung eighths.
                    val walk = listOf(0, 4, 7, 9, 10, 9, 7, 4)
                    walk.forEachIndexed { i, iv -> out += PromptNote(root + iv, t(bar, swung(i * 0.5)), (beat * 0.45).toLong(), if (i % 2 == 0) 80 else 66, CH_BASS) }
                    listOf(1.0, 3.0).forEach { b -> voicing.forEach { out += PromptNote(it, t(bar, b), (beat * 0.6).toLong(), 62, CH_CHORDS) } }
                }
                BackingStyle.JAZZ -> {
                    // Walking bass: root, chord tone, chord tone, chromatic approach to the next root.
                    val next = chords[(bar + 1) % chords.size]
                    val nextRoot = 36 + (next.root - 36).mod(12)
                    val walk = listOf(root, root + tones[1.coerceAtMost(tones.lastIndex)], root + tones[2.coerceAtMost(tones.lastIndex)], nextRoot + if (nextRoot > root + 7) -1 else 1)
                    walk.forEachIndexed { i, p -> out += PromptNote(p, t(bar, i.toDouble()), (beat * 0.9).toLong(), 78, CH_BASS) }
                    // Comping: rootless shells on 2-and and 4.
                    val shell = voicing.drop(1).ifEmpty { voicing }
                    listOf(swung(1.5), 3.0).forEach { b -> shell.forEach { out += PromptNote(it, t(bar, b), (beat * 0.5).toLong(), 58, CH_CHORDS) } }
                }
                BackingStyle.POP -> {
                    for (i in 0 until 8) out += PromptNote(root, t(bar, i * 0.5), (beat * 0.42).toLong(), if (i % 2 == 0) 82 else 70, CH_BASS)
                    for (b in 0 until 4) voicing.forEach { out += PromptNote(it, t(bar, b.toDouble()), (beat * 0.8).toLong(), if (b == 0) 66 else 56, CH_CHORDS) }
                }
            }
            if (drums) out += drumBar(style, bar, beat, ::swung)
        }
        return BackingTrack(style, key, bpm, bars, 4, out.sortedBy { it.startMs }, chart)
    }

    private fun drumBar(style: BackingStyle, bar: Int, beat: Double, swung: (Double) -> Double): List<PromptNote> {
        val out = ArrayList<PromptNote>()
        fun hit(note: Int, b: Double, vel: Int) { out += PromptNote(note, ((bar * 4 + b) * beat).toLong(), 60, vel, CH_DRUMS) }
        when (style) {
            BackingStyle.BALLAD -> { hit(KICK, 0.0, 70); hit(SNARE, 2.0, 50); for (i in 0 until 4) hit(HAT, i.toDouble(), 40) }
            BackingStyle.BLUES -> { hit(KICK, 0.0, 80); hit(KICK, 2.0, 70); hit(SNARE, 1.0, 70); hit(SNARE, 3.0, 70); for (i in 0 until 8) hit(HAT, swung(i * 0.5), if (i % 2 == 0) 55 else 40) }
            BackingStyle.JAZZ -> { listOf(0.0, 1.0, swung(1.5), 2.0, 3.0, swung(3.5)).forEach { hit(RIDE, it, 50) }; hit(HAT, 1.0, 45); hit(HAT, 3.0, 45) }
            BackingStyle.POP -> { hit(KICK, 0.0, 90); hit(KICK, 2.5, 75); hit(SNARE, 1.0, 85); hit(SNARE, 3.0, 85); for (i in 0 until 8) hit(HAT, i * 0.5, if (i % 2 == 0) 60 else 45) }
        }
        return out
    }
}
