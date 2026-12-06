package app.keysagain.content.library

import app.keysagain.content.score.NoteText
import app.keysagain.content.score.ScoreBuilder
import app.keysagain.content.theory.MusicKey
import app.keysagain.model.Hand
import app.keysagain.model.Piece
import app.keysagain.model.Score
import app.keysagain.model.ScoreSource
import app.keysagain.model.Stage
import app.keysagain.model.TimeSignature
import kotlin.math.roundToInt

/** A built-in library piece: metadata plus a lazily built [Score]. */
class BuiltInPiece internal constructor(
    val piece: Piece,
    val stage: Stage,
    val style: String,
    /** True when the left hand (or texture) is simplified from the original. */
    val arranged: Boolean,
    private val factory: () -> Score,
) {
    val id: String get() = piece.id
    val score: Score by lazy(factory)
}

/** Authoring scope for one piece: one [NoteText] string per voice. */
internal class PieceScope(private val b: ScoreBuilder, private val id: String) {
    private val q = b.ticksPerQuarter.toLong()

    fun rh(text: String, voice: Int = 1) { NoteText.write(b, Hand.RIGHT, voice, text, "$id RH v$voice") }
    fun lh(text: String, voice: Int = 1) { NoteText.write(b, Hand.LEFT, voice, text, "$id LH v$voice") }

    /** Chord symbols, one string per bar starting at the first full bar; several symbols in a bar split it evenly. */
    fun chords(vararg bars: String) {
        val first = if (b.pickupTicks > 0) 1 else 0
        for ((i, bar) in bars.withIndex()) {
            val symbols = bar.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (symbols.isEmpty()) continue
            val start = b.barStart(first + i)
            val each = b.measureTicks / symbols.size
            symbols.forEachIndexed { k, s -> b.chordSymbol(start + k * each, s) }
        }
    }

    fun dynamic(bar: Int, beatQuarters: Double, mark: String) {
        b.dynamic(b.barStart(bar) + (beatQuarters * q).toLong(), mark)
    }
}

/**
 * The built-in graded library: public-domain melodies and classics, plus original études written for
 * Keys Again. Authored in [NoteText] so every bar is checked against its time signature at build time;
 * each Score also carries generated MusicXML for engraving. Pieces whose accompaniment is simplified from
 * the original carry the "arr" tag and "arr. Keys Again" in the composer line.
 */
object BuiltInPieces {
    val all: List<BuiltInPiece> by lazy { definitions() }
    private val byId: Map<String, BuiltInPiece> by lazy { all.associateBy { it.id } }

    fun get(id: String): BuiltInPiece? = byId[id]
    fun forStage(stage: Stage): List<BuiltInPiece> = all.filter { it.stage == stage }
    const val URI_PREFIX = "builtin://"

    private fun piece(
        id: String, title: String, composer: String, grade: Double, stage: Stage, style: String,
        key: String, time: String = "4/4", bpm: Double, pickupQuarters: Double = 0.0,
        arranged: Boolean = false, extraTags: List<String> = emptyList(), body: PieceScope.() -> Unit,
    ): BuiltInPiece {
        val (num, den) = time.split("/").map { it.toInt() }
        val difficulty = (1 + (grade * 1.6).roundToInt()).coerceIn(1, 10)
        val tags = listOf("built-in", "stage:${stage.name.lowercase()}", "style:$style") + (if (arranged) listOf("arr") else emptyList()) + extraTags
        val meta = Piece(
            id = id, title = title, composer = composer, amebGrade = grade, difficulty = difficulty,
            source = ScoreSource.BUILT_IN, fileUri = "$URI_PREFIX$id", tags = tags,
        )
        return BuiltInPiece(meta, stage, style, arranged) {
            val b = ScoreBuilder(
                id = id, title = title, key = MusicKey.parse(key), time = TimeSignature(num, den), bpm = bpm,
                pickupTicks = (pickupQuarters * ScoreBuilder.TPQ).toLong(), composer = composer,
            )
            PieceScope(b, id).body()
            b.build(ScoreSource.BUILT_IN)
        }
    }

    private fun definitions(): List<BuiltInPiece> = listOf(
        // ---------------- Reawaken ----------------
        piece("hot-cross-buns", "Hot Cross Buns", "Traditional", 0.0, Stage.REAWAKEN, "folk", "C", bpm = 90.0) {
            rh("E4q/3 D4q/2 C4h/1 | E4q/3 D4q/2 C4h/1 | C4e/1 C4e C4e C4e D4e/2 D4e D4e D4e | E4q/3 D4q/2 C4h/1")
            lh("C3w | C3w | C3h G2h | C3w")
            chords("C", "C", "C G", "C")
        },
        piece("mary-had-a-little-lamb", "Mary Had a Little Lamb", "Traditional", 0.0, Stage.REAWAKEN, "folk", "C", bpm = 100.0) {
            rh("E4q/3 D4q/2 C4q/1 D4q/2 | E4q/3 E4q E4h | D4q/2 D4q D4h | E4q/3 G4q/5 G4h | E4q/3 D4q/2 C4q/1 D4q/2 | E4q/3 E4q E4q E4q | D4q/2 D4q E4q/3 D4q/2 | C4w/1")
            lh("C3w | C3w | G2w | C3w | C3w | C3w | G2w | C3w")
            chords("C", "C", "G", "C", "C", "C", "G", "C")
        },
        piece("twinkle-twinkle", "Twinkle, Twinkle, Little Star", "Traditional (French melody)", 0.5, Stage.REAWAKEN, "folk", "C", bpm = 100.0) {
            rh("C4q C4q G4q G4q | A4q A4q G4h | F4q F4q E4q E4q | D4q D4q C4h | G4q G4q F4q F4q | E4q E4q D4h | G4q G4q F4q F4q | E4q E4q D4h | C4q C4q G4q G4q | A4q A4q G4h | F4q F4q E4q E4q | D4q D4q C4h")
            lh("C3w | F2h C3h | F2h C3h | G2h C3h | C3h G2h | C3h G2h | C3h G2h | C3h G2h | C3w | F2h C3h | F2h C3h | G2h C3h")
            chords("C", "F C", "F C", "G C", "C G7", "C G", "C G7", "C G", "C", "F C", "F C", "G C")
        },
        piece("au-clair-de-la-lune", "Au clair de la lune", "Traditional French", 0.5, Stage.REAWAKEN, "folk", "C", bpm = 96.0) {
            rh("C4q C4q C4q D4q | E4h D4h | C4q E4q D4q D4q | C4w | C4q C4q C4q D4q | E4h D4h | C4q E4q D4q D4q | C4w | D4q D4q D4q D4q | A3h A3h | D4q C4q B3q A3q | G3w | C4q C4q C4q D4q | E4h D4h | C4q E4q D4q D4q | C4w")
            lh("C3w | C3h G2h | C3h G2h | C3w | C3w | C3h G2h | C3h G2h | C3w | G2w | D3w | G2w | G2w | C3w | C3h G2h | C3h G2h | C3w")
            chords("C", "C G", "C G", "C", "C", "C G", "C G", "C", "G", "Dm", "G7", "G", "C", "C G", "C G", "C")
        },
        piece("ode-to-joy", "Ode to Joy", "Ludwig van Beethoven, arr. Keys Again", 0.5, Stage.REAWAKEN, "classical", "C", bpm = 100.0, arranged = true) {
            rh("E4q E4q F4q G4q | G4q F4q E4q D4q | C4q C4q D4q E4q | E4q. D4e D4h | E4q E4q F4q G4q | G4q F4q E4q D4q | C4q C4q D4q E4q | D4q. C4e C4h | D4q D4q E4q C4q | D4q E4e F4e E4q C4q | D4q E4e F4e E4q D4q | C4q D4q G3h | E4q E4q F4q G4q | G4q F4q E4q D4q | C4q C4q D4q E4q | D4q. C4e C4h")
            lh("C3w | G2w | C3w | G2w | C3w | G2w | C3w | G2h C3h | G2h C3h | G2h C3h | G2w | C3h G2h | C3w | G2w | C3w | G2h C3h")
            chords("C", "G", "C", "G", "C", "G", "C", "G C", "G C", "G C", "G", "C G", "C", "G", "C", "G C")
        },
        piece("frere-jacques", "Frère Jacques (round for two hands)", "Traditional French", 1.0, Stage.REAWAKEN, "folk", "C", bpm = 100.0, extraTags = listOf("round", "hand-independence")) {
            rh("C4q D4q E4q C4q | C4q D4q E4q C4q | E4q F4q G4h | E4q F4q G4h | G4e A4e G4e F4e E4q C4q | G4e A4e G4e F4e E4q C4q | C4q G3q C4h | C4q G3q C4h | rw | rw")
            lh("rw | rw | C3q D3q E3q C3q | C3q D3q E3q C3q | E3q F3q G3h | E3q F3q G3h | G3e A3e G3e F3e E3q C3q | G3e A3e G3e F3e E3q C3q | C3q G2q C3h | C3q G2q C3h")
        },
        piece("jingle-bells", "Jingle Bells (chorus)", "James Lord Pierpont", 1.0, Stage.REAWAKEN, "folk", "C", bpm = 112.0) {
            rh("E4q E4q E4h | E4q E4q E4h | E4q G4q C4q. D4e | E4w | F4q F4q F4q. F4e | F4q E4q E4q E4e E4e | E4q D4q D4q E4q | D4h G4h | E4q E4q E4h | E4q E4q E4h | E4q G4q C4q. D4e | E4w | F4q F4q F4q F4q | F4q E4q E4q E4e E4e | G4q G4q F4q D4q | C4w")
            lh("C3w | C3w | C3w | C3w | F2w | C3w | D3w | G2w | C3w | C3w | C3w | C3w | F2w | C3w | G2w | C3w")
            chords("C", "C", "C", "C", "F", "C", "D7", "G7", "C", "C", "C", "C", "F", "C", "G7", "C")
        },
        piece("yankee-doodle", "Yankee Doodle", "Traditional American", 1.0, Stage.REAWAKEN, "folk", "C", bpm = 120.0) {
            rh("C4q C4q D4q E4q | C4q E4q D4q G3q | C4q C4q D4q E4q | C4h B3h | C4q C4q D4q E4q | F4q E4q D4q C4q | B3q G3q A3q B3q | C4h C4h")
            lh("C3w | C3h G2h | C3w | C3h G2h | C3w | F2h C3h | G2w | C3w")
            chords("C", "C G", "C", "C G", "C", "F C", "G", "C")
        },

        // ---------------- Rebuild ----------------
        piece("row-row-round", "Row, Row, Row Your Boat (round)", "Traditional", 1.5, Stage.REBUILD, "folk", "C", "6/8", bpm = 99.0, extraTags = listOf("round", "hand-independence", "compound-time")) {
            rh("C4q. C4q. | C4q D4e E4q. | E4q D4e E4q F4e | G4h. | C5e C5e C5e G4e G4e G4e | E4e E4e E4e C4e C4e C4e | G4q F4e E4q D4e | C4h. | rh. | rh.")
            lh("rh. | rh. | C3q. C3q. | C3q D3e E3q. | E3q D3e E3q F3e | G3h. | C4e C4e C4e G3e G3e G3e | E3e E3e E3e C3e C3e C3e | G3q F3e E3q D3e | C3h.")
        },
        piece("amazing-grace", "Amazing Grace", "Traditional American (New Britain)", 1.5, Stage.REBUILD, "folk", "G", "3/4", bpm = 80.0, pickupQuarters = 1.0) {
            rh("D4q | G4h B4e G4e | B4h A4q | G4h E4q | D4h D4q | G4h B4e G4e | B4h A4q | D5h.~ | D5h B4q | D5h B4e G4e | B4h A4q | G4h E4q | D4h D4q | G4h B4e G4e | B4h A4q | G4h.")
            lh("rq | G2h. | G2h. | C3h. | G2h. | G2h. | G2h D3q | D3h. | G2h. | G2h. | G2h. | C3h. | G2h. | G2h. | G2h D3q | G2h.")
            chords("G", "G", "C", "G", "G", "G D", "D", "G", "G", "G", "C", "G", "G", "G D7", "G")
        },
        piece("auld-lang-syne", "Auld Lang Syne", "Traditional Scottish", 1.5, Stage.REBUILD, "folk", "F", bpm = 84.0, pickupQuarters = 1.0) {
            rh("C4q | F4q. F4e F4q A4q | G4q. F4e G4q A4q | F4q. F4e A4q C5q | D5h. D5q | C5q. A4e A4q F4q | G4q. F4e G4q A4q | F4q. D4e D4q C4q | F4h.")
            lh("rq | F2w | C3w | F2w | Bb2w | F2w | C3w | Bb2h C3h | F2h.")
            chords("F", "C7", "F", "Bb", "F", "C7", "Bb C7", "F")
        },
        piece("greensleeves", "Greensleeves", "Traditional English", 2.0, Stage.REBUILD, "folk", "Am", "3/4", bpm = 96.0, pickupQuarters = 1.0) {
            rh("A4q | C5h D5q | E5q. F5e E5q | D5h B4q | G4q. A4e B4q | C5h A4q | A4q. G#4e A4q | B4h G#4q | E4h A4q | C5h D5q | E5q. F5e E5q | D5h B4q | G4q. A4e B4q | C5q. B4e A4q | G#4q. F#4e G#4q | A4h.")
            lh("rq | A2h. | C3h. | G2h. | E2h. | A2h. | E2h. | E2h. | E2h. | A2h. | C3h. | G2h. | E2h. | A2h. | E2h. | A2h.")
            chords("Am", "C", "G", "Em", "Am", "E", "E", "E", "Am", "C", "G", "Em", "Am", "E", "Am")
        },
        piece("minuet-in-g", "Minuet in G (BWV Anh. 114)", "Christian Petzold, arr. Keys Again", 2.0, Stage.REBUILD, "classical", "G", "3/4", bpm = 108.0, arranged = true) {
            rh("D5q G4e A4e B4e C5e | D5q G4q G4q | E5q C5e D5e E5e F#5e | G5q G4q G4q | C5q D5e C5e B4e A4e | B4q C5e B4e A4e G4e | F#4q G4e A4e B4e G4e | A4h. | D5q G4e A4e B4e C5e | D5q G4q G4q | E5q C5e D5e E5e F#5e | G5q G4q G4q | C5q D5e C5e B4e A4e | B4q C5e B4e A4e G4e | A4q B4e A4e G4e F#4e | G4h.")
            lh("G3h. | B3h. | C4h. | B3h. | A3h. | G3h. | D3h. | D3h. | G3h. | B3h. | C4h. | B3h. | C4h. | B3h. | D3h. | G2h.")
            dynamic(0, 0.0, "mf")
        },
        piece("alberti-morning", "Alberti Morning", "Keys Again (original study)", 2.0, Stage.REBUILD, "classical", "C", bpm = 88.0, extraTags = listOf("alberti-bass")) {
            rh("E5h. D5q | C5h A4h | B4q C5q D5q B4q | C5w | C5h. B4q | A4h F4h | G4q B4q D5q F5q | E5w")
            lh(
                "C3e G3e E3e G3e C3e G3e E3e G3e | F2e C3e A2e C3e F2e C3e A2e C3e | G2e D3e B2e D3e G2e D3e B2e D3e | " +
                    "C3e G3e E3e G3e C3e G3e E3e G3e | A2e E3e C3e E3e A2e E3e C3e E3e | D3e A3e F3e A3e D3e A3e F3e A3e | " +
                    "G2e F3e B2e F3e G2e F3e B2e F3e | C3e G3e E3e G3e C3h",
            )
            chords("C", "F", "G", "C", "Am", "Dm", "G7", "C")
            dynamic(0, 0.0, "p")
        },
        piece("pedal-chorale", "Pedal Chorale", "Keys Again (original study)", 2.0, Stage.REBUILD, "classical", "C", bpm = 72.0, extraTags = listOf("pedalling")) {
            rh("[E4 G4 C5]h [E4 G4 C5]h | [E4 A4 C5]h [E4 A4 C5]h | [F4 A4 C5]h [F4 A4 C5]h | [D4 G4 B4]h [D4 G4 B4]h | [E4 G4 C5]h [C4 E4 G4]h | [C4 F4 A4]h [C4 F4 A4]h | [B3 F4 G4]h [B3 D4 G4]h | [C4 E4 G4]w")
            lh("C3w | A2w | F2w | G2w | C3w | F2w | G2w | C3w")
            chords("C", "Am", "F", "G", "C", "F", "G7 G", "C")
            dynamic(0, 0.0, "mp")
        },
        piece("waltz-in-a-minor", "Little Waltz in A Minor", "Keys Again (original study)", 3.0, Stage.REBUILD, "classical", "Am", "3/4", bpm = 120.0, extraTags = listOf("waltz-bass")) {
            rh("E5q. D5e C5q | D5q F5q A5q | G#5h B4q | A4h. | C5q E5q A5q | A5q. G5e F5q | E5q D5q B4q | A4h.")
            lh("A2q [C3 E3]q [C3 E3]q | D2q [F2 A2]q [F2 A2]q | E2q [G#2 B2]q [G#2 B2]q | A2q [C3 E3]q [C3 E3]q | A2q [C3 E3]q [C3 E3]q | D2q [F2 A2]q [F2 A2]q | E2q [G#2 B2]q [G#2 B2]q | A2q [C3 E3]h")
            chords("Am", "Dm", "E", "Am", "Am", "Dm", "E", "Am")
        },

        // ---------------- Reclaim ----------------
        piece("canon-in-d", "Canon in D (simplified)", "Johann Pachelbel, arr. Keys Again", 3.0, Stage.RECLAIM, "classical", "D", bpm = 64.0, arranged = true) {
            val c1 = "F#5q E5q D5q C#5q | B4q A4q B4q C#5q"
            val c2 = "D5e F#5e A5e G5e F#5e D5e F#5e E5e | D5e B4e D5e A4e G4e B4e A4e G4e"
            val c3 = "[D5 F#5]q [C#5 E5]q [B4 D5]q [A4 C#5]q | [G4 B4]q [F#4 A4]q [G4 B4]q [A4 C#5]q"
            rh("$c1 | $c2 | $c3 | $c2 | [D5 F#5 A5]w")
            val ground = "D3q A2q B2q F#2q | G2q D2q G2q A2q"
            lh("$ground | $ground | $ground | $ground | [D2 D3]w")
            val chordBars = arrayOf("D A Bm F#m", "G D G A")
            chords(*Array(8) { chordBars[it % 2] }, "D")
            dynamic(0, 0.0, "p")
        },
        piece("fur-elise", "Für Elise (opening)", "Ludwig van Beethoven", 4.0, Stage.RECLAIM, "classical", "Am", "3/8", bpm = 72.0, pickupQuarters = 0.5) {
            rh("E5s D#5s | E5s D#5s E5s B4s D5s C5s | A4e rs C4s E4s A4s | B4e rs E4s G#4s B4s | C5e rs E4s E5s D#5s | E5s D#5s E5s B4s D5s C5s | A4e rs C4s E4s A4s | B4e rs E4s C5s B4s | A4q.")
            lh("re | rq. | A2s E3s A3s rs re | E2s E3s G#3s rs re | A2s E3s A3s rs re | rq. | A2s E3s A3s rs re | E2s E3s G#3s rs re | A2s E3s A3s rs re")
            dynamic(0, 0.0, "pp")
        },
        piece("gymnopedie-1", "Gymnopédie No. 1 (opening)", "Erik Satie", 4.0, Stage.RECLAIM, "classical", "D", "3/4", bpm = 72.0) {
            rh("rh. | rh. | rh. | rh. | rq F#5q A5q | G5q F#5q C#5q | B4q C#5q D5q | A4h. | F#4h.~ | F#4h.~ | F#4h.~ | F#4h.")
            lh("G2h. | D2h. | G2h. | D2h. | G2h. | D2h. | G2h. | D2h. | G2h. | D2h. | G2h. | D2h.")
            lh(
                "rq [B3 D4 F#4]h | rq [A3 C#4 F#4]h | rq [B3 D4 F#4]h | rq [A3 C#4 F#4]h | rq [B3 D4 F#4]h | rq [A3 C#4 F#4]h | " +
                    "rq [B3 D4 F#4]h | rq [A3 C#4 F#4]h | rq [B3 D4]h | rq [A3 C#4]h | rq [B3 D4]h | rq [A3 C#4]h",
                voice = 2,
            )
            chords("Gmaj7", "Dmaj7", "Gmaj7", "Dmaj7", "Gmaj7", "Dmaj7", "Gmaj7", "Dmaj7", "Gmaj7", "Dmaj7", "Gmaj7", "Dmaj7")
            dynamic(0, 0.0, "pp")
        },
        piece("syncopation-rag", "Syncopation Rag", "Keys Again (original study)", 4.0, Stage.RECLAIM, "ragtime", "C", bpm = 100.0, extraTags = listOf("syncopation")) {
            rh("C5e E5q E5e rq G5q | A4e C5q C5e rq F5q | B4e D5q D5e rq F5q | E5e G5q E5e C5h | C5e E5q E5e rq G5q | A4e C5q C5e rq F5q | D5e F5q D5e B4q G4q | C5h. rq")
            lh("C3q [E3 G3]q G2q [E3 G3]q | F2q [A2 C3]q C2q [A2 C3]q | G2q [B2 F3]q D2q [B2 F3]q | C3q [E3 G3]q G2q [E3 G3]q | C3q [E3 G3]q G2q [E3 G3]q | F2q [A2 C3]q C2q [A2 C3]q | G2q [B2 F3]q D2q [B2 F3]q | C3q [E3 G3]q C3h")
            chords("C", "F", "G7", "C", "C", "F", "G7", "C")
            dynamic(0, 0.0, "mf")
        },

        // ---------------- Beyond ----------------
        piece("prelude-in-c", "Prelude in C (BWV 846, bars 1–19)", "Johann Sebastian Bach", 5.0, Stage.BEYOND, "classical", "C", bpm = 66.0) {
            val bars = listOf(
                "C4 E4 G4 C5 E5", "C4 D4 A4 D5 F5", "B3 D4 G4 D5 F5", "C4 E4 G4 C5 E5", "C4 E4 A4 E5 A5",
                "C4 D4 F#4 A4 D5", "B3 D4 G4 D5 G5", "B3 C4 E4 G4 C5", "A3 C4 E4 G4 C5", "D3 A3 D4 F#4 C5",
                "G3 B3 D4 G4 B4", "G3 Bb3 E4 G4 C#5", "F3 A3 D4 A4 D5", "F3 Ab3 D4 F4 B4", "E3 G3 C4 G4 C5",
                "E3 F3 A3 C4 F4", "D3 F3 A3 C4 F4", "G2 D3 G3 B3 F4", "C3 E3 G3 C4 E4",
            ).map { it.split(" ") }
            rh(bars.joinToString(" | ") { n -> val fig = "${n[2]}s ${n[3]}s ${n[4]}s ${n[2]}s ${n[3]}s ${n[4]}s"; "re $fig re $fig" })
            lh(bars.joinToString(" | ") { n -> "${n[0]}h ${n[0]}h" })
            lh(bars.joinToString(" | ") { n -> "rs ${n[1]}e.~ ${n[1]}q rs ${n[1]}e.~ ${n[1]}q" }, voice = 2)
            chords("C", "Dm7/C", "G7/B", "C", "Am/C", "D7/C", "G/B", "Cmaj7/B", "Am7", "D7/A", "G", "C#dim7/G", "Dm/F", "Bdim7/F", "C/E", "F/E", "Dm7", "G7", "C")
            dynamic(0, 0.0, "p")
        },
        piece("pop-ballad-in-g", "Four-Chord Ballad in G", "Keys Again (original)", 3.0, Stage.BEYOND, "pop", "G", bpm = 76.0, extraTags = listOf("lead-sheet", "I-V-vi-IV")) {
            rh("B4q A4q G4q D5q | A4h. F#4q | G4q B4q E5q D5q | E5q D5q C5h | B4q. A4e G4q B4q | A4h F#4q A4q | B4q G4q E4h | E4q G4q C5h | B4w")
            lh("G2q D3q G3q D3q | D2q A2q D3q A2q | E2q B2q E3q B2q | C3q G3q C4q G3q | G2q D3q G3q D3q | D2q A2q D3q A2q | E2q B2q E3q B2q | C3q G3q C4q G3q | G2w")
            chords("G", "D", "Em", "C", "G", "D", "Em", "C", "G")
            dynamic(0, 0.0, "mp")
        },
        piece("twelve-bar-blues-in-c", "Twelve-Bar Blues in C", "Keys Again (original)", 4.0, Stage.BEYOND, "blues", "C", bpm = 100.0, extraTags = listOf("improvisation", "boogie-bass")) {
            val cRiffA = "G4e Bb4e C5q Eb5e E5e C5q"
            val cRiffB = "Bb4q G4q rh"
            val fRiffA = "C5e Eb5e F5q Ab5e A5e F5q"
            val fRiffB = "Eb5q C5q rh"
            val gRiffA = "D5e F5e G5q Bb5e B5e G5q"
            rh("$cRiffA | $cRiffB | $cRiffA | $cRiffB | $fRiffA | $fRiffB | $cRiffA | $cRiffB | $gRiffA | $fRiffA | $cRiffA | D5q B4q G4h | [Bb4 C5 E5]w")
            fun boogie(root: String, fifth: String, sixth: String, seventh: String) =
                "[$root $fifth]e [$root $fifth]e [$root $sixth]e [$root $sixth]e [$root $seventh]e [$root $seventh]e [$root $sixth]e [$root $sixth]e"
            val c = boogie("C3", "G3", "A3", "Bb3")
            val f = boogie("F2", "C3", "D3", "Eb3")
            val g = boogie("G2", "D3", "E3", "F3")
            lh("$c | $c | $c | $c | $f | $f | $c | $c | $g | $f | $c | $g | [C3 G3]w")
            chords("C7", "C7", "C7", "C7", "F7", "F7", "C7", "C7", "G7", "F7", "C7", "G7", "C7")
            dynamic(0, 0.0, "mf")
        },
        piece("ii-v-i-study", "ii–V–I Voicing Study", "Keys Again (original)", 5.0, Stage.BEYOND, "jazz", "C", bpm = 80.0, extraTags = listOf("rootless-voicings", "lead-sheet")) {
            rh("[F4 A4 C5 E5]w | [F4 A4 B4 E5]w | [E4 G4 B4 D5]w | [E4 G4 B4 D5]w | [Eb4 G4 Bb4 D5]w | [Eb4 G4 A4 D5]w | [D4 F4 A4 C5]w | [D4 F4 A4 C5]w | [Bb3 D4 F4 A4]w | [Bb3 D4 E4 A4]w | [A3 C4 E4 G4]w | [A3 C4 E4 G4]w")
            lh("D3w | G2w | C3w | C3w | C3w | F2w | Bb2w | Bb2w | G2w | C3w | F2w | F2w")
            chords("Dm7", "G7", "Cmaj7", "Cmaj7", "Cm7", "F7", "Bbmaj7", "Bbmaj7", "Gm7", "C7", "Fmaj7", "Fmaj7")
        },
    )
}
