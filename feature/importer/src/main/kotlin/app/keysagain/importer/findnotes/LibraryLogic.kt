package app.keysagain.importer.findnotes

import app.keysagain.model.ArrangementLevel
import app.keysagain.model.Difficulty
import app.keysagain.model.LibrarySong
import app.keysagain.model.MatchStatus
import app.keysagain.model.NotesSearchResult
import app.keysagain.model.NotesSource
import app.keysagain.model.PickedSong
import app.keysagain.model.Session
import app.keysagain.model.SongFile
import app.keysagain.model.TrackInfo
import app.keysagain.model.remote.NotesSearchEvent
import java.text.Normalizer

// ---------------- Search ----------------

data class SearchFilters(
    /** Empty = every source. */
    val sources: Set<NotesSource> = emptySet(),
    val pianoOnly: Boolean = false,
    val difficulty: Difficulty? = null,
    val bothHands: Boolean = false,
)

enum class SourcePhase { WAITING, DONE, FAILED }
data class SourceProgress(val source: NotesSource, val phase: SourcePhase, val count: Int = 0, val error: String? = null)

/** Accumulates a streamed search. Pure, so the view model and tests share it. */
data class SearchProgress(
    val query: String = "",
    val results: Map<String, NotesSearchResult> = emptyMap(),
    val sources: Map<NotesSource, SourceProgress> = emptyMap(),
    val running: Boolean = false,
    val done: Boolean = false,
    val fromCache: Boolean = false,
    val museScoreUrl: String? = null,
    val error: String? = null,
) {
    fun reduce(e: NotesSearchEvent): SearchProgress = when (e) {
        is NotesSearchEvent.Result -> copy(results = results + (e.result.id to e.result))
        is NotesSearchEvent.SourceDone -> copy(sources = sources + (e.source to SourceProgress(e.source, if (e.error == null) SourcePhase.DONE else SourcePhase.FAILED, e.count, e.error)))
        is NotesSearchEvent.Merged -> {
            val into = results[e.intoId]
            val merged = into?.copy(alsoOn = (into.alsoOn + e.source + (results[e.removedId]?.source?.let(::listOf) ?: emptyList())).distinct() - into.source)
            copy(results = (results - e.removedId).let { if (merged != null) it + (e.intoId to merged) else it })
        }
        is NotesSearchEvent.Done -> copy(
            running = false, done = true, fromCache = e.fromCache, museScoreUrl = e.museScoreSearchUrl,
            sources = sources.mapValues { (_, p) -> if (p.phase == SourcePhase.WAITING) p.copy(phase = SourcePhase.DONE) else p },
        )
    }

    companion object {
        fun start(query: String, sources: Collection<NotesSource>) =
            SearchProgress(query = query, running = true, sources = sources.associateWith { SourceProgress(it, SourcePhase.WAITING) })
    }
}

object SearchLogic {
    fun visible(results: Collection<NotesSearchResult>, f: SearchFilters): List<NotesSearchResult> = results
        .filter { r -> f.sources.isEmpty() || r.source in f.sources || r.alsoOn.any { it in f.sources } }
        .filter { r -> !f.pianoOnly || isPianoFriendly(r) }
        .filter { r -> f.difficulty == null || r.difficulty == f.difficulty }
        .filter { r -> !f.bothHands || hasBothHands(r.tracks) }
        .sortedWith(compareByDescending<NotesSearchResult> { it.matchScore }.thenBy { it.source.ordinal }.thenBy { it.title })

    /** Unknown track details (empty list) count as fine: the backend already applied its own checks. */
    fun isPianoFriendly(r: NotesSearchResult) = r.tracks.isEmpty() || r.tracks.any { it.isPianoLike || it.role == "piano" } || r.breakdown.piano >= 10

    /** A piano track spanning both staves, or separate parts above and below middle C. */
    fun hasBothHands(tracks: List<TrackInfo>): Boolean {
        if (tracks.isEmpty()) return true
        val pitched = tracks.filter { !it.isDrums && it.noteCount > 0 }
        if (pitched.any { (it.isPianoLike || it.role == "piano") && (it.lowestNote ?: 60) < 55 && (it.highestNote ?: 60) > 64 }) return true
        val low = pitched.any { (it.highestNote ?: 127) < 60 || it.role == "bass" }
        val high = pitched.any { (it.lowestNote ?: 0) >= 55 || it.role == "melody" }
        return low && high
    }

    /** Suggestions: matching history first, then picked Spotify songs, without duplicates. */
    fun suggestions(query: String, history: List<String>, picked: List<PickedSong>, limit: Int = 8): List<String> {
        val q = LibraryLogic.norm(query)
        val fromHistory = history.filter { q.isEmpty() || LibraryLogic.norm(it).contains(q) }
        val fromSpotify = picked.filter { it.match.status != MatchStatus.HIDDEN }.map { "${it.title} ${it.artist}" }
            .filter { q.isEmpty() || LibraryLogic.norm(it).contains(q) }
        return (fromHistory + fromSpotify).distinctBy { LibraryLogic.norm(it) }.filter { LibraryLogic.norm(it) != q }.take(limit)
    }

    /** Default track choice for saving: the analyzer's pick when there are several instruments. */
    fun defaultTracks(tracks: List<TrackInfo>): List<Int> = LocalMidi.choosePianoTracks(tracks)

    fun museScoreUrl(query: String) = "https://musescore.com/sheetmusic?text=" + java.net.URLEncoder.encode(query, "UTF-8")
}

// ---------------- Library ----------------

enum class LibraryView(val label: String) { ALL("All"), ARTIST("By artist"), DIFFICULTY("By difficulty"), RECENT("Recently played"), FAVOURITES("Favourites") }

data class LibraryRow(
    val song: LibrarySong,
    val files: List<SongFile>,
    val preferred: SongFile?,
    val bestScore: Double?,
    val lastPractisedMs: Long?,
    val hasEasier: Boolean,
) {
    val source: NotesSource? get() = preferred?.source
    val difficulty: Difficulty? get() = song.difficulty ?: preferred?.difficulty
    /** Piece to open in the studio: the preferred version's, else any converted one. */
    val pieceId: String? get() = preferred?.pieceId ?: files.firstOrNull { it.pieceId != null }?.pieceId
}

data class LibrarySection(val header: String?, val rows: List<LibraryRow>)

object LibraryLogic {
    fun norm(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")
        .lowercase().replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ").trim()

    fun songKey(title: String, artist: String?) = norm(title) + "|" + norm(artist.orEmpty())

    fun rows(songs: List<LibrarySong>, files: List<SongFile>, sessions: List<Session>): List<LibraryRow> {
        val bySong = files.groupBy { it.librarySongId }
        val byPiece = sessions.filter { it.pieceId != null }.groupBy { it.pieceId!! }
        return songs.map { s ->
            val fs = bySong[s.id].orEmpty().sortedBy { it.addedAtMs }
            val preferred = fs.firstOrNull { it.id == s.preferredFileId } ?: fs.firstOrNull { it.arrangementLevel == ArrangementLevel.FULL } ?: fs.firstOrNull()
            val played = fs.mapNotNull { it.pieceId }.flatMap { byPiece[it].orEmpty() }
            LibraryRow(
                song = s, files = fs, preferred = preferred,
                bestScore = played.mapNotNull { it.overallScore }.maxOrNull(),
                lastPractisedMs = played.maxOfOrNull { it.startEpochMs },
                hasEasier = fs.any { it.arrangementLevel != ArrangementLevel.FULL },
            )
        }
    }

    fun sections(rows: List<LibraryRow>, view: LibraryView, filter: String = ""): List<LibrarySection> {
        val q = norm(filter)
        val shown = rows.filter { q.isEmpty() || norm(it.song.title + " " + it.song.artist.orEmpty()).contains(q) }
        val byTitle = compareBy<LibraryRow> { norm(it.song.title) }
        return when (view) {
            LibraryView.ALL -> listOf(LibrarySection(null, shown.sortedWith(byTitle)))
            LibraryView.FAVOURITES -> listOf(LibrarySection(null, shown.filter { it.song.favourite }.sortedWith(byTitle)))
            LibraryView.RECENT -> listOf(LibrarySection(null, shown.filter { it.lastPractisedMs != null }.sortedByDescending { it.lastPractisedMs }))
            LibraryView.ARTIST -> shown.groupBy { it.song.artist?.trim()?.ifBlank { null } ?: "Unknown artist" }
                .toSortedMap(compareBy<String> { if (it == "Unknown artist") "￿" else norm(it) })
                .map { (a, r) -> LibrarySection(a, r.sortedWith(byTitle)) }
            LibraryView.DIFFICULTY -> (Difficulty.entries.map { it as Difficulty? } + null).mapNotNull { d ->
                val r = shown.filter { it.difficulty == d }
                if (r.isEmpty()) null else LibrarySection(d?.label() ?: "Not rated", r.sortedWith(byTitle))
            }
        }.filter { it.rows.isNotEmpty() || view == LibraryView.ALL }
    }
}

fun Difficulty.label() = name.lowercase().replaceFirstChar { it.uppercase() }

// ---------------- Spotify ----------------

enum class PickedStatus(val label: String) {
    SAVED("Found & saved"), REVIEW("Needs a look"), NOT_FOUND("Not found"), NOT_SEARCHED("Not searched"), SEARCHING("Searching"), HIDDEN("Hidden")
}

object SpotifyLogic {
    fun status(p: PickedSong, searching: Boolean = false): PickedStatus = if (searching) PickedStatus.SEARCHING else when (p.match.status) {
        MatchStatus.FOUND_SAVED -> PickedStatus.SAVED
        MatchStatus.REVIEW -> PickedStatus.REVIEW
        MatchStatus.NOT_FOUND -> PickedStatus.NOT_FOUND
        MatchStatus.NOT_SEARCHED -> PickedStatus.NOT_SEARCHED
        MatchStatus.SEARCHING -> PickedStatus.SEARCHING
        MatchStatus.HIDDEN -> PickedStatus.HIDDEN
    }

    /** Visible list in the plan's order; hidden songs only when asked. */
    fun visible(picked: List<PickedSong>, showHidden: Boolean): List<PickedSong> =
        picked.filter { showHidden || it.match.status != MatchStatus.HIDDEN }.sortedWith(PickedSong.ORDER)

    fun reviewQueue(picked: List<PickedSong>): List<PickedSong> =
        picked.filter { it.match.status == MatchStatus.REVIEW && it.match.bestResult != null }.sortedWith(PickedSong.ORDER)

    /** Best first, then alternatives, without duplicates. */
    fun candidates(p: PickedSong): List<NotesSearchResult> = (listOfNotNull(p.match.bestResult) + p.match.alternatives).distinctBy { it.id }
}
