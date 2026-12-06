package app.keysagain.learn.quiz

import app.keysagain.learn.common.AnswerMark
import app.keysagain.learn.common.Clef
import app.keysagain.learn.common.PromptNote
import app.keysagain.learn.music.Notes
import app.keysagain.model.SkillAxis
import kotlin.math.abs

/** What the player must play to answer a question on the keys. */
sealed interface Answer {
    /** One note; [anyOctave] accepts the right pitch class anywhere on the keyboard. */
    data class Note(val note: Int, val anyOctave: Boolean) : Answer
    /** Chord tones held together (any octave/voicing). [bass] pitch class required in the bass when set. */
    data class ChordTones(val pcs: Set<Int>, val bass: Int? = null) : Answer
    /**
     * Notes played in order. [pitchClassOnly] ignores octaves. [rhythmMs] (inter-onset intervals, one fewer
     * than notes) makes the rhythm count too.
     */
    data class Notes(val notes: List<Int>, val pitchClassOnly: Boolean = false, val rhythmMs: List<Long>? = null) : Answer
}

/** Staff shown with a question. */
data class StaffPrompt(val groups: List<List<Int>>, val clef: Clef, val preferFlats: Boolean = false)

data class Question(
    val id: String,
    val prompt: String,
    val answer: Answer,
    val skill: SkillAxis,
    val sub: String? = null,
    val staff: StaffPrompt? = null,
    /** Sound to play when the question appears (ear training), and on replay. */
    val audio: List<PromptNote> = emptyList(),
    /** Shown after answering. */
    val explanation: String = "",
    val level: Int = 1,
)

enum class Outcome { PENDING, RIGHT, WRONG }

data class Evaluation(val outcome: Outcome, val message: String? = null) {
    val mark: AnswerMark get() = when (outcome) { Outcome.RIGHT -> AnswerMark.RIGHT; Outcome.WRONG -> AnswerMark.WRONG; Outcome.PENDING -> AnswerMark.NONE }
}

/**
 * Judges key presses against one [Question]. Pure logic: feed it notes with their times
 * (System.nanoTime-based) and the set of notes currently held.
 */
class AnswerJudge(private val question: Question, private val chordWindowNanos: Long = 700_000_000L) {
    private val played = ArrayList<Int>()
    private val times = ArrayList<Long>()
    private val recent = ArrayList<Pair<Int, Long>>()

    val playedNotes: List<Int> get() = played

    fun reset() { played.clear(); times.clear(); recent.clear() }

    fun onNote(note: Int, timeNanos: Long, held: Set<Int>): Evaluation {
        played += note; times += timeNanos
        return when (val a = question.answer) {
            is Answer.Note -> {
                val ok = if (a.anyOctave) note.mod(12) == a.note.mod(12) else note == a.note
                if (ok) Evaluation(Outcome.RIGHT) else Evaluation(Outcome.WRONG, "You played ${Notes.name(note)}; the answer was ${if (a.anyOctave) Notes.pcName(a.note) else Notes.name(a.note)}.")
            }
            is Answer.ChordTones -> judgeChord(a, note, timeNanos, held)
            is Answer.Notes -> judgeSequence(a)
        }
    }

    private fun judgeChord(a: Answer.ChordTones, note: Int, t: Long, held: Set<Int>): Evaluation {
        recent += note to t
        recent.removeAll { t - it.second > chordWindowNanos }
        val sounding = HashSet<Int>(held)
        recent.forEach { sounding += it.first }
        val pcs = sounding.mapTo(HashSet()) { it.mod(12) }
        val stray = pcs.firstOrNull { it !in a.pcs }
        if (stray != null) return Evaluation(Outcome.WRONG, "${Notes.pcName(stray)} isn't in the chord. It needs ${a.pcs.sorted().joinToString { Notes.pcName(it) }}.")
        if (pcs.containsAll(a.pcs)) {
            val bassPc = sounding.min().mod(12)
            if (a.bass != null && bassPc != a.bass) return Evaluation(Outcome.WRONG, "Right notes, but ${Notes.pcName(a.bass)} should be in the bass.")
            return Evaluation(Outcome.RIGHT)
        }
        return Evaluation(Outcome.PENDING)
    }

    private fun judgeSequence(a: Answer.Notes): Evaluation {
        val i = played.size - 1
        if (i >= a.notes.size) return Evaluation(Outcome.WRONG, "Too many notes.")
        val ok = if (a.pitchClassOnly) played[i].mod(12) == a.notes[i].mod(12) else played[i] == a.notes[i]
        if (!ok) return Evaluation(Outcome.WRONG, "Note ${i + 1} should be ${if (a.pitchClassOnly) Notes.pcName(a.notes[i]) else Notes.name(a.notes[i])}, you played ${Notes.name(played[i])}.")
        if (played.size < a.notes.size) return Evaluation(Outcome.PENDING)
        val rhythm = a.rhythmMs ?: return Evaluation(Outcome.RIGHT)
        val err = RhythmMath.relativeError(rhythm, times)
        return if (err <= RHYTHM_TOLERANCE) Evaluation(Outcome.RIGHT, "Rhythm within ${(err * 100).toInt()}%.")
        else Evaluation(Outcome.WRONG, "Right notes, but the rhythm was ${(err * 100).toInt()}% off.")
    }

    companion object { const val RHYTHM_TOLERANCE = 0.3 }
}

object RhythmMath {
    /**
     * Mean relative error of played inter-onset intervals against [expectedMs], after scaling the
     * played tempo to the expected one (so a steady but slower echo still counts).
     */
    fun relativeError(expectedMs: List<Long>, onsetNanos: List<Long>): Double {
        if (expectedMs.isEmpty() || onsetNanos.size < 2) return 0.0
        val played = DoubleArray(minOf(expectedMs.size, onsetNanos.size - 1)) { (onsetNanos[it + 1] - onsetNanos[it]) / 1e6 }
        val expSum = expectedMs.take(played.size).sum().toDouble()
        val playSum = played.sum()
        if (expSum <= 0 || playSum <= 0) return 1.0
        val scale = expSum / playSum
        var total = 0.0
        for (k in played.indices) total += abs(played[k] * scale - expectedMs[k]) / expectedMs[k].coerceAtLeast(1)
        return total / played.size
    }

    /** Signed timing errors (ms) of [onsetNanos] against a beat grid starting at [gridStartNanos]. */
    fun gridErrors(onsetNanos: List<Long>, gridStartNanos: Long, expectedOffsetsMs: List<Long>): List<Double?> =
        expectedOffsetsMs.map { off ->
            val target = gridStartNanos + off * 1_000_000
            onsetNanos.minByOrNull { abs(it - target) }?.let { (it - target) / 1e6 }?.takeIf { abs(it) < 300 }
        }
}

/** Score keeping for a run of questions (also notes-per-minute for speed drills). */
data class QuizStats(
    val asked: Int = 0,
    val correct: Int = 0,
    val streak: Int = 0,
    val bestStreak: Int = 0,
    val totalAnswerMs: Long = 0,
) {
    fun record(right: Boolean, answerMs: Long): QuizStats {
        val s = if (right) streak + 1 else 0
        return copy(asked = asked + 1, correct = correct + if (right) 1 else 0, streak = s, bestStreak = maxOf(bestStreak, s), totalAnswerMs = totalAnswerMs + answerMs)
    }
    val accuracy: Double get() = if (asked == 0) 0.0 else correct.toDouble() / asked
    val meanAnswerMs: Long get() = if (asked == 0) 0 else totalAnswerMs / asked
    /** Correct answers per minute of answering time. */
    fun notesPerMinute(elapsedMs: Long): Double = if (elapsedMs <= 0) 0.0 else correct * 60_000.0 / elapsedMs
}
