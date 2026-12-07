package app.keysagain.learn.improv

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.keysagain.learn.common.Adaptive
import app.keysagain.learn.common.EmptyState
import app.keysagain.learn.common.LearnScreen
import app.keysagain.learn.music.Key
import app.keysagain.model.HandsSetting
import app.keysagain.model.Mode
import app.keysagain.notation.NoteDisplayState
import app.keysagain.notation.SheetMusicView
import app.keysagain.ui.AppNavigator
import app.keysagain.ui.KeyNav
import app.keysagain.ui.LocalFeedbackColors
import app.keysagain.ui.OnKeyNav
import app.keysagain.ui.Spacing

@Composable
fun ImprovRoute(nav: AppNavigator, vm: ImprovViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    OnKeyNav { k ->
        when (k) {
            KeyNav.Confirm -> when (state.tab) {
                ImprovTab.COMPOSER -> vm.toggleCompose()
                ImprovTab.LOOPER -> if (state.playing) vm.armLooper() else vm.togglePlay()
                else -> vm.togglePlay()
            }
            KeyNav.Next -> vm.setTab(ImprovTab.entries[(state.tab.ordinal + 1) % ImprovTab.entries.size])
            KeyNav.Previous -> vm.setTab(ImprovTab.entries[(state.tab.ordinal - 1).mod(ImprovTab.entries.size)])
            else -> Unit
        }
    }
    LearnScreen("Improvise", onBack = nav::back, keyBackEnabled = !state.playing && !state.composing, subtitle = "${state.style.label} in ${state.key.name} · ${state.bpm} bpm") { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            PrimaryTabRow(selectedTabIndex = state.tab.ordinal) {
                ImprovTab.entries.forEach { t -> Tab(selected = state.tab == t, onClick = { vm.setTab(t) }, text = { Text(t.label) }) }
            }
            state.message?.let { Text(it, Modifier.fillMaxWidth().padding(Spacing.s), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.primary) }
            when (state.tab) {
                ImprovTab.BACKING -> BackingPane(state, vm)
                ImprovTab.LEAD_SHEET -> LeadSheetPane(state, vm)
                ImprovTab.LOOPER -> LooperPane(state, vm)
                ImprovTab.COMPOSER -> ComposerPane(state, vm)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BackingControls(state: ImprovState, vm: ImprovViewModel) {
    Column(Modifier.fillMaxWidth().padding(Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
        Text("Style", style = MaterialTheme.typography.labelMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            BackingStyle.entries.forEach { st -> FilterChip(selected = state.style == st, onClick = { vm.configure(style = st) }, label = { Text(st.label) }) }
        }
        Text("Key", style = MaterialTheme.typography.labelMedium)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            items(Key.ALL.filter { it.mode == Mode.MAJOR }) { k -> FilterChip(selected = k == state.key, onClick = { vm.configure(key = k) }, label = { Text(k.shortName) }) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${state.bpm} bpm", modifier = Modifier.padding(end = Spacing.s))
            Slider(value = state.bpm.toFloat(), onValueChange = { vm.configure(bpm = it.toInt()) }, valueRange = 50f..200f, modifier = Modifier.weight(1f))
        }
        // Play/stop and drums together: the main action no longer sits beside a wrapping row of chips.
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.m)) {
            FilledIconButton(onClick = vm::togglePlay) { Icon(if (state.playing) Icons.Filled.Stop else Icons.Filled.PlayArrow, if (state.playing) "Stop backing" else "Play backing") }
            Text(if (state.playing) "Playing" else "Play the backing track", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Text("Drums", style = MaterialTheme.typography.bodyMedium)
            androidx.compose.material3.Switch(checked = state.drums, onCheckedChange = { vm.configure(drums = it) })
        }
    }
}

@Composable
private fun ChordChart(state: ImprovState, modifier: Modifier = Modifier) {
    val fb = LocalFeedbackColors.current
    val chart = state.track.chart
    val cols = if (chart.size % 4 == 0) 4 else chart.size
    Column(modifier, verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        chart.chunked(cols).forEachIndexed { row, slots ->
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                slots.forEachIndexed { i, slot ->
                    val idx = row * cols + i
                    val active = idx == state.currentSlot
                    Box(
                        Modifier.weight(1f).height(64.dp).clip(RoundedCornerShape(10.dp))
                            .background(if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                            .border(if (active) 2.dp else 0.dp, if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(10.dp)),
                        contentAlignment = Alignment.Center,
                    ) { Text(slot.symbol, style = MaterialTheme.typography.titleLarge) }
                }
            }
        }
        val match = state.lhMatches
        Text(
            when {
                state.heldChord == null -> "Improvise with your right hand; hold chords with your left."
                match == true -> "Left hand: ${state.heldChord} — fits"
                match == false -> "Left hand: ${state.heldChord} — try ${chart.getOrNull(state.currentSlot)?.symbol ?: ""}"
                else -> "Left hand: ${state.heldChord}"
            },
            color = when (match) { true -> fb.correct; false -> fb.late; null -> MaterialTheme.colorScheme.onSurfaceVariant },
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun BackingPane(state: ImprovState, vm: ImprovViewModel) {
    Adaptive { layout ->
        if (layout.twoPane) Row(Modifier.fillMaxSize()) {
            ChordChart(state, Modifier.weight(1.4f).padding(Spacing.m))
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) { BackingControls(state, vm); ScaleHint(state) }
        } else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            ChordChart(state, Modifier.padding(Spacing.m))
            BackingControls(state, vm)
            ScaleHint(state)
        }
    }
}

@Composable
private fun ScaleHint(state: ImprovState) {
    val tonic = app.keysagain.learn.music.Notes.pcName(state.key.tonic, state.key.preferFlats)
    val hint = when (state.style) {
        BackingStyle.BLUES -> "Try the $tonic blues scale: 1 ♭3 4 ♭5 5 ♭7."
        BackingStyle.JAZZ -> "Aim for chord tones (3rds and 7ths) on the downbeats."
        BackingStyle.BALLAD -> "Use the $tonic major pentatonic and leave space between phrases."
        BackingStyle.POP -> "Start with the $tonic major pentatonic; repeat short motifs."
    }
    Text(hint, Modifier.padding(horizontal = Spacing.m), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun LeadSheetPane(state: ImprovState, vm: ImprovViewModel) {
    val sheet = state.leadSheet
    Column(Modifier.fillMaxSize()) {
        if (sheet == null) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                Text("Melody plus chord symbols — you supply the left hand.", style = MaterialTheme.typography.bodyLarge)
                Button(onClick = vm::leadSheetFromBacking) { Text("Lead sheet over the ${state.style.label.lowercase()} backing") }
                if (state.leadSheetPieces.isNotEmpty()) Text("Or open a piece:", style = MaterialTheme.typography.labelMedium)
                state.leadSheetPieces.take(30).forEach { p -> AssistChip(onClick = { vm.loadLeadSheet(p) }, label = { Text(p.title) }) }
            }
            return@Column
        }
        val display = remember(sheet) { NoteDisplayState(sheet, hands = HandsSetting.RIGHT, showFingering = false) }
        val pos = remember(vm) { vm::leadSheetTick }
        SheetMusicView(display, pos, Modifier.weight(1f).fillMaxWidth(), linesVisible = 2)
        ChordChart(state, Modifier.padding(horizontal = Spacing.m))
        Row(Modifier.padding(Spacing.m), horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            FilledIconButton(onClick = vm::togglePlay) { Icon(if (state.playing) Icons.Filled.Stop else Icons.Filled.PlayArrow, if (state.playing) "Stop" else "Play") }
            OutlinedButton(onClick = vm::leadSheetFromBacking) { Text("New melody") }
            ExportButtons(vm)
        }
    }
}

@Composable
private fun LooperPane(state: ImprovState, vm: ImprovViewModel) {
    val fb = LocalFeedbackColors.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
        Text("Record a ${state.track.bars}-bar layer over the backing; it loops with up to ${ImprovViewModel.MAX_LAYERS} layers.", style = MaterialTheme.typography.bodyMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s), verticalAlignment = Alignment.CenterVertically) {
            FilledIconButton(onClick = vm::togglePlay) { Icon(if (state.playing) Icons.Filled.Stop else Icons.Filled.PlayArrow, if (state.playing) "Stop" else "Play") }
            Button(onClick = vm::armLooper, enabled = !state.looperArmed && !state.looperRecording) {
                Icon(Icons.Filled.FiberManualRecord, null, tint = fb.wrong); Text(if (state.looperRecording) " Recording…" else if (state.looperArmed) " Armed" else " Record layer")
            }
            OutlinedButton(onClick = vm::undoLayer, enabled = state.layers.isNotEmpty()) { Text("Undo") }
            OutlinedButton(onClick = vm::clearLayers, enabled = state.layers.isNotEmpty()) { Text("Clear") }
        }
        state.layers.forEachIndexed { i, layer ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(12.dp).clip(RoundedCornerShape(6.dp)).background(if (i % 2 == 0) fb.rightHand else fb.leftHand))
                Text("  Layer ${i + 1}: ${layer.size} notes", style = MaterialTheme.typography.bodyMedium)
            }
        }
        ChordChart(state)
        BackingControls(state, vm)
    }
}

@Composable
private fun ComposerPane(state: ImprovState, vm: ImprovViewModel) {
    val fb = LocalFeedbackColors.current
    var title by rememberSaveable { mutableStateOf("") }
    Column(Modifier.fillMaxSize()) {
        val sc = state.composition
        if (sc != null && sc.notes.isNotEmpty()) {
            val display = remember(sc) { NoteDisplayState(sc, showFingering = false) }
            SheetMusicView(display, { 0L }, Modifier.weight(1f).fillMaxWidth(), linesVisible = 2)
        } else Box(Modifier.weight(1f).fillMaxWidth()) {
            EmptyState("Compose by playing", "Tap record, wait for the one-bar count-in, then play. Each take is quantised and added to the end of your piece.")
        }
        Column(Modifier.fillMaxWidth().padding(Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = vm::toggleCompose) {
                    Icon(if (state.composing) Icons.Filled.Stop else Icons.Filled.FiberManualRecord, null, tint = if (state.composing) MaterialTheme.colorScheme.onPrimary else fb.wrong)
                    Text(if (state.composing) " Stop" else " Record")
                }
                listOf(2, 4).forEach { g -> FilterChip(selected = state.grid == g, onClick = { vm.setGrid(g) }, label = { Text(if (g == 2) "Eighths" else "Sixteenths") }) }
                Text("${state.bpm} bpm")
            }
            if (sc != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = vm::playComposition) { Text("Play") }
                    OutlinedButton(onClick = vm::clearComposition) { Text("Clear") }
                    ExportButtons(vm)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(title, { title = it }, label = { Text("Title") }, singleLine = true, modifier = Modifier.weight(1f))
                    Button(onClick = { vm.saveComposition(title) }) { Text("Save to library") }
                }
            }
        }
    }
}

/** MIDI / MusicXML export through the system file picker. */
@Composable
private fun ExportButtons(vm: ImprovViewModel) {
    val context = LocalContext.current
    var pending by remember { mutableStateOf<ExportFormat?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        val format = pending ?: return@rememberLauncherForActivityResult
        pending = null
        if (uri == null) return@rememberLauncherForActivityResult
        val bytes = vm.exportBytes(format) ?: return@rememberLauncherForActivityResult
        runCatching { context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) } }
            .onSuccess { vm.setMessage("Exported ${format.ext.uppercase()}") }
            .onFailure { vm.setMessage("Export failed: ${it.message}") }
    }
    OutlinedButton(onClick = { pending = ExportFormat.MIDI; launcher.launch(vm.exportName(ExportFormat.MIDI)) }) { Text("MIDI") }
    OutlinedButton(onClick = {
        // Check availability first so the picker isn't opened for nothing.
        if (vm.exportBytes(ExportFormat.MUSICXML) != null) { pending = ExportFormat.MUSICXML; launcher.launch(vm.exportName(ExportFormat.MUSICXML)) }
    }) { Text("MusicXML") }
}
