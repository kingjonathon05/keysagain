package app.keysagain.content.library

import app.keysagain.model.Piece
import app.keysagain.model.PieceLibrary
import app.keysagain.model.Score
import app.keysagain.model.UserPieceStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The production [PieceLibrary]: built-in pieces (from [BuiltInPieces]) merged with the user's own pieces
 * (imports and arrangements) persisted by [UserPieceStore]. Built-ins always come first, ordered by grade;
 * user pieces follow in the store's order. Built-in ids are reserved: a user piece that collides is stored
 * under a "user-" prefixed id.
 */
@Singleton
class ContentPieceLibrary @Inject constructor(private val userStore: UserPieceStore) : PieceLibrary {
    private val builtIns: List<Piece> = BuiltInPieces.all.map { it.piece }.sortedWith(compareBy({ it.amebGrade ?: 0.0 }, { it.title }))

    override fun observePieces(): Flow<List<Piece>> = userStore.observePieces().map { user -> builtIns + user.filter { BuiltInPieces.get(it.id) == null } }

    override suspend fun piece(id: String): Piece? = BuiltInPieces.get(id)?.piece ?: userStore.piece(id)

    override suspend fun score(pieceId: String): Score? {
        val builtIn = BuiltInPieces.get(pieceId)
        // Built-in scores are generated on first use (MusicXML included), so keep that off the main thread.
        return if (builtIn != null) withContext(Dispatchers.Default) { builtIn.score } else userStore.score(pieceId)
    }

    override suspend fun add(piece: Piece, score: Score): Piece {
        val stored = if (BuiltInPieces.get(piece.id) != null) piece.copy(id = "user-${piece.id}") else piece
        userStore.save(stored, if (score.id == stored.id) score else score.copy(id = stored.id))
        return stored
    }

    /** Removes a user piece. Built-in pieces cannot be removed; returns false for them. */
    suspend fun remove(id: String): Boolean {
        if (BuiltInPieces.get(id) != null) return false
        userStore.delete(id)
        return true
    }
}
