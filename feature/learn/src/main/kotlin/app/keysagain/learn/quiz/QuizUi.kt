package app.keysagain.learn.quiz

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.keysagain.learn.common.AnswerBanner
import app.keysagain.learn.common.MiniStaff
import app.keysagain.learn.common.PromptText
import app.keysagain.learn.common.QuizProgress
import app.keysagain.learn.music.Notes
import app.keysagain.notation.PianoKeyboardView
import app.keysagain.ui.LocalFeedbackColors
import app.keysagain.ui.Spacing

/**
 * A question answered on the keys: prompt, optional staff, played notes, feedback, and an on-screen
 * keyboard as a touch fallback for the real one. Fills the space it is given.
 */
@Composable
fun QuestionPanel(
    state: QuizState,
    onKeyTap: (Int) -> Unit,
    onReplay: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
    lowestNote: Int = 48,
    highestNote: Int = 84,
    showProgress: Boolean = true,
    header: @Composable (() -> Unit)? = null,
) {
    val fb = LocalFeedbackColors.current
    val q = state.question
    Column(modifier.fillMaxSize().padding(Spacing.m), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
        header?.invoke()
        if (showProgress) state.total?.let { QuizProgress(state.index + if (state.evaluation.outcome != Outcome.PENDING) 1 else 0, it, state.stats.correct, Modifier.widthIn(max = 560.dp)) }
        if (q == null) return@Column
        PromptText(q.prompt, sub = q.sub, modifier = Modifier.padding(top = Spacing.s))
        q.staff?.let { st ->
            MiniStaff(st.groups, st.clef, Modifier.widthIn(max = 360.dp).fillMaxWidth().height(150.dp), preferFlats = st.preferFlats)
        }
        if (state.played.isNotEmpty()) {
            Text(state.played.joinToString("  ") { Notes.name(it) }, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        AnswerBanner(state.evaluation.mark, when (state.evaluation.outcome) {
            Outcome.PENDING -> state.evaluation.message ?: if (state.playingAudio) "Listen…" else "Play it on your keyboard or tap the keys below"
            Outcome.RIGHT -> "Right! " + (state.evaluation.message ?: "")
            Outcome.WRONG -> state.evaluation.message ?: "Not quite"
        }, Modifier.widthIn(max = 560.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            if (q.audio.isNotEmpty()) OutlinedButton(onClick = onReplay, enabled = !state.playingAudio) { Icon(Icons.AutoMirrored.Filled.VolumeUp, null); Text(" Hear again") }
            // Skipping is the secondary choice; once answered, Next is the main action.
            if (state.evaluation.outcome == Outcome.PENDING) OutlinedButton(onClick = onNext) { Icon(Icons.Filled.SkipNext, null); Text(" Skip") }
            else Button(onClick = onNext) { Icon(Icons.Filled.SkipNext, null); Text(" Next") }
        }
        Spacer(Modifier.weight(1f))
        val highlights = remember(state.played, state.evaluation, q) {
            val map = HashMap<Int, Color>()
            val wrong = state.evaluation.outcome == Outcome.WRONG
            state.played.forEach { map[it] = if (wrong) fb.wrong else fb.correct }
            if (state.evaluation.outcome != Outcome.PENDING) answerNotes(q.answer).forEach { if (it !in map) map[it] = fb.keyHighlight }
            map
        }
        PianoKeyboardView(lowestNote, highestNote, highlights, Modifier.fillMaxWidth().height(110.dp), labels = true, onKeyDown = onKeyTap)
    }
}

/** Concrete notes to light up for an answer (pitch-class answers shown around middle C). */
fun answerNotes(a: Answer): List<Int> = when (a) {
    is Answer.Note -> listOf(if (a.anyOctave) 60 + a.note.mod(12) else a.note)
    is Answer.ChordTones -> a.pcs.map { 60 + it }
    is Answer.Notes -> if (a.pitchClassOnly) a.notes.map { 48 + it.mod(12) } else a.notes
}

/** Final score card for a run of questions. */
@Composable
fun QuizSummary(stats: QuizStats, title: String, modifier: Modifier = Modifier, extra: String? = null, onAgain: () -> Unit, onDone: () -> Unit) {
    Column(modifier.fillMaxWidth().padding(Spacing.l), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
        Text(title, style = MaterialTheme.typography.headlineSmall)
        Text("${stats.correct} / ${stats.asked} right", style = MaterialTheme.typography.displaySmall)
        Text("Best streak ${stats.bestStreak} · average ${stats.meanAnswerMs / 100 / 10.0}s per answer", style = MaterialTheme.typography.bodyMedium)
        extra?.let { Text(it, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary) }
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            Button(onClick = onAgain) { Text("Again") }
            OutlinedButton(onClick = onDone) { Text("Done") }
        }
    }
}
