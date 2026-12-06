package app.keysagain.notation

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.keysagain.model.Hand
import app.keysagain.model.Measure
import app.keysagain.model.Score
import app.keysagain.model.ScoreNote
import app.keysagain.model.TempoChange
import app.keysagain.model.TimeSignature
import app.keysagain.model.Verdict
import app.keysagain.ui.KeysAgainTheme

private val previewScore: Score by lazy {
    val rh = listOf(64, 64, 65, 67, 67, 65, 64, 62, 60, 60, 62, 64, 64, 62, 62)
    val lh = listOf(48, 43, 48, 43)
    var id = 0
    val notes = rh.mapIndexed { i, p -> ScoreNote(id++, p, i * 480L, 480L, Hand.RIGHT, measureIndex = i / 4, finger = if (i % 4 == 0) 3 else null) } +
        lh.mapIndexed { i, p -> ScoreNote(id++, p, i * 1920L, 1920L, Hand.LEFT, measureIndex = i) }
    Score(
        id = "preview", title = "Ode to Joy",
        notes = notes.sortedWith(compareBy({ it.startTick }, { it.pitch })).mapIndexed { i, n -> n.copy(id = i) },
        measures = (0 until 4).map { Measure(it, it + 1, it * 1920L, 1920L, TimeSignature(4, 4)) },
        tempos = listOf(TempoChange(0, 100.0)),
    )
}

private val previewState get() = NoteDisplayState(
    score = previewScore,
    results = mapOf(0 to emptySet(), 1 to setOf(Verdict.LATE), 2 to setOf(Verdict.WRONG_NOTE)),
    nextExpected = setOf(3, 4),
    heatmap = mapOf(0 to 0.1f, 1 to 0.6f),
)

@Preview(widthDp = 800, heightDp = 400)
@Composable
private fun SheetPreview() = KeysAgainTheme {
    SheetMusicView(previewState, positionTick = { 1400L }, modifier = Modifier.fillMaxWidth().height(400.dp), linesVisible = 2)
}

@Preview(widthDp = 400, heightDp = 700)
@Composable
private fun FallingPreview() = KeysAgainTheme {
    FallingNotesView(previewState, positionTick = { 900L }, lowestNote = 36, highestNote = 84)
}

@Preview(widthDp = 600, heightDp = 120)
@Composable
private fun KeyboardPreview() = KeysAgainTheme {
    Column {
        PianoKeyboardView(48, 72, highlighted = mapOf(60 to Color(0xFF2E9E5B), 64 to Color(0xFFFFC93C)), labels = true, onKeyDown = {}, onKeyUp = {})
    }
}
