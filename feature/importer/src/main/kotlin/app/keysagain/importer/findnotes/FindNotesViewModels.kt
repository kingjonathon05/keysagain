package app.keysagain.importer.findnotes

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.keysagain.data.findnotes.RoomFindNotesRepository
import app.keysagain.importer.importing.DraftController
import app.keysagain.importer.importing.DraftState
import app.keysagain.importer.importing.ImportService
import app.keysagain.model.ArrangementLevel
import app.keysagain.model.FindNotesRepository
import app.keysagain.model.FindNotesSettings
import app.keysagain.model.LibrarySong
import app.keysagain.model.MatchStatus
import app.keysagain.model.NotesSearchResult
import app.keysagain.model.NotesSource
import app.keysagain.model.PickedSong
import app.keysagain.model.PieceLibrary
import app.keysagain.model.ProfileRepository
import app.keysagain.model.SessionRepository
import app.keysagain.model.SongFile
import app.keysagain.model.TopRange
import app.keysagain.model.remote.FindAllRequest
import app.keysagain.model.remote.FindAllStatus
import app.keysagain.model.remote.MatchAction
import app.keysagain.model.remote.NotesSourceStatus
import app.keysagain.model.remote.NotesSourceToggle
import app.keysagain.model.remote.SpotifyPlaylist
import app.keysagain.model.remote.SpotifyTrack
import app.keysagain.remote.api.BackendApi
import app.keysagain.remote.api.BackendException
import app.keysagain.remote.api.Endpoint
import app.keysagain.remote.notes.FindAllListener
import app.keysagain.remote.notes.NotesClient
import app.keysagain.remote.notes.NotesQuery
import app.keysagain.remote.settings.RemoteSettingsStore
import app.keysagain.remote.sync.SyncScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Every file of every library song as one flow. */
@OptIn(ExperimentalCoroutinesApi::class)
fun FindNotesRepository.allFilesFlow(): Flow<List<SongFile>> = when (this) {
    is RoomFindNotesRepository -> observeAllFiles()
    else -> observeLibrary().flatMapLatest { songs ->
        if (songs.isEmpty()) flowOf(emptyList()) else combine(songs.map { observeFiles(it.id) }) { arr -> arr.flatMap { it } }
    }
}

/** Active keyboard's range (for the search's key-range check), C2..C7 by default. */
suspend fun ProfileRepository.keyRange(): IntRange {
    val id = profile.first().activeKeyboardProfileId
    val kb = keyboardProfiles.first().firstOrNull { it.id == id }
    return (kb?.lowestNote ?: 36)..(kb?.highestNote ?: 96)
}

private fun Throwable.friendly(): String = when {
    this is BackendException && code == NotesClient.NOT_PAIRED -> "Find Notes searches on your Keys Again backend. Pair it in Connections first."
    this is BackendException && httpStatus == 0 -> "Can't reach your backend right now. Your library still works offline."
    else -> message ?: "Something went wrong"
}

// ===================== Search =====================

data class SearchUi(
    val query: String = "",
    val filters: SearchFilters = SearchFilters(),
    val suggestions: List<String> = emptyList(),
    val progress: SearchProgress = SearchProgress(),
    val results: List<NotesSearchResult> = emptyList(),
    val paired: Boolean = true,
    val enabledSources: Set<NotesSource> = FindNotesSettings().enabledSources,
)

class SearchLogicHolder(
    private val scope: CoroutineScope,
    private val repo: FindNotesRepository,
    private val client: NotesClient,
    private val range: suspend () -> IntRange,
) {
    val query = MutableStateFlow("")
    val filters = MutableStateFlow(SearchFilters())
    val progress = MutableStateFlow(SearchProgress())
    private var job: Job? = null

    fun search(q: String = query.value) {
        val text = q.trim()
        if (text.isEmpty()) return
        query.value = text
        job?.cancel()
        job = scope.launch {
            repo.addSearchHistory(text)
            val settings = repo.settings.first()
            val f = filters.value
            val sources = (f.sources.ifEmpty { settings.enabledSources }).filter { it.automatic }.toSet()
            val r = range()
            progress.value = SearchProgress.start(text, sources)
            try {
                client.search(NotesQuery(text, sources = f.sources, lowestNote = r.first, highestNote = r.last, pianoOnly = f.pianoOnly || settings.pianoOnly, difficulty = f.difficulty))
                    .collect { e -> progress.value = progress.value.reduce(e) }
                progress.value = progress.value.copy(running = false, done = true, museScoreUrl = progress.value.museScoreUrl ?: SearchLogic.museScoreUrl(text))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                progress.value = progress.value.copy(running = false, done = true, error = e.friendly(), museScoreUrl = SearchLogic.museScoreUrl(text))
            }
        }
    }

    fun cancel() { job?.cancel(); progress.value = progress.value.copy(running = false) }
}

@HiltViewModel
class SearchViewModel @Inject constructor(
    private val repo: FindNotesRepository,
    client: NotesClient,
    service: FindNotesService,
    profiles: ProfileRepository,
    remote: RemoteSettingsStore,
    player: PreviewPlayer,
) : ViewModel() {
    val logic = SearchLogicHolder(viewModelScope, repo, client) { profiles.keyRange() }
    val preview = PreviewController(viewModelScope, client, service, player)
    val player = player

    val ui: StateFlow<SearchUi> = combine(
        combine(logic.query, logic.filters, logic.progress) { q, f, p -> Triple(q, f, p) },
        repo.observeSearchHistory(), repo.observePicked(), remote.state.map { it.isPaired }, repo.settings,
    ) { (q, f, p), history, picked, paired, settings ->
        SearchUi(q, f, SearchLogic.suggestions(q, history, picked), p, SearchLogic.visible(p.results.values, f), paired, settings.enabledSources)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SearchUi())

    fun setQuery(q: String) { logic.query.value = q }
    fun search(q: String = logic.query.value) = logic.search(q)
    fun setFilters(f: SearchFilters) { logic.filters.value = f }
    fun open(r: NotesSearchResult) = preview.open(r, SongRef(r.title, r.artist))

    override fun onCleared() { preview.close() }
}

// ===================== Library =====================

data class LibraryUi(
    val loaded: Boolean = false,
    val view: LibraryView = LibraryView.ALL,
    val filter: String = "",
    val sections: List<LibrarySection> = emptyList(),
    val total: Int = 0,
    val selected: LibraryRow? = null,
    val busy: String? = null,
    val message: String? = null,
)

@HiltViewModel
class LibraryViewModel @Inject constructor(
    private val repo: FindNotesRepository,
    private val service: FindNotesService,
    private val importService: ImportService,
    private val library: PieceLibrary,
    private val store: app.keysagain.data.findnotes.NotesFileStore,
    sessions: SessionRepository,
) : ViewModel() {
    private val view = MutableStateFlow(LibraryView.ALL)
    private val filter = MutableStateFlow("")
    private val selectedId = MutableStateFlow<String?>(null)
    private val busy = MutableStateFlow<String?>(null)
    private val message = MutableStateFlow<String?>(null)
    val draft = DraftController(viewModelScope, importService)
    /** Song the current import is for; null = a new song named after the file. */
    private var importFor: String? = null

    private val rows = combine(repo.observeLibrary(), repo.allFilesFlow(), sessions.observeSessions(0)) { s, f, se -> LibraryLogic.rows(s, f, se) }

    val ui: StateFlow<LibraryUi> = combine(
        rows, combine(view, filter) { v, f -> v to f }, selectedId, busy, message,
    ) { r, (v, f), sel, b, m ->
        LibraryUi(true, v, f, LibraryLogic.sections(r, v, f), r.size, r.firstOrNull { it.song.id == sel }, b, m)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LibraryUi())

    fun setView(v: LibraryView) { view.value = v }
    fun setFilter(f: String) { filter.value = f }
    fun select(id: String?) { selectedId.value = id; message.value = null; draft.reset() }
    fun clearMessage() { message.value = null }

    private fun work(label: String, done: String? = null, block: suspend () -> Unit) {
        busy.value = label
        viewModelScope.launch {
            try { block(); done?.let { message.value = it } }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { message.value = e.message ?: "Something went wrong" }
            finally { busy.value = null }
        }
    }

    fun toggleFavourite(songId: String) { viewModelScope.launch { service.toggleFavourite(songId) } }
    fun setPreferred(file: SongFile) { viewModelScope.launch { service.setPreferred(file) } }
    fun edit(file: SongFile) = work("Updating the notes", "Saved") { service.edit(file) }
    fun rename(songId: String, title: String, artist: String?) { viewModelScope.launch { service.renameSong(songId, title, artist) } }
    fun deleteFile(file: SongFile) { viewModelScope.launch { service.deleteFile(file) } }
    fun deleteSong(songId: String) { viewModelScope.launch { service.deleteSong(songId); if (selectedId.value == songId) selectedId.value = null } }
    fun arrange(file: SongFile, level: ArrangementLevel) =
        work("Arranging (${level.name.lowercase()})", "${level.name.lowercase().replaceFirstChar { it.uppercase() }} version ready") { service.arrange(file, level) }
    fun reconvert(file: SongFile) = work("Converting", "Ready to practise") { service.reconvert(file) }

    /** Tracks of a saved file for the edit dialog's piano-track picker (empty until the bytes are on the phone). */
    suspend fun tracks(file: SongFile): List<app.keysagain.model.TrackInfo> = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
        store.read(file)?.let { b -> runCatching { SongMatchSafe.analyze(b).tracks }.getOrNull() }.orEmpty()
    }

    // ---- Import own files (reuses the importer's flows) ----
    fun importFile(uri: Uri, forSong: String?) { importFor = forSong; draft.run("Opening file") { p -> importService.importFile(uri, p) } }
    fun importAudio(uri: Uri, forSong: String?, title: String? = null) {
        importFor = forSong
        val name = title?.takeIf { it.isNotBlank() } ?: importService.describe(uri).name.substringBeforeLast('.').ifBlank { "Song from audio" }
        draft.run("Decoding audio") { p -> importService.songFromAudio(uri, name, p) }
    }

    fun saveImport() {
        val target = importFor
        draft.save(tags = listOf("find-notes")) { piece ->
            val score = library.score(piece.id) ?: error("The imported notes are missing")
            val song = target?.let { repo.song(it) }
            val ref = if (song != null) SongRef(song.title, song.artist, song.spotifyTrackId, song.id) else SongRef(piece.title, piece.composer)
            val file = service.saveImportedPiece(piece, score, ref)
            selectedId.value = file.librarySongId
        }
    }

    val importState: StateFlow<DraftState> get() = draft.state
}

// ===================== Spotify =====================

data class SpotifyUi(
    val paired: Boolean = false,
    val spotifyConnected: Boolean? = null,
    val range: TopRange = TopRange.MEDIUM,
    val songs: List<PickedSong> = emptyList(),
    val review: List<PickedSong> = emptyList(),
    val showHidden: Boolean = false,
    val findAll: FindAllStatus? = null,
    val searching: Set<String> = emptySet(),
    val loading: Boolean = false,
    val message: String? = null,
    val threshold: Int = 85,
)

@HiltViewModel
class SpotifyViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repo: FindNotesRepository,
    private val client: NotesClient,
    private val backend: BackendApi,
    private val remote: RemoteSettingsStore,
    private val listener: FindAllListener,
    private val profiles: ProfileRepository,
    service: FindNotesService,
    player: PreviewPlayer,
) : ViewModel() {
    val preview = PreviewController(viewModelScope, client, service, player)
    val player = player
    private val spotifyConnected = MutableStateFlow<Boolean?>(null)
    private val showHidden = MutableStateFlow(false)
    private val findAll = MutableStateFlow<FindAllStatus?>(null)
    private val searching = MutableStateFlow<Set<String>>(emptySet())
    private val loading = MutableStateFlow(false)
    private val message = MutableStateFlow<String?>(null)
    private var poller: Job? = null
    @Volatile private var visible = false

    val ui: StateFlow<SpotifyUi> = combine(
        combine(remote.state.map { it.isPaired }, spotifyConnected, repo.settings) { p, c, s -> Triple(p, c, s) },
        repo.observePicked(), combine(showHidden, findAll, searching) { h, f, s -> Triple(h, f, s) }, loading, message,
    ) { (paired, connected, settings), picked, (hidden, fa, srch), load, msg ->
        SpotifyUi(
            paired, connected, settings.topRange, SpotifyLogic.visible(picked, hidden), SpotifyLogic.reviewQueue(picked), hidden,
            fa, srch + listOfNotNull(fa?.takeIf { it.running }?.currentTitle?.let { t -> picked.firstOrNull { it.title == t }?.spotifyTrackId }), load, msg,
            settings.autoSaveThreshold,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SpotifyUi())

    /** The tab is on screen: refresh and poll find-all while it runs. */
    fun setVisible(v: Boolean) {
        visible = v
        if (v) { refresh(); poll() } else { poller?.cancel(); poller = null }
    }

    fun clearMessage() { message.value = null }
    fun setShowHidden(v: Boolean) { showHidden.value = v }

    fun setRange(r: TopRange) {
        viewModelScope.launch { repo.updateSettings { it.copy(topRange = r) }; refresh() }
    }

    fun refresh() {
        viewModelScope.launch {
            val s = remote.current()
            if (!s.isPaired) { spotifyConnected.value = false; return@launch }
            loading.value = true
            try {
                spotifyConnected.value = runCatching { backend.spotifyStatus(Endpoint(s.backendUrl!!, s.deviceToken)).connected }.getOrNull() ?: spotifyConnected.value
                if (spotifyConnected.value == false) return@launch
                val range = repo.settings.first().topRange
                val list = client.picked(range)
                val local = repo.observePicked().first().map { it.spotifyTrackId }.toSet()
                repo.upsertPicked(list)
                repo.removePicked(local - list.map { it.spotifyTrackId }.toSet())
                findAll.value = runCatching { client.findAllStatus() }.getOrNull()?.also(listener::onStatus) ?: findAll.value
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                message.value = e.friendly()
            } finally { loading.value = false }
        }
    }

    private fun poll() {
        if (poller?.isActive == true) return
        poller = viewModelScope.launch {
            while (visible) {
                val st = runCatching { client.findAllStatus() }.getOrNull()
                if (st != null) {
                    val was = findAll.value?.running == true
                    findAll.value = st
                    listener.onStatus(st)
                    if (was && !st.running) {
                        refresh()
                        runCatching { SyncScheduler.syncSoon(context) } // pull the auto-saved files into the library
                    }
                    if (!st.running && !was) break
                }
                delay(if (st?.running == true) 3_000 else 10_000)
            }
        }
    }

    fun startFindAll() {
        viewModelScope.launch {
            try {
                val settings = repo.settings.first()
                val r = profiles.keyRange()
                findAll.value = client.startFindAll(FindAllRequest(autoSaveThreshold = settings.autoSaveThreshold, lowestNote = r.first, highestNote = r.last))
                findAll.value?.let(listener::onStatus)
                poller?.cancel(); poller = null
                poll()
            } catch (e: CancellationException) { throw e } catch (e: Exception) { message.value = e.friendly() }
        }
    }

    /** Sends a match action; offline, applies it locally so sync pushes it later. */
    private fun act(p: PickedSong, action: MatchAction, local: (PickedSong) -> PickedSong, after: suspend () -> Unit = {}) {
        viewModelScope.launch {
            try {
                if (action.action == MatchAction.Action.SEARCH_AGAIN) searching.value = searching.value + p.spotifyTrackId
                val m = client.matchAction(p.spotifyTrackId, action)
                repo.upsertPicked(listOf(p.copy(match = m)))
                after()
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                if (e is BackendException && e.httpStatus == 0 && action.action != MatchAction.Action.SEARCH_AGAIN) {
                    repo.upsertPicked(listOf(local(p)))
                    message.value = "Saved on this phone; it syncs when the backend is reachable."
                } else message.value = e.friendly()
            } finally { searching.value = searching.value - p.spotifyTrackId }
        }
    }

    fun hide(p: PickedSong) = act(p, MatchAction(MatchAction.Action.HIDE), { it.copy(match = it.match.copy(status = MatchStatus.HIDDEN)) })
    fun unhide(p: PickedSong) = act(p, MatchAction(MatchAction.Action.UNHIDE), { it.copy(match = it.match.copy(status = MatchStatus.NOT_SEARCHED)) })
    fun reject(p: PickedSong) = act(p, MatchAction(MatchAction.Action.REJECT), { it.copy(match = it.match.copy(status = MatchStatus.NOT_FOUND)) })
    fun searchAgain(p: PickedSong) = act(p, MatchAction(MatchAction.Action.SEARCH_AGAIN), { it })

    /** Confirms [result] for [p]: the backend saves it to the library, and the next sync brings the file down. */
    fun confirm(p: PickedSong, result: NotesSearchResult) {
        preview.close()
        act(p, MatchAction(MatchAction.Action.CONFIRM, result.id), {
            it.copy(match = it.match.copy(status = MatchStatus.FOUND_SAVED, bestResult = result))
        }) { runCatching { SyncScheduler.syncSoon(context) }; message.value = "Saved \"${p.title}\" to your library" }
    }

    fun listen(p: PickedSong, result: NotesSearchResult) = preview.open(result, SongRef(p.title, p.artist, p.spotifyTrackId))

    // ---- Picking songs and playlists ----
    val playlists = MutableStateFlow<List<SpotifyPlaylist>?>(null)
    val trackResults = MutableStateFlow<List<SpotifyTrack>?>(null)

    fun loadPlaylists() {
        playlists.value = null
        viewModelScope.launch { try { playlists.value = client.playlists() } catch (e: CancellationException) { throw e } catch (e: Exception) { message.value = e.friendly(); playlists.value = emptyList() } }
    }

    fun follow(ids: List<String>) {
        viewModelScope.launch {
            try { client.follow(ids); message.value = "Following ${ids.size} playlist${if (ids.size == 1) "" else "s"}"; refresh() }
            catch (e: CancellationException) { throw e } catch (e: Exception) { message.value = e.friendly() }
        }
    }

    fun searchTracks(q: String) {
        if (q.isBlank()) return
        trackResults.value = null
        viewModelScope.launch { try { trackResults.value = client.searchSpotify(q.trim()) } catch (e: CancellationException) { throw e } catch (e: Exception) { message.value = e.friendly(); trackResults.value = emptyList() } }
    }

    fun pick(track: SpotifyTrack) {
        viewModelScope.launch {
            try { repo.upsertPicked(client.pick(listOf(track.id))); message.value = "Added \"${track.title}\"" }
            catch (e: CancellationException) { throw e } catch (e: Exception) { message.value = e.friendly() }
        }
    }

    fun unpick(p: PickedSong) {
        viewModelScope.launch {
            try { client.unpick(p.spotifyTrackId); repo.removePicked(setOf(p.spotifyTrackId)) }
            catch (e: CancellationException) { throw e } catch (e: Exception) { message.value = e.friendly() }
        }
    }

    override fun onCleared() { preview.close() }
}

// ===================== Settings =====================

data class FindNotesSettingsUi(
    val settings: FindNotesSettings = FindNotesSettings(),
    val sources: List<NotesSourceStatus> = emptyList(),
    val message: String? = null,
)

@HiltViewModel
class FindNotesSettingsViewModel @Inject constructor(
    private val repo: FindNotesRepository,
    private val client: NotesClient,
) : ViewModel() {
    private val sources = MutableStateFlow<List<NotesSourceStatus>>(emptyList())
    private val message = MutableStateFlow<String?>(null)
    val ui: StateFlow<FindNotesSettingsUi> = combine(repo.settings, sources, message) { s, src, m -> FindNotesSettingsUi(s, src, m) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), FindNotesSettingsUi())

    fun load() {
        viewModelScope.launch { runCatching { client.sources() }.onSuccess { sources.value = it }.onFailure { message.value = "Source status needs the backend; changes are kept on this phone." } }
    }

    fun toggle(source: NotesSource, enabled: Boolean) {
        viewModelScope.launch {
            repo.updateSettings { s -> s.copy(enabledSources = if (enabled) s.enabledSources + source else s.enabledSources - source) }
            runCatching { client.setSources(listOf(NotesSourceToggle(source, enabled))) }.onSuccess { sources.value = it }
        }
    }

    fun setThreshold(v: Int) { viewModelScope.launch { repo.updateSettings { it.copy(autoSaveThreshold = v.coerceIn(50, 100)) } } }
    fun setRange(r: TopRange) { viewModelScope.launch { repo.updateSettings { it.copy(topRange = r) } } }
    fun setPianoOnly(v: Boolean) { viewModelScope.launch { repo.updateSettings { it.copy(pianoOnly = v) } } }
}

/** Library song lookup used when a Spotify song is already saved. */
fun List<LibrarySong>.forTrack(id: String) = firstOrNull { it.spotifyTrackId == id }
