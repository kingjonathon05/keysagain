package app.keysagain.data.findnotes

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.room.withTransaction
import app.keysagain.data.DataPrefs
import app.keysagain.data.TimeSource
import app.keysagain.data.db.DataJson
import app.keysagain.data.db.KeysAgainDatabase
import app.keysagain.model.FindNotesRepository
import app.keysagain.model.FindNotesSettings
import app.keysagain.model.LibrarySong
import app.keysagain.model.PickedSong
import app.keysagain.model.SongFile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Find Notes library and Spotify picks in Room; [FindNotesSettings] as JSON in the :core:data DataStore.
 * Deleting a song deletes its files' rows (the bytes under notes/ stay: other songs may share a file hash).
 */
@Singleton
class RoomFindNotesRepository @Inject constructor(
    private val db: KeysAgainDatabase,
    @DataPrefs private val prefs: DataStore<Preferences>,
    private val time: TimeSource,
) : FindNotesRepository {
    private val dao get() = db.findNotes()

    override fun observeLibrary(): Flow<List<LibrarySong>> = dao.observeSongs().map { l -> l.map { it.toModel() } }
    override fun observeFiles(librarySongId: String): Flow<List<SongFile>> = dao.observeFiles(librarySongId).map { l -> l.map { it.toModel() } }

    /** Every file of every song, for library rows (not part of the contract). */
    fun observeAllFiles(): Flow<List<SongFile>> = dao.observeAllFiles().map { l -> l.map { it.toModel() } }

    override suspend fun song(id: String): LibrarySong? = dao.song(id)?.toModel()
    override suspend fun file(id: String): SongFile? = dao.file(id)?.toModel()
    override suspend fun allFiles(): List<SongFile> = dao.allFiles().map { it.toModel() }
    override suspend fun upsertSong(song: LibrarySong) = dao.upsertSong(song.toEntity())
    override suspend fun upsertFile(file: SongFile) = dao.upsertFile(file.toEntity())

    override suspend fun deleteSong(id: String) = dao.deleteSong(id)

    /** Deletes a version; if it was the preferred one, the song falls back to its oldest remaining version. */
    override suspend fun deleteFile(id: String) = db.withTransaction {
        val f = dao.file(id) ?: return@withTransaction
        dao.deleteFile(id)
        val song = dao.song(f.librarySongId) ?: return@withTransaction
        if (song.preferredFileId == id) {
            val next = dao.filesOf(song.id).minByOrNull { it.addedAtMs }?.id
            dao.upsertSong(song.copy(preferredFileId = next, updatedAtMs = time.nowMs()))
        }
    }

    override fun observePicked(): Flow<List<PickedSong>> =
        dao.observePicked().map { l -> l.map { it.toModel() }.sortedWith(PickedSong.ORDER) }

    override suspend fun upsertPicked(songs: List<PickedSong>) { if (songs.isNotEmpty()) dao.upsertPicked(songs.map { it.toEntity() }) }
    override suspend fun removePicked(spotifyTrackIds: Set<String>) { if (spotifyTrackIds.isNotEmpty()) dao.deletePicked(spotifyTrackIds.toList()) }

    override fun observeSearchHistory(): Flow<List<String>> = dao.observeHistory(HISTORY_SIZE)

    override suspend fun addSearchHistory(query: String) {
        val q = query.trim().replace(Regex("\\s+"), " ")
        if (q.isEmpty()) return
        db.withTransaction {
            dao.upsertHistory(SearchHistoryEntity(q, time.nowMs()))
            dao.trimHistory(HISTORY_SIZE)
        }
    }

    override val settings: Flow<FindNotesSettings> = prefs.data.map { decode(it) }.distinctUntilChanged()

    override suspend fun updateSettings(transform: (FindNotesSettings) -> FindNotesSettings) {
        prefs.edit { p ->
            val next = transform(decode(p)).let { it.copy(autoSaveThreshold = it.autoSaveThreshold.coerceIn(0, 100)) }
            p[SETTINGS] = DataJson.encodeToString(FindNotesSettings.serializer(), next)
        }
    }

    private fun decode(p: Preferences): FindNotesSettings =
        p[SETTINGS]?.let { runCatching { DataJson.decodeFromString(FindNotesSettings.serializer(), it) }.getOrNull() } ?: FindNotesSettings()

    companion object {
        const val HISTORY_SIZE = 50
        val SETTINGS = stringPreferencesKey("find_notes_settings_json")
    }
}
