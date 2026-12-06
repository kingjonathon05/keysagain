package app.keysagain.learn.quiz

import app.keysagain.learn.common.Clef
import app.keysagain.learn.common.PromptNote
import app.keysagain.learn.music.Chord
import app.keysagain.learn.music.ChordIdentifier
import app.keysagain.learn.music.ChordQuality
import app.keysagain.learn.music.Intervals
import app.keysagain.learn.music.Key
import app.keysagain.learn.music.LocalExercises
import app.keysagain.learn.music.Notes
import app.keysagain.learn.music.RomanNumerals
import app.keysagain.learn.music.Scales
import app.keysagain.model.Mode
import app.keysagain.model.SkillAxis
import kotlin.random.Random

/** Question topics shared by theory, ear training, sight-reading drills, games and placement. */
enum class Topic(val title: String, val skill: SkillAxis) {
    NOTES_TREBLE("Treble notes", SkillAxis.TREBLE_READING),
    NOTES_BASS("Bass notes", SkillAxis.BASS_READING),
    NOTE_NAMES("Find the note", SkillAxis.TREBLE_READING),
    INTERVALS("Intervals", SkillAxis.HARMONY),
    KEY_SIGNATURES("Key signatures", SkillAxis.HARMONY),
    CIRCLE_OF_FIFTHS("Circle of fifths", SkillAxis.HARMONY),
    CHORDS("Chord building", SkillAxis.HARMONY),
    CADENCES("Cadences", SkillAxis.HARMONY),
    ROMAN_NUMERALS("Roman numerals", SkillAxis.HARMONY),
    EAR_INTERVALS("Intervals by ear", SkillAxis.EAR),
    EAR_CHORDS("Chord qualities", SkillAxis.EAR),
    EAR_PROGRESSIONS("Progressions", SkillAxis.EAR),
    EAR_DICTATION("Melodic dictation", SkillAxis.EAR),
    EAR_CALL_RESPONSE("Call and response", SkillAxis.EAR),
    SCALES("Scales", SkillAxis.TECHNIQUE),
    CHORD_SYMBOLS("Chord symbols", SkillAxis.HARMONY),
}

/** Deterministic question generators. Levels run 1..8; each widens range, keys or vocabulary. */
object QuestionBank {
    const val MAX_LEVEL = 8

    fun generate(topic: Topic, level: Int, rnd: Random, id: String = "${topic.name}-$level-${rnd.nextInt(1_000_000)}"): Question {
        val lv = level.coerceIn(1, MAX_LEVEL)
        return when (topic) {
            Topic.NOTES_TREBLE -> readNote(id, Clef.TREBLE, lv, rnd)
            Topic.NOTES_BASS -> readNote(id, Clef.BASS, lv, rnd)
            Topic.NOTE_NAMES -> noteName(id, lv, rnd)
            Topic.INTERVALS -> interval(id, lv, rnd)
            Topic.KEY_SIGNATURES -> keySignature(id, lv, rnd)
            Topic.CIRCLE_OF_FIFTHS -> circle(id, lv, rnd)
            Topic.CHORDS -> chord(id, lv, rnd)
            Topic.CADENCES -> cadence(id, lv, rnd)
            Topic.ROMAN_NUMERALS -> roman(id, lv, rnd)
            Topic.EAR_INTERVALS -> earInterval(id, lv, rnd)
            Topic.EAR_CHORDS -> earChord(id, lv, rnd)
            Topic.EAR_PROGRESSIONS -> earProgression(id, lv, rnd)
            Topic.EAR_DICTATION -> dictation(id, lv, rnd, withRhythm = false)
            Topic.EAR_CALL_RESPONSE -> dictation(id, lv, rnd, withRhythm = true)
            Topic.SCALES -> scale(id, lv, rnd)
            Topic.CHORD_SYMBOLS -> chordSymbol(id, lv, rnd)
        }
    }

    private fun <T> List<T>.pick(rnd: Random) = this[rnd.nextInt(size)]

    private fun keysForLevel(lv: Int): List<Key> = when {
        lv <= 2 -> listOf(Key(0, Mode.MAJOR))
        lv <= 3 -> listOf(0, 7, 5).map { Key(it, Mode.MAJOR) }
        lv <= 5 -> Key.ALL.filter { it.mode == Mode.MAJOR && kotlin.math.abs(it.fifths) <= 3 } + Key(9, Mode.MINOR)
        else -> Key.ALL.filter { kotlin.math.abs(it.fifths) <= (if (lv <= 6) 4 else 6) }
    }

    // ---------- Reading ----------

    private fun readNote(id: String, clef: Clef, lv: Int, rnd: Random): Question {
        // Ranges grow from the middle of the staff outward, then ledger lines, then accidentals.
        val (lo, hi) = when (clef) {
            Clef.TREBLE -> when { lv <= 1 -> 64 to 72; lv <= 2 -> 62 to 77; lv <= 4 -> 60 to 79; lv <= 6 -> 57 to 84; else -> 55 to 88 }
            Clef.BASS -> when { lv <= 1 -> 43 to 50; lv <= 2 -> 41 to 53; lv <= 4 -> 40 to 57; lv <= 6 -> 36 to 60; else -> 33 to 64 }
        }
        val accidentals = lv >= 5
        var note: Int
        do { note = rnd.nextInt(lo, hi + 1) } while (!accidentals && Notes.pcName(note).length > 1)
        val flats = accidentals && rnd.nextBoolean()
        return Question(
            id, "Play this note", Answer.Note(note, anyOctave = false), if (clef == Clef.TREBLE) SkillAxis.TREBLE_READING else SkillAxis.BASS_READING,
            staff = StaffPrompt(listOf(listOf(note)), clef, flats), explanation = "That's ${Notes.name(note, flats)}.", level = lv,
        )
    }

    private fun noteName(id: String, lv: Int, rnd: Random): Question {
        val pcs = if (lv <= 2) listOf(0, 2, 4, 5, 7, 9, 11) else (0..11).toList()
        val pc = pcs.pick(rnd)
        val flats = rnd.nextBoolean()
        val octave = if (lv >= 4) rnd.nextInt(3, 6) else 4
        return if (lv >= 4) Question(id, "Play ${Notes.pcName(pc, flats)}$octave", Answer.Note((octave + 1) * 12 + pc, false), SkillAxis.TREBLE_READING,
            sub = "Middle C is C4", explanation = "${Notes.pcName(pc, flats)}$octave is MIDI ${(octave + 1) * 12 + pc}.", level = lv)
        else Question(id, "Play any ${Notes.pcName(pc, flats)}", Answer.Note(pc, true), SkillAxis.TREBLE_READING, explanation = "Any ${Notes.pcName(pc, flats)} on the keyboard counts.", level = lv)
    }

    // ---------- Theory ----------

    private fun interval(id: String, lv: Int, rnd: Random): Question {
        val pool = when { lv <= 2 -> listOf(2, 4, 7, 12); lv <= 4 -> listOf(2, 3, 4, 5, 7, 9, 12); else -> (1..12).toList() }
        val semis = pool.pick(rnd)
        val down = lv >= 6 && rnd.nextBoolean()
        val root = rnd.nextInt(55, 72)
        val target = if (down) root - semis else root + semis
        return Question(id, "Play a ${Intervals.name(semis).lowercase()} ${if (down) "below" else "above"} ${Notes.name(root)}", Answer.Note(target, false), SkillAxis.HARMONY,
            staff = StaffPrompt(listOf(listOf(root)), if (root >= 60) Clef.TREBLE else Clef.BASS),
            explanation = "${Intervals.name(semis)} = $semis semitones: ${Notes.name(target)}.", level = lv)
    }

    private fun keySignature(id: String, lv: Int, rnd: Random): Question {
        val maxAcc = when { lv <= 2 -> 2; lv <= 4 -> 4; else -> 7 }
        val fifths = rnd.nextInt(-maxAcc, maxAcc + 1)
        val minor = lv >= 5 && rnd.nextBoolean()
        val key = Key.forFifths(fifths, if (minor) Mode.MINOR else Mode.MAJOR)
        val desc = when { fifths == 0 -> "no sharps or flats"; fifths > 0 -> "$fifths sharp${if (fifths > 1) "s" else ""}"; else -> "${-fifths} flat${if (fifths < -1) "s" else ""}" }
        return Question(id, "Play the tonic of the ${if (minor) "minor" else "major"} key with $desc", Answer.Note(key.tonic, true), SkillAxis.HARMONY,
            explanation = "$desc → ${key.name}.", level = lv)
    }

    private fun circle(id: String, lv: Int, rnd: Random): Question {
        val start = Key.ALL.filter { it.mode == Mode.MAJOR && kotlin.math.abs(it.fifths) <= (if (lv <= 3) 3 else 6) }.pick(rnd)
        return when (rnd.nextInt(if (lv <= 2) 2 else 4)) {
            0 -> Question(id, "One step clockwise from ${start.name}", Answer.Note(start.tonic + 7, true), SkillAxis.HARMONY, sub = "Up a fifth: one more sharp",
                explanation = "${start.name} → ${Key((start.tonic + 7).mod(12), Mode.MAJOR).name}.", level = lv)
            1 -> Question(id, "One step anticlockwise from ${start.name}", Answer.Note(start.tonic + 5, true), SkillAxis.HARMONY, sub = "Down a fifth: one more flat",
                explanation = "${start.name} → ${Key((start.tonic + 5).mod(12), Mode.MAJOR).name}.", level = lv)
            2 -> Question(id, "Play the relative minor of ${start.name}", Answer.Note(start.tonic + 9, true), SkillAxis.HARMONY,
                explanation = "Relative minor: down a minor 3rd → ${Notes.pcName(start.tonic + 9, start.preferFlats)} minor.", level = lv)
            else -> Question(id, "Play the dominant of ${start.name}", Answer.Note(start.tonic + 7, true), SkillAxis.HARMONY,
                explanation = "The dominant is the 5th degree: ${Notes.pcName(start.tonic + 7, start.preferFlats)}.", level = lv)
        }
    }

    private fun chordQualitiesFor(lv: Int) = when {
        lv <= 2 -> listOf(ChordQuality.MAJOR, ChordQuality.MINOR)
        lv <= 4 -> listOf(ChordQuality.MAJOR, ChordQuality.MINOR, ChordQuality.DIMINISHED, ChordQuality.AUGMENTED)
        lv <= 6 -> listOf(ChordQuality.MAJOR, ChordQuality.MINOR, ChordQuality.DOMINANT7, ChordQuality.MAJOR7, ChordQuality.MINOR7, ChordQuality.SUS4)
        else -> listOf(ChordQuality.DOMINANT7, ChordQuality.MAJOR7, ChordQuality.MINOR7, ChordQuality.HALF_DIMINISHED7, ChordQuality.DIMINISHED7, ChordQuality.MAJOR6)
    }

    private fun chord(id: String, lv: Int, rnd: Random): Question {
        val root = if (lv <= 2) listOf(0, 5, 7, 2, 9, 4).pick(rnd) else rnd.nextInt(12)
        val q = chordQualitiesFor(lv).pick(rnd)
        val flats = rnd.nextBoolean()
        val inversion = if (lv >= 5 && q.intervals.size == 3) rnd.nextInt(3) else 0
        val bass = (root + q.intervals[inversion]).mod(12)
        val chord = Chord(root, q, bass)
        val invText = when (inversion) { 1 -> ", first inversion"; 2 -> ", second inversion"; else -> "" }
        return Question(id, "Build ${Notes.pcName(root, flats)} ${q.displayName}$invText", Answer.ChordTones(chord.pitchClasses, if (inversion > 0) bass else null), SkillAxis.HARMONY,
            sub = "Hold all the notes together", explanation = "${chord.symbol(flats)} = ${chord.pitchClasses.joinToString { Notes.pcName(it, flats) }}.", level = lv)
    }

    private fun cadence(id: String, lv: Int, rnd: Random): Question {
        val key = keysForLevel(lv).pick(rnd)
        val type = rnd.nextInt(if (lv <= 3) 2 else 4)
        val (name, needed, desc) = when (type) {
            0 -> Triple("perfect", "V", "V → I")
            1 -> Triple("plagal", "IV", "IV → I")
            2 -> Triple("imperfect", "V", "ends on V")
            else -> Triple("interrupted", "vi", "V → vi")
        }
        val minorAdjusted = if (key.mode == Mode.MINOR) needed.lowercase().let { if (it == "v") "V" else if (it == "iv") "iv" else "VI" } else needed
        val chord = RomanNumerals.parse(minorAdjusted, key) ?: Chord(key.tonic, ChordQuality.MAJOR)
        val prompt = when (type) {
            0 -> "Play the chord before I in a perfect cadence in ${key.name}"
            1 -> "Play the chord before I in a plagal cadence in ${key.name}"
            2 -> "Play the chord an imperfect cadence ends on in ${key.name}"
            else -> "Play the chord an interrupted cadence lands on in ${key.name}"
        }
        return Question(id, prompt, Answer.ChordTones(chord.pitchClasses), SkillAxis.HARMONY, sub = "Hold the chord",
            explanation = "A $name cadence is $desc: ${chord.symbol(key.preferFlats)} ($minorAdjusted).", level = lv)
    }

    private fun roman(id: String, lv: Int, rnd: Random): Question {
        val key = keysForLevel(lv).pick(rnd)
        val degree = if (lv <= 2) listOf(0, 3, 4).pick(rnd) else rnd.nextInt(7)
        val seventh = lv >= 6 && rnd.nextBoolean()
        val chord = ChordIdentifier.diatonic(key, degree, seventh)
        val numeral = ChordIdentifier.romanNumeral(chord, key)
        return Question(id, "Play $numeral in ${key.name}", Answer.ChordTones(chord.pitchClasses), SkillAxis.HARMONY, sub = "Hold the chord",
            explanation = "$numeral in ${key.name} is ${chord.symbol(key.preferFlats)}.", level = lv)
    }

    private fun chordSymbol(id: String, lv: Int, rnd: Random): Question {
        val root = rnd.nextInt(12)
        val q = chordQualitiesFor(lv).pick(rnd)
        val chord = Chord(root, q)
        val sym = chord.symbol(rnd.nextBoolean())
        return Question(id, sym, Answer.ChordTones(chord.pitchClasses), SkillAxis.HARMONY, sub = "Play this chord", explanation = "$sym = ${chord.pitchClasses.joinToString { Notes.pcName(it) }}.", level = lv)
    }

    // ---------- Ear ----------

    private fun earInterval(id: String, lv: Int, rnd: Random): Question {
        val pool = when { lv <= 2 -> listOf(4, 7, 12); lv <= 3 -> listOf(2, 3, 4, 5, 7, 12); lv <= 5 -> listOf(1, 2, 3, 4, 5, 7, 8, 9, 12); else -> (1..12).toList() }
        val semis = pool.pick(rnd)
        val root = rnd.nextInt(55, 68)
        val harmonic = lv >= 6 && rnd.nextBoolean()
        val audio = if (harmonic) listOf(PromptNote(root, 0, 1200), PromptNote(root + semis, 0, 1200))
        else listOf(PromptNote(root, 0, 700), PromptNote(root + semis, 750, 900))
        return Question(id, "Play the top note", Answer.Note(root + semis, false), SkillAxis.EAR, sub = "The lower note is ${Notes.name(root)}",
            audio = audio, explanation = "${Intervals.name(semis)}: ${Notes.name(root)} → ${Notes.name(root + semis)}.", level = lv)
    }

    private fun earChord(id: String, lv: Int, rnd: Random): Question {
        val q = chordQualitiesFor(lv).pick(rnd)
        val root = rnd.nextInt(55, 64)
        val chord = Chord(root.mod(12), q)
        val voicing = q.intervals.map { root + it }
        val audio = voicing.mapIndexed { i, p -> PromptNote(p, i * 220L, 1400 - i * 220L) } + voicing.map { PromptNote(it, 1500, 1200) }
        return Question(id, "Play this chord back", Answer.ChordTones(chord.pitchClasses), SkillAxis.EAR, sub = "The root is ${Notes.name(root)}",
            audio = audio, explanation = "That was ${q.displayName}: ${chord.symbol()}.", level = lv)
    }

    private val progressionsByLevel = listOf(
        listOf("I", "IV", "V", "I"), listOf("I", "V", "IV", "I"), listOf("I", "vi", "IV", "V"), listOf("I", "IV", "I", "V"),
        listOf("ii", "V", "I"), listOf("I", "vi", "ii", "V"), listOf("vi", "IV", "I", "V"), listOf("I", "iii", "IV", "V"),
    )

    private fun earProgression(id: String, lv: Int, rnd: Random): Question {
        val key = Key(if (lv <= 3) 0 else listOf(0, 7, 5, 2).pick(rnd), Mode.MAJOR)
        val prog = progressionsByLevel.take(2 + lv.coerceAtMost(6)).pick(rnd)
        val chords = prog.mapNotNull { RomanNumerals.parse(it, key) }
        val audio = ArrayList<PromptNote>()
        chords.forEachIndexed { i, c ->
            val t = i * 1100L
            val bass = 48 + (c.root - 48).mod(12)
            audio += PromptNote(bass, t, 1000)
            c.voicing(60).forEach { audio += PromptNote(it, t, 1000, 70) }
        }
        return Question(id, "Play the bass notes in order", Answer.Notes(chords.map { it.root }, pitchClassOnly = true), SkillAxis.EAR,
            sub = "Key of ${key.name}, starting on ${Notes.pcName(key.tonic)}", audio = audio, explanation = prog.joinToString(" – ") + " in ${key.name}.", level = lv)
    }

    private fun dictation(id: String, lv: Int, rnd: Random, withRhythm: Boolean): Question {
        val key = Key(if (lv <= 3) 0 else listOf(0, 7, 5).pick(rnd), Mode.MAJOR)
        val len = (3 + lv / 2).coerceAtMost(8)
        val tonic = 60 + key.tonic.let { if (it > 6) it - 12 else it }
        val maxLeap = if (lv <= 2) 1 else if (lv <= 5) 2 else 4
        var degree = 0
        val notes = ArrayList<Int>()
        repeat(len) { i ->
            if (i > 0) degree = (degree + rnd.nextInt(-maxLeap, maxLeap + 1)).coerceIn(-2, 7)
            notes += LocalExercises.degreePitch(tonic, Scales.MAJOR, degree)
        }
        val beat = 500L
        val iois: List<Long> = if (withRhythm) List(len - 1) { listOf(beat, beat, beat / 2, beat * 3 / 2, beat * 2).take(if (lv <= 2) 2 else 5).pick(rnd) } else List(len - 1) { beat }
        var t = 0L
        val audio = notes.mapIndexed { i, p -> val n = PromptNote(p, t, (iois.getOrElse(i) { beat } * 0.9).toLong()); t += iois.getOrElse(i) { beat }; n }
        return Question(
            id, if (withRhythm) "Echo it back — notes and rhythm" else "Play the melody back", Answer.Notes(notes, rhythmMs = if (withRhythm) iois else null), SkillAxis.EAR,
            sub = "It starts on ${Notes.name(notes.first())}", audio = audio,
            explanation = notes.joinToString(" ") { Notes.name(it, key.preferFlats) }, level = lv,
        )
    }

    // ---------- Technique (placement) ----------

    private fun scale(id: String, lv: Int, rnd: Random): Question {
        val key = when {
            lv <= 1 -> Key(0, Mode.MAJOR)
            lv <= 2 -> listOf(Key(7, Mode.MAJOR), Key(5, Mode.MAJOR)).pick(rnd)
            lv <= 4 -> Key.ALL.filter { it.mode == Mode.MAJOR && kotlin.math.abs(it.fifths) in 2..4 }.pick(rnd)
            lv <= 6 -> Key.ALL.filter { it.mode == Mode.MINOR && kotlin.math.abs(it.fifths) <= 3 }.pick(rnd)
            else -> Key.ALL.filter { kotlin.math.abs(it.fifths) >= 4 }.pick(rnd)
        }
        val octaves = if (lv >= 4) 2 else 1
        val tonic = 60 + key.tonic.let { if (it > 6) it - 12 else it }
        val up = Scales.run(tonic, key.scale, octaves)
        val notes = up + up.reversed().drop(1)
        return Question(id, "Play ${key.name}, $octaves octave${if (octaves > 1) "s" else ""} up and down", Answer.Notes(notes), SkillAxis.TECHNIQUE,
            sub = "Right hand from ${Notes.name(tonic, key.preferFlats)}, as evenly as you can", explanation = notes.joinToString(" ") { Notes.name(it, key.preferFlats) }, level = lv)
    }
}
