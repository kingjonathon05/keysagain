package app.keysagain.learn.games

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.Diversity3
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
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
import app.keysagain.learn.common.ModuleCard
import app.keysagain.learn.common.StatTile
import app.keysagain.learn.quiz.QuestionBank
import app.keysagain.learn.quiz.QuestionPanel
import app.keysagain.learn.quiz.QuizRunner
import app.keysagain.learn.quiz.QuizState
import app.keysagain.learn.quiz.Topic
import app.keysagain.model.MetronomeSettings
import app.keysagain.model.NoteEvent
import app.keysagain.model.Piece
import app.keysagain.model.Session
import app.keysagain.model.SessionMode
import app.keysagain.ui.AppNavigator
import app.keysagain.ui.KeyNav
import app.keysagain.ui.LocalFeedbackColors
import app.keysagain.ui.OnKeyNav
import app.keysagain.ui.Spacing
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.math.roundToInt
import kotlin.random.Random

enum class Game(val title: String, val blurb: String) {
    ARCADE("Note-reading arcade", "Notes get faster. Three lives."),
    RHYTHM("Rhythm game", "Hit any key on the beat."),
    CHORD_RACE("Chord race", "Ten chord symbols against the clock."),
    DAILY("Daily challenge", "Same ten questions for everyone today."),
    DUET("Duet mode", "The app plays the other hand."),
}

data class GamesState(
    val game: Game? = null,
    val score: Int = 0,
    val lives: Int = Arcade.LIVES,
    val combo: Int = 0,
    val over: Boolean = false,
    val resultLine: String? = null,
    val dailyBest: Double? = null,
    val dailyDone: Boolean = false,
    val rhythmLevel: Int = 1,
    val rhythmJudgement: Judgement? = null,
    val rhythmRunning: Boolean = false,
    val duetPieces: List<Piece> = emptyList(),
)

@HiltViewModel
class GamesViewModel @Inject constructor(private val s: LearnServices, savedState: SavedStateHandle) : ViewModel() {
    private val _state = MutableStateFlow(GamesState())
    val state: StateFlow<GamesState> = _state.asStateFlow()
    private val runner = MutableStateFlow<QuizRunner?>(null)
    @OptIn(ExperimentalCoroutinesApi::class)
    val quiz: StateFlow<QuizState?> = runner.flatMapLatest { it?.state ?: flowOf(null) }.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    private val today = s.clock.epochDay()
    private var timerJob: Job? = null
    private var deadlineNanos = 0L
    private var limitMs = 0L
    private var startedMs = 0L
    @Volatile var rhythm: RhythmRound? = null; private set
    private var rhythmJob: Job? = null

    init {
        viewModelScope.launch {
            s.sessions.observeSessions(0).catch { emit(emptyList()) }.collect { list ->
                val daily = list.filter { it.exerciseId == DailyChallenge.exerciseId(today) }
                _state.update { it.copy(dailyBest = daily.mapNotNull { d -> d.overallScore }.maxOrNull(), dailyDone = daily.isNotEmpty()) }
            }
        }
        viewModelScope.launch {
            s.pieces.observePieces().catch { emit(emptyList()) }.collect { list -> _state.update { it.copy(duetPieces = list) } }
        }
        // Rhythm hits use the input's own timestamps for accuracy.
        viewModelScope.launch {
            s.input.events.filterIsInstance<NoteEvent.NoteOn>().collect { e ->
                val r = rhythm ?: return@collect
                if (!_state.value.rhythmRunning) return@collect
                r.onHit(e.timeNanos)?.let { j -> _state.update { it.copy(rhythmJudgement = j, score = r.score, combo = r.combo) } }
            }
        }
        savedState.get<String>(LearnRoutes.ARG_TOPIC)?.let { arg -> Game.entries.find { it.name.equals(arg, true) }?.let { open(it) } }
    }

    fun open(game: Game?) {
        stopAll()
        _state.update { it.copy(game = game, score = 0, lives = Arcade.LIVES, combo = 0, over = false, resultLine = null, rhythmJudgement = null) }
        when (game) {
            Game.ARCADE -> startArcade()
            Game.CHORD_RACE -> startChordRace()
            Game.DAILY -> startDaily()
            else -> Unit
        }
    }

    private fun stopAll() {
        timerJob?.cancel(); runner.value?.cancel(); runner.value = null
        rhythmJob?.cancel(); rhythm = null
        s.sound.metronome(null)
        _state.update { it.copy(rhythmRunning = false) }
    }

    // ---------- Arcade ----------

    private fun startArcade() {
        val rnd = Random(s.clock.nanoTime())
        var correct = 0
        val r = QuizRunner(viewModelScope, s.sound, s.clock::nanoTime, { s.input.heldNotes.value }, total = null, autoAdvanceMs = 350) { _, lastRight ->
            if (lastRight == true) correct++
            if (_state.value.lives <= 0) return@QuizRunner null
            limitMs = Arcade.timeLimitMs(correct)
            deadlineNanos = s.clock.nanoTime() + limitMs * 1_000_000
            QuestionBank.generate(if (rnd.nextBoolean()) Topic.NOTES_TREBLE else Topic.NOTES_BASS, Arcade.level(correct), rnd)
        }
        r.onAnswered = { _, right, ms ->
            _state.update {
                if (right) it.copy(score = it.score + Arcade.points(it.combo, ms, limitMs), combo = it.combo + 1)
                else it.copy(lives = it.lives - 1, combo = 0)
            }
            deadlineNanos = Long.MAX_VALUE
        }
        r.onFinished = { stats -> endGame("Score ${_state.value.score} · ${stats.correct} notes · best streak ${stats.bestStreak}", _state.value.score.toDouble(), "arcade") }
        startedMs = s.clock.epochMs()
        runner.value = r
        r.start()
        timerJob = viewModelScope.launch {
            while (isActive) {
                if (s.clock.nanoTime() > deadlineNanos) { deadlineNanos = Long.MAX_VALUE; r.advance() }
                delay(50)
            }
        }
    }

    fun arcadeProgress(): Float {
        if (deadlineNanos == Long.MAX_VALUE || limitMs == 0L) return 0f
        return ((deadlineNanos - s.clock.nanoTime()) / 1e6 / limitMs).toFloat().coerceIn(0f, 1f)
    }

    // ---------- Chord race ----------

    private fun startChordRace() {
        val rnd = Random(s.clock.nanoTime())
        viewModelScope.launch {
            val skill = runCatching { s.profiles.profile.map { it.skills[app.keysagain.model.SkillAxis.HARMONY] ?: 30.0 }.first() }.getOrDefault(30.0)
            val level = (1 + skill / 100 * 7).toInt().coerceIn(1, QuestionBank.MAX_LEVEL)
            val r = QuizRunner(viewModelScope, s.sound, s.clock::nanoTime, { s.input.heldNotes.value }, total = 10, autoAdvanceMs = 400) { i, _ ->
                if (i >= 10) null else QuestionBank.generate(Topic.CHORD_SYMBOLS, level, rnd)
            }
            r.onFinished = { stats ->
                val secs = r.elapsedMs() / 1000.0
                endGame("${stats.correct}/10 chords in ${"%.1f".format(secs)} s", stats.accuracy * 100, "chordrace")
            }
            startedMs = s.clock.epochMs()
            runner.value = r
            r.start()
        }
    }

    // ---------- Daily ----------

    private fun startDaily() {
        val questions = DailyChallenge.questions(today)
        var points = 0
        val r = QuizRunner(viewModelScope, s.sound, s.clock::nanoTime, { s.input.heldNotes.value }, total = questions.size, autoAdvanceMs = 900) { i, _ -> questions.getOrNull(i) }
        r.onAnswered = { _, right, ms -> points += DailyChallenge.points(right, ms); _state.update { it.copy(score = points) } }
        r.onFinished = { stats ->
            if (stats.asked > 0) endGame("Today: $points points · ${stats.correct}/${questions.size} right", points.toDouble(), DailyChallenge.exerciseId(today))
        }
        startedMs = s.clock.epochMs()
        runner.value = r
        r.start()
    }

    private fun endGame(line: String, score: Double, exerciseId: String) {
        timerJob?.cancel()
        _state.update { it.copy(over = true, resultLine = line) }
        viewModelScope.launch {
            runCatching {
                s.sessions.save(Session(s.newId("game"), startedMs, s.clock.epochMs() - startedMs, SessionMode.GAME, exerciseId = exerciseId, overallScore = score), emptyList())
            }
        }
    }

    fun onKey(note: Int) = runner.value?.onKey(note)
    fun next() = runner.value?.advance()

    // ---------- Rhythm ----------

    fun setRhythmLevel(level: Int) = _state.update { it.copy(rhythmLevel = level.coerceIn(1, 6)) }

    fun startRhythm() {
        stopAll()
        val level = _state.value.rhythmLevel
        val bpm = 76.0 + level * 8
        val beatNanos = (60_000_000_000.0 / bpm).toLong()
        val start = s.clock.nanoTime() + 4 * beatNanos // one bar count-in
        val round = RhythmRound(bpm, RhythmRound.build(level, 8, Random(s.clock.nanoTime())), start)
        rhythm = round
        startedMs = s.clock.epochMs()
        _state.update { it.copy(rhythmRunning = true, score = 0, combo = 0, over = false, resultLine = null, rhythmJudgement = null) }
        if (!s.sound.metronome(MetronomeSettings(bpm = bpm, countInBars = 1))) {
            val clicks = s.sound.launchClicks(viewModelScope, start - 4 * beatNanos, beatNanos, 4, listOf(true), 0.8f)
            rhythmJob = viewModelScope.launch { try { rhythmLoop(round) } finally { clicks.cancel() } }
        } else rhythmJob = viewModelScope.launch { rhythmLoop(round) }
    }

    private suspend fun rhythmLoop(round: RhythmRound) {
        while (viewModelScope.isActive) {
            val now = s.clock.nanoTime()
            round.tick(now)
            if (now > round.endNanos) break
            delay(16)
        }
        s.sound.metronome(null)
        _state.update { it.copy(rhythmRunning = false, score = round.score) }
        endGame("${(round.accuracy * 100).roundToInt()}% on the beat · best combo ${round.bestCombo} · ${round.score} points", round.accuracy * 100, "rhythm-${_state.value.rhythmLevel}")
    }

    fun nowNanos() = s.clock.nanoTime()

    override fun onCleared() { stopAll(); super.onCleared() }
}

@Composable
fun GamesRoute(nav: AppNavigator, vm: GamesViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val quiz by vm.quiz.collectAsStateWithLifecycle()
    OnKeyNav { k ->
        when {
            state.game == null -> if (k == KeyNav.Confirm) vm.open(Game.DAILY)
            state.game == Game.RHYTHM -> if (k == KeyNav.Confirm && !state.rhythmRunning) vm.startRhythm() else if (k == KeyNav.Back && !state.rhythmRunning) vm.open(null)
            state.over -> when (k) { KeyNav.Confirm -> vm.open(state.game); KeyNav.Back -> vm.open(null); else -> Unit }
            k is KeyNav.Key -> vm.onKey(k.note)
            k == KeyNav.Confirm -> vm.next()
            k == KeyNav.Back -> vm.open(null)
        }
    }
    LearnScreen(state.game?.title ?: "Games", onBack = { if (state.game != null) vm.open(null) else nav.back() }, keyBackEnabled = state.game == null) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when (val g = state.game) {
                null -> GamePicker(state, vm)
                Game.DUET -> DuetPicker(state, nav)
                Game.RHYTHM -> RhythmPane(state, vm)
                else -> if (state.over) GameOver(state, onAgain = { vm.open(g) }, onExit = { vm.open(null) })
                else quiz?.let { q ->
                    QuestionPanel(q, vm::onKey, {}, vm::next, lowestNote = 36, highestNote = 96, showProgress = g != Game.ARCADE, header = { GameHeader(state, g, vm) })
                }
            }
        }
    }
}

@Composable
private fun GamePicker(state: GamesState, vm: GamesViewModel) {
    val icons = mapOf(Game.ARCADE to Icons.Filled.SportsEsports, Game.RHYTHM to Icons.Filled.GraphicEq, Game.CHORD_RACE to Icons.Filled.Bolt, Game.DAILY to Icons.Filled.CalendarToday, Game.DUET to Icons.Filled.Diversity3)
    Adaptive { layout ->
        LazyVerticalGrid(GridCells.Fixed(if (layout.twoPane) 3 else if (layout.landscape) 2 else 1), Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(Spacing.m),
            horizontalArrangement = Arrangement.spacedBy(Spacing.s), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
            items(Game.entries) { g ->
                val sub = if (g == Game.DAILY) (state.dailyBest?.let { "Today's best: ${it.roundToInt()} points" } ?: g.blurb) else g.blurb
                ModuleCard(g.title, sub, icons.getValue(g), onClick = { vm.open(g) }, selected = g == Game.DAILY && !state.dailyDone)
            }
        }
    }
}

@Composable
private fun GameHeader(state: GamesState, game: Game, vm: GamesViewModel) {
    val fb = LocalFeedbackColors.current
    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s), verticalAlignment = Alignment.CenterVertically) {
        StatTile("score", state.score.toString())
        if (game == Game.ARCADE) {
            StatTile("combo", state.combo.toString())
            repeat(Arcade.LIVES) { i -> Icon(Icons.Filled.Favorite, contentDescription = null, tint = if (i < state.lives) fb.wrong else fb.missed) }
        }
    }
    if (game == Game.ARCADE) {
        var frame by remember { mutableLongStateOf(0L) }
        LaunchedEffect(Unit) { while (true) withFrameNanos { frame = it } }
        val color = MaterialTheme.colorScheme.primary
        val track = MaterialTheme.colorScheme.surfaceVariant
        Canvas(Modifier.fillMaxWidth().height(6.dp)) {
            frame
            drawRect(track)
            drawRect(color, size = size.copy(width = size.width * vm.arcadeProgress()))
        }
    }
}

@Composable
private fun GameOver(state: GamesState, onAgain: () -> Unit, onExit: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(Spacing.l), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Spacing.m, Alignment.CenterVertically)) {
        Text(if (state.game == Game.DAILY) "Daily challenge done" else "Game over", style = MaterialTheme.typography.headlineMedium)
        state.resultLine?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            Button(onClick = onAgain) { Text("Play again") }
            OutlinedButton(onClick = onExit) { Text("Games") }
        }
    }
}

@Composable
private fun DuetPicker(state: GamesState, nav: AppNavigator) {
    Column(Modifier.fillMaxSize().padding(Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
        Text("Pick a piece. You play one hand; the app plays the other through your keyboard or the synth.", style = MaterialTheme.typography.bodyMedium)
        if (state.duetPieces.isEmpty()) Text("No pieces in the library yet.", style = MaterialTheme.typography.bodySmall)
        androidx.compose.foundation.lazy.LazyColumn(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            items(state.duetPieces.size) { i ->
                val p = state.duetPieces[i]
                ModuleCard(p.title, p.composer ?: "Duet", Icons.Filled.Diversity3, onClick = { nav.go(LearnRoutes.studio(pieceId = p.id, mode = LearnRoutes.MODE_DUET)) })
            }
        }
    }
}

@Composable
private fun RhythmPane(state: GamesState, vm: GamesViewModel) {
    val fb = LocalFeedbackColors.current
    Column(Modifier.fillMaxSize().padding(Spacing.m), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            StatTile("score", state.score.toString())
            StatTile("combo", state.combo.toString())
            StatTile("level", state.rhythmLevel.toString())
        }
        var frame by remember { mutableLongStateOf(0L) }
        LaunchedEffect(state.rhythmRunning) { while (state.rhythmRunning) withFrameNanos { frame = it } }
        val lane = MaterialTheme.colorScheme.surfaceVariant
        val hitLine = MaterialTheme.colorScheme.primary
        Canvas(Modifier.fillMaxWidth().height(140.dp)) {
            frame
            drawRect(lane)
            val r = vm.rhythm ?: return@Canvas
            val now = vm.nowNanos()
            val hitX = size.width * 0.2f
            val pxPerNano = size.width * 0.7f / (r.beatNanos * 4f) // one bar across the lane
            drawLine(hitLine, Offset(hitX, 0f), Offset(hitX, size.height), 4.dp.toPx())
            val cy = size.height / 2
            for (i in r.targets.indices) {
                val x = hitX + (r.targets[i] - now) * pxPerNano
                if (x < -20f || x > size.width + 20f) continue
                val c = when (r.judged[i]) { Judgement.PERFECT -> fb.correct; Judgement.GOOD -> fb.late; Judgement.MISS -> fb.missed; null -> fb.rightHand }
                drawCircle(c, radius = 14.dp.toPx(), center = Offset(x, cy))
            }
        }
        state.rhythmJudgement?.let { j ->
            Text(j.label, style = MaterialTheme.typography.headlineSmall, color = when (j) { Judgement.PERFECT -> fb.correct; Judgement.GOOD -> fb.late; Judgement.MISS -> fb.wrong })
        }
        state.resultLine?.takeIf { !state.rhythmRunning }?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
        if (!state.rhythmRunning) {
            Text("Tap any key when a dot reaches the line. One bar count-in.", style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = { vm.setRhythmLevel(state.rhythmLevel - 1) }) { Text("−") }
                Text("Level ${state.rhythmLevel}")
                OutlinedButton(onClick = { vm.setRhythmLevel(state.rhythmLevel + 1) }) { Text("+") }
                Button(onClick = vm::startRhythm) { Text("Start") }
            }
        } else LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}

