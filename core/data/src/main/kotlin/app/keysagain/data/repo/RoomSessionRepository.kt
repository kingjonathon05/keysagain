package app.keysagain.data.repo

import app.keysagain.data.db.KeysAgainDatabase
import app.keysagain.data.db.toModel
import app.keysagain.data.progress.ProgressEngine
import app.keysagain.model.Recording
import app.keysagain.model.ScoredNote
import app.keysagain.model.Session
import app.keysagain.model.SessionRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Sessions and their judged notes in Room. Saving also updates XP, streaks, repertoire reviews, the skill
 * radar and achievements (see [ProgressEngine]). Recording files are moved into app storage.
 */
@Singleton
class RoomSessionRepository @Inject constructor(
    private val db: KeysAgainDatabase,
    private val engine: ProgressEngine,
) : SessionRepository {
    override suspend fun save(session: Session, notes: List<ScoredNote>, recording: Recording?) = engine.record(session, notes, recording)
    override fun observeSessions(sinceEpochMs: Long): Flow<List<Session>> = db.sessions().observeSince(sinceEpochMs).map { l -> l.map { it.toModel() } }
    override suspend fun session(id: String): Session? = db.sessions().get(id)?.toModel()
    override suspend fun notes(sessionId: String): List<ScoredNote> = db.sessions().notes(sessionId).map { it.toModel() }
    override suspend fun recording(sessionId: String): Recording? = db.sessions().recording(sessionId)?.toModel()
}
