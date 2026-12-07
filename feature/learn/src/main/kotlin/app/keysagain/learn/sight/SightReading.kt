package app.keysagain.learn.sight

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import app.keysagain.learn.practice.FeedbackOverlay
import app.keysagain.learn.practice.LiveState
import app.keysagain.learn.practice.LiveStatsPanel
import app.keysagain.learn.practice.MetronomeConfig
import app.keysagain.learn.practice.Phase
import app.keysagain.learn.practice.PracticeConfig
import app.keysagain.learn.practice.PracticeController
import app.keysagain.learn.practice.PracticeMode
import app.keysagain.learn.practice.TakeResult
import app.keysagain.learn.practice.TakeResultCard
import app.keysagain.learn.quiz.QuestionBank
import app.keysagain.learn.quiz.QuestionPanel
import app.keysagain.learn.quiz.QuizRunner
import app.keysagain.learn.quiz.QuizState
import app.keysagain.learn.quiz.Topic
import app.keysagain.model.ExerciseSpec
import app.keysagain.model.Score
import app.keysagain.model.Session
import app.keysagain.model.SessionMode
import app.keysagain.model.SessionSummary
import app.keysagain.model.SkillAxis
import app.keysagain.notation.NoteDisplayState
import app.keysagain.notation.SheetMusicView
import app.keysagain.ui.AppNavigator
import app.keysagain.ui.KeyNav
import app.keysagain.ui.OnKeyNav
import app.keysagain.ui.Spacing
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.math.roundToInt
import kotlin.random.Random

enum class DrillClef(val label: String) { TREBLE("Treble"), BASS("Bass"), BOTH("Both") }

data class SightState(
    val level: Int = 1,
    val exercise: ExerciseSpec? = null,
    val score: Score? = null,
    val lastResult: Pair<Double, SessionSummary>? = null,
    val saved: Boolean = false,
    val drillClef: DrillClef = DrillClef.BOTH,
    val drillSeconds: Int = 60,
    val drillResult: String? = null,
    val levelMessage: String? = null,
)

/** Level adaptation for endless sight-reading. */
object SightLevels {
    fun next(level: Int, score: Double): Int = when {
        score >= 85 -> (level + 1).coerceAtMost(10)
        score < 50 -> (level - 1).coerceAtLeast(1)
        else -> level
    }

    fun fromSkills(skills: Map<SkillAxis, Double>): Int {
        val v = listOfNotNull(skills[SkillAxis.TREBLE_READING], skills[SkillAxis.BASS_READING]).ifEmpty { return 1 }.average()
        return (1 + v / 100.0 * 9).roundToInt().coerceIn(1, 10)
    }
}

@HiltViewModel
class SightReadingViewModel @Inject constructor(private val s: LearnServices, savedState: SavedStateHandle) : ViewModel() {
    private val lessonId = savedState.get<String>(LearnRoutes.ARG_LESSON)
    private val levelArg = savedState.get<String>(LearnRoutes.ARG_LEVEL)?.toIntOrNull()
    private val _state = MutableStateFlow(SightState())
    val state: StateFlow<SightState> = _state.asStateFlow()

    val controller = PracticeController(s.input, s.scoring, s.sound, s.clock::nanoTime, s.clock::epochMs, viewModelScope, s.inputDispatcher)
    val live: StateFlow<LiveState> = controller.state

    private val drill = MutableStateFlow<QuizRunner?>(null)
    @OptIn(ExperimentalCoroutinesApi::class)
    val drillState: StateFlow<QuizState?> = drill.flatMapLatest { it?.state ?: flowOf(null) }.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    private var drillDeadlineNanos = 0L

    init {
        controller.onTakeComplete = { take -> viewModelScope.launch { onTake(take) } }
        viewModelScope.launch {
            val level = levelArg ?: runCatching { SightLevels.fromSkills(s.profiles.profile.first().skills) }.getOrDefault(1)
            _state.update { it.copy(level = level) }
            newExercise()
        }
    }

    /** Fresh exercise at the current level; seeds come from the clock so they never repeat. */
    fun newExercise() {
        val level = _state.value.level
        val seed = s.clock.nanoTime() xor s.clock.epochMs()
        val spec = ExerciseSpec("sightread-$level-$seed", ExerciseParams.SIGHT_READ, mapOf(ExerciseParams.LEVEL to level.toString()), seed)
        val score = runCatching { s.generate(spec) }.getOrNull()
        controller.reset()
        _state.update { it.copy(exercise = spec, score = score, lastResult = null, saved = false, levelMessage = null) }
    }

    fun start() {
        val score = _state.value.score ?: return
        _state.update { it.copy(lastResult = null) }
        controller.start(PracticeConfig(score, PracticeMode.FLOW, metronome = MetronomeConfig(countInBars = 1), judgeDynamics = false), s.newId("sight"))
    }

    fun stop() = controller.stop()

    private suspend fun onTake(take: TakeResult) {
        val score = take.overallScore
        val played = take.notes.any { it.playedPitch != null }
        var saved = false
        if (played) runCatching {
            s.sessions.save(
                Session(take.sessionId, take.startEpochMs, take.durationMs, SessionMode.SIGHT_READING, lessonId = lessonId,
                    exerciseId = _state.value.exercise?.let { LearnRoutes.json.encodeToString(ExerciseSpec.serializer(), it) },
                    overallScore = score, summary = take.summary),
                take.notes,
            )
            saved = true
        }
        val old = _state.value.level
        val new = if (played) SightLevels.next(old, score) else old
        _state.update {
            it.copy(lastResult = score to take.summary, saved = saved, level = new,
                levelMessage = when { new > old -> "Level up: $new"; new < old -> "Easing back to level $new"; else -> null })
        }
    }

    fun setLevel(level: Int) { _state.update { it.copy(level = level.coerceIn(1, 10)) }; newExercise() }

    // ---------- Flashcard speed drill ----------

    fun setDrillClef(c: DrillClef) = _state.update { it.copy(drillClef = c) }

    fun startDrill() {
        val st = _state.value
        val rnd = Random(s.clock.nanoTime())
        val level = st.level.coerceAtMost(QuestionBank.MAX_LEVEL)
        drillDeadlineNanos = s.clock.nanoTime() + st.drillSeconds * 1_000_000_000L
        val runner = QuizRunner(viewModelScope, s.sound, s.clock::nanoTime, { s.input.heldNotes.value }, total = null, autoAdvanceMs = 250) { _, _ ->
            if (s.clock.nanoTime() >= drillDeadlineNanos) return@QuizRunner null
            val topic = when (st.drillClef) { DrillClef.TREBLE -> Topic.NOTES_TREBLE; DrillClef.BASS -> Topic.NOTES_BASS; DrillClef.BOTH -> if (rnd.nextBoolean()) Topic.NOTES_TREBLE else Topic.NOTES_BASS }
            QuestionBank.generate(topic, level, rnd)
        }
        runner.onFinished = { stats ->
            val npm = stats.notesPerMinute(st.drillSeconds * 1000L)
            _state.update { it.copy(drillResult = "${npm.roundToInt()} notes per minute · ${stats.correct}/${stats.asked} right") }
            viewModelScope.launch {
                runCatching {
                    s.sessions.save(Session(s.newId("flash"), s.clock.epochMs() - st.drillSeconds * 1000L, st.drillSeconds * 1000L, SessionMode.SIGHT_READING,
                        lessonId = lessonId, exerciseId = "flashcards:${st.drillClef.name.lowercase()}", overallScore = stats.accuracy * 100), emptyList())
                }
            }
        }
        _state.update { it.copy(drillResult = null) }
        drill.value = runner
        runner.start()
        viewModelScope.launch {
            while (drill.value === runner && !runner.state.value.finished) {
                if (s.clock.nanoTime() >= drillDeadlineNanos) { runner.finish(); break }
                kotlinx.coroutines.delay(100)
            }
        }
    }

    fun drillSecondsLeft(): Int = ((drillDeadlineNanos - s.clock.nanoTime()) / 1_000_000_000L).toInt().coerceAtLeast(0)
    fun drillKey(note: Int) = drill.value?.onKey(note)
    fun drillNext() = drill.value?.advance()
    fun closeDrill() { drill.value?.cancel(); drill.value = null }

    override fun onCleared() { controller.reset(); drill.value?.cancel(); super.onCleared() }
}

@Composable
fun SightReadingRoute(nav: AppNavigator, vm: SightReadingViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val live by vm.live.collectAsStateWithLifecycle()
    val drill by vm.drillState.collectAsStateWithLifecycle()
    var tab by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableIntStateOf(0) }
    val running = live.phase == Phase.COUNT_IN || live.phase == Phase.PLAYING
    val drilling = drill != null && drill?.finished == false
    OnKeyNav { k ->
        if (tab == 1) {
            when {
                drilling && k is KeyNav.Key -> vm.drillKey(k.note)
                drilling && k == KeyNav.Confirm -> vm.drillNext()
                !drilling && k == KeyNav.Confirm -> vm.startDrill()
                !drilling && k == KeyNav.Next -> tab = 0
                else -> Unit
            }
        } else if (!running) when (k) {
            KeyNav.Confirm -> if (state.lastResult != null) vm.newExercise() else vm.start()
            KeyNav.Next -> tab = 1
            else -> Unit
        }
    }
    LearnScreen("Sight-reading", onBack = nav::back, keyBackEnabled = !running && !drilling, subtitle = "Level ${state.level}") { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            PrimaryTabRow(selectedTabIndex = tab) {
                Tab(selected = tab == 0, onClick = { if (!running) { vm.closeDrill(); tab = 0 } }, text = { Text("Endless exercises") })
                Tab(selected = tab == 1, onClick = { if (!running) tab = 1 }, text = { Text("Flashcard speed drill") })
            }
            if (tab == 0) ExercisePane(state, live, vm) else DrillPane(state, drill, vm)
        }
    }
}

@Composable
private fun ExercisePane(state: SightState, live: LiveState, vm: SightReadingViewModel) {
    val score = state.score
    val running = live.phase == Phase.COUNT_IN || live.phase == Phase.PLAYING
    if (score == null) { LinearProgressIndicator(Modifier.fillMaxWidth()); return }
    val display = remember(score, live.results, live.nextExpected) { NoteDisplayState(score, results = live.results, nextExpected = live.nextExpected, showFingering = state.level <= 2) }
    val pos = remember(vm) { vm.controller::positionTick }
    val beat = remember(vm) { vm.controller::beatPosition }
    val countIn = remember(vm) { vm.controller::countInBeatsLeft }
    Adaptive { layout ->
        val controls: @Composable () -> Unit = {
            Row(Modifier.fillMaxWidth().padding(Spacing.m), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                FilledIconButton(onClick = { if (running) vm.stop() else vm.start() }) { Icon(if (running) Icons.Filled.Stop else Icons.Filled.PlayArrow, if (running) "Stop" else "Play") }
                OutlinedButton(onClick = vm::newExercise, enabled = !running) { Text("New exercise") }
                Spacer(Modifier.weight(1f))
                OutlinedIconButton(onClick = { vm.setLevel(state.level - 1) }, enabled = !running && state.level > 1) {
                    Icon(Icons.Filled.Remove, contentDescription = "Easier level")
                }
                Text("Level ${state.level}", style = MaterialTheme.typography.titleSmall)
                OutlinedIconButton(onClick = { vm.setLevel(state.level + 1) }, enabled = !running && state.level < 10) {
                    Icon(Icons.Filled.Add, contentDescription = "Harder level")
                }
            }
        }
        val result: @Composable (Modifier) -> Unit = { m ->
            state.lastResult?.takeIf { live.phase == Phase.DONE }?.let { (sc, sum) ->
                Column(m) {
                    state.levelMessage?.let { Text(it, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(bottom = Spacing.s)) }
                    TakeResultCard(sc, sum, state.saved, Modifier.fillMaxWidth(), onAgain = vm::start, onLoopWeak = null, onPlayback = null, onDismiss = vm::newExercise)
                }
            }
        }
        if (layout.twoPane) {
            Row(Modifier.fillMaxSize()) {
                Column(Modifier.weight(2f)) {
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        SheetMusicView(display, pos, Modifier.fillMaxSize(), linesVisible = 2)
                        FeedbackOverlay(live, beat, countIn, score.measures.firstOrNull()?.timeSignature?.numerator ?: 4)
                    }
                    controls()
                }
                Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(Spacing.m)) {
                    result(Modifier.fillMaxWidth())
                    LiveStatsPanel(live)
                }
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    SheetMusicView(display, pos, Modifier.fillMaxSize(), linesVisible = if (layout.landscape) 2 else 1)
                    FeedbackOverlay(live, beat, countIn, score.measures.firstOrNull()?.timeSignature?.numerator ?: 4)
                    result(Modifier.align(Alignment.Center).padding(Spacing.m).widthIn(max = 480.dp).verticalScroll(rememberScrollState()))
                }
                controls()
            }
        }
    }
}

@Composable
private fun DrillPane(state: SightState, drill: QuizState?, vm: SightReadingViewModel) {
    val drilling = drill != null && !drill.finished
    if (drilling) {
        var secs by remember { mutableLongStateOf(state.drillSeconds.toLong()) }
        LaunchedEffect(drill.index) { secs = vm.drillSecondsLeft().toLong() }
        LaunchedEffect(Unit) { while (true) { secs = vm.drillSecondsLeft().toLong(); kotlinx.coroutines.delay(250) } }
        QuestionPanel(drill, vm::drillKey, {}, vm::drillNext, lowestNote = 36, highestNote = 96, showProgress = false, header = {
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                StatTile("seconds", secs.toString())
                StatTile("right", drill.stats.correct.toString())
                StatTile("streak", drill.stats.streak.toString())
            }
        })
        return
    }
    Column(Modifier.fillMaxSize().padding(Spacing.l), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
        Text("Notes flash up on the staff — play each one as fast as you can for ${state.drillSeconds} seconds.", style = MaterialTheme.typography.bodyLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            DrillClef.entries.forEach { c -> FilterChip(selected = state.drillClef == c, onClick = { vm.setDrillClef(c) }, label = { Text(c.label) }) }
        }
        state.drillResult?.let { Text(it, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.primary) }
        Button(onClick = vm::startDrill) { Text(if (state.drillResult == null) "Start drill" else "Go again") }
        Spacer(Modifier.width(Spacing.s))
    }
}
