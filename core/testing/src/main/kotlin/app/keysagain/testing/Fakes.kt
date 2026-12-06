package app.keysagain.testing

import app.keysagain.model.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/** In-memory fakes for every repository/service contract, for tests and previews. */

class FakeSessionRepository : SessionRepository {
    val sessions = MutableStateFlow<List<Session>>(emptyList())
    val notes = mutableMapOf<String, List<ScoredNote>>()
    val recordings = mutableMapOf<String, Recording>()
    override suspend fun save(session: Session, notes: List<ScoredNote>, recording: Recording?) {
        sessions.value = sessions.value.filterNot { it.id == session.id } + session
        this.notes[session.id] = notes
        recording?.let { recordings[session.id] = it }
    }
    override fun observeSessions(sinceEpochMs: Long): Flow<List<Session>> = sessions.map { l -> l.filter { it.startEpochMs >= sinceEpochMs }.sortedByDescending { it.startEpochMs } }
    override suspend fun session(id: String) = sessions.value.find { it.id == id }
    override suspend fun notes(sessionId: String) = notes[sessionId].orEmpty()
    override suspend fun recording(sessionId: String) = recordings[sessionId]
}

class FakeProfileRepository(initial: UserProfile = UserProfile()) : ProfileRepository {
    private val _profile = MutableStateFlow(initial)
    override val profile: Flow<UserProfile> = _profile
    override suspend fun update(transform: (UserProfile) -> UserProfile) { _profile.value = transform(_profile.value) }
    private val _keyboards = MutableStateFlow<List<KeyboardProfile>>(emptyList())
    override val keyboardProfiles: Flow<List<KeyboardProfile>> = _keyboards
    override suspend fun saveKeyboardProfile(profile: KeyboardProfile) { _keyboards.value = _keyboards.value.filterNot { it.id == profile.id } + profile }
    override suspend fun deleteKeyboardProfile(id: String) { _keyboards.value = _keyboards.value.filterNot { it.id == id } }
    private val _skills = MutableStateFlow<List<SkillSnapshot>>(emptyList())
    override fun observeSkillHistory(): Flow<List<SkillSnapshot>> = _skills
    override suspend fun saveSkillSnapshot(snapshot: SkillSnapshot) { _skills.value = _skills.value.filterNot { it.epochDay == snapshot.epochDay } + snapshot }
    private val _ach = MutableStateFlow<List<Achievement>>(emptyList())
    override val achievements: Flow<List<Achievement>> = _ach
    override suspend fun award(achievement: Achievement) { _ach.value = _ach.value + achievement }
}

class FakeReviewRepository : ReviewRepository {
    val items = MutableStateFlow<List<ReviewItem>>(emptyList())
    override fun observeDue(todayEpochDay: Long) = items.map { l -> l.filter { it.dueEpochDay <= todayEpochDay } }
    override fun observeAll(): Flow<List<ReviewItem>> = items
    override suspend fun upsert(item: ReviewItem) { items.value = items.value.filterNot { it.id == item.id } + item }
    override suspend fun grade(id: String, grade: Int, todayEpochDay: Long) {
        val i = items.value.find { it.id == id } ?: return
        val next = if (grade < 3) 1.0 else i.intervalDays * i.ease
        upsert(i.copy(intervalDays = next, dueEpochDay = todayEpochDay + next.toLong(), repetitions = i.repetitions + 1))
    }
}

class FakePieceLibrary(initial: List<Pair<Piece, Score>> = emptyList()) : PieceLibrary {
    private val store = MutableStateFlow(initial.associate { it.first.id to it })
    override fun observePieces() = store.map { m -> m.values.map { it.first } }
    override suspend fun piece(id: String) = store.value[id]?.first
    override suspend fun score(pieceId: String) = store.value[pieceId]?.second
    override suspend fun add(piece: Piece, score: Score): Piece { store.value = store.value + (piece.id to (piece to score)); return piece }
}

class FakeSongRepository : SongRepository {
    val songs = MutableStateFlow<List<Song>>(emptyList())
    override fun observeWishlist(): Flow<List<Song>> = songs
    override suspend fun upsert(songs: List<Song>) { val ids = songs.map { it.spotifyTrackId }.toSet(); this.songs.value = this.songs.value.filterNot { it.spotifyTrackId in ids } + songs }
    override suspend fun link(spotifyTrackId: String, pieceId: String) { songs.value = songs.value.map { if (it.spotifyTrackId == spotifyTrackId) it.copy(linkedPieceId = pieceId, wishlistStatus = WishlistStatus.HAVE_NOTES) else it } }
    override suspend fun setStatus(spotifyTrackId: String, status: WishlistStatus) { songs.value = songs.value.map { if (it.spotifyTrackId == spotifyTrackId) it.copy(wishlistStatus = status) else it } }
}

class FakeCoachStore : CoachStore {
    val messages = MutableStateFlow<List<CoachMessage>>(emptyList())
    val plans = MutableStateFlow<Map<Long, DailyPlan>>(emptyMap())
    override fun observeMessages(): Flow<List<CoachMessage>> = messages
    override suspend fun add(message: CoachMessage) { messages.value = messages.value + message }
    override fun observePlan(epochDay: Long) = plans.map { it[epochDay] }
    override suspend fun savePlan(plan: DailyPlan) { plans.value = plans.value + (plan.epochDay to plan) }
}

class FakeCoachService(private val store: FakeCoachStore = FakeCoachStore()) : CoachService {
    override fun observeMessages() = store.observeMessages()
    override fun observePlan(epochDay: Long) = store.observePlan(epochDay)
    override suspend fun planFor(epochDay: Long, regenerate: Boolean): DailyPlan =
        store.plans.value[epochDay]?.takeUnless { regenerate } ?: DailyPlan(
            epochDay,
            listOf(
                PlanBlock(PlanBlockKind.WARM_UP, 2, "Five-finger warm-up in C"),
                PlanBlock(PlanBlockKind.TECHNIQUE, 3, "C major scale, hands separate"),
                PlanBlock(PlanBlockKind.READING, 3, "Sight-reading"),
                PlanBlock(PlanBlockKind.PIECE, 5, "Current piece"),
                PlanBlock(PlanBlockKind.REVIEW, 2, "Review"),
            ),
        ).also { store.savePlan(it) }
    override suspend fun savePlan(plan: DailyPlan) = store.savePlan(plan)
    override suspend fun explain(sessionId: String) = "Fake explanation for $sessionId"
    override suspend fun chat(message: String) = CoachMessage("c${message.hashCode()}", 0, CoachMessageKind.CHAT_COACH, "Fake reply").also { store.add(it) }
    override suspend fun weeklyReport(weekStartEpochDay: Long) = CoachMessage("w$weekStartEpochDay", 0, CoachMessageKind.WEEKLY_REPORT, "Fake weekly report")
}

/** Builds small scores for tests: a C major scale, a chord sequence, and "Ode to Joy" opening. */
object TestScores {
    fun fromPitches(id: String, rightHand: List<Int>, leftHand: List<Int> = emptyList(), quarterTicks: Int = 480, bpm: Double = 100.0): Score {
        var nid = 0
        val notes = rightHand.mapIndexed { i, p -> ScoreNote(nid++, p, i * quarterTicks.toLong(), quarterTicks.toLong(), Hand.RIGHT, measureIndex = i / 4) } +
            leftHand.mapIndexed { i, p -> ScoreNote(nid++, p, i * quarterTicks.toLong(), quarterTicks.toLong(), Hand.LEFT, measureIndex = i / 4) }
        val len = maxOf(rightHand.size, leftHand.size)
        val bars = (len + 3) / 4
        val measures = (0 until bars).map { Measure(it, it + 1, it * 4L * quarterTicks, 4L * quarterTicks, TimeSignature(4, 4)) }
        return Score(id, id, notes = notes.sortedWith(compareBy({ it.startTick }, { it.pitch })), measures = measures, tempos = listOf(TempoChange(0, bpm)), ticksPerQuarter = quarterTicks)
    }

    val cMajorScale get() = fromPitches("c-major-scale", listOf(60, 62, 64, 65, 67, 69, 71, 72))
    val odeToJoy get() = fromPitches("ode-to-joy", listOf(64, 64, 65, 67, 67, 65, 64, 62, 60, 60, 62, 64, 64, 62, 62), leftHand = listOf(48, 48, 48, 48, 43, 43, 43, 43, 48, 48, 48, 48, 43, 43, 43))
}

class FakeCoachLlm(var reply: (String) -> String = { "Fake coach reply" }) : CoachLlm {
    override val isConfigured = MutableStateFlow(true)
    val calls = mutableListOf<Pair<String, List<LlmMessage>>>()
    override suspend fun complete(system: String, messages: List<LlmMessage>, maxTokens: Int): String {
        calls += system to messages; return reply(messages.lastOrNull()?.content.orEmpty())
    }
}

class FakeUserPieceStore : UserPieceStore {
    private val store = MutableStateFlow<Map<String, Pair<Piece, Score>>>(emptyMap())
    override fun observePieces() = store.map { m -> m.values.map { it.first } }
    override suspend fun piece(id: String) = store.value[id]?.first
    override suspend fun score(pieceId: String) = store.value[pieceId]?.second
    override suspend fun save(piece: Piece, score: Score) { store.value = store.value + (piece.id to (piece to score)) }
    override suspend fun delete(id: String) { store.value = store.value - id }
}
