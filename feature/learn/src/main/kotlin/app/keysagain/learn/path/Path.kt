package app.keysagain.learn.path

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.keysagain.learn.common.Adaptive
import app.keysagain.learn.common.LearnScreen
import app.keysagain.learn.common.LearnServices
import app.keysagain.learn.common.MeterBar
import app.keysagain.learn.home.label
import app.keysagain.model.Lesson
import app.keysagain.model.LessonType
import app.keysagain.model.Session
import app.keysagain.model.Stage
import app.keysagain.model.UserProfile
import app.keysagain.ui.AppNavigator
import app.keysagain.ui.KeyNav
import app.keysagain.ui.LocalFeedbackColors
import app.keysagain.ui.OnKeyNav
import app.keysagain.ui.Spacing
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.math.roundToInt

enum class LessonStatus { LOCKED, AVAILABLE, NEXT, DONE }

data class LessonNode(val lesson: Lesson, val status: LessonStatus, val best: Double?)

data class StageNode(val stage: Stage, val unlocked: Boolean, val gatePassed: Boolean, val units: List<Pair<Int, List<LessonNode>>>) {
    val lessons: List<LessonNode> get() = units.flatMap { it.second }
    val progress: Float get() = lessons.count { it.status == LessonStatus.DONE }.toFloat() / lessons.size.coerceAtLeast(1)
}

/** Progress and gate rules for the Relearn Path. */
object PathLogic {
    const val PASS = 70.0
    const val GATE_PASS = 80.0
    /** Share of a stage's lessons that must be done before its gate opens. */
    const val GATE_OPEN_SHARE = 0.75

    fun build(lessons: List<Lesson>, sessions: List<Session>, profile: UserProfile): List<StageNode> {
        val best = HashMap<String, Double>()
        val attempted = HashSet<String>()
        for (s in sessions) {
            val id = s.lessonId ?: continue
            attempted += id
            val sc = s.overallScore ?: 100.0 // unscored lessons (theory/ear) count as done when completed
            if (sc > (best[id] ?: -1.0)) best[id] = sc
        }
        val out = ArrayList<StageNode>()
        var previousGatePassed = true
        for (stage in Stage.entries) {
            val stageLessons = lessons.filter { it.stage == stage }.sortedWith(compareBy({ it.unit }, { it.order }))
            if (stageLessons.isEmpty()) continue
            val unlocked = stage.ordinal <= profile.stage.ordinal || previousGatePassed
            val gate = stageLessons.lastOrNull { it.isGate }
            val gatePassed = gate != null && (best[gate.id] ?: 0.0) >= GATE_PASS
            fun done(l: Lesson) = (best[l.id] ?: -1.0) >= if (l.isGate) GATE_PASS else PASS
            val nonGate = stageLessons.filter { !it.isGate }
            val gateOpen = nonGate.isEmpty() || nonGate.count(::done).toDouble() / nonGate.size >= GATE_OPEN_SHARE || stage.ordinal < profile.stage.ordinal
            var nextAssigned = false
            val nodes = stageLessons.map { l ->
                val status = when {
                    !unlocked -> LessonStatus.LOCKED
                    done(l) -> LessonStatus.DONE
                    l.isGate && !gateOpen -> LessonStatus.LOCKED
                    !nextAssigned -> { nextAssigned = true; LessonStatus.NEXT }
                    else -> LessonStatus.AVAILABLE
                }
                LessonNode(l, status, best[l.id])
            }
            out += StageNode(stage, unlocked, gatePassed, nodes.groupBy { it.lesson.unit }.toSortedMap().map { it.key to it.value })
            previousGatePassed = gatePassed || stage.ordinal < profile.stage.ordinal
        }
        return out
    }

    /** Stage the profile should be at given passed gates (never moves backwards). */
    fun stageAfterGates(stages: List<StageNode>, current: Stage): Stage {
        var stage = current
        for (n in stages) if (n.gatePassed && n.stage.ordinal >= stage.ordinal && n.stage != Stage.BEYOND) stage = Stage.entries[n.stage.ordinal + 1]
        return stage
    }
}

data class PathState(val loading: Boolean = true, val stages: List<StageNode> = emptyList(), val profile: UserProfile = UserProfile(), val focusId: String? = null) {
    val playable: List<LessonNode> get() = stages.flatMap { it.lessons }.filter { it.status != LessonStatus.LOCKED }
}

@HiltViewModel
class PathViewModel @Inject constructor(private val s: LearnServices) : ViewModel() {
    private val focus = MutableStateFlow<String?>(null)
    private val _navigate = MutableStateFlow<String?>(null)
    val navigate: StateFlow<String?> = _navigate.asStateFlow()

    val state: StateFlow<PathState> = combine(
        s.profiles.profile, s.sessions.observeSessions(0).catch { emit(emptyList()) }, focus,
    ) { profile, sessions, f ->
        val stages = PathLogic.build(s.curriculum.lessons(), sessions, profile)
        val promoted = PathLogic.stageAfterGates(stages, profile.stage)
        if (promoted != profile.stage) viewModelScope.launch { s.profiles.update { p -> if (p.stage.ordinal < promoted.ordinal) p.copy(stage = promoted) else p } }
        PathState(false, stages, profile, f ?: stages.flatMap { it.lessons }.firstOrNull { it.status == LessonStatus.NEXT }?.lesson?.id)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PathState())

    fun moveFocus(delta: Int) {
        val list = state.value.playable
        if (list.isEmpty()) return
        val i = list.indexOfFirst { it.lesson.id == state.value.focusId }
        focus.value = list[(if (i < 0) 0 else i + delta).mod(list.size)].lesson.id
    }

    fun start(lesson: Lesson) {
        viewModelScope.launch {
            val pid = LessonLauncher.candidatePieceId(lesson)
            val exists = pid != null && runCatching { s.pieces.piece(pid) }.getOrNull() != null
            _navigate.value = LessonLauncher.route(lesson, exists)
        }
    }

    fun startFocused() { state.value.playable.find { it.lesson.id == state.value.focusId }?.let { start(it.lesson) } }
    fun onNavigated() { _navigate.value = null }
}

@Composable
fun PathRoute(nav: AppNavigator, vm: PathViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val target by vm.navigate.collectAsStateWithLifecycle()
    LaunchedEffect(target) { target?.let { vm.onNavigated(); nav.goNow(it) } }
    OnKeyNav { k -> when (k) { KeyNav.Next -> vm.moveFocus(1); KeyNav.Previous -> vm.moveFocus(-1); KeyNav.Confirm -> vm.startFocused(); else -> Unit } }
    LearnScreen("Relearn Path", onBack = nav::back, subtitle = "Stage: ${state.profile.stage.label}") { pad ->
        Adaptive(Modifier.padding(pad)) { layout ->
            val list = rememberLazyListState()
            LaunchedEffect(state.focusId, state.loading) {
                val idx = flatIndex(state, state.focusId)
                // One row up, so the unit heading above the next lesson stays in view.
                if (idx >= 0) list.animateScrollToItem((idx - 1).coerceAtLeast(0))
            }
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                LazyColumn(state = list, modifier = Modifier.widthIn(max = if (layout.twoPane) 760.dp else 600.dp).fillMaxHeight(), contentPadding = androidx.compose.foundation.layout.PaddingValues(Spacing.m)) {
                    for (stage in state.stages) {
                        item(key = "stage-${stage.stage}") { StageHeader(stage) }
                        for ((unit, lessons) in stage.units) {
                            item(key = "unit-${stage.stage}-$unit") { Text("Unit $unit", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Spacing.m, bottom = Spacing.xs, start = 52.dp)) }
                            items(lessons, key = { it.lesson.id }) { node -> LessonRow(node, node.lesson.id == state.focusId) { vm.start(node.lesson) } }
                        }
                    }
                }
            }
        }
    }
}

private fun flatIndex(state: PathState, id: String?): Int {
    if (id == null) return -1
    var i = 0
    for (stage in state.stages) {
        i++
        for ((_, lessons) in stage.units) { i++; for (l in lessons) { if (l.lesson.id == id) return i; i++ } }
    }
    return -1
}

@Composable
private fun StageHeader(stage: StageNode) {
    val fb = LocalFeedbackColors.current
    Card(Modifier.fillMaxWidth().padding(top = Spacing.m), colors = CardDefaults.cardColors(containerColor = if (stage.unlocked) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.padding(Spacing.m)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stage.stage.label, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                if (!stage.unlocked) Icon(Icons.Filled.Lock, contentDescription = "Locked")
                if (stage.gatePassed) Icon(Icons.Filled.Flag, contentDescription = "Gate passed", tint = fb.correct)
            }
            Text(stageBlurb(stage.stage), style = MaterialTheme.typography.bodySmall)
            MeterBar(stage.progress, fb.correct, Modifier.fillMaxWidth().padding(top = Spacing.s))
            Text("${(stage.progress * 100).roundToInt()}% complete", style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = Spacing.xs))
        }
    }
}

private fun stageBlurb(stage: Stage) = when (stage) {
    Stage.REAWAKEN -> "Weeks 1–2 · posture, middle C, reading refresh, C/G/F scales"
    Stage.REBUILD -> "Weeks 3–8 · about Grade 2–3 · all major scales, harmonic minors, chords"
    Stage.RECLAIM -> "Weeks 9–16 · about Grade 4–5 · arpeggios, phrasing, longer pieces"
    Stage.BEYOND -> "Grade 6 and up · classical, pop, jazz and improvisation"
}

@Composable
private fun LessonRow(node: LessonNode, focused: Boolean, onClick: () -> Unit) {
    val fb = LocalFeedbackColors.current
    val locked = node.status == LessonStatus.LOCKED
    val color = when (node.status) {
        LessonStatus.DONE -> fb.correct
        LessonStatus.NEXT -> MaterialTheme.colorScheme.primary
        LessonStatus.AVAILABLE -> MaterialTheme.colorScheme.secondary
        LessonStatus.LOCKED -> MaterialTheme.colorScheme.outline
    }
    Row(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
            .background(if (focused) MaterialTheme.colorScheme.secondaryContainer else androidx.compose.ui.graphics.Color.Transparent)
            .clickable(enabled = !locked, onClick = onClick).padding(vertical = Spacing.s, horizontal = Spacing.s)
            .semantics { contentDescription = "${node.lesson.title}, ${node.status.name.lowercase()}" },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(36.dp).clip(CircleShape).background(color.copy(alpha = if (locked) 0.2f else 0.18f)), contentAlignment = Alignment.Center) {
            Icon(
                when (node.status) { LessonStatus.DONE -> Icons.Filled.Check; LessonStatus.LOCKED -> Icons.Filled.Lock; else -> if (node.lesson.isGate) Icons.Filled.Flag else Icons.Filled.PlayArrow },
                contentDescription = null, tint = color, modifier = Modifier.size(20.dp),
            )
        }
        Spacer(Modifier.width(Spacing.m))
        Column(Modifier.weight(1f)) {
            Text(node.lesson.title, style = MaterialTheme.typography.titleSmall, fontWeight = if (node.status == LessonStatus.NEXT) FontWeight.Bold else null,
                color = if (locked) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.onSurface)
            Text("${node.lesson.type.label} · ${node.lesson.description}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        node.best?.let { Text("${it.roundToInt()}%", style = MaterialTheme.typography.labelLarge, color = color) }
    }
    Spacer(Modifier.height(2.dp))
}

val LessonType.label: String get() = when (this) {
    LessonType.READING -> "Reading"
    LessonType.TECHNIQUE -> "Technique"
    LessonType.THEORY -> "Theory"
    LessonType.EAR -> "Ear"
    LessonType.PIECE -> "Piece"
    LessonType.SIGHT_READING -> "Sight-reading"
    LessonType.POSTURE -> "Posture"
    LessonType.GATE_TEST -> "Gate test"
}
