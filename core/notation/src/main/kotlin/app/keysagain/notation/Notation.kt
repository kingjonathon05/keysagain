package app.keysagain.notation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import app.keysagain.model.HandsSetting
import app.keysagain.model.Score
import app.keysagain.model.Verdict
import app.keysagain.model.midi.SmfFile
import app.keysagain.notation.export.MidiExporter
import app.keysagain.notation.export.MusicXmlExporter
import app.keysagain.notation.importer.MidiImporter
import app.keysagain.notation.importer.MusicXmlImporter
import app.keysagain.notation.importer.MxlReader
import app.keysagain.notation.render.FallingNotesCanvas
import app.keysagain.notation.render.PianoKeyboardCanvas
import app.keysagain.notation.render.SheetMusicCanvas

/**
 * FROZEN CONTRACT — notation API used by :feature:learn and :feature:importer.
 * Owner: :core:notation (workstream 2). Signatures are fixed.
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
    /** MIDI note numbers currently held on the keyboard (NoteInput.heldNotes), lit on the keyboard strip. */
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
) = FallingNotesCanvas(state, positionTick, lowestNote, highestNote, modifier, lookaheadMs)

/**
 * Engraved, scrolling sheet music with a live cursor. [onMeasureTap] used for A–B loop picking.
 * [linesVisible] systems are sized to fit the height (1 = portrait, 2 = landscape), limited so a line
 * still holds a couple of measures. With [annotationsEnabled], one pointer (S Pen or finger) draws ink
 * that is saved per score id, the stylus eraser end or side button erases, and two fingers scroll;
 * otherwise a drag scrolls and a tap reports the measure.
 */
@Composable
fun SheetMusicView(
    state: NoteDisplayState,
    positionTick: () -> Long,
    modifier: Modifier = Modifier,
    linesVisible: Int = 1,
    onMeasureTap: (measureIndex: Int) -> Unit = {},
    annotationsEnabled: Boolean = false,
) = SheetMusicCanvas(state, positionTick, modifier, linesVisible, onMeasureTap, annotationsEnabled)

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
) = PianoKeyboardCanvas(lowestNote, highestNote, highlighted, modifier, labels, onKeyDown, onKeyUp)

/** Parsers. Owner: :core:notation. */
object ScoreImport {
    /** Throws IllegalArgumentException (or an XML parse exception) for input that is not MusicXML. */
    fun fromMusicXml(xml: String, id: String): Score = MusicXmlImporter.parse(xml, id)
    /** Handles compressed .mxl too. */
    fun fromMxl(bytes: ByteArray, id: String): Score = MusicXmlImporter.parse(MxlReader.extractXml(bytes), id)
    /** Splits hands by track/channel, falling back to a split point at middle C. */
    fun fromMidi(smf: SmfFile, id: String, title: String): Score = MidiImporter.parse(smf, id, title)
}

/** Writers for export. Owner: :core:notation. */
object ScoreExport {
    /** Partwise MusicXML 4.0 (opens in MuseScore). */
    fun toMusicXml(score: Score): String = MusicXmlExporter.export(score)
    /** Format-1 file: conductor track, then "Right Hand" and "Left Hand" tracks. */
    fun toMidi(score: Score): SmfFile = MidiExporter.export(score)
}
