package app.keysagain.model

import kotlinx.coroutines.flow.Flow

/**
 * FROZEN CONTRACT — storage and service interfaces. Production owners in KDoc; fakes in :core:testing.
 */

/** Owner: :core:data (Room). */
interface SessionRepository {
    suspend fun save(session: Session, notes: List<ScoredNote>, recording: Recording? = null)
    fun observeSessions(sinceEpochMs: Long = 0): Flow<List<Session>>
    suspend fun session(id: String): Session?
    suspend fun notes(sessionId: String): List<ScoredNote>
    suspend fun recording(sessionId: String): Recording?
}

/** Owner: :core:data (DataStore + Room). */
interface ProfileRepository {
    val profile: Flow<UserProfile>
    suspend fun update(transform: (UserProfile) -> UserProfile)
    val keyboardProfiles: Flow<List<KeyboardProfile>>
    suspend fun saveKeyboardProfile(profile: KeyboardProfile)
    suspend fun deleteKeyboardProfile(id: String)
    fun observeSkillHistory(): Flow<List<SkillSnapshot>>
    suspend fun saveSkillSnapshot(snapshot: SkillSnapshot)
    val achievements: Flow<List<Achievement>>
    suspend fun award(achievement: Achievement)
}

/** Owner: :core:data. SM-2 style spaced repetition. [grade] 0..5. */
interface ReviewRepository {
    fun observeDue(todayEpochDay: Long): Flow<List<ReviewItem>>
    fun observeAll(): Flow<List<ReviewItem>>
    suspend fun upsert(item: ReviewItem)
    suspend fun grade(id: String, grade: Int, todayEpochDay: Long)
}

/** Owner: :core:content for built-ins; :core:data persists user imports. Loads Scores for pieces. */
interface PieceLibrary {
    fun observePieces(): Flow<List<Piece>>
    suspend fun piece(id: String): Piece?
    suspend fun score(pieceId: String): Score?
    /** Adds an imported or generated piece with its score. Returns the stored piece. */
    suspend fun add(piece: Piece, score: Score): Piece
}

/** Owner: :core:content. The Relearn Path. */
interface Curriculum {
    fun lessons(): List<Lesson>
    fun lessonsFor(stage: Stage): List<Lesson>
    fun lesson(id: String): Lesson?
    fun gateFor(stage: Stage): Lesson
}

/** Owner: :core:content. Generates exercise Scores deterministically from a spec. */
interface ExerciseGenerator {
    fun generate(spec: ExerciseSpec): Score
    /** Generator ids this implementation supports. */
    val generators: Set<String>
}

/** Owner: :core:data. Songs pulled from Spotify into the wishlist. */
interface SongRepository {
    fun observeWishlist(): Flow<List<Song>>
    suspend fun upsert(songs: List<Song>)
    suspend fun link(spotifyTrackId: String, pieceId: String)
    suspend fun setStatus(spotifyTrackId: String, status: WishlistStatus)
}

/** Owner: :feature:coach. In-app AI coach; falls back to local rules offline. */
interface CoachService {
    fun observeMessages(): Flow<List<CoachMessage>>
    fun observePlan(epochDay: Long): Flow<DailyPlan?>
    suspend fun planFor(epochDay: Long, regenerate: Boolean = false): DailyPlan
    suspend fun savePlan(plan: DailyPlan)
    suspend fun explain(sessionId: String): String
    suspend fun chat(message: String): CoachMessage
    suspend fun weeklyReport(weekStartEpochDay: Long): CoachMessage
}

/** Owner: :core:data. Raw CoachMessage / DailyPlan storage used by CoachService and the backend sync. */
interface CoachStore {
    fun observeMessages(): Flow<List<CoachMessage>>
    suspend fun add(message: CoachMessage)
    fun observePlan(epochDay: Long): Flow<DailyPlan?>
    suspend fun savePlan(plan: DailyPlan)
}

/** Owner: :core:remote — calls Claude through the backend's proxy (POST /api/llm/complete). The API key never touches the phone. */
interface CoachLlm {
    /** True when a backend URL and sign-in are configured. CoachService falls back to local rules when false or on error. */
    val isConfigured: kotlinx.coroutines.flow.StateFlow<Boolean>
    suspend fun complete(system: String, messages: List<LlmMessage>, maxTokens: Int = 1024): String
}

@kotlinx.serialization.Serializable
data class LlmMessage(val role: String, val content: String) // role: "user" | "assistant"

/** Owner: :core:data. Persists user pieces (imports, arrangements) and their Scores. :core:content's PieceLibrary merges these with built-ins. */
interface UserPieceStore {
    fun observePieces(): Flow<List<Piece>>
    suspend fun piece(id: String): Piece?
    suspend fun score(pieceId: String): Score?
    suspend fun save(piece: Piece, score: Score)
    suspend fun delete(id: String)
}
