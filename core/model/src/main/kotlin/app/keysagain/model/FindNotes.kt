package app.keysagain.model

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

/**
 * FROZEN CONTRACT — Find Notes (docs/FIND_NOTES_PLAN.md): search free MIDI sources, a song library with
 * versions, and Spotify picks with match status. Add, never rename or remove.
 */

@Serializable
enum class NotesSource(val label: String, val automatic: Boolean) {
    BITMIDI("BitMidi", true),
    FREEMIDI("FreeMidi", true),
    MIDIWORLD("MidiWorld", true),
    VGMUSIC("VGMusic", true),
    MUTOPIA("Mutopia", true),
    /** Link-out only: the app opens MuseScore's search page; the user downloads themselves. */
    MUSESCORE("MuseScore", false),
    USER_IMPORT("Imported", false),
    AUDIO_TRANSCRIPTION("From audio", false),
    /** midis101.com: large free pop/rock MIDI collection, searched automatically. (Addition.) */
    MIDIS101("Midis101", true),
}

@Serializable
enum class Difficulty { EASY, MEDIUM, HARD }

/** One track inside a candidate MIDI file. */
@Serializable
data class TrackInfo(
    val index: Int,
    val name: String? = null,
    /** General MIDI program 0..127 of the first program change, null if none. */
    val program: Int? = null,
    val channel: Int? = null,
    val noteCount: Int,
    val isDrums: Boolean,
    val lowestNote: Int? = null,
    val highestNote: Int? = null,
    val isPianoLike: Boolean = false,
    /** Heuristic role: "melody", "chords", "bass", "drums", "piano", "other". */
    val role: String = "other",
)

/** Weighted parts of [NotesSearchResult.matchScore] (plan: title 40, artist 20, length 15, piano 15, source 10). */
@Serializable
data class MatchBreakdown(val title: Int, val artist: Int, val length: Int, val piano: Int, val source: Int) {
    val total get() = title + artist + length + piano + source
}

/** A candidate file that passed the quality checks. [id] is stable: sha-1 of source + fileUrl. */
@Serializable
data class NotesSearchResult(
    val id: String,
    val query: String,
    val source: NotesSource,
    val title: String,
    val artist: String? = null,
    /** Direct file URL at the source (the phone downloads through the backend, never directly). */
    val fileUrl: String,
    /** The source's page for this file, for "open on site". */
    val pageUrl: String? = null,
    val durationSec: Int,
    val trackCount: Int,
    val tracks: List<TrackInfo> = emptyList(),
    /** 0..100. */
    val matchScore: Int,
    val breakdown: MatchBreakdown,
    val difficulty: Difficulty,
    /** sha-256 of the file bytes; identical files from different sources are merged on this. */
    val fileHash: String,
    /** Octaves (+/-) needed to fit the requested key range; 0 = already fits. */
    val transposeOctaves: Int = 0,
    /** Other sources that had the identical file (merged duplicates). */
    val alsoOn: List<NotesSource> = emptyList(),
    /** Mutopia: PDF / LilyPond page with the sheet music. */
    val sheetMusicUrl: String? = null,
    val licence: String? = null,
    val cachedUntilMs: Long = 0,
)

/** A song in the user's Find Notes library. [id] is a UUID; synced through the backend. */
@Serializable
data class LibrarySong(
    val id: String,
    val title: String,
    val artist: String? = null,
    /** SongFile.id of the preferred version. */
    val preferredFileId: String? = null,
    val difficulty: Difficulty? = null,
    val favourite: Boolean = false,
    val spotifyTrackId: String? = null,
    val addedAtMs: Long,
    val updatedAtMs: Long = addedAtMs,
)

/** One version (file) of a library song. The bytes live at [localPath] on the phone and in the backend's file store keyed by [fileHash]. */
@Serializable
data class SongFile(
    val id: String,
    val librarySongId: String,
    val source: NotesSource,
    val originalUrl: String? = null,
    val pageUrl: String? = null,
    val localPath: String? = null,
    val fileHash: String,
    /** Track indexes used as the piano part; empty = let the app choose melody + chords. */
    val pianoTracks: List<Int> = emptyList(),
    /** Piece the file was converted to (UserPieceStore), opened by the practice studio. */
    val pieceId: String? = null,
    val arrangementLevel: ArrangementLevel = ArrangementLevel.FULL,
    /** Edits applied when converting: semitones, tempo %, section in ms. */
    val transposeSemitones: Int = 0,
    val tempoPercent: Int = 100,
    val trimStartMs: Long? = null,
    val trimEndMs: Long? = null,
    val displayName: String? = null,
    val matchScore: Int? = null,
    val difficulty: Difficulty? = null,
    val durationSec: Int? = null,
    val addedAtMs: Long,
)

@Serializable
enum class MatchStatus { NOT_SEARCHED, SEARCHING, FOUND_SAVED, REVIEW, NOT_FOUND, HIDDEN }

/** Find-notes state of one picked Spotify song. */
@Serializable
data class SpotifyMatch(
    val spotifyTrackId: String,
    val status: MatchStatus = MatchStatus.NOT_SEARCHED,
    val bestResult: NotesSearchResult? = null,
    /** Up to 5 runners-up for the review queue. */
    val alternatives: List<NotesSearchResult> = emptyList(),
    val librarySongId: String? = null,
    val lastSearchedMs: Long? = null,
)

/** A Spotify song the user picked (directly or via a followed playlist), with its listening rank. */
@Serializable
data class PickedSong(
    val spotifyTrackId: String,
    val title: String,
    val artist: String,
    val durationMs: Long? = null,
    val albumArtUrl: String? = null,
    /** Position in Spotify's top tracks for the chosen range (1 = most played); null = not in top tracks. */
    val topRank: Int? = null,
    /** Last time Spotify reports it was played, for tie-breaks. */
    val lastPlayedMs: Long? = null,
    val addedAtMs: Long,
    /** Playlist ids it came from; empty = picked as a single song. */
    val fromPlaylists: List<String> = emptyList(),
    val match: SpotifyMatch = SpotifyMatch(spotifyTrackId),
) {
    companion object {
        /** Plan's order: top-tracks rank, then recently played, then the rest newest first. */
        val ORDER: Comparator<PickedSong> = compareBy<PickedSong>({ it.topRank == null }, { it.topRank ?: Int.MAX_VALUE })
            .thenByDescending { it.lastPlayedMs ?: Long.MIN_VALUE }
            .thenByDescending { it.addedAtMs }
    }
}

@Serializable
enum class TopRange(val spotifyParam: String) { SHORT("short_term"), MEDIUM("medium_term"), LONG("long_term") }

@Serializable
data class FindNotesSettings(
    val enabledSources: Set<NotesSource> = NotesSource.entries.filter { it.automatic && it != NotesSource.BITMIDI }.toSet(),
    val autoSaveThreshold: Int = 85,
    val topRange: TopRange = TopRange.MEDIUM,
    val pianoOnly: Boolean = false,
)

/** Owner: :core:data. Phone-side storage of the Find Notes library and Spotify picks (synced by :core:remote). */
interface FindNotesRepository {
    fun observeLibrary(): Flow<List<LibrarySong>>
    fun observeFiles(librarySongId: String): Flow<List<SongFile>>
    suspend fun song(id: String): LibrarySong?
    suspend fun file(id: String): SongFile?
    suspend fun allFiles(): List<SongFile>
    suspend fun upsertSong(song: LibrarySong)
    suspend fun upsertFile(file: SongFile)
    suspend fun deleteSong(id: String)
    suspend fun deleteFile(id: String)
    fun observePicked(): Flow<List<PickedSong>>
    suspend fun upsertPicked(songs: List<PickedSong>)
    suspend fun removePicked(spotifyTrackIds: Set<String>)
    fun observeSearchHistory(): Flow<List<String>>
    suspend fun addSearchHistory(query: String)
    val settings: Flow<FindNotesSettings>
    suspend fun updateSettings(transform: (FindNotesSettings) -> FindNotesSettings)
}
