package app.keysagain.coach.ui

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.keysagain.coach.CoachClock
import app.keysagain.coach.plan.PlanRefs
import app.keysagain.coach.voice.VoicePrefs
import app.keysagain.coach.work.WeeklyReportSchedule
import app.keysagain.model.CoachLlm
import app.keysagain.model.CoachMessage
import app.keysagain.model.CoachMessageKind
import app.keysagain.model.CoachService
import app.keysagain.model.Curriculum
import app.keysagain.model.DailyPlan
import app.keysagain.model.LessonType
import app.keysagain.model.PieceLibrary
import app.keysagain.model.PlanBlock
import app.keysagain.model.PlanBlockKind
import app.keysagain.model.ReviewKind
import app.keysagain.model.ReviewRepository
import app.keysagain.model.SessionMode
import app.keysagain.model.SessionRepository
import app.keysagain.ui.Routes
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Optional
import javax.inject.Inject
import kotlin.math.roundToInt

data class SessionRow(val id: String, val title: String, val epochMs: Long, val score: Int?, val minutes: Int)

data class CoachBusy(
    val plan: Boolean = false,
    val sending: Boolean = false,
    val report: Boolean = false,
    val explaining: Set<String> = emptySet(),
)

sealed interface CoachEvent {
    data class Navigate(val route: String) : CoachEvent
    data class Speak(val text: String) : CoachEvent
    data class Message(val text: String) : CoachEvent
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class CoachViewModel @Inject constructor(
    private val coach: CoachService,
    sessions: SessionRepository,
    private val reviews: ReviewRepository,
    private val pieces: PieceLibrary,
    private val curriculum: Optional<Curriculum>,
    llm: CoachLlm,
    private val clock: CoachClock,
    val voice: VoicePrefs,
    @ApplicationContext context: Context,
) : ViewModel() {

    val today: Long = clock.today()

    val plan: StateFlow<DailyPlan?> = coach.observePlan(today).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val messages: StateFlow<List<CoachMessage>> = coach.observeMessages()
        .mapLatest { l -> l.sortedBy { it.epochMs } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val recentSessions: StateFlow<List<SessionRow>> = sessions.observeSessions(clock.startOfDayMs(today - 14))
        .mapLatest { list ->
            list.sortedByDescending { it.startEpochMs }.take(12).map { s ->
                val title = s.pieceId?.let { runCatching { pieces.piece(it)?.title }.getOrNull() }
                    ?: s.lessonId?.let { id -> curriculum.orElse(null)?.lesson(id)?.title }
                    ?: modeTitle(s.mode)
                SessionRow(s.id, title, s.startEpochMs, s.overallScore?.roundToInt(), ((s.durationMs + 30_000) / 60_000).toInt())
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val llmConfigured: StateFlow<Boolean> = llm.isConfigured

    private val _busy = MutableStateFlow(CoachBusy())
    val busy: StateFlow<CoachBusy> = _busy.asStateFlow()

    /** Latest explanation per session id shown inline under the session. */
    private val _explanations = MutableStateFlow<Map<String, String>>(emptyMap())
    val explanations: StateFlow<Map<String, String>> = _explanations.asStateFlow()

    private val _events = Channel<CoachEvent>(Channel.BUFFERED)
    val events: Flow<CoachEvent> = _events.receiveAsFlow()

    init {
        runCatching { WeeklyReportSchedule.ensureScheduled(context) }
        viewModelScope.launch {
            if (coach.observePlan(today).first() == null) generatePlan(regenerate = false)
        }
    }

    fun regeneratePlan() = viewModelScope.launch { generatePlan(regenerate = true) }

    private suspend fun generatePlan(regenerate: Boolean) {
        if (_busy.value.plan) return
        _busy.update { it.copy(plan = true) }
        try {
            coach.planFor(today, regenerate)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _events.trySend(CoachEvent.Message("Couldn't make a plan: ${e.message ?: "unknown error"}"))
        } finally {
            _busy.update { it.copy(plan = false) }
        }
    }

    fun toggleDone(index: Int) = viewModelScope.launch {
        val p = plan.value ?: return@launch
        if (index !in p.blocks.indices) return@launch
        val blocks = p.blocks.toMutableList()
        blocks[index] = blocks[index].copy(done = !blocks[index].done)
        coach.savePlan(p.copy(blocks = blocks))
    }

    fun openBlock(block: PlanBlock) = viewModelScope.launch {
        _events.trySend(CoachEvent.Navigate(routeFor(block)))
    }

    fun send(text: String, spoken: Boolean = false) {
        val t = text.trim()
        if (t.isEmpty() || _busy.value.sending) return
        viewModelScope.launch {
            _busy.update { it.copy(sending = true) }
            try {
                val reply = coach.chat(t)
                if (voice.speakEnabled.value || spoken) _events.trySend(CoachEvent.Speak(reply.text))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _events.trySend(CoachEvent.Message("Message not sent: ${e.message ?: "unknown error"}"))
            } finally {
                _busy.update { it.copy(sending = false) }
            }
        }
    }

    fun explain(sessionId: String) {
        if (sessionId in _busy.value.explaining) return
        viewModelScope.launch {
            _busy.update { it.copy(explaining = it.explaining + sessionId) }
            try {
                val text = coach.explain(sessionId)
                _explanations.update { it + (sessionId to text) }
                if (voice.speakEnabled.value) _events.trySend(CoachEvent.Speak(text))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _events.trySend(CoachEvent.Message("Couldn't explain that session: ${e.message ?: "unknown error"}"))
            } finally {
                _busy.update { it.copy(explaining = it.explaining - sessionId) }
            }
        }
    }

    /** On-demand report over the last seven days. */
    fun writeReport() {
        if (_busy.value.report) return
        viewModelScope.launch {
            _busy.update { it.copy(report = true) }
            try {
                val msg = coach.weeklyReport(today - 6)
                if (voice.speakEnabled.value) _events.trySend(CoachEvent.Speak(msg.text))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _events.trySend(CoachEvent.Message("Couldn't write the report: ${e.message ?: "unknown error"}"))
            } finally {
                _busy.update { it.copy(report = false) }
            }
        }
    }

    fun reports(all: List<CoachMessage>) = all.filter { it.kind == CoachMessageKind.WEEKLY_REPORT }.sortedByDescending { it.epochMs }

    /** Where a plan block takes the player: exercise → studio, piece/lesson/review → its screen, else the module. */
    private suspend fun routeFor(block: PlanBlock): String {
        val ref = block.ref
        if (PlanRefs.isExercise(ref)) return Routes.studio(exerciseJson = ref)
        if (ref != null) {
            runCatching { reviews.observeAll().first() }.getOrNull()?.firstOrNull { it.id == ref }?.let { item ->
                return if (item.kind == ReviewKind.PIECE) Routes.studio(pieceId = item.refId, mode = SessionMode.REVIEW.name) else Routes.REPERTOIRE
            }
            curriculum.orElse(null)?.lesson(ref)?.let { lesson ->
                return when (lesson.type) {
                    LessonType.PIECE -> Routes.studio(pieceId = lesson.contentRef, mode = SessionMode.LESSON.name)
                    LessonType.THEORY -> Routes.THEORY
                    LessonType.EAR -> Routes.EAR
                    LessonType.SIGHT_READING, LessonType.READING -> Routes.SIGHT_READING
                    LessonType.TECHNIQUE -> Routes.GYM
                    LessonType.POSTURE -> Routes.POSTURE
                    LessonType.GATE_TEST -> Routes.PATH
                }
            }
            if (runCatching { pieces.piece(ref) }.getOrNull() != null) return Routes.studio(pieceId = ref)
        }
        return when (block.kind) {
            PlanBlockKind.WARM_UP, PlanBlockKind.TECHNIQUE -> Routes.GYM
            PlanBlockKind.READING -> Routes.SIGHT_READING
            PlanBlockKind.PIECE -> Routes.LIBRARY
            PlanBlockKind.REVIEW -> Routes.REPERTOIRE
            PlanBlockKind.THEORY -> Routes.THEORY
            PlanBlockKind.EAR -> Routes.EAR
            PlanBlockKind.FREE -> Routes.STUDIO
        }
    }

    private fun modeTitle(m: SessionMode) = when (m) {
        SessionMode.PLACEMENT -> "Placement test"
        SessionMode.LESSON -> "Lesson"
        SessionMode.PRACTICE_WAIT, SessionMode.PRACTICE_FLOW -> "Practice"
        SessionMode.TECHNIQUE -> "Technique"
        SessionMode.THEORY -> "Theory"
        SessionMode.EAR -> "Ear training"
        SessionMode.SIGHT_READING -> "Sight-reading"
        SessionMode.GAME -> "Game"
        SessionMode.IMPROV -> "Improvisation"
        SessionMode.FREE_PLAY -> "Free play"
        SessionMode.REVIEW -> "Review"
    }
}
