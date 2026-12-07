package app.keysagain.progress.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.keysagain.data.progress.ProgressMath
import app.keysagain.model.ReviewKind
import app.keysagain.model.SessionMode
import androidx.compose.foundation.layout.Box
import app.keysagain.ui.AppScreen
import app.keysagain.ui.EmptyState
import app.keysagain.ui.LoadingState
import app.keysagain.ui.KeyNav
import app.keysagain.ui.OnKeyNav
import app.keysagain.ui.Routes
import app.keysagain.ui.Spacing
import java.time.format.DateTimeFormatter

private val GRADE_LABELS = listOf("Forgot", "Barely", "Shaky", "OK", "Good", "Perfect")
private val DUE_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE d MMM")

/** Route for practising a review item (pieces open the studio in REVIEW mode). Null when there's nothing to open. */
internal fun practiceRoute(row: RepertoireRow): String? = when (row.item.kind) {
    ReviewKind.PIECE -> Routes.studio(pieceId = row.item.refId, mode = SessionMode.REVIEW.name)
    else -> null
}

@Composable
fun RepertoireScreen(vm: RepertoireViewModel, onBack: () -> Unit, onNavigate: (String) -> Unit) {
    LifecycleResumeEffect(Unit) { vm.refreshDay(); onPauseOrDispose { } }
    val state by vm.state.collectAsStateWithLifecycle()
    val selectedId by vm.selectedId.collectAsStateWithLifecycle()
    var rating by remember { mutableStateOf<RepertoireRow?>(null) }
    val rows = state?.all.orEmpty()
    val selected = rows.firstOrNull { it.item.id == selectedId } ?: rows.firstOrNull()
    val listState = rememberLazyListState()

    OnKeyNav { key ->
        val i = rows.indexOf(selected)
        when (key) {
            KeyNav.Next -> rows.getOrNull(i + 1)?.let { vm.selectedId.value = it.item.id }
            KeyNav.Previous -> rows.getOrNull(i - 1)?.let { vm.selectedId.value = it.item.id }
            KeyNav.Confirm -> selected?.let { r -> practiceRoute(r)?.let(onNavigate) ?: run { rating = r } }
            // While rating, the white keys C..A answer grades 0..5.
            is KeyNav.Key -> rating?.let { r ->
                val g = WHITE_KEY_GRADES[key.note.mod(12)]
                if (g != null) { vm.grade(r.item.id, g); rating = null }
            }
            else -> Unit
        }
    }
    LaunchedEffect(selected?.item?.id) {
        val i = rows.indexOf(selected)
        if (i >= 0) listState.animateScrollToItem(i + if (i >= (state?.due?.size ?: 0)) 1 else 0)
    }

    AppScreen("Repertoire", onBack = onBack) { pad ->
        val s = state
        if (s == null) { LoadingState(modifier = Modifier.padding(pad)); return@AppScreen }
        if (rows.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(pad), contentAlignment = Alignment.Center) {
                EmptyState(
                    title = "No pieces learned yet",
                    body = "Play a piece hands together at full speed with a score of 85 or more and it joins your repertoire. It comes back for a review just before you'd forget it.",
                    icon = Icons.Filled.MusicNote,
                    action = { Button(onClick = { onNavigate(Routes.LIBRARY) }) { Text("Choose a piece") } },
                )
            }
            return@AppScreen
        }
        BoxWithConstraints(Modifier.fillMaxSize().padding(pad)) {
            val twoPane = maxWidth >= 840.dp
            val list = @Composable { mod: Modifier ->
                LazyColumn(mod, state = listState, contentPadding = PaddingValues(vertical = Spacing.s)) {
                    item(key = "due-header") { Header(if (s.due.isEmpty()) "Nothing due today" else "Due now · ${s.due.size}") }
                    items(s.due, key = { it.item.id }) { r -> Row(r, s.today, r.item.id == selected?.item?.id, twoPane, { vm.selectedId.value = r.item.id; if (!twoPane) rating = r }) }
                    item(key = "up-header") { Header("Coming up") }
                    items(s.upcoming, key = { it.item.id }) { r -> Row(r, s.today, r.item.id == selected?.item?.id, twoPane, { vm.selectedId.value = r.item.id; if (!twoPane) rating = r }) }
                }
            }
            if (twoPane && selected != null) {
                Row(Modifier.fillMaxSize()) {
                    list(Modifier.weight(0.45f).fillMaxHeight())
                    VerticalDivider()
                    Detail(selected, s.today, vm, onNavigate, Modifier.weight(0.55f).fillMaxHeight())
                }
            } else list(Modifier.fillMaxSize())
        }
    }

    rating?.let { r ->
        AlertDialog(
            onDismissRequest = { rating = null },
            title = { Text(r.item.title) },
            text = { Detail(r, state?.today ?: 0, vm, { rating = null; onNavigate(it) }, Modifier, compact = true, onGraded = { rating = null }) },
            confirmButton = { TextButton(onClick = { rating = null }) { Text("Close") } },
        )
    }
}

/** C D E F G A → grades 0..5 (answering on the keyboard). */
private val WHITE_KEY_GRADES: Array<Int?> = arrayOf(0, null, 1, null, 2, 3, null, 4, null, 5, null, null)

@Composable
private fun Header(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(horizontal = Spacing.m, vertical = Spacing.s))
}

@Composable
private fun Row(r: RepertoireRow, today: Long, selected: Boolean, twoPane: Boolean, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(r.item.title) },
        supportingContent = {
            Column {
                Text(ProgressUiModel.relativeDue(r.item.dueEpochDay, today) + " · every ${r.item.intervalDays.toInt().coerceAtLeast(1).let { if (it == 1) "day" else "$it days" }}", color = if (r.isDue) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                LinearProgressIndicator(progress = { r.retention.toFloat() }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
            }
        },
        leadingContent = { Icon(if (r.item.kind == ReviewKind.PIECE) Icons.Filled.MusicNote else Icons.Filled.Replay, null) },
        trailingContent = { Text(kindLabel(r.item.kind), style = MaterialTheme.typography.labelSmall) },
        colors = if (selected && twoPane) ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.secondaryContainer) else ListItemDefaults.colors(),
        modifier = Modifier.clickable(onClick = onClick),
    )
}

private fun kindLabel(k: ReviewKind) = when (k) {
    ReviewKind.PIECE -> "Piece"
    ReviewKind.CHORD -> "Chord"
    ReviewKind.INTERVAL -> "Interval"
    ReviewKind.SCALE -> "Scale"
    ReviewKind.LESSON_SKILL -> "Skill"
}

@Composable
private fun Detail(
    r: RepertoireRow,
    today: Long,
    vm: RepertoireViewModel,
    onNavigate: (String) -> Unit,
    modifier: Modifier,
    compact: Boolean = false,
    onGraded: () -> Unit = {},
) {
    val previews = remember(r.item, today) { vm.preview(r.item) }
    Column(modifier.verticalScroll(rememberScrollState()).padding(if (compact) 0.dp else Spacing.l), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
        if (!compact) Text(r.item.title, style = MaterialTheme.typography.headlineSmall)
        Text("${ProgressUiModel.relativeDue(r.item.dueEpochDay, today)} (${ProgressMath.date(r.item.dueEpochDay).format(DUE_DATE)})", style = MaterialTheme.typography.bodyLarge)
        Text(
            "Remembered ${r.item.repetitions} ${if (r.item.repetitions == 1) "time" else "times"} in a row · reviewed every ${"%.0f".format(r.item.intervalDays)} days" +
                (r.lastGrade?.let { " · last: ${GRADE_LABELS[it]}" } ?: ""),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        practiceRoute(r)?.let { route ->
            Button(onClick = { onNavigate(route) }) { Text("Play it now") }
            Text("A review session grades itself from your score.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        HorizontalDivider()
        Text("Or rate how well you remembered it (keys C–A = 0–5)", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            GRADE_LABELS.forEachIndexed { g, label ->
                OutlinedButton(onClick = { vm.grade(r.item.id, g); onGraded() }) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(label)
                        Text("next ${ProgressMath.date(previews[g]).format(DUE_DATE)}", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
        if (!compact) {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Text(
                    "Spaced repetition brings a piece back just before you'd forget it. Each good review stretches the gap; a lapse brings it back tomorrow.",
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(Spacing.m),
                )
            }
            var confirmRemove by remember { mutableStateOf(false) }
            TextButton(onClick = { confirmRemove = true }) { Text("Remove from repertoire") }
            if (confirmRemove) {
                AlertDialog(
                    onDismissRequest = { confirmRemove = false },
                    title = { Text("Remove ${r.item.title}?") },
                    text = { Text("It won't come back for reviews. Your recordings and scores are kept.") },
                    confirmButton = { TextButton(onClick = { confirmRemove = false; vm.remove(r.item.id) }) { Text("Remove") } },
                    dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Cancel") } },
                )
            }
        }
    }
}
