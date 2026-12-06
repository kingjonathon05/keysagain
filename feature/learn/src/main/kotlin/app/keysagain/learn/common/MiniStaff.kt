package app.keysagain.learn.common

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.material3.MaterialTheme
import app.keysagain.learn.music.Notes

enum class Clef { TREBLE, BASS }

/** Picks the clef a single note reads best in. */
fun clefFor(note: Int): Clef = if (note >= 60) Clef.TREBLE else Clef.BASS

/** Staff position (diatonic steps) and accidental for a MIDI note, spelled with sharps or flats. */
internal data class StaffNote(val step: Int, val accidental: Char?)

internal fun staffNote(note: Int, preferFlats: Boolean): StaffNote {
    val name = Notes.name(note, preferFlats)
    val letter = "CDEFGAB".indexOf(name[0])
    val acc = name.getOrNull(1)?.takeIf { it == '#' || it == 'b' }
    val octave = note / 12 - 1
    return StaffNote(octave * 7 + letter, acc)
}

/**
 * A small engraved staff for flashcards and quiz prompts (single notes, chords or short sequences).
 * Self-contained so answer screens read correctly regardless of the full notation renderer.
 *
 * [groups] are drawn left to right; notes inside a group are stacked as a chord.
 */
@Composable
fun MiniStaff(
    groups: List<List<Int>>,
    clef: Clef,
    modifier: Modifier = Modifier,
    preferFlats: Boolean = false,
    noteColors: List<Color?> = emptyList(),
    label: String? = null,
) {
    val ink = MaterialTheme.colorScheme.onSurface
    val measurer = rememberTextMeasurer()
    val clefGlyph = if (clef == Clef.TREBLE) "𝄞" else "𝄢"
    val description = label ?: groups.joinToString(", ") { g -> g.joinToString("+") { Notes.name(it, preferFlats) } }
    val spelled = remember(groups, preferFlats) { groups.map { g -> g.map { staffNote(it, preferFlats) } } }
    Canvas(modifier.semantics { contentDescription = "Staff, ${clef.name.lowercase()} clef: $description" }) {
        val gap = (size.height / 10f).coerceAtMost(size.width / 14f)
        val bottomY = size.height / 2 + 2 * gap
        val bottomStep = if (clef == Clef.TREBLE) 30 else 18 // E4 / G2
        val left = gap * 0.5f
        val right = size.width - gap * 0.5f
        for (i in 0 until 5) {
            val y = bottomY - i * gap
            drawLine(ink, Offset(left, y), Offset(right, y), strokeWidth = gap * 0.08f)
        }
        val clefStyle = TextStyle(fontSize = (gap * (if (clef == Clef.TREBLE) 4.4f else 3.2f)).toSp(), color = ink)
        val clefLayout = measurer.measure(clefGlyph, clefStyle)
        val clefY = if (clef == Clef.TREBLE) bottomY - gap * 5.2f else bottomY - gap * 4.1f
        drawText(clefLayout, topLeft = Offset(left + gap * 0.3f, clefY))
        val startX = left + gap * 4f
        val slot = if (spelled.isEmpty()) 0f else (right - startX - gap) / spelled.size
        spelled.forEachIndexed { gi, group ->
            val cx = startX + slot * (gi + 0.5f)
            val color = noteColors.getOrNull(gi) ?: ink
            for (n in group) {
                val rel = n.step - bottomStep
                val y = bottomY - rel * gap / 2f
                // Ledger lines.
                if (rel < -1) { var s = -2; while (s >= rel) { val ly = bottomY - s * gap / 2f; drawLine(ink, Offset(cx - gap * 0.95f, ly), Offset(cx + gap * 0.95f, ly), gap * 0.08f); s -= 2 } }
                if (rel > 9) { var s = 10; while (s <= rel) { val ly = bottomY - s * gap / 2f; drawLine(ink, Offset(cx - gap * 0.95f, ly), Offset(cx + gap * 0.95f, ly), gap * 0.08f); s += 2 } }
                noteHead(cx, y, gap, color)
                n.accidental?.let { acc ->
                    val glyph = if (acc == '#') "♯" else "♭"
                    val layout = measurer.measure(glyph, TextStyle(fontSize = (gap * 2.0f).toSp(), color = color))
                    drawText(layout, topLeft = Offset(cx - gap * 2.1f, y - layout.size.height / 2f - if (acc == 'b') gap * 0.4f else 0f))
                }
            }
            // Stem for single notes / chords: up when below the middle line.
            if (group.isNotEmpty()) {
                val steps = group.map { it.step - bottomStep }
                val up = steps.average() < 4
                val x = if (up) cx + gap * 0.62f else cx - gap * 0.62f
                val yA = bottomY - (if (up) steps.min() else steps.max()) * gap / 2f
                val yB = bottomY - (if (up) steps.max() + 7 else steps.min() - 7) * gap / 2f
                drawLine(color, Offset(x, yA), Offset(x, yB), gap * 0.1f)
            }
        }
    }
}

private fun DrawScope.noteHead(cx: Float, cy: Float, gap: Float, color: Color) {
    rotate(-20f, pivot = Offset(cx, cy)) {
        drawOval(color, topLeft = Offset(cx - gap * 0.66f, cy - gap * 0.46f), size = Size(gap * 1.32f, gap * 0.92f))
    }
}
