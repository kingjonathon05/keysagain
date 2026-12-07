package app.keysagain.learn.placement

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.keysagain.learn.common.Adaptive
import app.keysagain.learn.common.LearnScreen
import app.keysagain.ui.Notice
import app.keysagain.ui.NoticeTone
import app.keysagain.learn.common.LearnServices
import app.keysagain.learn.common.SkillRadar
import app.keysagain.learn.common.label
import app.keysagain.learn.home.label
import app.keysagain.learn.quiz.QuestionPanel
import app.keysagain.learn.quiz.QuizRunner
import app.keysagain.learn.quiz.QuizState
import app.keysagain.model.NoteEvent
import app.keysagain.model.Score
import app.keysagain.model.Session
import app.keysagain.model.SessionMode
import app.keysagain.model.SkillAxis
import app.keysagain.model.SkillSnapshot
import app.keysagain.model.Stage
import app.keysagain.ui.AppNavigator
import app.keysagain.ui.KeyNav
import app.keysagain.ui.OnKeyNav
import app.keysagain.ui.Routes
import app.keysagain.ui.Spacing
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.math.roundToInt
import kotlin.random.Random

enum class PlacementPhase { INTRO, SECTION_INTRO, QUIZ, PROBE, ANALYSING, RESULTS }

data class PlacementState(
    val phase: PlacementPhase = PlacementPhase.INTRO,
    val sectionIndex: Int = 0,
    val sectionScores: Map<PlacementSection, Double> = emptyMap(),
    val probeNotes: Int = 0,
    val probe: ProbeResult? = null,
    val skills: Map<SkillAxis, Double> = emptyMap(),
    val previousSkills: Map<SkillAxis, Double>? = null,
    val stage: Stage? = null,
    val saved: Boolean = false,
) {
    val section: PlacementSection? get() = PlacementSection.entries.getOrNull(sectionIndex)
    val progress: Float get() = (sectionIndex + if (phase == PlacementPhase.PROBE || phase.ordinal >= PlacementPhase.ANALYSING.ordinal) 1 else 0).toFloat() / (PlacementSection.entries.size + 1)
}

@HiltViewModel
class PlacementViewModel @Inject constructor(private val s: LearnServices) : ViewModel() {
    private val _state = MutableStateFlow(PlacementState())
    val state: StateFlow<PlacementState> = _state.asStateFlow()
    /** The keyboard connection, so the intro can point to setup when nothing is connected. */
    val connection: StateFlow<app.keysagain.model.ConnectionState> = s.input.connection
    private val runner = MutableStateFlow<QuizRunner?>(null)
    @OptIn(ExperimentalCoroutinesApi::class)
    val quiz: StateFlow<QuizState?> = runner.flatMapLatest { it?.state ?: flowOf(null) }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val probeEvents = ArrayList<NoteEvent>()
    private var probeJob: Job? = null
    private var probeStartNanos = 0L
    private val startMs = s.clock.epochMs()

    fun begin() = _state.update { it.copy(phase = PlacementPhase.SECTION_INTRO, sectionIndex = 0) }

    fun startSection() {
        val section = _state.value.section ?: return startProbe()
        val stairs = Staircase()
        val rnd = Random(s.clock.nanoTime())
        val r = QuizRunner(viewModelScope, s.sound, s.clock::nanoTime, { s.input.heldNotes.value }, total = null, retries = 0, autoAdvanceMs = 900) { index, lastRight ->
            if (lastRight != null) stairs.record(lastRight)
            if (stairs.done) null else PlacementQuestions.question(section, stairs.level, index, rnd)
        }
        r.onFinished = { finishSection(section, stairs.score) }
        runner.value = r
        _state.update { it.copy(phase = PlacementPhase.QUIZ) }
        r.start()
    }

    fun skipSection() {
        val section = _state.value.section ?: return
        runner.value?.cancel()
        finishSection(section, 0.0)
    }

    private fun finishSection(section: PlacementSection, score: Double) {
        runner.value = null
        val next = _state.value.sectionIndex + 1
        _state.update {
            it.copy(sectionScores = it.sectionScores + (section to score), sectionIndex = next,
                phase = if (next < PlacementSection.entries.size) PlacementPhase.SECTION_INTRO else PlacementPhase.PROBE)
        }
    }

    fun onKey(note: Int) = runner.value?.onKey(note)
    fun replay() = runner.value?.replay()
    fun next() = runner.value?.advance()

    // ---------- Muscle-memory probe ----------

    fun startProbe() {
        probeEvents.clear()
        probeStartNanos = s.clock.nanoTime()
        _state.update { it.copy(phase = PlacementPhase.PROBE, probeNotes = 0) }
        probeJob?.cancel()
        probeJob = viewModelScope.launch {
            s.input.events.collect { e ->
                synchronized(probeEvents) { if (probeEvents.size < 20_000) probeEvents += e }
                if (e is NoteEvent.NoteOn) _state.update { it.copy(probeNotes = it.probeNotes + 1) }
            }
        }
    }

    fun probeSeconds(): Int = ((s.clock.nanoTime() - probeStartNanos) / 1_000_000_000L).toInt()

    fun finishProbe() {
        probeJob?.cancel()
        _state.update { it.copy(phase = PlacementPhase.ANALYSING) }
        viewModelScope.launch {
            val events = synchronized(probeEvents) { ArrayList(probeEvents) }
            val library = loadLibrary()
            val probe = ProbeAnalysis.analyze(events, library)
            val skills = PlacementScoring.skills(_state.value.sectionScores, probe)
            val previous = runCatching { s.profiles.profile.first().skills }.getOrNull()?.takeIf { it.isNotEmpty() }
            val stage = PlacementScoring.stage(skills)
            _state.update { it.copy(phase = PlacementPhase.RESULTS, probe = probe, skills = skills, previousSkills = previous, stage = stage) }
            save(skills, stage)
        }
    }

    private suspend fun loadLibrary(): List<Pair<String, Score>> = runCatching {
        s.pieces.observePieces().catch { emit(emptyList()) }.first().take(80).mapNotNull { p -> runCatching { s.pieces.score(p.id) }.getOrNull()?.let { p.title to it } }
    }.getOrDefault(emptyList())

    private suspend fun save(skills: Map<SkillAxis, Double>, stage: Stage) {
        runCatching {
            s.profiles.update { it.copy(stage = stage, skills = skills, placementDone = true) }
            s.profiles.saveSkillSnapshot(SkillSnapshot(s.clock.epochDay(), skills))
            s.sessions.save(Session(s.newId("placement"), startMs, s.clock.epochMs() - startMs, SessionMode.PLACEMENT, overallScore = skills.values.average()), emptyList())
        }.onSuccess { _state.update { it.copy(saved = true) } }
    }

    override fun onCleared() { runner.value?.cancel(); probeJob?.cancel(); super.onCleared() }
}

@Composable
fun PlacementRoute(nav: AppNavigator, vm: PlacementViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val quiz by vm.quiz.collectAsStateWithLifecycle()
    val connection by vm.connection.collectAsStateWithLifecycle()
    OnKeyNav { k ->
        when (state.phase) {
            PlacementPhase.INTRO -> if (k == KeyNav.Confirm) vm.begin()
            PlacementPhase.SECTION_INTRO -> when (k) { KeyNav.Confirm -> vm.startSection(); KeyNav.Next -> vm.skipSection(); else -> Unit }
            PlacementPhase.QUIZ -> when (k) { is KeyNav.Key -> vm.onKey(k.note); KeyNav.Confirm -> vm.next(); KeyNav.Next -> vm.replay(); else -> Unit }
            PlacementPhase.PROBE -> if (k == KeyNav.Confirm) vm.finishProbe()
            PlacementPhase.RESULTS -> if (k == KeyNav.Confirm) nav.go(Routes.PATH)
            PlacementPhase.ANALYSING -> Unit
        }
    }
    LearnScreen("Placement test", onBack = nav::back, keyBackEnabled = state.phase != PlacementPhase.QUIZ && state.phase != PlacementPhase.PROBE,
        subtitle = state.section?.title?.takeIf { state.phase == PlacementPhase.QUIZ || state.phase == PlacementPhase.SECTION_INTRO }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            LinearProgressIndicator(progress = { state.progress }, modifier = Modifier.fillMaxWidth())
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (state.phase) {
                    PlacementPhase.INTRO -> Centered {
                        Text("Let's find what's still there", style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
                        Text("About 15 minutes: reading in both clefs, scales, chords, rhythm and ear. Each part gets harder until you miss — that's the point, so don't worry about mistakes. Then play anything you remember.",
                            style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
                        if (connection !is app.keysagain.model.ConnectionState.Connected) {
                            Notice(
                                title = "Connect your keyboard first",
                                body = "You answer on the keys, so plug in your keyboard (or choose the microphone) before you begin.",
                                tone = NoticeTone.Warning,
                                actions = { TextButton(onClick = { nav.go(Routes.CONNECT) }) { Text("Connect keyboard") } },
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                            Button(onClick = vm::begin) { Text("Begin") }
                            TextButton(onClick = nav::back) { Text("Not now") }
                        }
                    }
                    PlacementPhase.SECTION_INTRO -> state.section?.let { sec ->
                        Centered {
                            Text("Part ${state.sectionIndex + 1} of ${PlacementSection.entries.size + 1}", style = MaterialTheme.typography.labelLarge)
                            Text(sec.title, style = MaterialTheme.typography.headlineMedium)
                            Text(sec.intro, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
                            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                                Button(onClick = vm::startSection) { Text("Start") }
                                OutlinedButton(onClick = vm::skipSection) { Text("Skip this part") }
                            }
                        }
                    }
                    PlacementPhase.QUIZ -> quiz?.let { q -> QuestionPanel(q, vm::onKey, vm::replay, vm::next, lowestNote = 36, highestNote = 96, showProgress = false) }
                    PlacementPhase.PROBE -> ProbePane(state, vm)
                    PlacementPhase.ANALYSING -> Centered { Text("Listening back…", style = MaterialTheme.typography.titleMedium); LinearProgressIndicator() }
                    PlacementPhase.RESULTS -> ResultsPane(state, onPath = { nav.go(Routes.PATH) }, onHome = nav::home)
                }
            }
        }
    }
}

@Composable
private fun Centered(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Spacing.l), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Spacing.m, Alignment.CenterVertically)) {
        Column(Modifier.widthIn(max = 620.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Spacing.m)) { content() }
    }
}

@Composable
private fun ProbePane(state: PlacementState, vm: PlacementViewModel) {
    var secs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) { while (true) { secs = vm.probeSeconds().toLong(); kotlinx.coroutines.delay(500) } }
    Centered {
        Text("Muscle memory", style = MaterialTheme.typography.headlineMedium)
        Text("Play anything you still remember — a piece, a scale, some chords, both hands if you can. Up to a couple of minutes. The app will try to name it.",
            style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
        Text("${state.probeNotes} notes · ${secs}s", style = MaterialTheme.typography.titleLarge)
        Button(onClick = vm::finishProbe) { Text(if (state.probeNotes == 0) "Skip" else "Done") }
    }
}

@Composable
private fun ResultsPane(state: PlacementState, onPath: () -> Unit, onHome: () -> Unit) {
    Adaptive { layout ->
        val radar: @Composable (Modifier) -> Unit = { m -> SkillRadar(state.skills, m, previous = state.previousSkills) }
        val details: @Composable () -> Unit = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                Text("Your starting stage: ${state.stage?.label ?: "—"}", style = MaterialTheme.typography.headlineMedium)
                Text(stageAdvice(state.stage), style = MaterialTheme.typography.bodyLarge)
                SkillAxis.entries.forEach { ax ->
                    Row { Text(ax.label, Modifier.weight(1f)); Text("${(state.skills[ax] ?: 0.0).roundToInt()} / 100", color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
                state.probe?.let { Text(it.summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                if (!state.saved) Text("Saving…", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    Button(onClick = onPath) { Text("See your path") }
                    TextButton(onClick = onHome) { Text("Home") }
                }
            }
        }
        if (layout.twoPane || layout.landscape) Row(Modifier.fillMaxSize().padding(Spacing.m)) {
            radar(Modifier.weight(1f).fillMaxSize())
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(Spacing.m)) { details() }
        } else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Spacing.m)) {
            radar(Modifier.fillMaxWidth().aspectRatio(1f))
            details()
            androidx.compose.foundation.layout.Spacer(Modifier.height(Spacing.l))
        }
    }
}

private fun stageAdvice(stage: Stage?) = when (stage) {
    Stage.REAWAKEN -> "We'll wake things up gently: hand shape, reading refreshers and simple pieces with both hands."
    Stage.REBUILD -> "Plenty is still there. Next: all the scales, chords and inversions, and steady hands together."
    Stage.RECLAIM -> "You're close to your old level. Arpeggios, phrasing and longer pieces come next."
    Stage.BEYOND -> "Strong all round — pick a style track and keep stretching."
    null -> ""
}
