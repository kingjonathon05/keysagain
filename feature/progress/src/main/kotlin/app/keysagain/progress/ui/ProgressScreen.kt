package app.keysagain.progress.ui

import androidx.compose.foundation.BorderStroke

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.CastConnected
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.keysagain.data.progress.AchievementStatus
import app.keysagain.data.progress.ProgressSummary
import app.keysagain.data.progress.TakeRecording
import app.keysagain.data.repo.ReminderSettings
import app.keysagain.model.SkillSnapshot
import app.keysagain.progress.cast.rememberPresentationHelper
import app.keysagain.progress.playback.PlaybackSink
import app.keysagain.progress.playback.PlaybackState
import app.keysagain.progress.reminder.ReminderScheduler
import app.keysagain.ui.AppScreen
import app.keysagain.ui.KeyNav
import app.keysagain.ui.NumericStyle
import app.keysagain.ui.OnKeyNav
import app.keysagain.ui.Spacing
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Number of columns for the card grid: phone portrait 1, landscape/tablet 2, DeX or large monitors 3. */
internal fun columnsFor(widthDp: Float): Int = when {
    widthDp < 600f -> 1
    widthDp < 1200f -> 2
    else -> 3
}

@Composable
fun ProgressScreen(vm: ProgressViewModel, onBack: () -> Unit, onOpenRepertoire: () -> Unit) {
    LifecycleResumeEffect(Unit) { vm.refreshDay(); onPauseOrDispose { } }
    val summary by vm.summary.collectAsStateWithLifecycle()
    val totals by vm.dayTotals.collectAsStateWithLifecycle()
    val today by vm.today.collectAsStateWithLifecycle()
    val history by vm.skillHistory.collectAsStateWithLifecycle()
    val achievements by vm.achievements.collectAsStateWithLifecycle()
    val recordings by vm.recordings.collectAsStateWithLifecycle()
    val playback by vm.playback.collectAsStateWithLifecycle()
    val reminder by vm.reminder.collectAsStateWithLifecycle()
    val goal by vm.goalMinutes.collectAsStateWithLifecycle()
    val due by vm.dueCount.collectAsStateWithLifecycle()
    val range by vm.trendRange.collectAsStateWithLifecycle()
    val rebuilding by vm.rebuilding.collectAsStateWithLifecycle()

    val cast = rememberPresentationHelper()
    val castDisplays = cast?.displays?.collectAsState()?.value.orEmpty()
    val castingOn = cast?.showingOn?.collectAsState()?.value

    val gridState = rememberLazyStaggeredGridState()
    val scope = rememberCoroutineScope()
    val cardCount = 8
    OnKeyNav { key ->
        when (key) {
            KeyNav.Next -> scope.launch { gridState.animateScrollToItem((gridState.firstVisibleItemIndex + 1).coerceAtMost(cardCount - 1)) }
            KeyNav.Previous -> scope.launch { gridState.animateScrollToItem((gridState.firstVisibleItemIndex - 1).coerceAtLeast(0)) }
            KeyNav.Confirm -> onOpenRepertoire()
            else -> Unit
        }
    }

    AppScreen(
        title = "Progress",
        onBack = onBack,
        actions = {
            if (cast != null && castDisplays.isNotEmpty()) {
                IconButton(onClick = {
                    if (castingOn != null) cast.dismiss()
                    else cast.show {
                        val live by vm.summary.collectAsState()
                        val skills by vm.skillHistory.collectAsState()
                        live?.let { ProgressPresentation(it, skills.lastOrNull()) }
                    }
                }) {
                    Icon(if (castingOn != null) Icons.Filled.CastConnected else Icons.Filled.Cast, contentDescription = if (castingOn != null) "Stop showing on TV" else "Show on TV")
                }
            }
        },
    ) { pad ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(pad)) {
            val cols = columnsFor(maxWidth.value)
            LazyVerticalStaggeredGrid(
                columns = StaggeredGridCells.Fixed(cols),
                state = gridState,
                contentPadding = PaddingValues(Spacing.m),
                horizontalArrangement = Arrangement.spacedBy(Spacing.m),
                verticalItemSpacing = Spacing.m,
                modifier = Modifier.fillMaxSize(),
            ) {
                item(key = "summary", span = StaggeredGridItemSpan.FullLine) {
                    SummaryCard(summary, due, onOpenRepertoire)
                }
                item(key = "settings") {
                    Section("Goal and reminders") {
                        GoalAndReminders(goal, reminder, rebuilding, vm::setGoal, vm::setReminder, vm::rebuild)
                    }
                }
                item(key = "heatmap", span = if (cols >= 2) StaggeredGridItemSpan.FullLine else StaggeredGridItemSpan.SingleLane) {
                    Section("Practice calendar") {
                        CalendarHeatmap(remember(totals, today, goal) { ProgressUiModel.heatmap(totals, today, ProgressViewModel.HEATMAP_WEEKS, goal) })
                    }
                }
                item(key = "minutes") {
                    Section("Minutes") {
                        RangeChips(range) { vm.trendRange.value = it }
                        val series = remember(totals, today, range) {
                            if (range == TrendRange.DAYS_30) ProgressUiModel.dailyMinutes(totals, today, 30) else ProgressUiModel.weeklyMinutes(totals, today, 12)
                        }
                        MinutesChart(series)
                        Text("This week: ${ProgressUiModel.formatMinutes(summary?.weekMs ?: 0)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                item(key = "accuracy") {
                    Section("Accuracy") {
                        val days = if (range == TrendRange.DAYS_30) 30 else 84
                        val (daily, avg) = remember(totals, today, days) { ProgressUiModel.accuracy(totals, today, days) }
                        AccuracyChart(daily, avg)
                        Text("Daily accuracy with a 7-day average", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                item(key = "radar") { Section("Skill radar") { SkillRadarWithHistory(history) } }
                item(key = "recordings") {
                    Section("Before and after") { BeforeAfter(recordings, playback, vm.player.sink(), vm::play, vm::stopPlayback) }
                }
                item(key = "achievements") { Section("Achievements") { Achievements(achievements) } }
            }
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
    ) {
        Column(Modifier.fillMaxWidth().padding(Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
private fun RangeChips(range: TrendRange, onChange: (TrendRange) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
        TrendRange.entries.forEach { r -> FilterChip(selected = r == range, onClick = { onChange(r) }, label = { Text(r.label) }) }
    }
}

@Composable
private fun SummaryCard(summary: ProgressSummary?, due: Int, onOpenRepertoire: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
        if (summary == null) {
            Row(Modifier.padding(Spacing.m), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(Spacing.s))
                Text("Loading your progress…")
            }
            return@Card
        }
        FlowRow(
            Modifier.fillMaxWidth().padding(Spacing.m),
            horizontalArrangement = Arrangement.spacedBy(Spacing.xl),
            verticalArrangement = Arrangement.spacedBy(Spacing.m),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.LocalFireDepartment, null, tint = MaterialTheme.colorScheme.secondary, modifier = Modifier.size(40.dp))
                Column {
                    Text(if (summary.streak.current == 1) "1 day streak" else "${summary.streak.current} day streak", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        when {
                            summary.streak.practicedToday -> "Practised today · best ${summary.streak.longest}"
                            summary.streak.atRisk -> "Play today to keep it · best ${summary.streak.longest}"
                            summary.streak.current == 0 && summary.streak.longest == 0 -> "Practise today to start one"
                            else -> "Best ${summary.streak.longest} days"
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            Column(Modifier.width(220.dp)) {
                Text("Level ${summary.level.level} · ${summary.level.title}", style = MaterialTheme.typography.titleMedium)
                LinearProgressIndicator(progress = { summary.level.fraction }, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
                Text("${summary.level.xpIntoLevel} of ${summary.level.xpForNextLevel} XP to the next level", style = MaterialTheme.typography.bodySmall)
            }
            Column(Modifier.width(200.dp)) {
                Text("Today ${summary.todayMinutes} of ${summary.goalMinutes} min", style = MaterialTheme.typography.titleMedium)
                LinearProgressIndicator(progress = { (summary.todayMinutes.toFloat() / summary.goalMinutes.coerceAtLeast(1)).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
                Text("${ProgressUiModel.formatMinutes(summary.totalMs)} in ${summary.totalSessions} ${if (summary.totalSessions == 1) "session" else "sessions"}", style = MaterialTheme.typography.bodySmall)
            }
            FilledTonalButton(onClick = onOpenRepertoire) { Text(if (due > 0) "Repertoire · $due due" else "Repertoire") }
        }
    }
}

@Composable
private fun Achievements(list: List<AchievementStatus>) {
    val earned = list.count { it.earned != null }
    Text("$earned of ${list.size} earned", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        list.sortedByDescending { it.earned != null }.forEach { a ->
            val got = a.earned != null
            AssistChip(
                onClick = {},
                label = { Text(a.def.title) },
                leadingIcon = { Icon(if (got) Icons.Filled.EmojiEvents else Icons.Filled.Lock, contentDescription = if (got) "Earned" else "Locked", modifier = Modifier.size(18.dp)) },
                enabled = got,
            )
        }
    }
}

private val TAKE_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM yyyy")
private fun takeDate(t: TakeRecording) = Instant.ofEpochMilli(t.startEpochMs).atZone(ZoneId.systemDefault()).format(TAKE_DATE)

@Composable
private fun BeforeAfter(
    pieces: List<PieceTakes>,
    playback: PlaybackState,
    sink: PlaybackSink,
    onPlay: (TakeRecording) -> Unit,
    onStop: () -> Unit,
) {
    val usable = pieces.filter { it.takes.size >= 2 }
    if (usable.isEmpty()) {
        Text(
            if (pieces.isEmpty()) "Recorded takes of a piece show up here, so you can hear an early take next to a recent one."
            else "Record ${pieces.first().title} again later to compare.",
            style = MaterialTheme.typography.bodyMedium,
        )
        return
    }
    var pieceIndex by remember(usable.size) { mutableIntStateOf(0) }
    val piece = usable[pieceIndex.coerceIn(0, usable.lastIndex)]
    var beforeIndex by remember(piece.pieceId) { mutableIntStateOf(0) }
    if (usable.size > 1) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            usable.forEachIndexed { i, p -> FilterChip(selected = i == pieceIndex, onClick = { pieceIndex = i }, label = { Text(p.title) }) }
        }
    } else Text(piece.title, style = MaterialTheme.typography.titleSmall)

    val before = piece.takes[beforeIndex.coerceIn(0, piece.takes.size - 2)]
    val after = piece.takes.last()
    TakeRow("Before", before, playback, onPlay, onStop) {
        if (piece.takes.size > 2) {
            TextButton(onClick = { beforeIndex = (beforeIndex + 1) % (piece.takes.size - 1) }) { Text("Another take") }
        }
    }
    TakeRow("Now", after, playback, onPlay, onStop) {}
    val delta = if (before.score != null && after.score != null) after.score!! - before.score!! else null
    if (delta != null) Text("${if (delta >= 0) "+" else ""}${"%.0f".format(delta)} points since then", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
    Text(
        when (sink) {
            PlaybackSink.KEYBOARD -> "Plays through your keyboard's speakers"
            PlaybackSink.PHONE_SYNTH -> "Plays through the phone"
            PlaybackSink.NONE -> "Connect your keyboard to hear recordings"
        },
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    (playback as? PlaybackState.Error)?.let { Text(it.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
}

@Composable
private fun TakeRow(label: String, take: TakeRecording, playback: PlaybackState, onPlay: (TakeRecording) -> Unit, onStop: () -> Unit, extra: @Composable () -> Unit) {
    val playing = (playback as? PlaybackState.Playing)?.takeIf { it.sessionId == take.recording.sessionId }
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { if (playing != null) onStop() else onPlay(take) }) {
            Icon(if (playing != null) Icons.Filled.Stop else Icons.Filled.PlayArrow, contentDescription = if (playing != null) "Stop" else "Play $label take")
        }
        Column(Modifier.weight(1f)) {
            Text("$label · ${takeDate(take)}", style = MaterialTheme.typography.bodyMedium)
            Text(take.score?.let { "Score ${"%.0f".format(it)}" } ?: "Not scored", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (playing != null && playing.durationMs > 0) {
                LinearProgressIndicator(progress = { (playing.positionMs.toFloat() / playing.durationMs).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            }
        }
        extra()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GoalAndReminders(
    goal: Int,
    reminder: ReminderSettings,
    rebuilding: Boolean,
    onGoal: (Int) -> Unit,
    onReminder: (ReminderSettings) -> Unit,
    onRebuild: () -> Unit,
) {
    val context = LocalContext.current
    var draftGoal by remember(goal) { mutableFloatStateOf(goal.toFloat()) }
    var showTime by remember { mutableStateOf(false) }
    var denied by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        denied = !granted
        if (granted) onReminder(reminder.copy(enabled = true))
    }

    Text("Daily goal: ${draftGoal.toInt()} minutes", style = MaterialTheme.typography.bodyLarge)
    Slider(
        value = draftGoal,
        onValueChange = { draftGoal = it },
        onValueChangeFinished = { onGoal(draftGoal.toInt()) },
        valueRange = 5f..60f,
        steps = 10,
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Daily reminder", style = MaterialTheme.typography.bodyLarge)
            Text(
                if (reminder.enabled) "Every day at %02d:%02d".format(reminder.hour, reminder.minute) else "Off",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = reminder.enabled, onCheckedChange = { on ->
            if (!on) onReminder(reminder.copy(enabled = false))
            else if (Build.VERSION.SDK_INT >= 33 && !ReminderScheduler.canNotify(context)) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
            else onReminder(reminder.copy(enabled = true))
        })
    }
    OutlinedButton(onClick = { showTime = true }) { Text("Change time") }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Skip the reminder once today's goal is met", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = reminder.skipIfPracticed, onCheckedChange = { onReminder(reminder.copy(skipIfPracticed = it)) })
    }
    if (denied || (reminder.enabled && !ReminderScheduler.canNotify(context))) {
        Text("Notifications are turned off for Keys Again.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = {
            context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }) { Text("Open notification settings") }
    }
    Spacer(Modifier.height(Spacing.s))
    TextButton(onClick = onRebuild, enabled = !rebuilding) { Text(if (rebuilding) "Recalculating…" else "Recalculate stats") }

    if (showTime) {
        val state = rememberTimePickerState(initialHour = reminder.hour, initialMinute = reminder.minute)
        AlertDialog(
            onDismissRequest = { showTime = false },
            confirmButton = { TextButton(onClick = { showTime = false; onReminder(reminder.copy(hour = state.hour, minute = state.minute)) }) { Text("Set") } },
            dismissButton = { TextButton(onClick = { showTime = false }) { Text("Cancel") } },
            text = { TimePicker(state) },
        )
    }
}

/** What the TV shows when the Progress screen is cast: big streak, today, and the radar. */
@Composable
fun ProgressPresentation(summary: ProgressSummary, latest: SkillSnapshot?) {
    Row(
        Modifier.fillMaxSize().padding(48.dp),
        horizontalArrangement = Arrangement.spacedBy(48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("${summary.streak.current}", style = MaterialTheme.typography.displayLarge, color = MaterialTheme.colorScheme.secondary)
            Text("day streak", style = MaterialTheme.typography.headlineMedium)
            Text("Today ${summary.todayMinutes} of ${summary.goalMinutes} minutes", style = MaterialTheme.typography.headlineSmall)
            Text("Level ${summary.level.level} · ${summary.level.title}", style = MaterialTheme.typography.headlineSmall)
        }
        SkillRadar(ProgressUiModel.radarValues(latest), null, Modifier.weight(1f).fillMaxSize())
    }
}

