package app.keysagain.data.repo

import androidx.room.withTransaction
import app.keysagain.data.TimeSource
import app.keysagain.data.db.KeysAgainDatabase
import app.keysagain.data.db.ReviewItemEntity
import app.keysagain.data.db.UserPieceScoreEntity
import app.keysagain.data.db.scoreFromJson
import app.keysagain.data.db.toEntity
import app.keysagain.data.db.toJson
import app.keysagain.data.db.toModel
import app.keysagain.data.progress.Sm2
import app.keysagain.model.CoachMessage
import app.keysagain.model.CoachStore
import app.keysagain.model.DailyPlan
import app.keysagain.model.Piece
import app.keysagain.model.ReviewItem
import app.keysagain.model.ReviewRepository
import app.keysagain.model.Score
import app.keysagain.model.Song
import app.keysagain.model.SongRepository
import app.keysagain.model.UserPieceStore
import app.keysagain.model.WishlistStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/** SM-2 review queue in Room. */
@Singleton
class RoomReviewRepository @Inject constructor(
    private val db: KeysAgainDatabase,
    private val time: TimeSource,
) : ReviewRepository {
    private val dao get() = db.reviews()

    override fun observeDue(todayEpochDay: Long): Flow<List<ReviewItem>> = dao.observeDue(todayEpochDay).map { l -> l.map { it.toModel() } }
    override fun observeAll(): Flow<List<ReviewItem>> = dao.observeAll().map { l -> l.map { it.toModel() } }

    /** Full rows, including last grade and review date, for the Repertoire screen. */
    fun observeAllDetailed(): Flow<List<ReviewItemEntity>> = dao.observeAll()

    override suspend fun upsert(item: ReviewItem) = db.withTransaction {
        val old = dao.get(item.id) ?: dao.byRef(item.kind.name, item.refId)
        if (old != null && old.id != item.id) dao.delete(old.id) // same reference under a new id: keep one row
        dao.upsert(item.toEntity(old?.lastReviewedEpochDay, old?.lastGrade, old?.createdEpochDay ?: time.today()))
    }

    override suspend fun grade(id: String, grade: Int, todayEpochDay: Long) = db.withTransaction {
        val old = dao.get(id) ?: return@withTransaction
        gradeRow(old, grade, todayEpochDay)
    }

    /** Applies SM-2 to [row]. Caller holds a transaction. */
    internal suspend fun gradeRow(row: ReviewItemEntity, grade: Int, todayEpochDay: Long) {
        val next = Sm2.review(row.toModel(), grade, todayEpochDay)
        dao.upsert(next.toEntity(todayEpochDay, grade.coerceIn(0, 5), row.createdEpochDay))
    }

    suspend fun delete(id: String) = dao.delete(id)
}

@Singleton
class RoomCoachStore @Inject constructor(private val db: KeysAgainDatabase, private val time: TimeSource) : CoachStore {
    override fun observeMessages(): Flow<List<CoachMessage>> = db.coach().observeMessages().map { l -> l.map { it.toModel() } }
    override suspend fun add(message: CoachMessage) = db.coach().upsertMessage(message.toEntity())
    override fun observePlan(epochDay: Long): Flow<DailyPlan?> = db.coach().observePlan(epochDay).map { it?.toModel() }.distinctUntilChanged()
    override suspend fun savePlan(plan: DailyPlan) = db.coach().upsertPlan(plan.toEntity(time.nowMs()))
}

@Singleton
class RoomSongRepository @Inject constructor(private val db: KeysAgainDatabase, private val time: TimeSource) : SongRepository {
    override fun observeWishlist(): Flow<List<Song>> = db.songs().observeAll().map { l -> l.map { it.toModel() } }

    /**
     * Inserts or refreshes songs from Spotify. Local state (status, linked piece) wins over the incoming
     * defaults for songs already on the wishlist, so a re-sync never resets progress.
     */
    override suspend fun upsert(songs: List<Song>) = db.withTransaction {
        if (songs.isEmpty()) return@withTransaction
        val existing = db.songs().byIds(songs.map { it.spotifyTrackId }).associateBy { it.spotifyTrackId }
        val now = time.nowMs()
        db.songs().upsertAll(songs.mapIndexed { i, s ->
            val old = existing[s.spotifyTrackId]
            if (old == null) s.toEntity(now - i) // keeps the incoming order under "newest first"
            else old.copy(
                title = s.title, artist = s.artist, albumArtUrl = s.albumArtUrl ?: old.albumArtUrl,
                linkedPieceId = old.linkedPieceId ?: s.linkedPieceId,
                wishlistStatus = if (s.wishlistStatus != WishlistStatus.WANT) s.wishlistStatus.name else old.wishlistStatus,
            )
        })
    }

    override suspend fun link(spotifyTrackId: String, pieceId: String) = db.songs().link(spotifyTrackId, pieceId)
    override suspend fun setStatus(spotifyTrackId: String, status: WishlistStatus) = db.songs().setStatus(spotifyTrackId, status.name)
}

@Singleton
class RoomUserPieceStore @Inject constructor(private val db: KeysAgainDatabase, private val time: TimeSource) : UserPieceStore {
    override fun observePieces(): Flow<List<Piece>> = db.userPieces().observeAll().map { l -> l.map { it.toModel() } }
    override suspend fun piece(id: String): Piece? = db.userPieces().get(id)?.toModel()
    override suspend fun score(pieceId: String): Score? = db.userPieces().scoreJson(pieceId)?.let { scoreFromJson(it) }
    override suspend fun save(piece: Piece, score: Score) =
        db.userPieces().save(piece.toEntity(time.nowMs()), UserPieceScoreEntity(piece.id, score.toJson()))
    override suspend fun delete(id: String) = db.userPieces().delete(id)
}
