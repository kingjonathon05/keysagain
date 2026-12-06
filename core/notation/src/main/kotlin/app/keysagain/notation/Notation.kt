package app.keysagain.notation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import app.keysagain.model.HandsSetting
import app.keysagain.model.Score
import app.keysagain.model.Verdict
import app.keysagain.model.midi.SmfFile
import app.keysagain.ui.NotBuiltYet

/**
 * FROZEN CONTRACT — notation API used by :feature:learn and :feature:importer.
 * Owner: :core:notation (workstream 2). Signatures are fixed; bodies are step-zero stubs.
 *
 * [positionTick] is read every frame (120 fps) — pass a lambda backed by the scoring run's
 * position plus interpolation, never a recomposing State.
 */
@Immutable
data class NoteDisplayState(
    val score: Score,
    val hands: HandsSetting = HandsSetting.BOTH,
    /** Verdicts per ScoreNote.id for notes already judged. */
    val results: Map<Int, Set<Verdict>> = emptyMap(),
    /** ScoreNote ids the player should play next. */
    val nextExpected: Set<Int> = emptySet(),
    val heldNotes: Set<Int> = emptySet(),
    val showFingering: Boolean = true,
    val loopStartTick: Long? = null,
    val loopEndTick: Long? = null,
    /** Per-measure error rate 0..1 for the heatmap overlay; empty = no heatmap. */
    val heatmap: Map<Int, Float> = emptyMap(),
)

/** Game-style falling notes over a keyboard strip, drawn on Canvas at display refresh rate. */
@Composable
fun FallingNotesView(
    state: NoteDisplayState,
    positionTick: () -> Long,
    lowestNote: Int,
    highestNote: Int,
    modifier: Modifier = Modifier,
    lookaheadMs: Double = 3000.0,
) { NotBuiltYet("Falling notes") }

/** Engraved, scrolling sheet music with a live cursor. [onMeasureTap] used for A–B loop picking. */
@Composable
fun SheetMusicView(
    state: NoteDisplayState,
    positionTick: () -> Long,
    modifier: Modifier = Modifier,
    linesVisible: Int = 1,
    onMeasureTap: (measureIndex: Int) -> Unit = {},
    annotationsEnabled: Boolean = false,
) { NotBuiltYet("Sheet music") }

/** On-screen piano strip. [highlighted] colours keys; [onKey] makes it tappable (touch fallback for the real keyboard). */
@Composable
fun PianoKeyboardView(
    lowestNote: Int,
    highestNote: Int,
    highlighted: Map<Int, Color> = emptyMap(),
    modifier: Modifier = Modifier,
    labels: Boolean = false,
    onKeyDown: ((note: Int) -> Unit)? = null,
    onKeyUp: ((note: Int) -> Unit)? = null,
) { NotBuiltYet("Keyboard") }

/** Parsers. Owner: :core:notation. */
object ScoreImport {
    fun fromMusicXml(xml: String, id: String): Score = TODO("workstream 2")
    /** Handles compressed .mxl too. */
    fun fromMxl(bytes: ByteArray, id: String): Score = TODO("workstream 2")
    /** Splits hands by track/channel, falling back to a split point at middle C. */
    fun fromMidi(smf: SmfFile, id: String, title: String): Score = TODO("workstream 2")
}

/** Writers for export. Owner: :core:notation. */
object ScoreExport {
    fun toMusicXml(score: Score): String = TODO("workstream 2")
    fun toMidi(score: Score): SmfFile = TODO("workstream 2")
}
