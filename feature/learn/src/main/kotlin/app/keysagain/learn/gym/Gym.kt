package app.keysagain.learn.gym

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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Card
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.keysagain.learn.common.Adaptive
import app.keysagain.learn.common.LearnRoutes
import app.keysagain.learn.common.LearnScreen
import app.keysagain.learn.common.LearnServices
import app.keysagain.learn.common.StatTile
import app.keysagain.learn.music.ExerciseParams
import app.keysagain.learn.music.Key
import app.keysagain.learn.practice.FeedbackOverlay
import app.keysagain.learn.practice.LiveState
import app.keysagain.learn.practice.MetronomeConfig
import app.keysagain.learn.practice.Phase
import app.keysagain.learn.practice.PracticeConfig
import app.keysagain.learn.practice.PracticeController
import app.keysagain.learn.practice.PracticeMode
import app.keysagain.learn.practice.TakeResult
import app.keysagain.model.ExerciseSpec
import app.keysagain.model.HandsSetting
import app.keysagain.model.Mode
import app.keysagain.model.Score
import app.keysagain.model.Session
import app.keysagain.model.SessionMode
import app.keysagain.model.SessionSummary
import app.keysagain.notation.FallingNotesView
import app.keysagain.notation.NoteDisplayState
import app.keysagain.ui.AppNavigator
import app.keysagain.ui.KeyNav
import app.keysagain.ui.OnKeyNav
import app.keysagain.ui.Spacing
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.math.roundToInt

enum class GymCategory(val label: String, val generator: String) {
    SCALES("Scales", ExerciseParams.SCALE),
    ARPEGGIOS("Arpeggios", ExerciseParams.ARPEGGIO),
    FIVE_FINGER("Five-finger", ExerciseParams.FIVE_FINGER),
    HANON("Hanon", ExerciseParams.HANON),
    INVERSIONS("Inversions", ExerciseParams.CHORD_INVERSIONS),
    PROGRESSIONS("Progressions", ExerciseParams.CHORD_PROGRESSION),
}

data class GymSettings(
    val category: GymCategory = GymCategory.SCALES,
    val key: Key = Key(0, Mode.MAJOR),
    val hands: HandsSetting = HandsSetting.RIGHT,
    val motion: String = "parallel",
    val octaves: Int = 1,
    val bpm: Int = 72,
    val subdivision: Int = 2,
    val hanon: Int = 1,
    val progression: String = "I-IV-V7-I",
)

data class GymState(
    val settings: GymSettings = GymSettings(),
    val spec: ExerciseSpec? = null,
    val score: Score? = null,
    val evenness: Evenness? = null,
    val summary: SessionSummary? = null,
    val overall: Double? = null,
    val error: String? = null,
)

/** Builds the ExerciseSpec for a gym setting (shared with tests and the "open in studio" link). */
object GymSpecs {
    val PROGRESSIONS = listOf("I-IV-V7-I", "I-vi-IV-V", "ii7-V7-Imaj7", "I-V-vi-IV", "vi-ii-V-I")
    val MOTIONS = listOf("parallel", "contrary", "thirds", "sixths")

    fun spec(s: GymSettings): ExerciseSpec {
        val p = HashMap<String, String>()
        p[ExerciseParams.KEY] = s.key.id()
        p[ExerciseParams.HANDS] = s.hands.name
        p[ExerciseParams.BPM] = s.bpm.toString()
        when (s.category) {
            GymCategory.SCALES -> { p[ExerciseParams.OCTAVES] = s.octaves.toString(); p[ExerciseParams.MOTION] = if (s.hands == HandsSetting.BOTH) s.motion else "parallel"; p[ExerciseParams.SUBDIVISION] = s.subdivision.toString() }
            GymCategory.ARPEGGIOS -> { p[ExerciseParams.OCTAVES] = s.octaves.toString(); p[ExerciseParams.SUBDIVISION] = s.subdivision.toString() }
            GymCategory.HANON -> p[ExerciseParams.NUMBER] = s.hanon.toString()
            GymCategory.PROGRESSIONS -> p[ExerciseParams.PROGRESSION] = s.progression
            else -> Unit
        }
        val id = "${s.category.generator}-" + p.entries.sortedBy { it.key }.joinToString("-") { it.value }
        return ExerciseSpec(id, s.category.generator, p)
    }

    fun categoryFor(arg: String?): GymCategory? = when (arg?.lowercase()) {
        "scales", "scale" -> GymCategory.SCALES
        "arpeggios", "arpeggio" -> GymCategory.ARPEGGIOS
        "fivefinger" -> GymCategory.FIVE_FINGER
        "hanon" -> GymCategory.HANON
        "inversions", "chords" -> GymCategory.INVERSIONS
        "progressions" -> GymCategory.PROGRESSIONS
        else -> null
    }
}

@HiltViewModel
class GymViewModel @Inject constructor(private val s: LearnServices, savedState: SavedStateHandle) : ViewModel() {
    private val lessonId = savedState.get<String>(LearnRoutes.ARG_LESSON)
    private val _state = MutableStateFlow(GymState())
    val state: StateFlow<GymState> = _state.asStateFlow()
    val controller = PracticeController(s.input, s.scoring, s.sound, s.clock::nanoTime, s.clock::epochMs, viewModelScope, s.inputDispatcher)
    val live: StateFlow<LiveState> = controller.state

    init {
        controller.onTakeComplete = { viewModelScope.launch { onTake(it) } }
        GymSpecs.categoryFor(savedState.get<String>(LearnRoutes.ARG_CATEGORY))?.let { c -> _state.update { it.copy(settings = it.settings.copy(category = c)) } }
        regenerate()
    }

    fun update(transform: (GymSettings) -> GymSettings) {
        if (controller.isRunning) controller.reset()
        _state.update { it.copy(settings = transform(it.settings)) }
        regenerate()
    }

    private fun regenerate() {
        val spec = GymSpecs.spec(_state.value.settings)
        val score = runCatching { s.withFingering(s.generate(spec)) }
        _state.update { it.copy(spec = spec, score = score.getOrNull(), error = score.exceptionOrNull()?.message, evenness = null, summary = null, overall = null) }
    }

    fun start() {
        val score = _state.value.score ?: return
        val st = _state.value.settings
        _state.update { it.copy(evenness = null, summary = null, overall = null) }
        controller.start(
            PracticeConfig(score, PracticeMode.FLOW, hands = HandsSetting.BOTH, tempoPercent = 100, metronome = MetronomeConfig(subdivision = 1, countInBars = 1), judgeDuration = st.category != GymCategory.HANON),
            s.newId("gym"),
        )
    }

    fun stop() = controller.stop()

    private suspend fun onTake(take: TakeResult) {
        val ev = EvennessAnalysis.analyze(take.notes)
        _state.update { it.copy(evenness = ev, summary = take.summary, overall = take.overallScore) }
        if (take.notes.none { it.playedPitch != null }) return
        runCatching {
            s.sessions.save(
                Session(take.sessionId, take.startEpochMs, take.durationMs, SessionMode.TECHNIQUE, lessonId = lessonId,
                    exerciseId = _state.value.spec?.let { LearnRoutes.json.encodeToString(ExerciseSpec.serializer(), it) },
                    overallScore = (take.overallScore * 0.7 + ev.score * 0.3), summary = take.summary),
                take.notes,
            )
        }
    }

    override fun onCleared() { controller.reset(); super.onCleared() }
}

@Composable
fun GymRoute(nav: AppNavigator, vm: GymViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val live by vm.live.collectAsStateWithLifecycle()
    val running = live.phase == Phase.COUNT_IN || live.phase == Phase.PLAYING
    OnKeyNav { k ->
        if (running) return@OnKeyNav
        when (k) {
            KeyNav.Confirm -> vm.start()
            KeyNav.Next -> vm.update { it.copy(key = Key.ALL[(Key.ALL.indexOf(it.key) + 1).mod(Key.ALL.size)]) }
            KeyNav.Previous -> vm.update { it.copy(key = Key.ALL[(Key.ALL.indexOf(it.key) - 1).mod(Key.ALL.size)]) }
            else -> Unit
        }
    }
    LearnScreen("Technique gym", onBack = nav::back, keyBackEnabled = !running, subtitle = state.score?.title) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            PrimaryScrollableTabRow(selectedTabIndex = state.settings.category.ordinal, edgePadding = Spacing.m) {
                GymCategory.entries.forEach { c -> Tab(selected = c == state.settings.category, onClick = { vm.update { it.copy(category = c) } }, text = { Text(c.label) }) }
            }
            Adaptive { layout ->
                if (layout.twoPane) {
                    Row(Modifier.fillMaxSize()) {
                        Column(Modifier.weight(1.4f).fillMaxHeight()) {
                            Stage(state, live, vm, Modifier.weight(1f).fillMaxWidth())
                            Transport(state, running, vm, nav)
                        }
                        Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(Spacing.m)) {
                            Options(state, vm, running)
                            Results(state)
                        }
                    }
                } else {
                    Column(Modifier.fillMaxSize()) {
                        Stage(state, live, vm, Modifier.weight(1f).fillMaxWidth())
                        Transport(state, running, vm, nav)
                        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = Spacing.m)) {
                            Results(state)
                            Options(state, vm, running)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Stage(state: GymState, live: LiveState, vm: GymViewModel, modifier: Modifier) {
    val score = state.score ?: run { Box(modifier) { Text(state.error ?: "…", Modifier.padding(Spacing.m)) }; return }
    val display = remember(score, live.results, live.nextExpected) { NoteDisplayState(score, results = live.results, nextExpected = live.nextExpected) }
    val pos = remember(vm) { vm.controller::positionTick }
    val beat = remember(vm) { vm.controller::beatPosition }
    val countIn = remember(vm) { vm.controller::countInBeatsLeft }
    val low = ((score.notes.minOfOrNull { it.pitch } ?: 48) - 5).coerceAtLeast(21)
    val high = ((score.notes.maxOfOrNull { it.pitch } ?: 84) + 5).coerceAtMost(108)
    Box(modifier) {
        FallingNotesView(display, pos, low, high, Modifier.fillMaxSize())
        FeedbackOverlay(live, beat, countIn, 4)
    }
}

@Composable
private fun Transport(state: GymState, running: Boolean, vm: GymViewModel, nav: AppNavigator) {
    Row(Modifier.fillMaxWidth().padding(horizontal = Spacing.m, vertical = Spacing.s), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
        FilledIconButton(onClick = { if (running) vm.stop() else vm.start() }, enabled = state.score != null) {
            Icon(if (running) Icons.Filled.Stop else Icons.Filled.PlayArrow, if (running) "Stop" else "Start")
        }
        Text("${state.settings.bpm} bpm", style = MaterialTheme.typography.titleSmall)
        Slider(value = state.settings.bpm.toFloat(), onValueChange = { v -> vm.update { it.copy(bpm = (v / 2).roundToInt() * 2) } }, valueRange = 40f..176f, modifier = Modifier.weight(1f), enabled = !running)
        OutlinedButton(onClick = { state.spec?.let { nav.go(LearnRoutes.studio(exercise = it, mode = LearnRoutes.MODE_FLOW)) } }, enabled = !running && state.spec != null) { Text("Studio") }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Options(state: GymState, vm: GymViewModel, running: Boolean) {
    val st = state.settings
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.s), modifier = Modifier.padding(vertical = Spacing.s)) {
        Text("Key", style = MaterialTheme.typography.labelMedium)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            items(Key.ALL) { k -> FilterChip(selected = k == st.key, onClick = { vm.update { it.copy(key = k) } }, label = { Text(k.shortName) }, enabled = !running) }
        }
        Text("Hands", style = MaterialTheme.typography.labelMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            listOf(HandsSetting.RIGHT to "Right", HandsSetting.LEFT to "Left", HandsSetting.BOTH to "Together").forEach { (h, l) ->
                FilterChip(selected = st.hands == h, onClick = { vm.update { it.copy(hands = h) } }, label = { Text(l) }, enabled = !running)
            }
        }
        if (st.category == GymCategory.SCALES && st.hands == HandsSetting.BOTH) {
            Text("Motion", style = MaterialTheme.typography.labelMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                GymSpecs.MOTIONS.forEach { m -> FilterChip(selected = st.motion == m, onClick = { vm.update { it.copy(motion = m) } }, label = { Text(m.replaceFirstChar { c -> c.uppercase() }) }, enabled = !running) }
            }
        }
        if (st.category == GymCategory.SCALES || st.category == GymCategory.ARPEGGIOS) {
            // Two separate choices, so they get separate rows (they used to share one row of look-alike chips).
            Text("Octaves", style = MaterialTheme.typography.labelMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                (1..4).forEach { o -> FilterChip(selected = st.octaves == o, onClick = { vm.update { it.copy(octaves = o) } }, label = { Text("$o") }, enabled = !running) }
            }
            Text("Notes per beat", style = MaterialTheme.typography.labelMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                listOf(1 to "1 (crotchets)", 2 to "2 (quavers)", 4 to "4 (semiquavers)").forEach { (d, l) ->
                    FilterChip(selected = st.subdivision == d, onClick = { vm.update { it.copy(subdivision = d) } }, label = { Text(l) }, enabled = !running)
                }
            }
        }
        if (st.category == GymCategory.HANON) {
            Text("Exercise", style = MaterialTheme.typography.labelMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                (1..3).forEach { n -> FilterChip(selected = st.hanon == n, onClick = { vm.update { it.copy(hanon = n) } }, label = { Text("No. $n") }, enabled = !running) }
            }
        }
        if (st.category == GymCategory.PROGRESSIONS) {
            Text("Progression", style = MaterialTheme.typography.labelMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                GymSpecs.PROGRESSIONS.forEach { p -> FilterChip(selected = st.progression == p, onClick = { vm.update { it.copy(progression = p) } }, label = { Text(p.replace("-", "–")) }, enabled = !running) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Results(state: GymState) {
    val ev = state.evenness ?: return
    val sum = state.summary ?: return
    Card(Modifier.fillMaxWidth().padding(vertical = Spacing.s)) {
        Column(Modifier.padding(Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                StatTile("evenness", ev.score.roundToInt().toString())
                StatTile("timing spread", "±${ev.timingSdMs.roundToInt()} ms")
                StatTile("loudness spread", "±${ev.velocitySd.roundToInt()}")
                StatTile("notes", "${sum.notesCorrect}/${sum.notesExpected}")
            }
            ev.weakestFinger?.let { f ->
                val side = if (f.hand == app.keysagain.model.Hand.RIGHT) "right" else "left"
                val what = buildList {
                    if (kotlin.math.abs(f.meanDeviationMs) >= 15) add(if (f.meanDeviationMs < 0) "rushes ${(-f.meanDeviationMs).roundToInt()} ms" else "drags ${f.meanDeviationMs.roundToInt()} ms")
                    val dv = f.meanVelocity - ev.meanVelocity
                    if (kotlin.math.abs(dv) >= 6) add(if (dv > 0) "plays louder" else "plays softer")
                }
                if (what.isNotEmpty()) Text("Watch your $side-hand finger ${f.finger}: it ${what.joinToString(" and ")}.", style = MaterialTheme.typography.bodyMedium)
            }
            TimingBars(ev.points, Modifier.fillMaxWidth())
            VelocityLine(ev.points, ev.meanVelocity, Modifier.fillMaxWidth())
            FingerChart(ev.fingers, ev.meanVelocity, Modifier.fillMaxWidth())
            Spacer(Modifier.height(Spacing.xs).width(1.dp))
        }
    }
}
