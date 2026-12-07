package app.keysagain.learn.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoGraph
import androidx.compose.material.icons.filled.Celebration
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.FitnessCenter
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Piano
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.AssistChip
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.keysagain.learn.common.Adaptive
import app.keysagain.learn.common.ConnectionChip
import app.keysagain.learn.common.LearnScreen
import app.keysagain.learn.common.MeterBar
import app.keysagain.learn.common.ModuleCard
import app.keysagain.learn.common.SectionTitle
import app.keysagain.learn.common.StatTile
import app.keysagain.model.PlanBlockKind
import app.keysagain.ui.AppNavigator
import app.keysagain.ui.KeyNav
import app.keysagain.ui.LocalFeedbackColors
import app.keysagain.ui.OnKeyNav
import app.keysagain.ui.Routes
import app.keysagain.update.ui.UpdateBanner
import app.keysagain.ui.Spacing

private data class ModuleLink(val title: String, val subtitle: String, val icon: ImageVector, val route: String)

private val modules = listOf(
    ModuleLink("Relearn Path", "Stages, units and gates", Icons.Filled.Explore, Routes.PATH),
    ModuleLink("Library", "Pieces to practise", Icons.Filled.LibraryMusic, Routes.LIBRARY),
    ModuleLink("Technique gym", "Scales, arpeggios, Hanon", Icons.Filled.FitnessCenter, Routes.GYM),
    ModuleLink("Sight-reading", "Fresh exercises, flashcards", Icons.Filled.Visibility, Routes.SIGHT_READING),
    ModuleLink("Theory", "Answer on the keys", Icons.AutoMirrored.Filled.MenuBook, Routes.THEORY),
    ModuleLink("Ear training", "Hear it, play it back", Icons.Filled.Hearing, Routes.EAR),
    ModuleLink("Improvise", "Backing tracks, looper", Icons.AutoMirrored.Filled.QueueMusic, Routes.IMPROV),
    ModuleLink("Games", "Arcade, rhythm, daily", Icons.Filled.SportsEsports, Routes.GAMES),
    ModuleLink("Coach", "Plans and advice", Icons.Filled.SmartToy, Routes.COACH),
    ModuleLink("Progress", "Streaks, radar, history", Icons.Filled.AutoGraph, Routes.PROGRESS),
    ModuleLink("Find Notes", "Search, library and Spotify", Icons.Filled.MusicNote, Routes.SONGS),
    ModuleLink("Import", "MusicXML, MIDI, scan", Icons.Filled.Download, Routes.IMPORT),
    ModuleLink("Placement test", "Find your level again", Icons.Filled.School, Routes.PLACEMENT),
    ModuleLink("Settings", "Keyboard, updates", Icons.Filled.Settings, Routes.SETTINGS),
)

@Composable
fun HomeRoute(nav: AppNavigator, vm: HomeViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val target by vm.navigate.collectAsStateWithLifecycle()
    LaunchedEffect(target) { target?.let { vm.onNavigated(); nav.goNow(it) } }
    LaunchedEffect(Unit) { vm.checkOnboarding() }
    HomeScreen(state, onStart = vm::start, onToggle = vm::toggleDone, onContinue = vm::continuePiece, onRegenerate = { vm.loadPlan(true) }, go = nav::go)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    state: HomeState,
    onStart: (PlanItem) -> Unit,
    onToggle: (PlanItem) -> Unit,
    onContinue: () -> Unit,
    onRegenerate: () -> Unit,
    go: (String) -> Unit,
) {
    var selected by remember { mutableIntStateOf(-1) }
    OnKeyNav { k ->
        val items = state.items
        when (k) {
            KeyNav.Next -> if (items.isNotEmpty()) selected = (selected + 1).mod(items.size)
            KeyNav.Previous -> if (items.isNotEmpty()) selected = (selected - 1).mod(items.size)
            KeyNav.Confirm -> (items.getOrNull(selected) ?: state.nextItem)?.let(onStart)
            else -> Unit
        }
    }
    LearnScreen("Keys Again", onBack = null, actions = {
        ConnectionChip(state.connection, onClick = { go(Routes.CONNECT) }, modifier = Modifier.padding(end = Spacing.s))
    }) { pad ->
        Adaptive(Modifier.padding(pad)) { layout ->
            if (layout.twoPane) {
                Row(Modifier.fillMaxSize().padding(horizontal = Spacing.m)) {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(end = Spacing.m)) {
                        Header(state, go)
                        PlanCard(state, selected, onStart, onToggle, onRegenerate)
                        ContinueCard(state, onContinue)
                    }
                    ModuleGrid(Modifier.weight(1f), columns = 2, go = go)
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(if (layout.landscape) 3 else 2),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(Spacing.m),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.s),
                    verticalArrangement = Arrangement.spacedBy(Spacing.s),
                ) {
                    item(span = { GridItemSpan(maxLineSpan) }) { Header(state, go) }
                    item(span = { GridItemSpan(maxLineSpan) }) { PlanCard(state, selected, onStart, onToggle, onRegenerate) }
                    item(span = { GridItemSpan(maxLineSpan) }) { ContinueCard(state, onContinue) }
                    item(span = { GridItemSpan(maxLineSpan) }) { SectionTitle("Explore") }
                    items(modules, key = { it.route }) { m -> ModuleCard(m.title, m.subtitle, m.icon, onClick = { go(m.route) }, subtitleLines = 2) }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Header(state: HomeState, go: (String) -> Unit) {
    val fb = LocalFeedbackColors.current
    Column(Modifier.fillMaxWidth().padding(bottom = Spacing.s)) {
        UpdateBanner(onOpen = { go(Routes.UPDATES) }, modifier = Modifier.fillMaxWidth().padding(bottom = Spacing.s))
        val name = state.profile.displayName.ifBlank { null }
        Text(if (name != null) "Welcome back, $name" else "Welcome back", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.padding(top = Spacing.s))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
            StatTile("day streak", state.streakDays.toString(), color = if (state.streakDays > 0) fb.late else MaterialTheme.colorScheme.onSurface)
            StatTile("stage", state.profile.stage.label)
            StatTile("min today", state.minutesToday.toString())
            if (state.reviewsDue > 0) StatTile("reviews due", state.reviewsDue.toString())
        }
        if (!state.loading && !state.profile.placementDone) {
            Card(Modifier.fillMaxWidth().padding(top = Spacing.m), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                Row(Modifier.padding(Spacing.m), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.School, null)
                    Spacer(Modifier.width(Spacing.m))
                    Column(Modifier.weight(1f)) {
                        Text("Find your level", style = MaterialTheme.typography.titleSmall)
                        Text("A 15-minute check of what your hands still remember. It sets where your plan starts.", style = MaterialTheme.typography.bodySmall)
                    }
                    Button(onClick = { go(Routes.PLACEMENT) }) { Text("Start") }
                }
            }
        }
    }
}

@Composable
private fun PlanCard(state: HomeState, selected: Int, onStart: (PlanItem) -> Unit, onToggle: (PlanItem) -> Unit, onRegenerate: () -> Unit) {
    val fb = LocalFeedbackColors.current
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
    ) {
        Column(Modifier.padding(Spacing.m)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Today's plan", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text("${state.doneMinutes} of ${state.planMinutes} min", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(onClick = onRegenerate) { Icon(Icons.Filled.Refresh, contentDescription = "Rebuild plan") }
            }
            MeterBar(if (state.planMinutes == 0) 0f else state.doneMinutes.toFloat() / state.planMinutes, fb.correct, Modifier.fillMaxWidth().padding(vertical = Spacing.s))
            state.plan?.note?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = Spacing.s)) }
            state.planError?.let { Text(it, color = fb.wrong, style = MaterialTheme.typography.bodySmall) }
            if (state.plan == null && state.planError == null) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = Spacing.s)) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(Spacing.s))
                    Text("Building your plan…", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            state.items.forEach { item ->
                Row(
                    Modifier.fillMaxWidth().padding(vertical = Spacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { onToggle(item) }) {
                        Icon(
                            if (item.done) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked,
                            contentDescription = if (item.done) "Mark not done" else "Mark done",
                            tint = if (item.done) fb.correct else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Column(Modifier.weight(1f)) {
                        Text(item.block.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            fontWeight = if (item.index == selected) FontWeight.Bold else null)
                        Text("${item.block.kind.label} · ${item.block.minutes} min", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (item.index == selected || (selected < 0 && item == state.nextItem)) {
                        Button(onClick = { onStart(item) }, contentPadding = ButtonDefaults.ButtonWithIconContentPadding) {
                            Icon(Icons.Filled.PlayArrow, null, Modifier.size(ButtonDefaults.IconSize))
                            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                            Text("Start")
                        }
                    } else {
                        TextButton(onClick = { onStart(item) }) { Text(if (item.done) "Again" else "Start") }
                    }
                }
            }
        }
    }
}

@Composable
private fun ContinueCard(state: HomeState, onContinue: () -> Unit) {
    val piece = state.currentPiece ?: return
    Card(
        Modifier.fillMaxWidth().padding(top = Spacing.s),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
    ) {
        Row(Modifier.padding(Spacing.m), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Piano, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(Spacing.m))
            Column(Modifier.weight(1f)) {
                Text("Continue", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(piece.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                state.lastSession?.takeIf { it.pieceId == piece.id }?.overallScore?.let {
                    Text("Last take ${it.toInt()}%", style = MaterialTheme.typography.bodySmall)
                }
            }
            FilledTonalButton(onClick = onContinue) { Text("Practise") }
        }
    }
}

@Composable
private fun ModuleGrid(modifier: Modifier, columns: Int, go: (String) -> Unit) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(columns), modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(Spacing.s), verticalArrangement = Arrangement.spacedBy(Spacing.s),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = Spacing.m),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) { SectionTitle("Explore") }
        items(modules, key = { it.route }) { m -> ModuleCard(m.title, m.subtitle, m.icon, onClick = { go(m.route) }, subtitleLines = 2) }
        item(span = { GridItemSpan(maxLineSpan) }) {
            AssistChip(onClick = { go(Routes.GAMES) }, label = { Text("Daily challenge") }, leadingIcon = { Icon(Icons.Filled.Celebration, null) })
        }
    }
}

val PlanBlockKind.label: String get() = when (this) {
    PlanBlockKind.WARM_UP -> "Warm-up"
    PlanBlockKind.TECHNIQUE -> "Technique"
    PlanBlockKind.READING -> "Reading"
    PlanBlockKind.PIECE -> "Piece"
    PlanBlockKind.REVIEW -> "Review"
    PlanBlockKind.THEORY -> "Theory"
    PlanBlockKind.EAR -> "Ear"
    PlanBlockKind.FREE -> "Free play"
}
