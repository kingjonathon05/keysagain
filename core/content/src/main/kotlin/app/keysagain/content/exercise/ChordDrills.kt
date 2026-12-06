package app.keysagain.content.exercise

import app.keysagain.content.score.ScoreBuilder
import app.keysagain.content.theory.Chord
import app.keysagain.content.theory.ChordQuality
import app.keysagain.content.theory.Fingerings
import app.keysagain.content.theory.MusicKey
import app.keysagain.content.theory.RomanNumerals
import app.keysagain.content.theory.spellWithLetter
import app.keysagain.model.ExerciseSpec
import app.keysagain.model.Hand
import app.keysagain.model.Score
import kotlin.math.abs

enum class ChordVoicing { CLOSE, SHELL, ROOTLESS }
enum class ChordStyle { BLOCK, BROKEN, ALBERTI }

/** Named progressions accepted by the "chord-progression" generator (any "-"-separated numerals work too). */
object Progressions {
    val NAMED: Map<String, List<String>> = mapOf(
        "I-IV-V-I" to listOf("I", "IV", "V", "I"),
        "I-IV-V7-I" to listOf("I", "IV", "V7", "I"),
        "I-vi-IV-V" to listOf("I", "vi", "IV", "V"),
        "I-V-vi-IV" to listOf("I", "V", "vi", "IV"),
        "ii-V-I" to listOf("ii7", "V7", "Imaj7"),
        "I-vi-ii-V" to listOf("I", "vi", "ii", "V"),
        "cadential" to listOf("I", "IV", "I64", "V", "I"),
        "i-iv-V-i" to listOf("i", "iv", "V", "i"),
        "i-VI-III-VII" to listOf("i", "VI", "III", "VII"),
        "12-bar-blues" to listOf("I7", "I7", "I7", "I7", "IV7", "IV7", "I7", "I7", "V7", "IV7", "I7", "V7"),
        "perfect-cadence" to listOf("IV", "V", "I"),
        "plagal-cadence" to listOf("I", "IV", "I"),
        "interrupted-cadence" to listOf("I", "V", "vi"),
    )

    fun numerals(name: String): List<String> = NAMED[name] ?: name.split('-', ' ', ',').filter { it.isNotBlank() }
}

/** Voice-leading helpers shared by chord drills, ear training and backing tracks. */
object VoiceLeading {
    /** Root-position close voicing whose lowest note is at or above [lowest]. */
    fun firstVoicing(pcs: IntArray, lowest: Int): IntArray {
        val out = IntArray(pcs.size)
        var prev = lowest + Math.floorMod(pcs[0] - lowest, 12)
        out[0] = prev
        for (i in 1 until pcs.size) { prev += 1 + Math.floorMod(pcs[i] - prev - 1, 12); out[i] = prev }
        return out
    }

    /**
     * The close voicing of chord tones [pcs] (any rotation, any octave) nearest to [previous]: minimal total
     * movement of corresponding voices, top note kept within [minTop]..[maxTop].
     */
    fun nearest(pcs: IntArray, previous: IntArray, minTop: Int = 64, maxTop: Int = 81): IntArray {
        var best: IntArray? = null
        var bestCost = Int.MAX_VALUE
        var fallback: IntArray? = null
        var fallbackCost = Int.MAX_VALUE
        val center = previous.average()
        val windowCenter = (minTop + maxTop) / 2
        for (rot in pcs.indices) {
            val ordered = IntArray(pcs.size) { pcs[(rot + it) % pcs.size] }
            for (low in minOf(previous[0] - 9, minTop - 24)..maxOf(previous[0] + 9, maxTop)) {
                if (Math.floorMod(low, 12) != ordered[0]) continue
                val v = firstVoicing(ordered, low)
                if (v.last() !in minTop..maxTop) {
                    val off = abs(v.last() - windowCenter)
                    if (off < fallbackCost) { fallbackCost = off; fallback = v }
                    continue
                }
                var cost = 0
                for (i in v.indices) cost += abs(v[i] - previous[minOf(i, previous.size - 1)])
                cost = cost * 4 + abs((v.average() - center).toInt())
                if (cost < bestCost) { bestCost = cost; best = v }
            }
        }
        return best ?: fallback ?: firstVoicing(pcs, previous[0])
    }
}

/** Chord inversion drills and progressions in any key with voice leading. */
object ChordDrills {
    fun inversions(spec: ExerciseSpec): Score {
        val p = Params(spec)
        val key = p.key()
        val quality = when (p.string("quality", "")) {
            "" -> if (key.isMajor) ChordQuality.MAJOR else ChordQuality.MINOR
            else -> ChordQuality.entries.firstOrNull { it.name.equals(p.string("quality", "").replace('-', '_'), true) || it.suffix == p.string("quality", "") }
                ?: (if (key.isMajor) ChordQuality.MAJOR else ChordQuality.MINOR)
        }
        val hands = p.enum("hands", Hands.BOTH, Hands.entries.toTypedArray())
        val chord = Chord(key.tonic, quality)
        val n = quality.size
        val b = ScoreBuilder(spec.id, "${chord.symbol(key)} chord and its inversions, ${hands.label}", key = key, bpm = p.double("bpm", 72.0))
        val dur = b.q * p.int("beats", 2, 1..4)
        val order = (0 until n) + n + (n - 1 downTo 0)
        for (hand in hands.hands) {
            val v = b.voice(hand)
            val rootStart = (if (hand == Hand.RIGHT) 60 else 48) + Math.floorMod(key.tonic - (if (hand == Hand.RIGHT) 60 else 48), 12)
            val base = if (rootStart > (if (hand == Hand.RIGHT) 66 else 54)) rootStart - 12 else rootStart
            for (step in order) {
                val inv = step % n
                val octave = step / n
                val lowest = base + octave * 12 + Math.floorMod(chord.tones[inv] - key.tonic, 12)
                val pitches = chord.inverted(inv).closeVoicing(lowest)
                v.chord(pitches, dur, Fingerings.blockChord(pitches, hand), spellings(pitches, chord, key))
            }
        }
        return b.build()
    }

    fun progression(spec: ExerciseSpec): Score {
        val p = Params(spec)
        val key = p.key()
        val name = p.string("progression", if (key.isMajor) "I-IV-V-I" else "i-iv-V-i")
        val numerals = Progressions.numerals(name)
        val allKeys = p.bool("allKeys", false)
        val voicing = p.enum("voicing", ChordVoicing.CLOSE, ChordVoicing.entries.toTypedArray())
        val style = p.enum("style", ChordStyle.BLOCK, ChordStyle.entries.toTypedArray())
        val keys = if (allKeys) (if (key.isMajor) MusicKey.CIRCLE_MAJORS else MusicKey.CIRCLE_MINORS).let { c -> val i = c.indexOf(key).coerceAtLeast(0); c.drop(i) + c.take(i) } else listOf(key)
        val title = "$name ${if (allKeys) "round the circle of fifths from ${key.name}" else "in ${key.name}"}" +
            (if (voicing != ChordVoicing.CLOSE) " (${voicing.name.lowercase()} voicings)" else "")
        val b = ScoreBuilder(spec.id, title, key = if (allKeys) MusicKey(0, key.mode) else key, bpm = p.double("bpm", 72.0))
        val dur = b.q * p.int("beats", 2, 1..4)
        val rh = b.voice(Hand.RIGHT)
        val lh = b.voice(Hand.LEFT)
        var previous: IntArray? = null
        var previousLh: IntArray? = null
        for (k in keys) for (numeral in numerals) {
            val chord = RomanNumerals.chord(numeral, k)
            val tones = when (voicing) {
                ChordVoicing.CLOSE -> chord.tones
                ChordVoicing.SHELL -> if (chord.quality.isSeventh) intArrayOf(chord.tones[1], chord.tones[3]) else intArrayOf(chord.tones[0], chord.tones[1])
                ChordVoicing.ROOTLESS -> if (chord.quality.isSeventh) intArrayOf(chord.tones[1], chord.tones[2], chord.tones[3], (chord.root + 2) % 12) else chord.tones
            }
            val voiced = previous?.let { prev -> if (prev.size == tones.size) VoiceLeading.nearest(tones, prev) else null }
                ?: VoiceLeading.firstVoicing(tones, if (voicing == ChordVoicing.CLOSE) 60 else 57).let { if (it.last() > 79) IntArray(it.size) { i -> it[i] - 12 } else it }
            previous = voiced
            b.chordSymbol(rh.tick, chord.symbol(k))
            val rhSpell = spellings(voiced, chord, k)
            val each = b.q / 2
            when (style) {
                ChordStyle.BLOCK -> rh.chord(voiced, dur, Fingerings.blockChord(voiced, Hand.RIGHT), rhSpell)
                ChordStyle.BROKEN -> {
                    val fingers = Fingerings.blockChord(voiced, Hand.RIGHT)
                    var t = 0L
                    var i = 0
                    while (t < dur) {
                        val idx = i % voiced.size
                        rh.note(voiced[idx], minOf(each, dur - t), fingers[idx], rhSpell[idx])
                        t += each; i++
                    }
                }
                ChordStyle.ALBERTI -> {
                    // Alberti bass: the left hand breaks a close triad (bottom-top-middle-top) under a sustained melody note.
                    rh.note(voiced.last(), dur, null, rhSpell.last())
                    val triad = if (chord.quality.isSeventh) intArrayOf(chord.tones[0], chord.tones[1], chord.tones[3]) else chord.tones
                    val lhVoiced = previousLh?.let { VoiceLeading.nearest(triad, it, 52, 62) } ?: VoiceLeading.firstVoicing(triad, 48)
                    previousLh = lhVoiced
                    val lhSpell = spellings(lhVoiced, chord, k)
                    val fingers = Fingerings.blockChord(lhVoiced, Hand.LEFT)
                    val order = intArrayOf(0, 2, 1, 2)
                    var t = 0L
                    var i = 0
                    while (t < dur) {
                        val idx = order[i % 4]
                        lh.note(lhVoiced[idx], minOf(each, dur - t), fingers[idx], lhSpell[idx])
                        t += each; i++
                    }
                }
            }
            if (style != ChordStyle.ALBERTI) {
                val bass = 43 + Math.floorMod(chord.bass - 43, 12)
                lh.note(bass, dur, null, spellWithLetter(bass, letterOfTone(chord, chord.bass, k)))
            }
        }
        return b.build()
    }

    /** Letter for each pitch: chord tones stacked in thirds from the root's letter in [key]. */
    internal fun spellings(pitches: IntArray, chord: Chord, key: MusicKey): List<String> = pitches.map { spellWithLetter(it, letterOfTone(chord, Math.floorMod(it, 12), key)) }

    internal fun letterOfTone(chord: Chord, pc: Int, key: MusicKey): Int {
        val rootLetter = rootLetter(chord.root, key)
        val idx = chord.tones.indexOf(pc)
        if (idx >= 0) return (rootLetter + 2 * idx) % 7
        // Added 9th (rootless voicings).
        if (Math.floorMod(pc - chord.root, 12) == 2) return (rootLetter + 1) % 7
        return key.spell(60 + pc).let { "CDEFGAB".indexOf(it[0]) }
    }

    private fun rootLetter(rootPc: Int, key: MusicKey): Int {
        val deg = key.degreeOf(rootPc, app.keysagain.content.theory.ScaleType.NATURAL_MINOR).takeIf { !key.isMajor && it >= 0 }
            ?: key.degreeOf(rootPc).takeIf { it >= 0 }
        if (deg != null) return key.letterOfDegree(deg)
        // Chromatic roots (bVII, bII...): flat spelling in flat contexts, otherwise the letter of the spelled root.
        return "CDEFGAB".indexOf(key.spell(60 + rootPc)[0])
    }
}
