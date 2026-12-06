package app.keysagain.coach

import app.keysagain.coach.analysis.Finding
import app.keysagain.coach.analysis.MistakeAnalysis
import app.keysagain.coach.analysis.MistakeAnalyzer
import app.keysagain.coach.analysis.NotePositions
import app.keysagain.coach.digest.CoachContext
import app.keysagain.coach.digest.PieceFinding
import app.keysagain.model.CoachStore
import app.keysagain.model.Curriculum
import app.keysagain.model.ExerciseGenerator
import app.keysagain.model.Lesson
import app.keysagain.model.PieceLibrary
import app.keysagain.model.ProfileRepository
import app.keysagain.model.ReviewKind
import app.keysagain.model.ReviewRepository
import app.keysagain.model.Session
import app.keysagain.model.SessionRepository
import app.keysagain.model.Stage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.util.Optional
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Gathers a [CoachContext] from the repositories and runs [MistakeAnalyzer] over recent sessions.
 * Analyses are cached per session id (sessions are immutable once saved), so chat turns stay cheap.
 * Curriculum and ExerciseGenerator are optional: until :core:content binds them the coach plans without lessons.
 */
@Singleton
class CoachContextLoader @Inject constructor(
    private val sessions: SessionRepository,
    private val profiles: ProfileRepository,
    private val reviews: ReviewRepository,
    private val pieces: PieceLibrary,
    private val store: CoachStore,
    private val curriculum: Optional<Curriculum>,
    private val exerciseGenerator: Optional<ExerciseGenerator>,
    private val clock: CoachClock,
) {
    private val analyzer = MistakeAnalyzer()
    private val analysisCache = object : LinkedHashMap<String, MistakeAnalysis>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MistakeAnalysis>?) = size > 48
    }
    private val positionsCache = object : LinkedHashMap<String, NotePositions?>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, NotePositions?>?) = size > 12
    }

    /**
     * @param forDay the day the context is for (plans may be made for tomorrow).
     * @param sinceEpochDay load sessions from this day on (default: four weeks back).
     */
    suspend fun load(forDay: Long = clock.today(), sinceEpochDay: Long = forDay - HISTORY_DAYS): CoachContext {
        val profile = profiles.profile.first()
        val all = sessions.observeSessions(0).first()
        val sinceMs = clock.startOfDayMs(minOf(sinceEpochDay, forDay - HISTORY_DAYS))
        val recent = all.filter { it.startEpochMs >= sinceMs }.sortedByDescending { it.startEpochMs }
        val due = reviews.observeDue(forDay).first().sortedWith(compareBy({ it.dueEpochDay }, { it.ease }))

        val (current, upcoming) = lessons(profile.stage, all)

        val library = runCatching { pieces.observePieces().first() }.getOrDefault(emptyList()).associateBy { it.id }
        val wanted = buildSet {
            recent.mapNotNullTo(this) { it.pieceId }
            due.filter { it.kind == ReviewKind.PIECE }.mapTo(this) { it.refId }
            current?.contentRef?.let { add(it) }
            upcoming.forEach { add(it.contentRef) }
        }
        val titles = HashMap<String, String>()
        for (id in wanted) {
            val p = library[id] ?: runCatching { pieces.piece(id) }.getOrNull()
            if (p != null) titles[id] = p.title
        }

        val tendencies = tendencies(recent, forDay)
        return CoachContext(
            today = forDay,
            profile = profile,
            sessions = recent,
            pieceTitles = titles,
            due = due,
            currentLesson = current,
            upcomingLessons = upcoming,
            tendencies = tendencies,
            skillHistory = profiles.observeSkillHistory().first(),
            generators = exerciseGenerator.orElse(null)?.generators,
            yesterdayPlan = store.observePlan(forDay - 1).first(),
        )
    }

    /** Analysis of one session's judged notes, with beats when the piece's score is available. */
    suspend fun analyze(session: Session): MistakeAnalysis {
        synchronized(analysisCache) { analysisCache[session.id] }?.let { return it }
        val notes = sessions.notes(session.id)
        val positions = session.pieceId?.let { positionsFor(it) }
        val result = withContext(Dispatchers.Default) { analyzer.analyze(notes, positions) }
        synchronized(analysisCache) { analysisCache[session.id] = result }
        return result
    }

    suspend fun pieceTitle(pieceId: String?): String? = pieceId?.let { runCatching { pieces.piece(it)?.title }.getOrNull() }

    private suspend fun positionsFor(pieceId: String): NotePositions? {
        synchronized(positionsCache) { if (positionsCache.containsKey(pieceId)) return positionsCache[pieceId] }
        val score = runCatching { pieces.score(pieceId) }.getOrNull()
        val positions = score?.let { withContext(Dispatchers.Default) { NotePositions(it) } }
        synchronized(positionsCache) { positionsCache[pieceId] = positions }
        return positions
    }

    private suspend fun tendencies(recent: List<Session>, today: Long): List<PieceFinding> {
        val candidates = recent.filter { today - clock.dayOf(it.startEpochMs) in 0..TENDENCY_DAYS }.take(MAX_ANALYSED)
        val found = ArrayList<Pair<PieceFinding, Double>>()
        for (s in candidates) {
            val analysis = analyze(s)
            val daysAgo = (today - clock.dayOf(s.startEpochMs)).toInt().coerceAtLeast(0)
            for (f in analysis.findings.take(2)) {
                found += PieceFinding(f, s.pieceId, s.id, daysAgo) to f.weight / (1.0 + 0.25 * daysAgo)
            }
        }
        // Keep the strongest instance of each kind of problem (same type/hand/piece).
        return found.sortedByDescending { it.second }.map { it.first }
            .distinctBy { Triple(it.finding::class, handOf(it.finding), it.pieceId) }
            .take(8)
    }

    private fun handOf(f: Finding) = when (f) {
        is Finding.BeatTiming -> f.hand
        is Finding.HandTiming -> f.hand
        is Finding.Unsteady -> f.hand
        is Finding.TroubleBars -> f.hand
        is Finding.Dynamics -> f.hand
        is Finding.Duration -> f.hand
        else -> null
    }

    /** Current lesson = first lesson of the stage not yet passed (score ≥ 80 on it or its piece). */
    private fun lessons(stage: Stage, all: List<Session>): Pair<Lesson?, List<Lesson>> {
        val c = curriculum.orElse(null) ?: return null to emptyList()
        val list = runCatching { c.lessonsFor(stage) }.getOrDefault(emptyList()).sortedWith(compareBy({ it.unit }, { it.order }))
        if (list.isEmpty()) return null to emptyList()
        val passedLessons = all.filter { (it.overallScore ?: 0.0) >= PASS_SCORE }.mapNotNullTo(HashSet()) { it.lessonId }
        val passedPieces = all.filter { (it.overallScore ?: 0.0) >= PASS_SCORE }.mapNotNullTo(HashSet()) { it.pieceId }
        val idx = list.indexOfFirst { it.id !in passedLessons && it.contentRef !in passedPieces }
        if (idx < 0) return null to emptyList()
        return list[idx] to list.drop(idx + 1).take(3)
    }

    private companion object {
        const val HISTORY_DAYS = 28L
        const val TENDENCY_DAYS = 7L
        const val MAX_ANALYSED = 5
        const val PASS_SCORE = 80.0
    }
}
