package app.keysagain.data.findnotes

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/*
 * Find Notes tables (schema version 2, added by AutoMigration 1 -> 2). Enums by name, lists and nested
 * objects as JSON text, like the rest of the schema. No foreign keys: sync can deliver a file before its song,
 * and deleting a song removes its files in one transaction instead.
 */

@Entity(tableName = "library_songs", indices = [Index("artist"), Index("spotifyTrackId")])
data class LibrarySongEntity(
    @PrimaryKey val id: String,
    val title: String,
    val artist: String?,
    val preferredFileId: String?,
    val difficulty: String?,
    val favourite: Boolean,
    val spotifyTrackId: String?,
    val addedAtMs: Long,
    val updatedAtMs: Long,
)

@Entity(tableName = "song_files", indices = [Index("librarySongId"), Index("fileHash"), Index("pieceId")])
data class SongFileEntity(
    @PrimaryKey val id: String,
    val librarySongId: String,
    val source: String,
    val originalUrl: String?,
    val pageUrl: String?,
    val localPath: String?,
    val fileHash: String,
    /** JSON array of track indexes. */
    val pianoTracks: String,
    val pieceId: String?,
    val arrangementLevel: String,
    val transposeSemitones: Int,
    val tempoPercent: Int,
    val trimStartMs: Long?,
    val trimEndMs: Long?,
    val displayName: String?,
    val matchScore: Int?,
    val difficulty: String?,
    val durationSec: Int?,
    val addedAtMs: Long,
)

/** A picked Spotify song; the [SpotifyMatch] is embedded as JSON ([matchJson]) with its status denormalised for queries. */
@Entity(tableName = "picked_songs", indices = [Index("matchStatus")])
data class PickedSongEntity(
    @PrimaryKey val spotifyTrackId: String,
    val title: String,
    val artist: String,
    val durationMs: Long?,
    val albumArtUrl: String?,
    val topRank: Int?,
    val lastPlayedMs: Long?,
    val addedAtMs: Long,
    /** JSON array of playlist ids. */
    val fromPlaylists: String,
    val matchStatus: String,
    @ColumnInfo(typeAffinity = ColumnInfo.TEXT) val matchJson: String,
)

@Entity(tableName = "notes_search_history")
data class SearchHistoryEntity(
    @PrimaryKey val query: String,
    val lastUsedMs: Long,
)

@Dao
interface FindNotesDao {
    @Query("SELECT * FROM library_songs ORDER BY title COLLATE NOCASE") fun observeSongs(): Flow<List<LibrarySongEntity>>
    @Query("SELECT * FROM library_songs WHERE id = :id") suspend fun song(id: String): LibrarySongEntity?
    @Upsert suspend fun upsertSong(song: LibrarySongEntity)
    @Query("DELETE FROM library_songs WHERE id = :id") suspend fun deleteSongRow(id: String)

    @Query("SELECT * FROM song_files WHERE librarySongId = :songId ORDER BY addedAtMs") fun observeFiles(songId: String): Flow<List<SongFileEntity>>
    @Query("SELECT * FROM song_files ORDER BY addedAtMs") fun observeAllFiles(): Flow<List<SongFileEntity>>
    @Query("SELECT * FROM song_files WHERE id = :id") suspend fun file(id: String): SongFileEntity?
    @Query("SELECT * FROM song_files ORDER BY addedAtMs") suspend fun allFiles(): List<SongFileEntity>
    @Query("SELECT * FROM song_files WHERE librarySongId = :songId") suspend fun filesOf(songId: String): List<SongFileEntity>
    @Upsert suspend fun upsertFile(file: SongFileEntity)
    @Query("DELETE FROM song_files WHERE id = :id") suspend fun deleteFile(id: String)
    @Query("DELETE FROM song_files WHERE librarySongId = :songId") suspend fun deleteFilesOf(songId: String)

    @Transaction
    suspend fun deleteSong(id: String) { deleteFilesOf(id); deleteSongRow(id) }

    @Query("SELECT * FROM picked_songs") fun observePicked(): Flow<List<PickedSongEntity>>
    @Upsert suspend fun upsertPicked(songs: List<PickedSongEntity>)
    @Query("DELETE FROM picked_songs WHERE spotifyTrackId IN (:ids)") suspend fun deletePicked(ids: List<String>)

    @Query("SELECT `query` FROM notes_search_history ORDER BY lastUsedMs DESC LIMIT :limit") fun observeHistory(limit: Int): Flow<List<String>>
    @Upsert suspend fun upsertHistory(entry: SearchHistoryEntity)
    @Query("DELETE FROM notes_search_history WHERE `query` NOT IN (SELECT `query` FROM notes_search_history ORDER BY lastUsedMs DESC LIMIT :keep)")
    suspend fun trimHistory(keep: Int)
}
