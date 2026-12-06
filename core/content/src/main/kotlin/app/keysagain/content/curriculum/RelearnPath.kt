package app.keysagain.content.curriculum

import app.keysagain.content.curriculum.ContentRef.Companion.exercise
import app.keysagain.content.curriculum.ContentRef.Companion.piece
import app.keysagain.content.curriculum.ContentRef.Companion.posture
import app.keysagain.content.curriculum.ContentRef.Companion.theory
import app.keysagain.content.exercise.TheoryTopic
import app.keysagain.model.Lesson
import app.keysagain.model.LessonType
import app.keysagain.model.SkillAxis
import app.keysagain.model.SkillAxis.BASS_READING
import app.keysagain.model.SkillAxis.EAR
import app.keysagain.model.SkillAxis.HAND_INDEPENDENCE
import app.keysagain.model.SkillAxis.HARMONY
import app.keysagain.model.SkillAxis.REPERTOIRE
import app.keysagain.model.SkillAxis.RHYTHM
import app.keysagain.model.SkillAxis.TECHNIQUE
import app.keysagain.model.SkillAxis.TREBLE_READING
import app.keysagain.model.Stage

/** Beyond's style tracks. */
enum class StyleTrack(val title: String) { CLASSICAL("Classical repertoire"), POP_CHORDS("Pop chord playing"), JAZZ_VOICINGS("Jazz voicings"), IMPROVISATION("Improvisation") }

/** Extra lesson data beyond the frozen [Lesson] model. */
data class LessonDetails(
    val lessonId: String,
    val unitTitle: String,
    /** What the lesson practises, as short checklist items. */
    val practises: List<String>,
    val focus: Set<SkillAxis>,
    val minutes: Int,
    /** How the lesson counts as done. */
    val passCriteria: String,
    val styleTrack: StyleTrack? = null,
)

data class StageInfo(val stage: Stage, val title: String, val summary: String, val weeks: String, val amebGrades: String, val units: List<String>)

/** One lesson plus its details. */
internal class PathEntry(val lesson: Lesson, val details: LessonDetails)

private class PathBuilder {
    val entries = ArrayList<PathEntry>()
    val stages = ArrayList<StageInfo>()

    inner class StageScope(val stage: Stage, val prefix: String) {
        var unit = 0
        val unitTitles = ArrayList<String>()

        inner class UnitScope(val title: String, val track: StyleTrack?) {
            var order = 0

            fun lesson(
                type: LessonType, title: String, description: String, ref: String,
                practises: List<String>, focus: Set<SkillAxis>, minutes: Int = 10,
                pass: String = defaultPass(type),
            ) {
                order++
                val id = "$prefix.$unit.$order"
                entries += PathEntry(
                    Lesson(id, stage, unit, order, title, type, description, ref),
                    LessonDetails(id, this.title, practises, focus, minutes, pass, track),
                )
            }
        }

        fun unit(title: String, track: StyleTrack? = null, body: UnitScope.() -> Unit) {
            unit++
            unitTitles += title
            UnitScope(title, track).body()
        }

        fun gate(title: String, description: String, practises: List<String>, minutes: Int = 20) {
            unit++
            unitTitles += "Gate test"
            val id = "$prefix.gate"
            entries += PathEntry(
                Lesson(id, stage, unit, 1, title, LessonType.GATE_TEST, description, ContentRef.gate(stage), isGate = true),
                LessonDetails(id, "Gate test", practises, SkillAxis.entries.toSet(), minutes, "Pass every requirement in the gate (see GateSpecs).", null),
            )
        }
    }

    fun stage(stage: Stage, prefix: String, title: String, summary: String, weeks: String, grades: String, body: StageScope.() -> Unit) {
        val s = StageScope(stage, prefix)
        s.body()
        stages += StageInfo(stage, title, summary, weeks, grades, s.unitTitles.toList())
    }

    private fun defaultPass(type: LessonType): String = when (type) {
        LessonType.PIECE -> "Play the piece through at the target tempo with 85% accuracy (wait mode first, then flow mode)."
        LessonType.TECHNIQUE -> "Two clean runs in flow mode at the target tempo: 90% notes, timing spread under 40 ms."
        LessonType.SIGHT_READING -> "First-time play-through in flow mode with 75% accuracy; a fresh exercise every attempt."
        LessonType.READING -> "Answer 20 notes at 90% accuracy on the keys."
        LessonType.THEORY -> "8 of 10 questions answered correctly on the keys."
        LessonType.EAR -> "8 of 10 items played back correctly."
        LessonType.POSTURE -> "Work through each checkpoint with the posture camera or a mirror."
        LessonType.GATE_TEST -> "Pass every requirement in the gate."
    }
}

/**
 * The Relearn Path: four stages (Reawaken, Rebuild, Reclaim, Beyond), each made of units of lessons and ending in
 * a gate test. Levels map loosely to AMEB grades; week counts assume 15–20 minutes a day.
 */
object RelearnPath {
    internal val entries: List<PathEntry>
    val stages: List<StageInfo>

    init {
        val b = PathBuilder()
        b.reawaken(); b.rebuild(); b.reclaim(); b.beyond()
        entries = b.entries
        stages = b.stages
    }

    val lessons: List<Lesson> get() = entries.map { it.lesson }

    private fun PathBuilder.reawaken() = stage(
        Stage.REAWAKEN, "rw", "Reawaken",
        "Posture and hand shape, finding middle C again, treble and bass reading refresh, C/G/F major scales and simple hands-together pieces.",
        "Weeks 1–2", "Preliminary – Grade 1",
    ) {
        unit("Finding your way back") {
            lesson(LessonType.POSTURE, "Sit, shape, breathe", "Set up the bench, your distance from the keys and a relaxed, rounded hand before playing a note. Five minutes here saves weeks of tension later.",
                posture("bench-and-hand-shape"), listOf("Bench height and distance", "Rounded hand, playing on fingertips", "Relaxed shoulders and wrists"), setOf(TECHNIQUE), minutes = 5)
            lesson(LessonType.READING, "Middle C and its neighbours", "Find middle C on your keyboard and the landmark notes either side of it: treble G and bass F. Notes appear in both clefs; play each one as it appears.",
                exercise("notereading", "clef" to "grand", "level" to 1, "count" to 16), listOf("Middle C on the keyboard and on both staves", "Treble G and bass F landmarks", "Reading up and down by step"), setOf(TREBLE_READING, BASS_READING), minutes = 6)
            lesson(LessonType.TECHNIQUE, "Five fingers in C", "Wake the fingers up in the C five-finger position: each hand plays C–D–E–F–G and back, one finger per key, listening for an even, connected sound.",
                exercise("fivefinger", "key" to "C", "pattern" to "updown", "hands" to "both", "bpm" to 72), listOf("Finger numbers 1–5 in both hands", "Even, legato quarter notes", "Hands together in parallel octaves"), setOf(TECHNIQUE, HAND_INDEPENDENCE), minutes = 5)
            lesson(LessonType.EAR, "Steps and skips", "Hear two notes and play them back: is it a step, a skip, a 5th or an octave? Your ear remembers more than you think.",
                exercise("ear-interval", "level" to 1), listOf("Echo two-note patterns", "Major 2nd, major 3rd, perfect 5th, octave"), setOf(EAR), minutes = 5)
            lesson(LessonType.PIECE, "Hot Cross Buns", "A three-note tune to get the right hand moving again, with a simple left hand of whole notes. Start in wait mode, then let the app keep time.",
                piece("hot-cross-buns"), listOf("E–D–C in the right hand with fingers 3–2–1", "Counting eighth notes in bar 3", "Left hand C and G whole notes"), setOf(REPERTOIRE, TREBLE_READING), minutes = 6)
        }
        unit("Reading refresh") {
            lesson(LessonType.READING, "Treble clef landmarks", "Middle C up to the C above: read each note and play it straight away. Aim for steady speed rather than racing.",
                exercise("notereading", "clef" to "treble", "level" to 2, "count" to 20), listOf("Line notes E G B D F and space notes F A C E", "C4–C5 by sight"), setOf(TREBLE_READING))
            lesson(LessonType.READING, "Bass clef landmarks", "The bass clef is usually what fades first. Read C3 to middle C, using bass F and middle C as anchors.",
                exercise("notereading", "clef" to "bass", "level" to 2, "count" to 20), listOf("Line notes G B D F A and space notes A C E G", "C3–C4 by sight"), setOf(BASS_READING))
            lesson(LessonType.READING, "Counting again", "Whole, half and quarter notes on one key: clap it in your head, then play it with the metronome.",
                exercise("rhythm", "level" to 1, "bars" to 4), listOf("Counting 1-2-3-4 aloud", "Holding long notes for full value"), setOf(RHYTHM), minutes = 6)
            lesson(LessonType.THEORY, "Note names on the keyboard", "The app names a note; you find and play it. Quick-fire practice that reconnects names, staves and keys.",
                theory(TheoryTopic.NOTE_NAMES, 1), listOf("White-key names around middle C", "Finding notes without looking for long"), setOf(TREBLE_READING, BASS_READING), minutes = 6)
            lesson(LessonType.SIGHT_READING, "First sight-reading", "Four bars in C, right hand only, mostly steps. Look ahead one note, keep going through mistakes.",
                exercise("sightread", "level" to 1, "seed" to 1), listOf("Keeping a steady pulse", "Reading by step and skip"), setOf(TREBLE_READING, RHYTHM), minutes = 6)
            lesson(LessonType.PIECE, "Mary Had a Little Lamb", "A familiar melody with fingers 1–5 in C position and the first hands-together moments: the left hand holds C and G under the tune.",
                piece("mary-had-a-little-lamb"), listOf("Right hand in C position", "Left hand whole notes under a moving melody"), setOf(REPERTOIRE, HAND_INDEPENDENCE))
        }
        unit("Scales come back") {
            lesson(LessonType.TECHNIQUE, "C major scale — right hand", "One octave, fingers 1-2-3, thumb under, 1-2-3-4-5. Slow and even; listen for the thumb crossing.",
                exercise("scale", "key" to "C", "octaves" to 1, "hands" to "right", "rhythm" to "quarter", "bpm" to 60), listOf("Thumb under after finger 3", "Even tone through the crossing"), setOf(TECHNIQUE))
            lesson(LessonType.TECHNIQUE, "C major scale — left hand", "Left hand 5-4-3-2-1, then finger 3 crosses over to A. The crossing should be silent and smooth.",
                exercise("scale", "key" to "C", "octaves" to 1, "hands" to "left", "rhythm" to "quarter", "bpm" to 60), listOf("Finger 3 over the thumb", "Steady left-hand pulse"), setOf(TECHNIQUE))
            lesson(LessonType.TECHNIQUE, "G major scale", "One octave each hand, then hands together: same fingering as C, with F sharp under finger 4 (RH) and 2 (LH).",
                exercise("scale", "key" to "G", "octaves" to 1, "hands" to "both", "rhythm" to "quarter", "bpm" to 60), listOf("F# in the key signature", "C-type fingering in a new key"), setOf(TECHNIQUE))
            lesson(LessonType.TECHNIQUE, "F major scale", "F major breaks the pattern: the right hand thumb goes on C, finger 4 on B flat.",
                exercise("scale", "key" to "F", "octaves" to 1, "hands" to "both", "rhythm" to "quarter", "bpm" to 60), listOf("Right hand 1-2-3-4 then 1-2-3-4", "Bb under finger 4"), setOf(TECHNIQUE))
            lesson(LessonType.THEORY, "One sharp, one flat", "Name the key from its key signature and play its tonic triad; then play the sharps or flats a key signature contains.",
                theory(TheoryTopic.KEY_SIGNATURES, 1), listOf("G major has F#", "F major has Bb", "Tonic triads of C, G, F"), setOf(HARMONY))
            lesson(LessonType.EAR, "Major or minor?", "Hear a chord and play it back; is it bright (major) or dark (minor)?",
                exercise("ear-chord", "level" to 1), listOf("Major vs minor triads", "Playing back chords in any position"), setOf(EAR, HARMONY), minutes = 6)
            lesson(LessonType.PIECE, "Twinkle, Twinkle, Little Star", "Melody with the right hand stretching from C to A; the left hand changes between F, C and G under it.",
                piece("twinkle-twinkle"), listOf("Extending out of five-finger position", "Two left-hand changes per bar"), setOf(REPERTOIRE, HAND_INDEPENDENCE))
            lesson(LessonType.SIGHT_READING, "Sight-reading in 3/4 and 4/4", "Four bars, keys of C, G or F, dotted halves and quarter rests.",
                exercise("sightread", "level" to 2, "seed" to 2), listOf("Dotted half notes", "Quarter rests", "One-sharp and one-flat keys"), setOf(TREBLE_READING, RHYTHM), minutes = 6)
        }
        unit("Hands together again") {
            lesson(LessonType.TECHNIQUE, "C major, hands together", "One octave, hands together: the thumbs cross at different moments, so go slowly and listen for unison landings.",
                exercise("scale", "key" to "C", "octaves" to 1, "hands" to "both", "rhythm" to "quarter", "bpm" to 60), listOf("Coordinating two different crossings", "Landing together on each beat"), setOf(TECHNIQUE, HAND_INDEPENDENCE))
            lesson(LessonType.TECHNIQUE, "Contrary motion in C", "Start both thumbs on middle C and move outwards: the fingering mirrors, so it is easier than parallel motion.",
                exercise("scale", "key" to "C", "octaves" to 1, "hands" to "both", "motion" to "contrary", "rhythm" to "quarter", "bpm" to 66), listOf("Mirror fingering", "Symmetry around middle C"), setOf(TECHNIQUE))
            lesson(LessonType.THEORY, "Intervals up to an octave", "Build 2nds, 3rds, 4ths, 5ths and octaves above a note by playing them.",
                theory(TheoryTopic.INTERVALS, 1), listOf("Counting letter names", "Major 2nd and 3rd, perfect 4th, 5th, octave"), setOf(HARMONY, TREBLE_READING), minutes = 8)
            lesson(LessonType.PIECE, "Ode to Joy", "Beethoven's theme with a simple left hand. Watch the dotted rhythm in bars 4 and 8 and the dip to low G in bar 12.",
                piece("ode-to-joy"), listOf("Dotted quarter then eighth", "Shifting hand position in bar 12"), setOf(REPERTOIRE, RHYTHM))
            lesson(LessonType.PIECE, "Frère Jacques round", "The left hand plays the same tune two bars later — your first real hand-independence workout.",
                piece("frere-jacques"), listOf("Two independent lines", "Keeping the left hand steady while the right moves"), setOf(HAND_INDEPENDENCE, REPERTOIRE))
            lesson(LessonType.PIECE, "Au clair de la lune", "A gentle French song that dips below middle C; the left hand moves to D and G in the middle section.",
                piece("au-clair-de-la-lune"), listOf("Right hand reaching down to G3", "Phrasing in four-bar sentences"), setOf(REPERTOIRE, BASS_READING))
            lesson(LessonType.PIECE, "Jingle Bells", "Repeated notes, a dotted rhythm and a quick hand shift up to G — a cheerful test of everything in this stage.",
                piece("jingle-bells"), listOf("Repeated notes without tension", "Dotted quarters and eighths"), setOf(REPERTOIRE, RHYTHM))
            lesson(LessonType.PIECE, "Yankee Doodle", "A brisk tune that walks down to G below middle C and back; keep the quarter notes even.",
                piece("yankee-doodle"), listOf("Steady quarter notes at 120", "Right hand crossing below middle C"), setOf(REPERTOIRE, TREBLE_READING))
        }
        gate("Reawaken gate", "Show the basics are back: a hands-together piece, a scale, a fresh sight-reading exercise, key signatures and two-note echoes.",
            listOf("Ode to Joy at 100 bpm", "C major scale hands together", "Sight-reading level 2", "Key-signature questions", "Interval echoes"))
    }

    private fun PathBuilder.rebuild() = stage(
        Stage.REBUILD, "rb", "Rebuild",
        "All major and harmonic minor scales, primary chords and inversions, basic pedalling, Alberti bass and steady hand independence.",
        "Weeks 3–8", "About AMEB Grade 2–3",
    ) {
        unit("Every major key") {
            lesson(LessonType.TECHNIQUE, "D and A major, two octaves", "Two octaves hands together. D major has F# and C#; A major adds G#. Same C-type fingering, new black keys.",
                exercise("scale", "key" to "D", "octaves" to 2, "hands" to "both", "bpm" to 66), listOf("Two-octave crossings", "C-type fingering in D and A"), setOf(TECHNIQUE))
            lesson(LessonType.TECHNIQUE, "E and B major", "E major is still C-type; B major keeps the right hand but the left starts on finger 4.",
                exercise("scale", "key" to "B", "octaves" to 2, "hands" to "both", "bpm" to 66), listOf("Left hand 4-3-2-1-4-3-2-1 in B", "Five sharps under the fingers"), setOf(TECHNIQUE))
            lesson(LessonType.TECHNIQUE, "B flat and E flat major", "The flat keys: the right hand's finger 4 lives on B flat, and the left hand's finger 4 on the 4th degree.",
                exercise("scale", "key" to "Bb", "octaves" to 2, "hands" to "both", "bpm" to 66), listOf("Right hand 4 on Bb", "Left hand 3-2-1-4-3-2-1", "Starting a scale on finger 2"), setOf(TECHNIQUE))
            lesson(LessonType.TECHNIQUE, "A flat, D flat and F sharp major", "Black-key scales feel easiest once you trust the rule: thumbs only on the white keys.",
                exercise("scale", "key" to "Db", "octaves" to 2, "hands" to "both", "bpm" to 66), listOf("Thumbs on F and C in D flat", "Groups of two and three black keys"), setOf(TECHNIQUE))
            lesson(LessonType.THEORY, "The circle of fifths", "Each step clockwise adds a sharp; anticlockwise adds a flat. Find neighbours, dominants and relative minors on the keys.",
                theory(TheoryTopic.CIRCLE_OF_FIFTHS, 1), listOf("Order of sharps and flats", "Dominant of a key", "Relative minors"), setOf(HARMONY))
            lesson(LessonType.PIECE, "Amazing Grace", "A hymn in 3/4 starting on an upbeat; let the left hand's bass notes ring for the full bar.",
                piece("amazing-grace"), listOf("Pickup (anacrusis) entries", "Tied notes across the bar", "Shaping a long melody"), setOf(REPERTOIRE, RHYTHM))
            lesson(LessonType.PIECE, "Auld Lang Syne", "In F major with dotted rhythms throughout; the left hand moves to B flat and C under the tune.",
                piece("auld-lang-syne"), listOf("Dotted quarter–eighth patterns", "F major hand position"), setOf(REPERTOIRE, RHYTHM))
            lesson(LessonType.SIGHT_READING, "Melody between the hands", "Eight bars where the tune passes from right hand to left every bar.",
                exercise("sightread", "level" to 3, "seed" to 3), listOf("Reading both clefs in turn", "Eighth-note pairs"), setOf(TREBLE_READING, BASS_READING), minutes = 8)
        }
        unit("Minor keys") {
            lesson(LessonType.THEORY, "Building minor scales", "Natural and harmonic minor from the relative major: raise the 7th for the harmonic form.",
                theory(TheoryTopic.SCALES, 2), listOf("Relative major and minor", "Raised 7th in harmonic minor"), setOf(HARMONY))
            lesson(LessonType.TECHNIQUE, "A, E and D harmonic minor", "Two octaves hands together with the raised 7th. Listen for the augmented 2nd between the 6th and 7th.",
                exercise("scale", "key" to "Am", "mode" to "harmonic", "octaves" to 2, "hands" to "both", "bpm" to 66), listOf("G# in A harmonic minor", "Augmented 2nd step"), setOf(TECHNIQUE))
            lesson(LessonType.TECHNIQUE, "G, C and F harmonic minor", "Flat-side minors: F minor starts like F major's right hand.",
                exercise("scale", "key" to "Gm", "mode" to "harmonic", "octaves" to 2, "hands" to "both", "bpm" to 66), listOf("F# in G minor, B natural in C minor", "Right hand 1-2-3-4 in F minor"), setOf(TECHNIQUE))
            lesson(LessonType.TECHNIQUE, "B, F sharp and C sharp minor", "Sharp-side minors: in F# and C# minor the right hand starts on finger 3.",
                exercise("scale", "key" to "F#m", "mode" to "harmonic", "octaves" to 2, "hands" to "both", "bpm" to 66), listOf("E# and B# leading notes", "Starting on finger 3"), setOf(TECHNIQUE))
            lesson(LessonType.EAR, "Four chord colours", "Major, minor, diminished and augmented: play each chord back and name it.",
                exercise("ear-chord", "level" to 2), listOf("Diminished vs augmented", "Playing back by ear"), setOf(EAR, HARMONY), minutes = 6)
            lesson(LessonType.PIECE, "Greensleeves", "A minor in 3/4 with the long–short rhythm on almost every bar and G sharps at the cadences.",
                piece("greensleeves"), listOf("Dotted quarter–eighth in 3/4", "Raised 7th at cadences", "Left hand bass on each downbeat"), setOf(REPERTOIRE, BASS_READING))
            lesson(LessonType.READING, "Bass clef ledger lines", "Notes down to E2 and up to middle C: read them quickly enough to keep a steady beat.",
                exercise("notereading", "clef" to "bass", "level" to 3, "count" to 24), listOf("Ledger lines below the bass staff", "Bass notes by sight at 60 bpm"), setOf(BASS_READING))
        }
        unit("Primary chords and inversions") {
            lesson(LessonType.THEORY, "Building triads", "Root, 3rd and 5th: build major and minor triads on any note, then first and second inversions.",
                theory(TheoryTopic.CHORD_BUILDING, 1), listOf("Major = 4 + 3 semitones", "Minor = 3 + 4 semitones"), setOf(HARMONY))
            lesson(LessonType.TECHNIQUE, "C major triad and inversions", "Root position, first and second inversion and back, hands together. RH 1-3-5 / 1-2-5 / 1-3-5.",
                exercise("chord-inversions", "key" to "C", "hands" to "both"), listOf("Inversion fingerings", "Moving the hand as one shape"), setOf(TECHNIQUE, HARMONY))
            lesson(LessonType.TECHNIQUE, "Inversions in G and F", "The same shapes in G and F; then try D and A on your own.",
                exercise("chord-inversions", "key" to "G", "hands" to "both"), listOf("Recognising shapes by sight", "Even chord tone"), setOf(TECHNIQUE, HARMONY))
            lesson(LessonType.THEORY, "I, IV and V", "The primary chords of a key, named with Roman numerals and played on the keys.",
                theory(TheoryTopic.ROMAN_NUMERALS, 1), listOf("Tonic, subdominant, dominant", "Primary chords in any major key"), setOf(HARMONY))
            lesson(LessonType.TECHNIQUE, "I–IV–V–I with voice leading", "Move each chord to the nearest inversion so the right hand barely moves; the left hand plays the roots.",
                exercise("chord-progression", "key" to "C", "progression" to "I-IV-V-I"), listOf("Common tones held", "Smooth voice leading", "Left hand roots"), setOf(HARMONY, HAND_INDEPENDENCE))
            lesson(LessonType.TECHNIQUE, "I–IV–V–I in every key", "Round the circle of fifths: the progression in all twelve major keys.",
                exercise("chord-progression", "key" to "C", "progression" to "I-IV-V-I", "allKeys" to true), listOf("Transposing by shape", "All 12 major keys"), setOf(HARMONY, TECHNIQUE), minutes = 12)
            lesson(LessonType.EAR, "Hearing I, IV and V", "Listen to a four-chord progression, play its bass line back and name the numerals.",
                exercise("ear-progression", "level" to 1), listOf("Hearing the bass line", "Tonic, subdominant, dominant by ear"), setOf(EAR, HARMONY), minutes = 8)
            lesson(LessonType.PIECE, "Little Waltz in A Minor", "Waltz bass (bass note, chord, chord) under a singing melody. Keep the left-hand chords light.",
                piece("waltz-in-a-minor"), listOf("Waltz accompaniment", "Melody over a lighter left hand"), setOf(REPERTOIRE, HAND_INDEPENDENCE))
        }
        unit("Pedal and Alberti bass") {
            lesson(LessonType.POSTURE, "Legato pedalling", "Learn the syncopated pedal change: play, lift, press — so the harmony changes cleanly without a gap.",
                posture("pedalling"), listOf("Heel on the floor", "Change after each new chord"), setOf(TECHNIQUE), minutes = 6)
            lesson(LessonType.PIECE, "Pedal Chorale", "Slow chords that only sound connected with good pedalling. Change the pedal on every chord.",
                piece("pedal-chorale"), listOf("Clean pedal changes", "Balanced chord voicing"), setOf(REPERTOIRE, TECHNIQUE))
            lesson(LessonType.TECHNIQUE, "Alberti patterns", "The left hand breaks each chord bottom–top–middle–top under a held right-hand note.",
                exercise("chord-progression", "key" to "C", "progression" to "I-IV-V-I", "style" to "alberti", "beats" to 4), listOf("Forearm rotation", "Even eighth notes in the left hand"), setOf(TECHNIQUE, HAND_INDEPENDENCE))
            lesson(LessonType.PIECE, "Alberti Morning", "A Classical-style melody over a continuous Alberti bass.",
                piece("alberti-morning"), listOf("Alberti bass under a melody", "Quiet accompaniment, singing tune"), setOf(REPERTOIRE, HAND_INDEPENDENCE))
            lesson(LessonType.TECHNIQUE, "Hanon No. 1", "The classic finger-independence pattern up and down two octaves, in eighth notes at first.",
                exercise("hanon", "number" to 1, "hands" to "both", "rhythm" to "eighth", "bpm" to 60), listOf("Lifting each finger", "Evenness between fingers 3-4-5"), setOf(TECHNIQUE))
            lesson(LessonType.SIGHT_READING, "Hands together at sight", "Eight bars with a held left hand: keep your eyes ahead of your hands.",
                exercise("sightread", "level" to 4, "seed" to 4), listOf("Hands-together reading", "Dotted rhythms"), setOf(TREBLE_READING, BASS_READING, HAND_INDEPENDENCE), minutes = 8)
        }
        unit("Hands independence") {
            lesson(LessonType.PIECE, "Row, Row, Row Your Boat (round)", "A round in 6/8: the left hand enters two bars after the right with the same tune.",
                piece("row-row-round"), listOf("Compound time (6/8)", "Two independent voices"), setOf(HAND_INDEPENDENCE, RHYTHM))
            lesson(LessonType.PIECE, "Minuet in G", "The famous minuet from the Anna Magdalena notebook: eighth-note runs in the right hand over a steady bass.",
                piece("minuet-in-g"), listOf("Eighth-note runs with clean fingering", "Bass line on every downbeat", "Phrasing in four-bar units"), setOf(REPERTOIRE, HAND_INDEPENDENCE), minutes = 15)
            lesson(LessonType.TECHNIQUE, "Contrary motion, two octaves", "G major in contrary motion over two octaves: both hands turn at the same time.",
                exercise("scale", "key" to "G", "octaves" to 2, "hands" to "both", "motion" to "contrary", "bpm" to 72), listOf("Simultaneous turn-arounds", "Mirror fingering"), setOf(TECHNIQUE))
            lesson(LessonType.THEORY, "Perfect and plagal cadences", "V–I and IV–I: the two endings you'll find in almost every piece.",
                theory(TheoryTopic.CADENCES, 1), listOf("Perfect cadence V–I", "Plagal cadence IV–I"), setOf(HARMONY))
            lesson(LessonType.EAR, "3rds, 4ths and 5ths", "Interval echoes with minor 3rds and perfect 4ths added.",
                exercise("ear-interval", "level" to 2), listOf("Major vs minor 3rd", "4th vs 5th"), setOf(EAR), minutes = 6)
            lesson(LessonType.READING, "Eighth notes and rests", "Rhythm reading with eighth-note pairs, half-beat rests and two-bar patterns.",
                exercise("rhythm", "level" to 3, "bars" to 8), listOf("Counting 1-and-2-and", "Rests as part of the rhythm"), setOf(RHYTHM), minutes = 6)
        }
        gate("Rebuild gate", "About AMEB Grade 2–3: a repertoire piece, a harmonic minor scale, primary chords in every key, hands-together sight-reading, cadences and chord colours.",
            listOf("Minuet in G", "A harmonic minor, two octaves hands together", "I–IV–V–I round the circle", "Sight-reading level 4", "Cadence questions", "Chord-quality echoes"), minutes = 25)
    }

    private fun PathBuilder.reclaim() = stage(
        Stage.RECLAIM, "rc", "Reclaim",
        "Arpeggios, dynamics and phrasing, syncopation, longer repertoire pieces and sight-reading at Grade 3.",
        "Weeks 9–16", "About AMEB Grade 4–5",
    ) {
        unit("Arpeggios") {
            lesson(LessonType.TECHNIQUE, "C, G and F major arpeggios", "Two octaves hands together in triplets. The thumb passes under in one smooth movement of the arm.",
                exercise("arpeggio", "key" to "C", "octaves" to 2, "hands" to "both"), listOf("RH 1-2-3, LH 5-4-2-1", "Lateral arm movement"), setOf(TECHNIQUE))
            lesson(LessonType.TECHNIQUE, "A, E and D minor arpeggios", "Minor arpeggios with the same white-key fingering.",
                exercise("arpeggio", "key" to "Am", "octaves" to 2, "hands" to "both"), listOf("Minor triad shapes", "Even triplets"), setOf(TECHNIQUE))
            lesson(LessonType.TECHNIQUE, "Black-key arpeggios", "E flat major: start on finger 2 and put the thumb on G — the first white note of the chord.",
                exercise("arpeggio", "key" to "Eb", "octaves" to 2, "hands" to "both"), listOf("Thumb on white keys only", "RH 2-1-2-4 pattern"), setOf(TECHNIQUE))
            lesson(LessonType.TECHNIQUE, "Arpeggio inversions", "C major arpeggio starting on E (first inversion): the 4th finger takes over before the crossing.",
                exercise("arpeggio", "key" to "C", "inversion" to 1, "octaves" to 2, "hands" to "both"), listOf("1-2-4 right-hand groups", "Planning crossings"), setOf(TECHNIQUE))
            lesson(LessonType.TECHNIQUE, "Dominant 7th arpeggios", "G7 in C major: four notes per octave, every finger used.",
                exercise("arpeggio", "key" to "C", "chord" to "dominant_7", "octaves" to 2, "hands" to "both", "rhythm" to "sixteenth"), listOf("Four-note groups", "1-2-3-4 right hand"), setOf(TECHNIQUE, HARMONY))
            lesson(LessonType.THEORY, "Seventh chords", "Dominant, major and minor 7ths built on any root.",
                theory(TheoryTopic.CHORD_BUILDING, 3), listOf("Dominant 7th = major triad + minor 7th", "Major 7th vs minor 7th"), setOf(HARMONY))
            lesson(LessonType.TECHNIQUE, "Hanon No. 2", "A wider shape with a stretch to the 6th: keep the hand relaxed at the top.",
                exercise("hanon", "number" to 2, "hands" to "both", "bpm" to 66), listOf("Stretch without tension", "Sixteenth notes at 66"), setOf(TECHNIQUE))
        }
        unit("Dynamics and phrasing") {
            lesson(LessonType.POSTURE, "Arm weight and tone", "Use arm weight, not finger force, to colour the sound from pp to f.",
                posture("arm-weight"), listOf("Dropping weight into the key", "Voicing the melody"), setOf(TECHNIQUE), minutes = 6)
            lesson(LessonType.PIECE, "Gymnopédie No. 1", "Satie's slow waltz: a floating melody over alternating bass notes and chords. Everything soft, the melody just above it.",
                piece("gymnopedie-1"), listOf("Bass then chord in the left hand", "pp with a singing top line", "Long held notes"), setOf(REPERTOIRE, HAND_INDEPENDENCE), minutes = 15)
            lesson(LessonType.PIECE, "Für Elise (opening)", "The opening section: the semitone turn, broken chords shared between the hands and a smooth hand-over.",
                piece("fur-elise"), listOf("E–D# turn kept light", "Hand-over between LH and RH arpeggios", "3/8 lilt"), setOf(REPERTOIRE, HAND_INDEPENDENCE), minutes = 15)
            lesson(LessonType.TECHNIQUE, "Hanon No. 3 with dynamics", "Play it twice: crescendo going up, diminuendo coming down.",
                exercise("hanon", "number" to 3, "hands" to "both", "bpm" to 66), listOf("Graded dynamics", "Evenness at every volume"), setOf(TECHNIQUE))
            lesson(LessonType.EAR, "Melodic dictation", "Hear a short melody with simple rhythm and play it back.",
                exercise("ear-melody", "level" to 3), listOf("Remembering contour", "Singing back in your head"), setOf(EAR), minutes = 8)
        }
        unit("Syncopation") {
            lesson(LessonType.READING, "Syncopated rhythms", "Short–long–short patterns and notes that start off the beat.",
                exercise("rhythm", "level" to 5, "bars" to 8), listOf("Eighth–quarter–eighth", "Counting through off-beats"), setOf(RHYTHM))
            lesson(LessonType.PIECE, "Syncopation Rag", "Ragtime-style syncopations over a stride left hand.",
                piece("syncopation-rag"), listOf("Stride bass: bass note then chord", "Syncopated melody against a steady beat"), setOf(REPERTOIRE, RHYTHM, HAND_INDEPENDENCE), minutes = 15)
            lesson(LessonType.SIGHT_READING, "Sight-reading with broken chords", "Eight bars in up to two sharps or flats, with left-hand chords and occasional accidentals.",
                exercise("sightread", "level" to 5, "seed" to 5), listOf("Accidentals", "Left hand chords"), setOf(TREBLE_READING, BASS_READING), minutes = 8)
            lesson(LessonType.READING, "Dotted eighths and sixteenths", "Faster subdivisions: dotted-eighth–sixteenth and running sixteenths.",
                exercise("rhythm", "level" to 7, "bars" to 8), listOf("Subdividing in 4s", "Dotted-eighth snap"), setOf(RHYTHM))
        }
        unit("Longer repertoire") {
            lesson(LessonType.PIECE, "Canon in D", "Pachelbel's ground bass with three variations above it. Keep the bass line rock steady.",
                piece("canon-in-d"), listOf("Repeating ground bass", "Thirds in the right hand", "Pacing a longer piece"), setOf(REPERTOIRE, HAND_INDEPENDENCE), minutes = 15)
            lesson(LessonType.TECHNIQUE, "Scales a 10th apart", "D major with the right hand starting on F#: the hands play a 10th apart throughout.",
                exercise("scale", "key" to "D", "octaves" to 2, "hands" to "both", "motion" to "thirds", "bpm" to 72), listOf("Independent crossings", "Listening to the 10ths"), setOf(TECHNIQUE, HAND_INDEPENDENCE))
            lesson(LessonType.TECHNIQUE, "Scales a 6th apart", "F major with the left hand starting on A below: the hands play a 6th apart.",
                exercise("scale", "key" to "F", "octaves" to 2, "hands" to "both", "motion" to "sixths", "bpm" to 72), listOf("Different starting fingers", "Even 6ths"), setOf(TECHNIQUE, HAND_INDEPENDENCE))
            lesson(LessonType.TECHNIQUE, "Chromatic scale", "Third finger on every black key, thumb on the whites, 2 on F and C (right hand).",
                exercise("chromatic", "start" to "C", "octaves" to 2, "hands" to "both"), listOf("Chromatic fingering", "Close hand position"), setOf(TECHNIQUE))
            lesson(LessonType.TECHNIQUE, "E flat, B flat and G sharp minor", "The remaining harmonic minors, completing all 24 keys.",
                exercise("scale", "key" to "Ebm", "mode" to "harmonic", "octaves" to 2, "hands" to "both", "bpm" to 72), listOf("Left hand 2-1-4-3-2-1-3 in E flat minor", "All 24 keys"), setOf(TECHNIQUE))
            lesson(LessonType.THEORY, "Imperfect and interrupted cadences", "Endings that stop on V, or swerve to vi.",
                theory(TheoryTopic.CADENCES, 2), listOf("Imperfect cadence (ends on V)", "Interrupted cadence V–vi"), setOf(HARMONY))
            lesson(LessonType.THEORY, "Roman numerals with inversions", "Every diatonic chord, in root position and inversions (6 and 6/4).",
                theory(TheoryTopic.ROMAN_NUMERALS, 2), listOf("ii, iii, vi, vii°", "Figured-bass inversions"), setOf(HARMONY))
        }
        unit("Sight-reading at Grade 3") {
            lesson(LessonType.SIGHT_READING, "Reading in two clefs", "Level 5 exercises with chords and accidentals.",
                exercise("sightread", "level" to 5, "seed" to 6), listOf("Keeping going", "Looking ahead a bar"), setOf(TREBLE_READING, BASS_READING), minutes = 8)
            lesson(LessonType.SIGHT_READING, "Moving bass lines and 6/8", "Level 6: walking left hand, wider leaps, compound time.",
                exercise("sightread", "level" to 6, "seed" to 7), listOf("6/8 at sight", "Leaps up to a 6th"), setOf(TREBLE_READING, BASS_READING, RHYTHM), minutes = 8)
            lesson(LessonType.EAR, "Hearing progressions", "I–vi–IV–V, I–V–vi–IV and friends: play the bass line back.",
                exercise("ear-progression", "level" to 2), listOf("vi vs IV", "Common pop progressions"), setOf(EAR, HARMONY), minutes = 8)
            lesson(LessonType.READING, "Speed reading, both clefs", "Notes jump between clefs across five octaves: aim for 40 notes a minute.",
                exercise("notereading", "clef" to "grand", "level" to 4, "count" to 32), listOf("Ledger lines in both clefs", "Notes-per-minute score"), setOf(TREBLE_READING, BASS_READING))
        }
        gate("Reclaim gate", "About AMEB Grade 4–5: Für Elise opening, arpeggios hands together, Grade 3 sight-reading, progressions by ear and numerals with inversions.",
            listOf("Für Elise opening", "G major arpeggio, two octaves", "Sight-reading level 6", "Progressions by ear", "Roman numerals with inversions"), minutes = 25)
    }

    private fun PathBuilder.beyond() = stage(
        Stage.BEYOND, "by", "Beyond",
        "Ongoing, Grade 6+: pick a style track — classical repertoire, pop chord playing, jazz voicings or improvisation.",
        "Ongoing", "AMEB Grade 6+",
    ) {
        unit("Classical repertoire", StyleTrack.CLASSICAL) {
            lesson(LessonType.PIECE, "Prelude in C (BWV 846)", "Bach's prelude: one broken-chord figure, nineteen harmonies. Voice the held notes and keep the sixteenths flowing.",
                piece("prelude-in-c"), listOf("Even broken chords", "Held inner voices", "Hearing harmonic rhythm"), setOf(REPERTOIRE, TECHNIQUE), minutes = 20)
            lesson(LessonType.TECHNIQUE, "Three-octave scales", "E major across three octaves in sixteenths.",
                exercise("scale", "key" to "E", "octaves" to 3, "hands" to "both", "rhythm" to "sixteenth", "bpm" to 76), listOf("Sustained speed", "Even crossings at tempo"), setOf(TECHNIQUE))
            lesson(LessonType.TECHNIQUE, "Diminished 7th arpeggios", "Four minor 3rds stacked: the symmetrical arpeggio.",
                exercise("arpeggio", "key" to "C", "chord" to "diminished_7", "octaves" to 2, "hands" to "both", "rhythm" to "sixteenth"), listOf("Symmetrical shapes", "Four-note groups"), setOf(TECHNIQUE, HARMONY))
            lesson(LessonType.SIGHT_READING, "Grade 4 sight-reading", "Twelve bars, up to four sharps or flats, Alberti left hand, syncopation and sixteenths.",
                exercise("sightread", "level" to 7, "seed" to 8), listOf("Reading ahead at tempo", "Complex rhythms at sight"), setOf(TREBLE_READING, BASS_READING, RHYTHM), minutes = 10)
            lesson(LessonType.EAR, "Seventh chords by ear", "Dominant, major and minor 7ths, plus half-diminished and diminished.",
                exercise("ear-chord", "level" to 4), listOf("Hearing the 7th", "Five seventh-chord colours"), setOf(EAR, HARMONY), minutes = 8)
        }
        unit("Pop chord playing", StyleTrack.POP_CHORDS) {
            lesson(LessonType.THEORY, "Chords from a chord chart", "Read a chord symbol, play the chord: triads, inversions, diminished and augmented.",
                theory(TheoryTopic.CHORD_BUILDING, 2), listOf("Chord symbols", "Slash chords and inversions"), setOf(HARMONY))
            lesson(LessonType.TECHNIQUE, "I–V–vi–IV in every key", "The four-chord pop progression round the circle of fifths with smooth voice leading.",
                exercise("chord-progression", "key" to "C", "progression" to "I-V-vi-IV", "allKeys" to true), listOf("Voice-leading in every key", "Root in the left hand"), setOf(HARMONY, TECHNIQUE), minutes = 12)
            lesson(LessonType.TECHNIQUE, "Broken-chord comping", "Break each chord into steady eighths — the basis of piano-ballad accompaniment.",
                exercise("chord-progression", "key" to "G", "progression" to "I-vi-IV-V", "style" to "broken", "beats" to 4), listOf("Arpeggiated accompaniment", "Even eighths"), setOf(HARMONY, RHYTHM))
            lesson(LessonType.PIECE, "Four-Chord Ballad in G", "A lead-sheet melody over I–V–vi–IV with a flowing left hand.",
                piece("pop-ballad-in-g"), listOf("Melody over a chord pattern", "Left-hand root–fifth–octave"), setOf(REPERTOIRE, HAND_INDEPENDENCE))
            lesson(LessonType.EAR, "Pop progressions by ear", "Name and play back common pop progressions.",
                exercise("ear-progression", "level" to 2, "seed" to 11), listOf("I–V–vi–IV vs I–vi–IV–V"), setOf(EAR, HARMONY), minutes = 8)
            lesson(LessonType.TECHNIQUE, "Ballad backing: play a melody on top", "The app plays a ballad left hand in G; you improvise or play a melody on top with the chord symbols.",
                exercise("backing", "style" to "ballad", "key" to "G"), listOf("Following chord symbols", "Pentatonic melody over changes"), setOf(HARMONY, EAR))
        }
        unit("Jazz voicings", StyleTrack.JAZZ_VOICINGS) {
            lesson(LessonType.THEORY, "Sevenths and their numerals", "ii7, V7, Imaj7 and friends in major and minor keys.",
                theory(TheoryTopic.ROMAN_NUMERALS, 3), listOf("Seventh-chord numerals", "Inversions 6/5, 4/3, 4/2"), setOf(HARMONY))
            lesson(LessonType.TECHNIQUE, "Shell voicings: ii–V–I", "3rd and 7th in the right hand, root in the left, round every key. Notice how little the hand moves.",
                exercise("chord-progression", "key" to "C", "progression" to "ii-V-I", "voicing" to "shell", "allKeys" to true, "beats" to 4), listOf("Guide tones 3 and 7", "Smooth voice leading"), setOf(HARMONY), minutes = 12)
            lesson(LessonType.TECHNIQUE, "Rootless voicings", "Four-note voicings (3-5-7-9 and 7-9-3-5) that leave the root to the bass.",
                exercise("chord-progression", "key" to "C", "progression" to "ii-V-I", "voicing" to "rootless", "beats" to 4), listOf("A and B voicings", "Adding the 9th"), setOf(HARMONY, TECHNIQUE))
            lesson(LessonType.PIECE, "ii–V–I Voicing Study", "Rootless voicings through C, B flat and F.",
                piece("ii-v-i-study"), listOf("Voicings in three keys", "Left-hand roots"), setOf(REPERTOIRE, HARMONY))
            lesson(LessonType.EAR, "Hearing jazz chords", "Seventh chords and suspended sounds by ear.",
                exercise("ear-chord", "level" to 4, "seed" to 3), listOf("Half-diminished vs minor 7th", "Sus4"), setOf(EAR, HARMONY), minutes = 8)
            lesson(LessonType.TECHNIQUE, "Comping over a jazz backing", "The app plays shell voicings over ii–V–I–VI; you comp or solo over the top.",
                exercise("backing", "style" to "jazz", "key" to "F"), listOf("Chord tones on strong beats", "Swing feel"), setOf(HARMONY, RHYTHM))
        }
        unit("Improvisation", StyleTrack.IMPROVISATION) {
            lesson(LessonType.PIECE, "Twelve-Bar Blues in C", "A blues riff over a boogie bass: learn it, then make it your own.",
                piece("twelve-bar-blues-in-c"), listOf("12-bar form", "Boogie left hand", "Blue notes (E flat, B flat)"), setOf(REPERTOIRE, HAND_INDEPENDENCE))
            lesson(LessonType.TECHNIQUE, "Improvise over the blues", "The app plays a 12-bar boogie in C; improvise with C–Eb–F–F#–G–Bb.",
                exercise("backing", "style" to "blues", "key" to "C"), listOf("Blues scale", "Call-and-response phrases", "Leaving space"), setOf(EAR, RHYTHM))
            lesson(LessonType.TECHNIQUE, "Pentatonic over a pop groove", "Improvise with the G major pentatonic over I–V–vi–IV.",
                exercise("backing", "style" to "pop", "key" to "G"), listOf("Major pentatonic", "Landing on chord tones"), setOf(EAR, HARMONY))
            lesson(LessonType.EAR, "Call and response", "Hear a phrase and answer it note for note — the core skill of improvising by ear.",
                exercise("ear-melody", "level" to 4), listOf("Echoing phrases", "Wider leaps"), setOf(EAR), minutes = 8)
            lesson(LessonType.TECHNIQUE, "Blues changes in F", "The 12-bar blues with shell voicings in F.",
                exercise("chord-progression", "key" to "F", "progression" to "12-bar-blues", "voicing" to "shell", "beats" to 4), listOf("Dominant 7th shells", "12-bar form"), setOf(HARMONY))
        }
        gate("Beyond checkpoint", "A Grade 6 benchmark you can retake as you grow: a substantial piece, fluent scales, advanced sight-reading and ear work.",
            listOf("Prelude in C", "Three-octave scales", "Sight-reading level 8", "Chord colours by ear"), minutes = 30)
    }
}
