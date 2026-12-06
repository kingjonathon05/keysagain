package app.keysagain.data.findnotes

import app.keysagain.data.db.DataJson
import app.keysagain.model.ArrangementLevel
import app.keysagain.model.Difficulty
import app.keysagain.model.LibrarySong
import app.keysagain.model.MatchStatus
import app.keysagain.model.NotesSource
import app.keysagain.model.PickedSong
import app.keysagain.model.SongFile
import app.keysagain.model.SpotifyMatch
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer

private val ints = ListSerializer(Int.serializer())
private val strings = ListSerializer(String.serializer())

private inline fun <reified E : Enum<E>> enumOr(name: String?, fallback: E): E =
    name?.let { n -> enumValues<E>().firstOrNull { it.name == n } } ?: fallback

private inline fun <reified E : Enum<E>> enumOrNull(name: String?): E? =
    name?.let { n -> enumValues<E>().firstOrNull { it.name == n } }

fun LibrarySong.toEntity() = LibrarySongEntity(id, title, artist, preferredFileId, difficulty?.name, favourite, spotifyTrackId, addedAtMs, updatedAtMs)

fun LibrarySongEntity.toModel() = LibrarySong(
    id = id, title = title, artist = artist, preferredFileId = preferredFileId, difficulty = enumOrNull<Difficulty>(difficulty),
    favourite = favourite, spotifyTrackId = spotifyTrackId, addedAtMs = addedAtMs, updatedAtMs = updatedAtMs,
)

fun SongFile.toEntity() = SongFileEntity(
    id = id, librarySongId = librarySongId, source = source.name, originalUrl = originalUrl, pageUrl = pageUrl, localPath = localPath,
    fileHash = fileHash, pianoTracks = DataJson.encodeToString(ints, pianoTracks), pieceId = pieceId, arrangementLevel = arrangementLevel.name,
    transposeSemitones = transposeSemitones, tempoPercent = tempoPercent, trimStartMs = trimStartMs, trimEndMs = trimEndMs,
    displayName = displayName, matchScore = matchScore, difficulty = difficulty?.name, durationSec = durationSec, addedAtMs = addedAtMs,
)

fun SongFileEntity.toModel() = SongFile(
    id = id, librarySongId = librarySongId, source = enumOr(source, NotesSource.USER_IMPORT), originalUrl = originalUrl, pageUrl = pageUrl,
    localPath = localPath, fileHash = fileHash,
    pianoTracks = runCatching { DataJson.decodeFromString(ints, pianoTracks) }.getOrDefault(emptyList()),
    pieceId = pieceId, arrangementLevel = enumOr(arrangementLevel, ArrangementLevel.FULL), transposeSemitones = transposeSemitones,
    tempoPercent = tempoPercent, trimStartMs = trimStartMs, trimEndMs = trimEndMs, displayName = displayName, matchScore = matchScore,
    difficulty = enumOrNull<Difficulty>(difficulty), durationSec = durationSec, addedAtMs = addedAtMs,
)

fun PickedSong.toEntity() = PickedSongEntity(
    spotifyTrackId = spotifyTrackId, title = title, artist = artist, durationMs = durationMs, albumArtUrl = albumArtUrl, topRank = topRank,
    lastPlayedMs = lastPlayedMs, addedAtMs = addedAtMs, fromPlaylists = DataJson.encodeToString(strings, fromPlaylists),
    matchStatus = match.status.name, matchJson = DataJson.encodeToString(SpotifyMatch.serializer(), match),
)

fun PickedSongEntity.toModel(): PickedSong {
    val match = runCatching { DataJson.decodeFromString(SpotifyMatch.serializer(), matchJson) }.getOrNull()
        ?: SpotifyMatch(spotifyTrackId, enumOr(matchStatus, MatchStatus.NOT_SEARCHED))
    return PickedSong(
        spotifyTrackId = spotifyTrackId, title = title, artist = artist, durationMs = durationMs, albumArtUrl = albumArtUrl, topRank = topRank,
        lastPlayedMs = lastPlayedMs, addedAtMs = addedAtMs,
        fromPlaylists = runCatching { DataJson.decodeFromString(strings, fromPlaylists) }.getOrDefault(emptyList()),
        match = match,
    )
}
