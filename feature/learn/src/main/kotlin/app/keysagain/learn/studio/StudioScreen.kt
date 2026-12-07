package app.keysagain.learn.studio

import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.CastConnected
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import app.keysagain.progress.cast.FallingNotesPresentation
import app.keysagain.progress.cast.PresentationDisplay
import app.keysagain.progress.cast.rememberPresentationHelper
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material3.FilledTonalButton
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import app.keysagain.learn.practice.TickClock
import androidx.compose.material.icons.filled.FrontHand
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.ViewStream
import androidx.compose.material.icons.filled.WaterfallChart
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.keysagain.learn.common.Adaptive
import app.keysagain.learn.common.EmptyState
import app.keysagain.learn.common.LayoutInfo
import app.keysagain.learn.common.LearnScreen
import app.keysagain.learn.practice.FeedbackOverlay
import app.keysagain.learn.practice.LiveState
import app.keysagain.learn.practice.LiveStatsPanel
import app.keysagain.learn.practice.Phase
import app.keysagain.learn.practice.PracticeController
import app.keysagain.learn.practice.PracticeMode
import app.keysagain.learn.practice.TakeResultCard
import app.keysagain.model.Hand
import app.keysagain.model.HandsSetting
import app.keysagain.model.Score
import app.keysagain.notation.FallingNotesView
import app.keysagain.notation.NoteDisplayState
import app.keysagain.notation.SheetMusicView
import app.keysagain.ui.AppNavigator
import app.keysagain.ui.KeyNav
import app.keysagain.ui.LocalFeedbackColors
import app.keysagain.ui.NumericStyle
import app.keysagain.ui.OnKeyNav
import app.keysagain.ui.Routes
import app.keysagain.ui.Spacing
import kotlin.math.roundToInt

@Composable
fun StudioRoute(nav: AppNavigator, vm: StudioViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val live by vm.live.collectAsStateWithLifecycle()
    val held by vm.heldNotes.collectAsStateWithLifecycle()
    val sounding by vm.listenSounding.collectAsStateWithLifecycle()
    StudioScreen(state, live, if (state.listen != null) sounding else held, vm, onBack = nav::back, openLibrary = { nav.go(Routes.LIBRARY) })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StudioScreen(state: StudioState, live: LiveState, held: Set<Int>, vm: StudioViewModel, onBack: () -> Unit, openLibrary: () -> Unit) {
    val running = live.phase == Phase.COUNT_IN || live.phase == Phase.PLAYING
    var showSettings by rememberSaveable { mutableStateOf(false) }
    val backUsedByScore = remember(state.score) { vm.scoreUsesBackKey() }
    val cast = rememberPresentationHelper()
    val castDisplays by (cast?.displays ?: remember { MutableStateFlow(emptyList<PresentationDisplay>()) }).collectAsState()
    val castingOn by (cast?.showingOn ?: remember { MutableStateFlow<Int?>(null) }).collectAsState()
    // System back while listening returns to the ready state rather than leaving the studio.
    BackHandler(enabled = state.listen != null) { vm.stopListening() }
    OnKeyNav { k ->
        if (state.listen != null) {
            // Highest C: play/pause, lowest C: stop listening, C#/B: next/previous bar.
            when (k) {
                KeyNav.Confirm -> vm.toggleListen()
                KeyNav.Back -> vm.stopListening()
                KeyNav.Next -> vm.seekListenBars(1)
                KeyNav.Previous -> vm.seekListenBars(-1)
                else -> Unit
            }
            return@OnKeyNav
        }
        if (state.playback != null) {
            when (k) { KeyNav.Confirm -> vm.togglePlaybackAudio(); KeyNav.Back -> vm.closePlayback(); else -> Unit }
            return@OnKeyNav
        }
        if (running) {
            if (k == KeyNav.Back && !backUsedByScore) vm.stop()
            return@OnKeyNav
        }
        when (k) {
            KeyNav.Confirm -> vm.start()
            KeyNav.Next -> vm.toggleView()
            KeyNav.Previous -> vm.update { it.copy(mode = if (it.mode == PracticeMode.WAIT) PracticeMode.FLOW else PracticeMode.WAIT) }
            else -> Unit
        }
    }
    LearnScreen(
        title = state.title, onBack = onBack,
        keyBackEnabled = !running && state.playback == null && state.listen == null,
        subtitle = state.lessonId?.let { "Lesson" } ?: if (state.fallbackScoring) "Basic scoring" else null,
        actions = {
            if (state.score != null && state.playback == null) {
                IconButton(onClick = vm::toggleView) {
                    Icon(if (state.settings.view == StudioView.FALLING) Icons.Filled.ViewStream else Icons.Filled.WaterfallChart,
                        contentDescription = if (state.settings.view == StudioView.FALLING) "Show sheet music" else "Show falling notes")
                }
                IconButton(onClick = { vm.update { it.copy(showFingering = !it.showFingering) } }) {
                    Icon(Icons.Filled.FrontHand, contentDescription = if (state.settings.showFingering) "Hide fingering" else "Show fingering",
                        tint = if (state.settings.showFingering) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(onClick = { showSettings = true }) { Icon(Icons.Filled.Tune, contentDescription = "Practice settings") }
                if (cast != null && castDisplays.isNotEmpty()) {
                    IconButton(onClick = {
                        if (castingOn != null) cast.dismiss() else cast.show { CastFallingNotes(vm) }
                    }) {
                        Icon(if (castingOn != null) Icons.Filled.CastConnected else Icons.Filled.Cast,
                            contentDescription = if (castingOn != null) "Stop showing on the TV" else "Show falling notes on a TV or monitor")
                    }
                }
            }
        },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when {
                state.loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                state.error != null && state.score == null && state.playback == null ->
                    EmptyState("Couldn't open this", state.error, action = { Button(onClick = openLibrary) { Text("Open the library") } })
                state.playback != null -> PlaybackPane(state, state.playback, vm)
                state.score == null -> EmptyState("Pick something to practise", "Choose a piece from the library, or start a lesson from the Relearn Path.",
                    action = { Button(onClick = openLibrary) { Icon(Icons.Filled.LibraryMusic, null); Spacer(Modifier.width(Spacing.s)); Text("Library") } })
                else -> Adaptive { layout -> PracticePane(state, state.score, live, held, vm, layout) }
            }
        }
    }
    if (showSettings) {
        ModalBottomSheet(onDismissRequest = { showSettings = false }) {
            StudioSettingsSheet(state, vm)
        }
    }
}

@Composable
private fun PracticePane(state: StudioState, score: Score, live: LiveState, held: Set<Int>, vm: StudioViewModel, layout: LayoutInfo) {
    val set = state.settings
    val running = live.phase == Phase.COUNT_IN || live.phase == Phase.PLAYING
    val loopStart = set.loopA?.let { score.measures.getOrNull(it)?.startTick }
    val loopEnd = set.loopB?.let { b -> score.measures.getOrNull(b)?.let { it.startTick + it.lengthTicks } }
    val listening = state.listen != null
    val display = remember(score, set.hands, live.results, live.nextExpected, held, set.showFingering, loopStart, loopEnd, listening) {
        if (listening) NoteDisplayState(score, set.hands, emptyMap(), emptySet(), held, set.showFingering, loopStart, loopEnd)
        else NoteDisplayState(score, set.hands, live.results, live.nextExpected, held, set.showFingering, loopStart, loopEnd)
    }
    val position: () -> Long = remember(vm, listening) { if (listening) vm::listenPositionTick else vm.controller::positionTick }
    val beat = remember(vm) { vm.controller::beatPosition }
    val countIn = remember(vm) { vm.controller::countInBeatsLeft }
    val beatsPerBar = score.measures.firstOrNull()?.timeSignature?.numerator ?: 4
    val music: @Composable (Modifier) -> Unit = { m ->
        Box(m) {
            when (set.view) {
                StudioView.FALLING -> FallingNotesView(display, position, state.lowestNote, state.highestNote, Modifier.fillMaxSize())
                StudioView.SHEET -> SheetMusicView(display, position, Modifier.fillMaxSize(), linesVisible = if (layout.landscape) 2 else 1, onMeasureTap = { if (!running) vm.onMeasureTap(it) })
            }
            if (!listening) FeedbackOverlay(live, beat, countIn, beatsPerBar)
        }
    }
    val result = state.lastTake.takeIf { live.phase == Phase.DONE && !listening }
    val bar: @Composable (Boolean) -> Unit = { compact ->
        val l = state.listen
        if (l != null) ListenBar(state, score, l, vm, compact) else TransportBar(state, live, vm, compact)
    }
    LaunchedEffect(layout.twoPane) { vm.applyLayoutDefault(layout.twoPane) }
    if (layout.twoPane) {
        Row(Modifier.fillMaxSize()) {
            Column(Modifier.weight(2f).fillMaxHeight()) {
                music(Modifier.weight(1f).fillMaxWidth())
                bar(false)
            }
            Column(Modifier.weight(1f).widthIn(max = 420.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(Spacing.m)) {
                if (result != null) {
                    TakeResultCard(result.score, result.summary, result.saved, Modifier.fillMaxWidth(), onAgain = vm::start,
                        onLoopWeak = vm::loopWeakBars, onPlayback = { vm.openPlayback(result.sessionId) }, onDismiss = vm::dismissResult)
                    Spacer(Modifier.height(Spacing.m))
                }
                if (listening) ListenTips() else LiveStatsPanel(live)
                TakeHistory(state, vm)
            }
        }
    } else {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                music(Modifier.fillMaxSize())
                if (result != null) {
                    Box(Modifier.fillMaxSize().padding(Spacing.m), contentAlignment = Alignment.Center) {
                        TakeResultCard(result.score, result.summary, result.saved, Modifier.widthIn(max = 480.dp).verticalScroll(rememberScrollState()), onAgain = vm::start,
                            onLoopWeak = vm::loopWeakBars, onPlayback = { vm.openPlayback(result.sessionId) }, onDismiss = vm::dismissResult)
                    }
                }
            }
            bar(layout.compactHeight)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun TransportBar(state: StudioState, live: LiveState, vm: StudioViewModel, compact: Boolean) {
    val set = state.settings
    val running = live.phase == Phase.COUNT_IN || live.phase == Phase.PLAYING
    val hasLeft = state.score?.notes?.any { it.hand == Hand.LEFT } == true
    Surface(tonalElevation = 2.dp) {
        Column(Modifier.fillMaxWidth().padding(horizontal = Spacing.m, vertical = Spacing.s)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                FilledIconButton(onClick = { if (running) vm.stop() else vm.start() }) {
                    Icon(if (running) Icons.Filled.Stop else Icons.Filled.PlayArrow, contentDescription = if (running) "Stop" else "Start a take")
                }
                Spacer(Modifier.width(Spacing.s))
                // Hear the piece first: plays it with the app's piano at the chosen tempo, hands and loop.
                FilledTonalButton(onClick = vm::startListening, enabled = !running) {
                    Icon(Icons.Filled.Headphones, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(Spacing.xs))
                    Text("Listen")
                }
                Spacer(Modifier.width(Spacing.s))
                SingleChoiceSegmentedButtonRow(Modifier.weight(1f)) {
                    PracticeMode.entries.forEachIndexed { i, m ->
                        SegmentedButton(
                            selected = set.mode == m, onClick = { vm.update { it.copy(mode = m, metronome = it.metronome.copy(enabled = m == PracticeMode.FLOW)) } },
                            shape = SegmentedButtonDefaults.itemShape(i, PracticeMode.entries.size),
                        ) { Text(if (m == PracticeMode.WAIT) "Wait" else "Flow") }
                    }
                }
            }
            if (hasLeft) HandsRow(set.hands, vm)
            if (!compact) TempoRow(set.tempoPercent, vm)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                if (set.hasLoop) {
                    InputChip(selected = true, onClick = { vm.setLoop(null, null) }, label = { Text("Bars ${set.loopA!! + 1}–${set.loopB!! + 1}") },
                        leadingIcon = { Icon(Icons.Filled.Repeat, null) }, trailingIcon = { Icon(Icons.Filled.Close, contentDescription = "Clear loop") })
                } else if (set.loopA != null) {
                    AssistChip(onClick = { vm.setLoop(null, null) }, label = { Text("A = bar ${set.loopA + 1}, tap B") }, leadingIcon = { Icon(Icons.Filled.Repeat, null) })
                } else {
                    AssistChip(onClick = { vm.update { it.copy(view = StudioView.SHEET) } }, label = { Text("A–B loop: tap bars") }, leadingIcon = { Icon(Icons.Filled.Repeat, null) })
                }
                FilterChip(selected = set.metronome.enabled, onClick = { vm.update { it.copy(metronome = it.metronome.copy(enabled = !it.metronome.enabled)) } }, label = { Text("Metronome") },
                    leadingIcon = { Icon(Icons.Filled.MusicNote, null) }, enabled = set.mode == PracticeMode.FLOW)
                FilterChip(selected = set.autoSpeedUp, onClick = { vm.update { it.copy(autoSpeedUp = !it.autoSpeedUp) } }, label = { Text("Auto speed-up") })
                if (hasLeft) FilterChip(selected = set.duet, onClick = { vm.update { it.copy(duet = !it.duet, hands = if (!it.duet && it.hands == HandsSetting.BOTH) HandsSetting.RIGHT else it.hands) } },
                    label = { Text("Duet") }, enabled = state.canPlaySound)
                if (compact) Text("${set.tempoPercent}%", style = NumericStyle, modifier = Modifier.align(Alignment.CenterVertically))
            }
        }
    }
}

@Composable
private fun HandsRow(hands: HandsSetting, vm: StudioViewModel) {
    Row(Modifier.padding(top = Spacing.xs), verticalAlignment = Alignment.CenterVertically) {
        Text("Hands", style = MaterialTheme.typography.labelLarge, modifier = Modifier.width(56.dp))
        SingleChoiceSegmentedButtonRow(Modifier.weight(1f)) {
            val options = listOf(HandsSetting.LEFT to "Left", HandsSetting.BOTH to "Both", HandsSetting.RIGHT to "Right")
            options.forEachIndexed { i, (h, label) ->
                SegmentedButton(selected = hands == h, onClick = { vm.update { it.copy(hands = h) } }, shape = SegmentedButtonDefaults.itemShape(i, options.size)) { Text(label) }
            }
        }
    }
}

@Composable
private fun TempoRow(tempoPercent: Int, vm: StudioViewModel) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Filled.Timer, contentDescription = "Tempo", modifier = Modifier.padding(end = Spacing.s))
        Slider(
            value = tempoPercent.toFloat(), onValueChange = { v -> vm.update { it.copy(tempoPercent = (v / 5).roundToInt() * 5) } },
            valueRange = PracticeController.MIN_TEMPO.toFloat()..PracticeController.MAX_TEMPO.toFloat(), steps = (PracticeController.MAX_TEMPO - PracticeController.MIN_TEMPO) / 5 - 1,
            modifier = Modifier.weight(1f),
        )
        Text("$tempoPercent%", style = NumericStyle, modifier = Modifier.width(52.dp).padding(start = Spacing.s))
    }
}

/** Listen mode controls: play/pause, restart, stop, scrub, tempo and hands. Nothing is scored or recorded. */
@Composable
private fun ListenBar(state: StudioState, score: Score, listen: ListenUi, vm: StudioViewModel, compact: Boolean) {
    val set = state.settings
    val hasLeft = score.notes.any { it.hand == Hand.LEFT }
    val clock = remember(score) { TickClock(score) }
    val speed = set.tempoPercent / 100.0
    // Poll the player's clock once per frame while playing, for the scrubber and the time readout.
    var pos by remember { mutableLongStateOf(vm.listenPositionTick()) }
    LaunchedEffect(listen.playing, listen.startTick, listen.endTick, listen.finished) {
        pos = vm.listenPositionTick()
        while (listen.playing) { withFrameMillis { }; pos = vm.listenPositionTick() }
    }
    var dragging by remember { mutableStateOf<Float?>(null) }
    val shown = dragging?.toLong() ?: pos.coerceIn(listen.startTick, listen.endTick)
    val startMs = clock.tickToMs(listen.startTick)
    val totalMs = (clock.tickToMs(listen.endTick) - startMs) / speed
    val elapsedMs = ((clock.tickToMs(shown) - startMs) / speed).coerceIn(0.0, totalMs)
    val barIndex = score.measures.indexOfLast { it.startTick <= shown }.coerceAtLeast(0)
    val handsLabel = when (set.hands) { HandsSetting.BOTH -> "Both hands"; HandsSetting.RIGHT -> "Right hand"; HandsSetting.LEFT -> "Left hand" }
    val section = if (set.hasLoop) "Bars ${set.loopA!! + 1}–${set.loopB!! + 1}, looping" else "Whole piece"
    Surface(tonalElevation = 2.dp) {
        Column(Modifier.fillMaxWidth().padding(horizontal = Spacing.m, vertical = Spacing.s)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Headphones, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(Spacing.s))
                Column(Modifier.weight(1f)) {
                    Text(
                        when { listen.playing -> "Listening"; listen.finished -> "Finished"; else -> "Paused" },
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text("$handsLabel · $section · ${set.tempoPercent}%", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Button(onClick = vm::start) { Text("Practise") }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(formatTime(elapsedMs), style = NumericStyle, modifier = Modifier.width(48.dp))
                Slider(
                    value = shown.toFloat(),
                    onValueChange = { dragging = it },
                    onValueChangeFinished = { dragging?.let { vm.seekListen(it.toLong()) }; dragging = null },
                    valueRange = listen.startTick.toFloat()..maxOf(listen.endTick, listen.startTick + 1).toFloat(),
                    modifier = Modifier.weight(1f).semantics { contentDescription = "Position, bar ${barIndex + 1} of ${score.measures.size}" },
                )
                Text(formatTime(totalMs), style = NumericStyle, modifier = Modifier.width(48.dp).padding(start = Spacing.s))
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Bar ${barIndex + 1} of ${score.measures.size}", style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
                IconButton(onClick = vm::restartListening) { Icon(Icons.Filled.Replay, contentDescription = "Play from the start") }
                FilledIconButton(onClick = vm::toggleListen, modifier = Modifier.size(56.dp)) {
                    Icon(if (listen.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, contentDescription = if (listen.playing) "Pause" else "Play",
                        modifier = Modifier.size(32.dp))
                }
                IconButton(onClick = vm::stopListening) { Icon(Icons.Filled.Stop, contentDescription = "Stop listening") }
                Spacer(Modifier.weight(1f))
            }
            when {
                listen.noteCount == 0 -> Text("No ${if (set.hands == HandsSetting.BOTH) "" else handsLabel.lowercase() + " "}notes in this section. Pick other hands or clear the loop.",
                    style = MaterialTheme.typography.bodySmall, color = LocalFeedbackColors.current.late)
                !state.canPlaySound -> Text("No sound output is available, so the notes move silently. Connect a keyboard with MIDI out to hear them.",
                    style = MaterialTheme.typography.bodySmall, color = LocalFeedbackColors.current.late)
            }
            if (!compact) TempoRow(set.tempoPercent, vm)
            if (hasLeft) HandsRow(set.hands, vm)
            if (compact) Text("${set.tempoPercent}%", style = NumericStyle)
        }
    }
}

@Composable
private fun ListenTips() {
    Text("Listening", style = MaterialTheme.typography.titleSmall)
    Spacer(Modifier.height(Spacing.xs))
    Text("The app plays the piece with the hands, section and tempo you picked. Nothing is scored or recorded.", style = MaterialTheme.typography.bodyMedium)
    Spacer(Modifier.height(Spacing.s))
    Text("On the keyboard: hold the top C to pause or play, the bottom C to stop, C# or B to jump a bar.", style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

private fun formatTime(ms: Double): String {
    val total = (ms / 1000).toInt().coerceAtLeast(0)
    return "${total / 60}:${(total % 60).toString().padStart(2, '0')}"
}

@Composable
private fun TakeHistory(state: StudioState, vm: StudioViewModel) {
    if (state.takes.isEmpty()) return
    HorizontalDivider(Modifier.padding(vertical = Spacing.m))
    Text("Takes", style = MaterialTheme.typography.titleSmall)
    state.takes.forEach { t ->
        Row(Modifier.fillMaxWidth().padding(vertical = Spacing.xs), verticalAlignment = Alignment.CenterVertically) {
            Text("${t.score.roundToInt()}", style = NumericStyle, modifier = Modifier.width(40.dp))
            Text("${(t.summary.accuracy * 100).roundToInt()}% notes · ${t.summary.tempoPercent}%", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            if (t.saved) TextButton(onClick = { vm.openPlayback(t.sessionId) }) { Text("Play") }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StudioSettingsSheet(state: StudioState, vm: StudioViewModel) {
    val set = state.settings
    val m = set.metronome
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Spacing.l, vertical = Spacing.s), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
        Text("Metronome", style = MaterialTheme.typography.titleMedium)
        Text("Subdivision", style = MaterialTheme.typography.labelMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            listOf(1 to "Beats", 2 to "Eighths", 3 to "Triplets", 4 to "Sixteenths").forEach { (v, label) ->
                FilterChip(selected = m.subdivision == v, onClick = { vm.update { it.copy(metronome = it.metronome.copy(subdivision = v)) } }, label = { Text(label) })
            }
        }
        Text("Swing ${(m.swing * 100).roundToInt()}%", style = MaterialTheme.typography.labelMedium)
        Slider(value = m.swing.toFloat(), onValueChange = { v -> vm.update { it.copy(metronome = it.metronome.copy(swing = v.toDouble())) } }, valueRange = 0f..0.33f)
        Text("Accents", style = MaterialTheme.typography.labelMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            AccentPresets.forEach { (label, pattern) ->
                FilterChip(selected = m.accents == pattern, onClick = { vm.update { it.copy(metronome = it.metronome.copy(accents = pattern)) } }, label = { Text(label) })
            }
        }
        Text("Count-in", style = MaterialTheme.typography.labelMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            listOf(0, 1, 2).forEach { bars -> FilterChip(selected = m.countInBars == bars, onClick = { vm.update { it.copy(metronome = it.metronome.copy(countInBars = bars)) } }, label = { Text(if (bars == 0) "None" else "$bars bar${if (bars > 1) "s" else ""}") }) }
        }
        Text("Volume", style = MaterialTheme.typography.labelMedium)
        Slider(value = m.volume, onValueChange = { v -> vm.update { it.copy(metronome = it.metronome.copy(volume = v)) } })

        HorizontalDivider()
        Text("Auto speed-up", style = MaterialTheme.typography.titleMedium)
        SwitchRow("Speed up after a clean pass", set.autoSpeedUp) { on -> vm.update { it.copy(autoSpeedUp = on) } }
        Text("Step ${set.autoSpeedStep}% · target ${set.autoSpeedTarget}%", style = MaterialTheme.typography.labelMedium)
        Slider(value = set.autoSpeedStep.toFloat(), onValueChange = { v -> vm.update { it.copy(autoSpeedStep = v.roundToInt()) } }, valueRange = 2f..10f, steps = 7)
        Slider(value = set.autoSpeedTarget.toFloat(), onValueChange = { v -> vm.update { it.copy(autoSpeedTarget = (v / 5).roundToInt() * 5) } }, valueRange = 60f..150f, steps = 17)

        val score = state.score
        if (score != null && score.measures.size > 1) {
            HorizontalDivider()
            Text("A–B loop", style = MaterialTheme.typography.titleMedium)
            val last = score.measures.lastIndex
            var range by remember(set.loopA, set.loopB) { mutableStateOf((set.loopA ?: 0).toFloat()..(set.loopB ?: last).toFloat()) }
            Text("Bars ${range.start.roundToInt() + 1}–${range.endInclusive.roundToInt() + 1}", style = MaterialTheme.typography.labelMedium)
            RangeSlider(value = range, onValueChange = { range = it }, valueRange = 0f..last.toFloat(), steps = (last - 1).coerceAtLeast(0),
                onValueChangeFinished = { vm.setLoop(range.start.roundToInt(), range.endInclusive.roundToInt()) })
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                OutlinedButton(onClick = { vm.setLoop(null, null) }) { Text("Clear loop") }
            }
        }
        HorizontalDivider()
        SwitchRow("Show fingering", set.showFingering) { on -> vm.update { it.copy(showFingering = on) } }
        SwitchRow("Duet: app plays the other hand", set.duet) { on -> vm.update { it.copy(duet = on, hands = if (on && it.hands == HandsSetting.BOTH) HandsSetting.RIGHT else it.hands) } }
        if (!state.canPlaySound) Text("Connect a keyboard with MIDI out (or enable the app's synth) to hear the duet part.", style = MaterialTheme.typography.bodySmall, color = LocalFeedbackColors.current.late)
        Spacer(Modifier.height(Spacing.l))
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

private val AccentPresets: List<Pair<String, List<Boolean>>> = listOf(
    "Downbeat" to listOf(true),
    "1 and 3" to listOf(true, false, true, false),
    "Backbeat" to listOf(false, true, false, true),
    "Waltz" to listOf(true, false, false),
    "None" to listOf(false),
)

@Composable
private fun PlaybackPane(state: StudioState, pb: PlaybackState, vm: StudioViewModel) {
    val fb = LocalFeedbackColors.current
    val score = state.score
    Column(Modifier.fillMaxSize()) {
        if (score != null) {
            val display = remember(score, pb.heatmap) {
                NoteDisplayState(score, results = pb.notes.mapNotNull { n -> n.expectedNoteId?.let { it to n.verdicts } }.toMap(), heatmap = pb.heatmap, showFingering = false)
            }
            val pos = remember(vm) { vm::playbackPositionTick }
            SheetMusicView(display, pos, Modifier.weight(1f).fillMaxWidth(), linesVisible = 2)
        } else Spacer(Modifier.weight(1f))
        Surface(tonalElevation = 2.dp) {
            Column(Modifier.fillMaxWidth().padding(Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FilledIconButton(onClick = vm::togglePlaybackAudio, enabled = pb.recording != null) {
                        Icon(if (pb.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, contentDescription = if (pb.playing) "Pause recording" else "Play recording")
                    }
                    Spacer(Modifier.width(Spacing.s))
                    Column(Modifier.weight(1f)) {
                        Text("Error heatmap", style = MaterialTheme.typography.titleSmall)
                        Text(pb.summary?.let { "${(it.accuracy * 100).roundToInt()}% notes · ${(it.timingScore * 100).roundToInt()}% on time" } ?: "${pb.notes.size} judged notes",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = vm::closePlayback) { Text("Back to practice") }
                }
                val worst = pb.heatmap.entries.filter { it.value > 0f }.sortedByDescending { it.value }.take(6)
                if (worst.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                        worst.forEach { (m, v) ->
                            Card { Column(Modifier.padding(Spacing.s)) {
                                Text("Bar ${m + 1}", style = MaterialTheme.typography.labelMedium)
                                Text("${(v * 100).roundToInt()}%", color = if (v > 0.5f) fb.wrong else fb.late, style = NumericStyle)
                            } }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                        Button(onClick = vm::loopWeakBars, enabled = score != null && (pb.summary?.weakMeasures?.isNotEmpty() == true)) { Text("Loop weak bars") }
                        OutlinedButton(onClick = vm::explainPlayback) { Text("Ask the coach") }
                    }
                } else OutlinedButton(onClick = vm::explainPlayback) { Text("Ask the coach") }
                pb.explanation?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            }
        }
    }
}

/** Big falling notes on a second display (HDMI, screen mirroring, DeX), driven by the same take as the phone. */
@Composable
private fun CastFallingNotes(vm: StudioViewModel) {
    val state by vm.state.collectAsState()
    val live by vm.live.collectAsState()
    val heldKeys by vm.heldNotes.collectAsState()
    val sounding by vm.listenSounding.collectAsState()
    val score = state.score ?: return
    val set = state.settings
    val listening = state.listen != null
    val held = if (listening) sounding else heldKeys
    val display = remember(score, set.hands, live.results, live.nextExpected, held, set.showFingering, listening) {
        if (listening) NoteDisplayState(score, set.hands, heldNotes = held, showFingering = set.showFingering)
        else NoteDisplayState(score, set.hands, live.results, live.nextExpected, held, set.showFingering)
    }
    val position: () -> Long = remember(vm, listening) { if (listening) vm::listenPositionTick else vm.controller::positionTick }
    FallingNotesPresentation(display, position, state.lowestNote, state.highestNote)
}
