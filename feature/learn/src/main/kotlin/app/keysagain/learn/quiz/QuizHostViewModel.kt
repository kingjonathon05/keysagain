package app.keysagain.learn.quiz

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.keysagain.learn.common.LearnServices
import app.keysagain.model.Session
import app.keysagain.model.SessionMode
import app.keysagain.model.SkillAxis
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlin.random.Random

/**
 * Shared host for topic-based quizzes (theory, ear training): picks a topic, runs 10 questions with
 * a level that adapts to the player, and saves a session when done.
 */
abstract class QuizHostViewModel(
    protected val s: LearnServices,
    private val mode: SessionMode,
    private val lessonId: String?,
    private val questionsPerRun: Int = 10,
    private val retries: Int = 0,
) : ViewModel() {
    private val _topic = MutableStateFlow<Topic?>(null)
    val topic: StateFlow<Topic?> = _topic.asStateFlow()
    private val _runner = MutableStateFlow<QuizRunner?>(null)
    private val _lastResult = MutableStateFlow<QuizStats?>(null)
    val lastResult: StateFlow<QuizStats?> = _lastResult.asStateFlow()

    @OptIn(ExperimentalCoroutinesApi::class)
    val quiz: StateFlow<QuizState?> = _runner.flatMapLatest { it?.state ?: flowOf(null) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private var level = 1
    private var runStreak = 0
    private var startMs = 0L

    /** Starting level for a topic, from the player's skill radar. */
    protected open suspend fun startingLevel(topic: Topic): Int {
        val skills = runCatching { s.profiles.profile.first() }.getOrNull()?.skills.orEmpty()
        val v = skills[topic.skill] ?: return 1
        return (1 + (v / 100.0 * (QuestionBank.MAX_LEVEL - 1))).toInt().coerceIn(1, QuestionBank.MAX_LEVEL)
    }

    fun selectTopic(topic: Topic?) {
        _runner.value?.cancel()
        _runner.value = null
        _lastResult.value = null
        _topic.value = topic
    }

    fun startQuiz() {
        val topic = _topic.value ?: return
        viewModelScope.launch {
            level = startingLevel(topic)
            runStreak = 0
            val rnd = Random(s.clock.nanoTime())
            val runner = QuizRunner(viewModelScope, s.sound, s.clock::nanoTime, { s.input.heldNotes.value }, questionsPerRun, retries) { index, lastRight ->
                if (index >= questionsPerRun) return@QuizRunner null
                if (lastRight == true) { runStreak++; if (runStreak >= 2) { level = (level + 1).coerceAtMost(QuestionBank.MAX_LEVEL); runStreak = 0 } }
                else if (lastRight == false) { runStreak = 0; level = (level - 1).coerceAtLeast(1) }
                QuestionBank.generate(topic, level, rnd)
            }
            runner.onFinished = { stats -> onFinished(topic, stats) }
            startMs = s.clock.epochMs()
            _runner.value = runner
            runner.start()
        }
    }

    private fun onFinished(topic: Topic, stats: QuizStats) {
        _lastResult.value = stats
        if (stats.asked == 0) return
        viewModelScope.launch {
            runCatching {
                s.sessions.save(
                    Session(
                        id = s.newId(mode.name.lowercase()), startEpochMs = startMs, durationMs = s.clock.epochMs() - startMs,
                        mode = mode, lessonId = lessonId, exerciseId = "quiz:${topic.name.lowercase()}",
                        overallScore = stats.accuracy * 100,
                    ),
                    emptyList(),
                )
                nudgeSkill(topic.skill, stats)
            }
        }
    }

    /** Moves the radar axis a little towards this run's result (placement sets the baseline). */
    private suspend fun nudgeSkill(axis: SkillAxis, stats: QuizStats) {
        val observed = (level.toDouble() / QuestionBank.MAX_LEVEL * 100 * (0.5 + stats.accuracy / 2)).coerceIn(0.0, 100.0)
        s.profiles.update { p ->
            val cur = p.skills[axis]
            p.copy(skills = p.skills + (axis to if (cur == null) observed else cur * 0.85 + observed * 0.15))
        }
    }

    fun onKey(note: Int) = _runner.value?.onKey(note)
    fun replay() = _runner.value?.replay()
    fun next() = _runner.value?.advance()
    fun endQuiz() { _runner.value?.finish() }

    override fun onCleared() { _runner.value?.cancel(); super.onCleared() }
}
