package app.keysagain.importer.findnotes

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.withFrameMillis
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.keysagain.importer.common.MessageCard
import app.keysagain.importer.common.PrimaryButton
import app.keysagain.importer.common.ProgressPanel
import app.keysagain.importer.common.SecondaryButton
import app.keysagain.importer.common.WidthClass
import app.keysagain.importer.common.keyFocus
import app.keysagain.importer.common.widthClassOf
import app.keysagain.model.NotesSearchResult
import app.keysagain.model.NotesSource
import app.keysagain.model.TopRange
import app.keysagain.notation.FallingNotesView
import app.keysagain.notation.NoteDisplayState
import app.keysagain.ui.AppNavigator
import app.keysagain.ui.AppScreen
import app.keysagain.ui.Routes
import app.keysagain.ui.Spacing
import kotlinx.coroutines.launch

/** Find Notes tabs. */
enum class FindTab(val label: String) { SEARCH("Search"), LIBRARY("Library"), SPOTIFY("Spotify") }

/** Old per-song "get the notes three ways" wishlist screen, still reachable from Find Notes. */
const val SONGS_WISHLIST_ROUTE = "songs/wishlist"

/**
 * Routes.SONGS: "Find Notes". Search free MIDI sources (backend), keep a library of versions (works offline), and
 * work through picked Spotify songs. Keyboard: Next/Previous walk the tabs and the current tab's controls, Confirm
 * presses, Back leaves (or closes the open detail/preview).
 */
@Composable
fun FindNotesScreen(
    nav: AppNavigator,
    search: SearchViewModel = hiltViewModel(),
    library: LibraryViewModel = hiltViewModel(),
    spotify: SpotifyViewModel = hiltViewModel(),
    settings: FindNotesSettingsViewModel = hiltViewModel(),
    initialTab: FindTab = FindTab.SEARCH,
) {
    var tab by rememberSaveable { mutableStateOf(initialTab) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val libUi by library.ui.collectAsStateWithLifecycle()

    val showSnack: (String, String?, (() -> Unit)?) -> Unit = { text, action, onAction ->
        scope.launch {
            val r = snackbar.showSnackbar(text, actionLabel = action, withDismissAction = action == null, duration = if (action != null) SnackbarDuration.Long else SnackbarDuration.Short)
            if (r == SnackbarResult.ActionPerformed) onAction?.invoke()
        }
    }
    val openStudio: (String) -> Unit = { id -> nav.go(Routes.studio(pieceId = id)) }
    val openListen: (String) -> Unit = { id -> nav.go(Routes.studio(pieceId = id, mode = STUDIO_MODE_LISTEN)) }
    val openUrl: (String) -> Unit = { url -> runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } }
    val transcribe = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) { library.importAudio(uri, null, search.ui.value.query); tab = FindTab.LIBRARY }
    }

    val onBack: () -> Unit = when {
        showSettings -> ({ showSettings = false })
        tab == FindTab.LIBRARY && libUi.selected != null -> ({ library.select(null) })
        else -> nav::back
    }
    AppScreen(
        "Find Notes",
        onBack = onBack,
        actions = {
            IconButton(onClick = { showSettings = true }) { Icon(Icons.Filled.Settings, contentDescription = "Find Notes settings") }
            IconButton(onClick = { nav.go(Routes.CONNECTIONS) }) { Icon(Icons.Filled.Link, contentDescription = "Connections") }
        },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                PrimaryTabRow(selectedTabIndex = tab.ordinal) {
                    FindTab.entries.forEach { t -> Tab(selected = tab == t, onClick = { tab = t }, text = { Text(t.label) }) }
                }
                val tabActions: List<() -> Unit> = FindTab.entries.map { t -> { tab = t } }
                when (tab) {
                    FindTab.SEARCH -> SearchTab(search, tabActions, showSnack, openStudio, openUrl, onTranscribe = { transcribe.launch(arrayOf("audio/*")) })
                    FindTab.LIBRARY -> LibraryTab(library, tabActions, showSnack, openStudio, openListen, onSimplify = { nav.go(Routes.simplify(it)) }, onClassic = { nav.go(SONGS_WISHLIST_ROUTE) })
                    FindTab.SPOTIFY -> SpotifyTab(spotify, tabActions, showSnack, openStudio, onConnect = { nav.go(Routes.CONNECTIONS) })
                }
            }
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(Spacing.m))
        }
    }
    if (showSettings) FindNotesSettingsSheet(settings, onDismiss = { showSettings = false })
}

// ---------------- Shared pieces ----------------

/** Two panes on tablets / landscape, one on phones. */
@Composable
fun rememberWide(content: @Composable (wide: Boolean) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        content(widthClassOf(maxWidth) != WidthClass.COMPACT || maxWidth > maxHeight)
    }
}

/** Keyboard selection index for tabs (0..2) followed by [own] actions. Returns the selected index. */
@Composable
fun rememberTabKeyNav(tabActions: List<() -> Unit>, own: List<() -> Unit>): Int {
    val all = tabActions + own
    return app.keysagain.importer.common.rememberKeyNavActions(all.size, onConfirm = { all[it]() })
}

@Composable
fun SourceChip(source: NotesSource) = AssistChip(onClick = {}, label = { Text(source.label) })

fun formatDuration(sec: Int?): String = sec?.let { "%d:%02d".format(it / 60, it % 60) } ?: "–"

fun Collection<NotesSource>.labels() = joinToString(", ") { it.label }

/** Result summary line: source · length · instruments · difficulty · match. */
fun NotesSearchResult.summary(): String = buildList {
    add(source.label + if (alsoOn.isNotEmpty()) " (+${alsoOn.size})" else "")
    add(formatDuration(durationSec))
    add("$trackCount instrument${if (trackCount == 1) "" else "s"}")
    add(difficulty.label())
    add("match $matchScore")
}.joinToString(" · ")

/** The preview: falling notes of the first 30 s, play/stop, track picker, save. [sel] offsets keyboard indexes. */
@Composable
fun PreviewPanel(
    state: PreviewState,
    controller: PreviewController,
    player: PreviewPlayer,
    sel: Int,
    onSaved: (String?) -> Unit,
    extraActions: @Composable () -> Unit = {},
    showSave: Boolean = true,
) {
    val playing by player.playing.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
        when (state) {
            PreviewState.Idle -> Unit
            is PreviewState.Loading -> {
                Text(state.result.title, style = MaterialTheme.typography.titleLarge)
                ProgressPanel("Downloading through your backend", null, onCancel = controller::close)
            }
            is PreviewState.Failed -> MessageCard("Couldn't preview", state.message, isError = true) {
                SecondaryButton("Close", sel == 0, controller::close)
            }
            is PreviewState.Ready -> {
                val r = state.result
                Text(r.title, style = MaterialTheme.typography.titleLarge)
                Text(listOfNotNull(r.artist, r.summary()).joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                state.score?.let { score ->
                    val low = (score.notes.minOfOrNull { it.pitch } ?: 48).coerceAtMost(48) / 12 * 12
                    val high = ((score.notes.maxOfOrNull { it.pitch } ?: 84).coerceAtLeast(72) / 12 + 1) * 12
                    val display = remember(score) { NoteDisplayState(score = score, showFingering = false) }
                    val map = remember(score) { score.tempoMap }
                    FallingNotesView(display, positionTick = { map.msToTick(player.elapsedMs().toDouble()) }, lowestNote = low, highestNote = high.coerceAtMost(108), modifier = Modifier.fillMaxWidth().height(220.dp))
                    PreviewProgress(playing, player, lengthMs = remember(score) { PreviewLogic.lengthMs(score) })
                } ?: Text("No notes to show in the first 30 seconds of the chosen tracks.", style = MaterialTheme.typography.bodySmall)
                Text(if (player.throughKeyboard) "Plays through your keyboard's speakers" else "Plays through the phone", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    if (playing) SecondaryButton("Stop", sel == 0, controller::stop) else SecondaryButton("Play 30 s", sel == 0, controller::play)
                    if (showSave) PrimaryButton(if (state.saving) "Saving…" else if (state.saved != null) "Saved" else "Save", sel == 1, { controller.save { onSaved(it.pieceId) } }, enabled = !state.saving && state.saved == null)
                }
                state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (showSave && state.needsTrackPick && state.saved == null) {
                    HorizontalDivider()
                    Text("Which part is the piano?", style = MaterialTheme.typography.titleMedium)
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.keyFocus(sel == 2)) {
                        Checkbox(checked = state.autoPick, onCheckedChange = controller::setAutoPick)
                        Text("Let the app pick melody and chords")
                    }
                    state.tracks.filter { !it.isDrums && it.noteCount > 0 }.forEachIndexed { i, t ->
                        ListItem(
                            headlineContent = { Text(t.name?.takeIf { it.isNotBlank() } ?: "Track ${t.index + 1}") },
                            supportingContent = { Text(listOfNotNull(t.role.replaceFirstChar { it.uppercase() }, gmName(t.program), "${t.noteCount} notes").joinToString(" · ")) },
                            leadingContent = { Checkbox(checked = t.index in state.chosen, onCheckedChange = { controller.toggleTrack(t.index) }, enabled = !state.autoPick) },
                            modifier = Modifier.keyFocus(sel == 3 + i),
                        )
                    }
                }
                extraActions()
            }
        }
    }
}

/** Elapsed / length bar under the preview's falling notes, updated every frame while it plays. */
@Composable
private fun PreviewProgress(playing: Boolean, player: PreviewPlayer, lengthMs: Long) {
    var elapsed by remember { mutableLongStateOf(0L) }
    LaunchedEffect(playing) {
        elapsed = 0L
        while (playing) { withFrameMillis { }; elapsed = player.elapsedMs() }
    }
    val shown = elapsed.coerceIn(0L, lengthMs)
    Column(Modifier.fillMaxWidth()) {
        LinearProgressIndicator(progress = { PreviewLogic.progress(shown, lengthMs) }, modifier = Modifier.fillMaxWidth())
        Row(Modifier.fillMaxWidth().padding(top = Spacing.xs)) {
            Text(PreviewLogic.clock(shown), style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1f))
            Text(PreviewLogic.clock(lengthMs), style = MaterialTheme.typography.labelSmall)
        }
    }
}

/** Studio `mode` argument that opens a piece playing back (matches :feature:learn's LearnRoutes.MODE_LISTEN). */
const val STUDIO_MODE_LISTEN = "listen"

/** Preview timing helpers (pure, unit-tested). */
object PreviewLogic {
    /** Length of the preview: the end of its last note, capped at [PreviewPlayer.PREVIEW_MS]; at least 1 ms. */
    fun lengthMs(score: app.keysagain.model.Score): Long {
        val map = score.tempoMap
        val end = score.notes.maxOfOrNull { map.tickToMs(it.startTick + it.durationTicks) } ?: 0.0
        return end.toLong().coerceIn(1L, PreviewPlayer.PREVIEW_MS)
    }

    fun progress(elapsedMs: Long, lengthMs: Long): Float = if (lengthMs <= 0) 0f else (elapsedMs.toFloat() / lengthMs).coerceIn(0f, 1f)

    fun clock(ms: Long): String { val s = (ms / 1000).coerceAtLeast(0); return "${s / 60}:${(s % 60).toString().padStart(2, '0')}" }
}

/** Keyboard actions for [PreviewPanel] in its index order. */
fun previewActions(state: PreviewState, c: PreviewController, player: PreviewPlayer, onSaved: (String?) -> Unit): List<() -> Unit> = when (state) {
    is PreviewState.Ready -> buildList {
        add { if (player.playing.value) c.stop() else c.play() }
        add { c.save { onSaved(it.pieceId) } }
        if (state.needsTrackPick && state.saved == null) {
            add { c.setAutoPick(!state.autoPick) }
            state.tracks.filter { !it.isDrums && it.noteCount > 0 }.forEach { t -> add { c.toggleTrack(t.index) } }
        }
    }
    is PreviewState.Failed -> listOf(c::close)
    is PreviewState.Loading -> listOf(c::close)
    PreviewState.Idle -> emptyList()
}

private val GM_FAMILIES = listOf(
    "Piano", "Chromatic perc.", "Organ", "Guitar", "Bass", "Strings", "Ensemble", "Brass",
    "Reed", "Pipe", "Synth lead", "Synth pad", "Synth FX", "Ethnic", "Percussive", "Sound FX",
)
fun gmName(program: Int?): String? = program?.takeIf { it in 0..127 }?.let { GM_FAMILIES[it / 8] }

/** Preview as a bottom sheet (phones). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PreviewSheet(controller: PreviewController, player: PreviewPlayer, sel: Int, onSaved: (String?) -> Unit, showSave: Boolean = true, extra: @Composable () -> Unit = {}) {
    val state by controller.state.collectAsStateWithLifecycle()
    if (state == PreviewState.Idle) return
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = controller::close, sheetState = sheet) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Spacing.m, vertical = Spacing.s)) {
            PreviewPanel(state, controller, player, sel, onSaved, extra, showSave)
        }
    }
}

// ---------------- Settings sheet ----------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FindNotesSettingsSheet(vm: FindNotesSettingsViewModel, onDismiss: () -> Unit) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.load() }
    val sources = NotesSource.entries.filter { it.automatic }
    var threshold by remember(ui.settings.autoSaveThreshold) { mutableIntStateOf(ui.settings.autoSaveThreshold) }
    val actions: List<() -> Unit> = sources.map { s -> { vm.toggle(s, s !in ui.settings.enabledSources); Unit } } +
        listOf<() -> Unit>({ vm.setThreshold(threshold - 5) }, { vm.setThreshold(threshold + 5) }) + TopRange.entries.map { r -> { vm.setRange(r); Unit } } +
        listOf<() -> Unit>({ vm.setPianoOnly(!ui.settings.pianoOnly) })
    val sel = app.keysagain.importer.common.rememberKeyNavActions(actions.size, onConfirm = { actions[it]() })
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
            Text("Find Notes settings", style = MaterialTheme.typography.titleLarge)
            Text("Sources", style = MaterialTheme.typography.titleMedium)
            sources.forEachIndexed { i, s ->
                val status = ui.sources.firstOrNull { it.source == s }
                ListItem(
                    headlineContent = { Text(s.label) },
                    supportingContent = {
                        Text(
                            when {
                                status == null -> "Searched automatically"
                                !status.robotsAllowed -> "Blocked by the site's robots rules"
                                status.lastError != null -> "Last error: ${status.lastError}"
                                else -> "Working · quality weight ${status.weight}/10"
                            },
                        )
                    },
                    trailingContent = { Switch(checked = s in ui.settings.enabledSources, onCheckedChange = { vm.toggle(s, it) }) },
                    modifier = Modifier.keyFocus(sel == i),
                )
            }
            Text("MuseScore is link-out only: the app opens its search page and you download there.", style = MaterialTheme.typography.bodySmall)
            HorizontalDivider()
            Text("Auto-save Spotify matches scoring $threshold or more", style = MaterialTheme.typography.titleMedium)
            Slider(
                value = threshold.toFloat(), onValueChange = { threshold = it.toInt() }, onValueChangeFinished = { vm.setThreshold(threshold) },
                valueRange = 50f..100f, steps = 9, modifier = Modifier.keyFocus(sel == sources.size || sel == sources.size + 1),
            )
            Text("Lower scores go to the review queue.", style = MaterialTheme.typography.bodySmall)
            HorizontalDivider()
            Text("Order Spotify songs by your top tracks over", style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                TopRange.entries.forEachIndexed { i, r ->
                    FilterChip(selected = ui.settings.topRange == r, onClick = { vm.setRange(r) }, label = { Text(r.label()) }, modifier = Modifier.keyFocus(sel == sources.size + 2 + i))
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.keyFocus(sel == actions.size - 1)) {
                Switch(checked = ui.settings.pianoOnly, onCheckedChange = vm::setPianoOnly)
                Text("  Only show piano-friendly files")
            }
            ui.message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

fun TopRange.label() = when (this) { TopRange.SHORT -> "4 weeks"; TopRange.MEDIUM -> "6 months"; TopRange.LONG -> "All time" }

/** Status chip colours/labels for Spotify songs. */
@Composable
fun StatusChip(status: PickedStatus) {
    val c = MaterialTheme.colorScheme
    val (bg, fg) = when (status) {
        PickedStatus.SAVED -> c.primaryContainer to c.onPrimaryContainer
        PickedStatus.REVIEW -> c.tertiaryContainer to c.onTertiaryContainer
        PickedStatus.NOT_FOUND -> c.errorContainer to c.onErrorContainer
        PickedStatus.SEARCHING -> c.secondaryContainer to c.onSecondaryContainer
        PickedStatus.NOT_SEARCHED, PickedStatus.HIDDEN -> c.surfaceVariant to c.onSurfaceVariant
    }
    AssistChip(
        onClick = {}, label = { Text(status.label) },
        leadingIcon = if (status == PickedStatus.SEARCHING) ({ CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp) }) else null,
        colors = AssistChipDefaults.assistChipColors(containerColor = bg, labelColor = fg),
    )
}

/** Asks for notification permission (Android 13+) right before starting find-all. */
@Composable
fun rememberNotificationPermission(): () -> Unit {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val context = LocalContext.current
    return {
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}
