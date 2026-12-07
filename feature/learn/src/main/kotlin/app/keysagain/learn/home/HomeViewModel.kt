package app.keysagain.learn.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.keysagain.learn.common.LearnRoutes
import app.keysagain.learn.common.LearnServices
import app.keysagain.learn.path.LessonLauncher
import app.keysagain.model.ConnectionState
import app.keysagain.model.DailyPlan
import app.keysagain.model.KeyboardProfile
import app.keysagain.model.Piece
import app.keysagain.model.PlanBlock
import app.keysagain.model.PlanBlockKind
import app.keysagain.model.ReviewKind
import app.keysagain.model.Session
import app.keysagain.model.SessionMode
import app.keysagain.model.Stage
import app.keysagain.model.UserProfile
import app.keysagain.ui.Routes
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject

data class PlanItem(val index: Int, val block: PlanBlock, val done: Boolean)

data class HomeState(
    val loading: Boolean = true,
    val profile: UserProfile = UserProfile(),
    val plan: DailyPlan? = null,
    val items: List<PlanItem> = emptyList(),
    val streakDays: Int = 0,
    val minutesToday: Int = 0,
    val currentPiece: Piece? = null,
    val lastSession: Session? = null,
    val reviewsDue: Int = 0,
    val connection: ConnectionState = ConnectionState.Disconnected,
    val planError: String? = null,
) {
    val nextItem: PlanItem? get() = items.firstOrNull { !it.done }
    val planMinutes: Int get() = items.sumOf { it.block.minutes }
    val doneMinutes: Int get() = items.filter { it.done }.sumOf { it.block.minutes }
}

@HiltViewModel
class HomeViewModel @Inject constructor(private val s: LearnServices) : ViewModel() {
    private val today = s.clock.epochDay()
    private val todayStartMs = LocalDate.ofEpochDay(today).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val planFlow = MutableStateFlow<DailyPlan?>(null)
    private val planError = MutableStateFlow<String?>(null)
    private val _navigate = MutableStateFlow<String?>(null)
    /** One-shot navigation requests (first-run onboarding, resolved plan blocks). */
    val navigate: StateFlow<String?> = _navigate.asStateFlow()
    private var onboardingStep = 0

    private val sessions = s.sessions.observeSessions(todayStartMs - 400L * 86_400_000L)
    private val currentPiece = sessions.map { list -> list.firstOrNull { it.pieceId != null } }
        .map { sess -> sess?.pieceId?.let { runCatching { s.pieces.piece(it) }.getOrNull() } }

    val state: StateFlow<HomeState> = combine(
        combine(s.profiles.profile, planFlow, planError, ::Triple),
        sessions,
        currentPiece,
        s.reviews.observeDue(today).map { it.size },
        s.input.connection,
    ) { (profile, plan, error), sess, piece, due, conn ->
        val todays = sess.filter { it.startEpochMs >= todayStartMs }
        HomeState(
            loading = false, profile = profile, plan = plan,
            items = plan?.let { PlanProgress.items(it, todays) }.orEmpty(),
            streakDays = Streaks.current(sess.map { epochDayOf(it.startEpochMs) }.toSet(), today),
            minutesToday = (todays.sumOf { it.durationMs } / 60_000).toInt(),
            currentPiece = piece, lastSession = sess.firstOrNull(), reviewsDue = due, connection = conn, planError = error,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeState())

    init {
        viewModelScope.launch { s.coach.observePlan(today).collect { if (it != null) planFlow.value = it } }
        loadPlan(regenerate = false)
    }

    private fun epochDayOf(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate().toEpochDay()

    fun loadPlan(regenerate: Boolean) {
        viewModelScope.launch {
            planError.value = null
            runCatching { s.coach.planFor(today, regenerate) }
                .onSuccess { planFlow.value = it }
                .onFailure { planError.value = "Couldn't build today's plan. Tap refresh to try again." }
        }
    }

    /**
     * First run: keyboard setup (CONNECT), then the placement test. Called when Home is shown. Offered once per
     * install: someone who backs out isn't sent there again on every launch (Home keeps a "Find your level" card).
     */
    fun checkOnboarding() {
        viewModelScope.launch {
            val profile = s.profiles.profile.first()
            if (profile.placementDone) return@launch
            if (onboardingStep == 0 && s.onboarding.offered) return@launch
            val keyboards: List<KeyboardProfile> = s.profiles.keyboardProfiles.first()
            when {
                onboardingStep == 0 && keyboards.isEmpty() -> { onboardingStep = 1; _navigate.value = Routes.CONNECT }
                onboardingStep <= 1 -> { onboardingStep = 2; s.onboarding.offered = true; _navigate.value = Routes.PLACEMENT }
            }
        }
    }

    fun onNavigated() { _navigate.value = null }

    fun start(item: PlanItem) {
        viewModelScope.launch { _navigate.value = routeFor(item.block) }
    }

    fun toggleDone(item: PlanItem) {
        val plan = state.value.plan ?: return
        val blocks = plan.blocks.toMutableList()
        if (item.index !in blocks.indices) return
        blocks[item.index] = blocks[item.index].copy(done = !item.done)
        val updated = plan.copy(blocks = blocks)
        planFlow.value = updated
        viewModelScope.launch { runCatching { s.coach.savePlan(updated) } }
    }

    fun continuePiece() {
        val piece = state.value.currentPiece ?: run { _navigate.value = Routes.LIBRARY; return }
        _navigate.value = LearnRoutes.studio(pieceId = piece.id, mode = LearnRoutes.MODE_WAIT)
    }

    /** Resolves a plan block to a route: an explicit ref (piece, lesson, exercise, review item) wins, else the block kind. */
    suspend fun routeFor(block: PlanBlock): String {
        val ref = block.ref?.trim()?.takeIf { it.isNotEmpty() }
        if (ref != null) {
            runCatching { s.pieces.piece(ref) }.getOrNull()?.let { return LearnRoutes.studio(pieceId = it.id, mode = LearnRoutes.MODE_WAIT) }
            s.curriculum.lesson(ref)?.let { lesson ->
                val pid = LessonLauncher.candidatePieceId(lesson)
                val exists = pid != null && runCatching { s.pieces.piece(pid) }.getOrNull() != null
                return LessonLauncher.route(lesson, exists)
            }
            LearnRoutes.decodeExercise(ref)?.let { return LearnRoutes.studio(exercise = it, mode = LearnRoutes.MODE_WAIT) }
            val review = runCatching { s.reviews.observeAll().first() }.getOrDefault(emptyList()).find { it.id == ref }
            if (review != null) return when (review.kind) {
                ReviewKind.PIECE -> LearnRoutes.studio(pieceId = review.refId, mode = SessionMode.REVIEW.name)
                ReviewKind.CHORD -> LearnRoutes.theory("chords")
                ReviewKind.INTERVAL -> LearnRoutes.ear("intervals")
                ReviewKind.SCALE -> LearnRoutes.gym("scales")
                ReviewKind.LESSON_SKILL -> s.curriculum.lesson(review.refId)?.let { LessonLauncher.route(it, false) } ?: Routes.PATH
            }
        }
        return when (block.kind) {
            PlanBlockKind.WARM_UP -> LearnRoutes.gym("fivefinger")
            PlanBlockKind.TECHNIQUE -> LearnRoutes.gym("scales")
            PlanBlockKind.READING -> LearnRoutes.sightReading()
            PlanBlockKind.PIECE -> state.value.currentPiece?.let { LearnRoutes.studio(pieceId = it.id, mode = LearnRoutes.MODE_WAIT) } ?: Routes.LIBRARY
            PlanBlockKind.REVIEW -> Routes.REPERTOIRE
            PlanBlockKind.THEORY -> LearnRoutes.theory()
            PlanBlockKind.EAR -> LearnRoutes.ear()
            PlanBlockKind.FREE -> Routes.IMPROV
        }
    }
}

/** Practice-day streaks. */
object Streaks {
    /** Consecutive practice days ending today (or yesterday, if today has no practice yet). */
    fun current(days: Set<Long>, today: Long): Int {
        var d = if (today in days) today else today - 1
        var n = 0
        while (d in days) { n++; d-- }
        return n
    }
}

/** Marks plan blocks done from today's sessions (each session completes at most one block). */
object PlanProgress {
    fun modesFor(kind: PlanBlockKind): Set<SessionMode> = when (kind) {
        PlanBlockKind.WARM_UP, PlanBlockKind.TECHNIQUE -> setOf(SessionMode.TECHNIQUE)
        PlanBlockKind.READING -> setOf(SessionMode.SIGHT_READING)
        PlanBlockKind.PIECE -> setOf(SessionMode.PRACTICE_WAIT, SessionMode.PRACTICE_FLOW, SessionMode.LESSON)
        PlanBlockKind.REVIEW -> setOf(SessionMode.REVIEW)
        PlanBlockKind.THEORY -> setOf(SessionMode.THEORY)
        PlanBlockKind.EAR -> setOf(SessionMode.EAR)
        PlanBlockKind.FREE -> setOf(SessionMode.IMPROV, SessionMode.FREE_PLAY, SessionMode.GAME)
    }

    fun items(plan: DailyPlan, todaysSessions: List<Session>): List<PlanItem> {
        val unused = todaysSessions.sortedBy { it.startEpochMs }.toMutableList()
        val done = BooleanArray(plan.blocks.size) { plan.blocks[it].done }
        // First pass: sessions that name the block's ref.
        plan.blocks.forEachIndexed { i, b ->
            if (done[i] || b.ref == null) return@forEachIndexed
            val match = unused.firstOrNull { it.pieceId == b.ref || it.lessonId == b.ref || it.exerciseId == b.ref }
            if (match != null) { done[i] = true; unused -= match }
        }
        // Second pass: by session mode.
        plan.blocks.forEachIndexed { i, b ->
            if (done[i]) return@forEachIndexed
            val modes = modesFor(b.kind)
            val match = unused.firstOrNull { it.mode in modes || (b.kind == PlanBlockKind.REVIEW && it.pieceId != null && it.mode == SessionMode.PRACTICE_FLOW) }
            if (match != null) { done[i] = true; unused -= match }
        }
        return plan.blocks.mapIndexed { i, b -> PlanItem(i, b, done[i]) }
    }
}

val Stage.label: String get() = when (this) {
    Stage.REAWAKEN -> "Reawaken"
    Stage.REBUILD -> "Rebuild"
    Stage.RECLAIM -> "Reclaim"
    Stage.BEYOND -> "Beyond"
}
