package app.keysagain.testing

import app.keysagain.model.FindNotesRepository
import app.keysagain.model.FindNotesSettings
import app.keysagain.model.LibrarySong
import app.keysagain.model.PickedSong
import app.keysagain.model.SongFile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/** In-memory [FindNotesRepository] (Find Notes) for JVM tests. State is public for assertions. */
class FakeFindNotesRepository(initialSettings: FindNotesSettings = FindNotesSettings()) : FindNotesRepository {
    val songs = MutableStateFlow<Map<String, LibrarySong>>(emptyMap())
    val files = MutableStateFlow<Map<String, SongFile>>(emptyMap())
    val picked = MutableStateFlow<Map<String, PickedSong>>(emptyMap())
    val history = MutableStateFlow<List<String>>(emptyList())
    val settingsState = MutableStateFlow(initialSettings)

    override fun observeLibrary(): Flow<List<LibrarySong>> = songs.map { m -> m.values.sortedBy { it.title.lowercase() } }
    override fun observeFiles(librarySongId: String): Flow<List<SongFile>> =
        files.map { m -> m.values.filter { it.librarySongId == librarySongId }.sortedBy { it.addedAtMs } }
    /** Not in the contract; handy for library views. */
    fun observeAllFiles(): Flow<List<SongFile>> = files.map { m -> m.values.sortedBy { it.addedAtMs } }

    override suspend fun song(id: String) = songs.value[id]
    override suspend fun file(id: String) = files.value[id]
    override suspend fun allFiles() = files.value.values.sortedBy { it.addedAtMs }
    override suspend fun upsertSong(song: LibrarySong) { songs.value = songs.value + (song.id to song) }
    override suspend fun upsertFile(file: SongFile) { files.value = files.value + (file.id to file) }
    override suspend fun deleteSong(id: String) {
        songs.value = songs.value - id
        files.value = files.value.filterValues { it.librarySongId != id }
    }
    override suspend fun deleteFile(id: String) {
        val f = files.value[id] ?: return
        files.value = files.value - id
        val s = songs.value[f.librarySongId] ?: return
        if (s.preferredFileId == id) {
            val next = files.value.values.filter { it.librarySongId == s.id }.minByOrNull { it.addedAtMs }?.id
            upsertSong(s.copy(preferredFileId = next))
        }
    }

    override fun observePicked(): Flow<List<PickedSong>> = picked.map { m -> m.values.sortedWith(PickedSong.ORDER) }
    override suspend fun upsertPicked(songs: List<PickedSong>) { picked.value = picked.value + songs.associateBy { it.spotifyTrackId } }
    override suspend fun removePicked(spotifyTrackIds: Set<String>) { picked.value = picked.value - spotifyTrackIds }

    override fun observeSearchHistory(): Flow<List<String>> = history
    override suspend fun addSearchHistory(query: String) {
        val q = query.trim()
        if (q.isNotEmpty()) history.value = (listOf(q) + history.value.filter { it != q }).take(50)
    }

    override val settings: Flow<FindNotesSettings> = settingsState
    override suspend fun updateSettings(transform: (FindNotesSettings) -> FindNotesSettings) { settingsState.value = transform(settingsState.value) }
}
