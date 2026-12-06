package app.keysagain.learn.quiz

import app.keysagain.learn.common.Sound
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class QuizState(
    val question: Question? = null,
    val evaluation: Evaluation = Evaluation(Outcome.PENDING),
    val played: List<Int> = emptyList(),
    val stats: QuizStats = QuizStats(),
    val index: Int = 0,
    val total: Int? = null,
    val attemptsLeft: Int = 0,
    val finished: Boolean = false,
    val playingAudio: Boolean = false,
    val startedNanos: Long = 0,
)

/**
 * Drives a run of questions answered on the keys: judging, retries, auto-advance, audio prompts and
 * stats. [next] supplies question [index] (null ends the run) and sees whether the previous was right,
 * so adaptive callers (placement, arcade) can change level.
 */
class QuizRunner(
    private val scope: CoroutineScope,
    private val sound: Sound,
    private val nanoTime: () -> Long,
    private val held: () -> Set<Int>,
    private val total: Int?,
    private val retries: Int = 0,
    private val autoAdvanceMs: Long = 1_100,
    private val next: (index: Int, lastRight: Boolean?) -> Question?,
) {
    private val _state = MutableStateFlow(QuizState(total = total))
    val state: StateFlow<QuizState> = _state.asStateFlow()

    /** Called once per question when it is decided. */
    var onAnswered: ((Question, Boolean, Long) -> Unit)? = null
    /** Called when the run ends. */
    var onFinished: ((QuizStats) -> Unit)? = null

    private var judge: AnswerJudge? = null
    private var shownAt = 0L
    private var advanceJob: Job? = null
    private var audioJob: Job? = null
    private var decided = false

    fun start() {
        _state.value = QuizState(total = total, startedNanos = nanoTime())
        show(0, null)
    }

    private fun show(index: Int, lastRight: Boolean?) {
        advanceJob?.cancel()
        val q = next(index, lastRight)
        if (q == null) { finish(); return }
        judge = AnswerJudge(q)
        decided = false
        shownAt = nanoTime()
        _state.update { it.copy(question = q, evaluation = Evaluation(Outcome.PENDING), played = emptyList(), index = index, attemptsLeft = retries) }
        if (q.audio.isNotEmpty()) replay()
    }

    fun replay() {
        val q = _state.value.question ?: return
        if (q.audio.isEmpty()) return
        audioJob?.cancel()
        _state.update { it.copy(playingAudio = true) }
        audioJob = scope.launch {
            try { sound.play(q.audio) } finally { _state.update { it.copy(playingAudio = false) } }
        }
    }

    fun onKey(note: Int) {
        val st = _state.value
        val q = st.question ?: return
        val j = judge ?: return
        if (decided || st.finished) return
        val eval = j.onNote(note, nanoTime(), held())
        when (eval.outcome) {
            Outcome.PENDING -> _state.update { it.copy(played = j.playedNotes.toList()) }
            Outcome.RIGHT -> decide(q, true, eval)
            Outcome.WRONG -> if (st.attemptsLeft > 0) {
                j.reset()
                _state.update { it.copy(evaluation = Evaluation(Outcome.WRONG, (eval.message ?: "Not quite.") + " Try again."), played = emptyList(), attemptsLeft = it.attemptsLeft - 1) }
                if (q.audio.isNotEmpty()) scope.launch { delay(600); replay() }
            } else decide(q, false, eval)
        }
    }

    private fun decide(q: Question, right: Boolean, eval: Evaluation) {
        decided = true
        val ms = (nanoTime() - shownAt) / 1_000_000
        _state.update { it.copy(evaluation = eval.copy(message = eval.message ?: if (right) q.explanation.ifBlank { "Right!" } else q.explanation), played = judge?.playedNotes?.toList().orEmpty(), stats = it.stats.record(right, ms)) }
        onAnswered?.invoke(q, right, ms)
        advanceJob = scope.launch {
            delay(if (right) autoAdvanceMs else autoAdvanceMs * 2)
            advance()
        }
    }

    /** Moves on now (Confirm key). Skips an undecided question as wrong. */
    fun advance() {
        val st = _state.value
        val q = st.question ?: return
        if (st.finished) return
        if (!decided) { decide(q, false, Evaluation(Outcome.WRONG, "Skipped. ${q.explanation}")); return }
        advanceJob?.cancel()
        show(st.index + 1, st.evaluation.outcome == Outcome.RIGHT)
    }

    fun finish() {
        advanceJob?.cancel(); audioJob?.cancel()
        _state.update { it.copy(finished = true, playingAudio = false) }
        onFinished?.invoke(_state.value.stats)
    }

    fun elapsedMs(): Long = (nanoTime() - _state.value.startedNanos) / 1_000_000

    fun cancel() { advanceJob?.cancel(); audioJob?.cancel() }
}
