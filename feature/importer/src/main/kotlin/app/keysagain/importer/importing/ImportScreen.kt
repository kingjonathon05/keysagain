package app.keysagain.importer.importing

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.keysagain.importer.common.ActionCard
import app.keysagain.importer.common.AdaptivePanes
import app.keysagain.importer.common.MessageCard
import app.keysagain.importer.common.PrimaryButton
import app.keysagain.importer.common.ProgressPanel
import app.keysagain.importer.common.SecondaryButton
import app.keysagain.importer.common.rememberKeyNavActions
import app.keysagain.importer.leadsheet.LeadSheetOptions
import app.keysagain.importer.leadsheet.LeftHandStyle
import app.keysagain.importer.leadsheet.RightHandStyle
import app.keysagain.ui.AppNavigator
import app.keysagain.ui.AppScreen
import app.keysagain.ui.Routes
import app.keysagain.ui.Spacing
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
class ImportViewModel @Inject constructor(private val service: ImportService) : ViewModel() {
    val draft = DraftController(viewModelScope, service)
    private var lastUri: Uri? = null
    private var lastChart: Triple<String, String?, LeadSheetOptions>? = null

    fun importUri(uri: Uri) {
        lastUri = uri; lastChart = null
        draft.run("Opening file") { progress -> service.importFile(uri, progress) }
    }

    fun audio(uri: Uri) {
        lastUri = uri; lastChart = null
        val title = service.describe(uri).name.substringBeforeLast('.').ifBlank { "Song from audio" }
        draft.run("Decoding audio") { progress -> service.songFromAudio(uri, title, progress) }
    }

    fun chart(text: String, title: String?, options: LeadSheetOptions) {
        lastChart = Triple(text, title, options); lastUri = null
        draft.run("Building lead sheet") { service.leadSheet(text, title, options) }
    }

    fun retry() {
        lastChart?.let { (t, ti, o) -> chart(t, ti, o); return }
        lastUri?.let { importUri(it); return }
        draft.reset()
    }
}

private val DOC_TYPES = arrayOf("*/*")
private val AUDIO_TYPES = arrayOf("audio/*")

@Composable
fun ImportScreen(nav: AppNavigator, vm: ImportViewModel = hiltViewModel()) {
    val state by vm.draft.state.collectAsStateWithLifecycle()
    var chordMode by rememberSaveable { mutableStateOf(false) }
    val openDoc = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::importUri) }
    val openAudio = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::audio) }
    val chart = rememberSaveable { mutableStateOf(ChartForm()) }

    val menu: List<() -> Unit> = listOf(
        { chordMode = false; openDoc.launch(DOC_TYPES) },
        { chordMode = false; openAudio.launch(AUDIO_TYPES) },
        { chordMode = true; vm.draft.reset() },
        { nav.go(Routes.SCAN) },
    )
    val actions: List<() -> Unit> = when (val s = state) {
        DraftState.Idle -> if (chordMode) listOf({ vm.chart(chart.value.text, chart.value.title, chart.value.options()) }, { chordMode = false }) else menu
        is DraftState.Working -> listOf(vm.draft::cancel)
        is DraftState.Review -> listOf({ vm.draft.save() }, vm.draft::reset)
        is DraftState.Saving -> emptyList()
        is DraftState.Saved -> listOf({ nav.go(Routes.studio(pieceId = s.piece.id)) }, { nav.go(Routes.simplify(s.piece.id)) }, { chordMode = false; vm.draft.reset() })
        is DraftState.Failed -> listOfNotNull(vm::retry, if (s.offerMusicXml) ({ vm.draft.reset(); openDoc.launch(DOC_TYPES) }) else null)
    }
    val selected = rememberKeyNavActions(actions.size, onConfirm = { actions[it]() })
    val idleMenu = state == DraftState.Idle && !chordMode

    AppScreen("Import music", onBack = nav::back) { pad ->
        AdaptivePanes(
            modifier = Modifier.padding(pad),
            compactShowsSecondaryOnly = !idleMenu,
            primary = { ImportMenu(if (idleMenu) selected else -1, menu) },
            secondary = {
                if (idleMenu) HelpCard()
                else ImportContent(state, chordMode, selected, chart, vm, nav, onCancelChart = { chordMode = false }, openDoc = openDoc::launch)
            },
        )
    }
}

@Composable
private fun ColumnScope.ImportMenu(selected: Int, menu: List<() -> Unit>) {
    Text("Bring in music", style = MaterialTheme.typography.headlineSmall)
    ActionCard("Open a file", "MusicXML (.musicxml, .xml, .mxl), MIDI (.mid) or a PDF of printed music.", Icons.Filled.FileOpen, selected == 0, menu[0])
    ActionCard("Song from audio", "Pick a recording you own. The app hears the melody and chords and writes a lead sheet.", Icons.Filled.Audiotrack, selected == 1, menu[1])
    ActionCard("Chord chart", "Type or paste chords like | C | Am | F G | and get a lead sheet with a simple left hand.", Icons.Filled.TextFields, selected == 2, menu[2])
    ActionCard("Scan printed music", "Photograph pages with the camera; they're recognised into notation.", Icons.Filled.CameraAlt, selected == 3, menu[3])
}

@Composable
private fun ColumnScope.ImportContent(
    state: DraftState,
    chordMode: Boolean,
    selected: Int,
    chart: androidx.compose.runtime.MutableState<ChartForm>,
    vm: ImportViewModel,
    nav: AppNavigator,
    onCancelChart: () -> Unit,
    openDoc: (Array<String>) -> Unit,
) {
    when (state) {
        DraftState.Idle -> if (chordMode) ChordChartEditor(chart, selected, onBuild = { vm.chart(chart.value.text, chart.value.title, chart.value.options()) }, onCancel = onCancelChart)
        is DraftState.Working -> ProgressPanel(state.stage, state.progress, onCancel = vm.draft::cancel)
        is DraftState.Review -> ReviewPanel(state.draft, vm.draft, selected, onSave = { vm.draft.save() }, onDiscard = vm.draft::reset)
        is DraftState.Saving -> ReviewPanel(state.draft, vm.draft, -1, onSave = {}, onDiscard = {}, saving = true)
        is DraftState.Saved -> SavedPanel(state.piece, selected,
            onPractice = { nav.go(Routes.studio(pieceId = state.piece.id)) },
            onSimplify = { nav.go(Routes.simplify(state.piece.id)) },
            onAnother = vm.draft::reset)
        is DraftState.Failed -> FailedPanel(state.message, state.offerMusicXml, selected, onRetry = vm::retry,
            onMusicXml = { vm.draft.reset(); openDoc(DOC_TYPES) })
    }
}

@Composable
private fun HelpCard() {
    MessageCard(
        "Tips",
        "MusicXML keeps the most detail (fingering, dynamics, spelling). MIDI files are split into hands by track, " +
            "or at middle C. Scans and audio are recognised automatically, so check the result before you learn it.",
    )
}

/** Saveable form state for the chord-chart editor. */
data class ChartForm(
    val text: String = "",
    val title: String = "",
    val bpm: String = "",
    val rootFifth: Boolean = true,
    val rightHandChords: Boolean = false,
) : java.io.Serializable {
    fun options() = LeadSheetOptions(
        leftHand = if (rootFifth) LeftHandStyle.ROOT_FIFTH else LeftHandStyle.ROOT,
        rightHand = if (rightHandChords) RightHandStyle.BLOCK_CHORDS else RightHandStyle.NONE,
        defaultBpm = bpm.toDoubleOrNull()?.coerceIn(30.0, 240.0) ?: 90.0,
    )
}

private const val CHART_EXAMPLE = "Title: My song\nTempo: 92\n4/4\n| C | G | Am | F |\n| C / G / | F / C / |\n|: Am | F | C | G :|"

/** Chord chart entry. Keyboard actions: 0 = Build, 1 = Cancel. */
@Composable
fun ColumnScope.ChordChartEditor(form: androidx.compose.runtime.MutableState<ChartForm>, selected: Int, onBuild: () -> Unit, onCancel: (() -> Unit)? = null) {
    val f = form.value
    Text("Chord chart", style = MaterialTheme.typography.titleLarge)
    Text(
        "Bars between | lines. Use / for a beat of the same chord, % to repeat a bar, |: :| for repeats. " +
            "\"Tempo:\", \"Key:\" and a time signature like 3/4 are optional.",
        style = MaterialTheme.typography.bodySmall,
    )
    OutlinedTextField(f.title, { form.value = f.copy(title = it) }, label = { Text("Title (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(
        f.text, { form.value = f.copy(text = it) },
        label = { Text("Chords") },
        placeholder = { Text(CHART_EXAMPLE) },
        modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp),
    )
    OutlinedTextField(
        f.bpm, { v -> form.value = f.copy(bpm = v.filter { it.isDigit() }.take(3)) },
        label = { Text("Tempo (BPM, optional)") }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth(),
    )
    Text("Left hand plays", style = MaterialTheme.typography.labelLarge)
    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s), verticalAlignment = Alignment.CenterVertically) {
        FilterChip(selected = !f.rootFifth, onClick = { form.value = f.copy(rootFifth = false) }, label = { Text("Root only") })
        FilterChip(selected = f.rootFifth, onClick = { form.value = f.copy(rootFifth = true) }, label = { Text("Root and fifth") })
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
        Switch(checked = f.rightHandChords, onCheckedChange = { form.value = f.copy(rightHandChords = it) })
        Text("Right hand plays the chords too")
    }
    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
        PrimaryButton("Build lead sheet", selected == 0, onBuild, enabled = f.text.isNotBlank())
        if (onCancel != null) SecondaryButton("Cancel", selected == 1, onCancel)
    }
}

