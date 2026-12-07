package app.keysagain.coach.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.FitnessCenter
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Piano
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.School
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfo
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.window.core.layout.WindowSizeClass
import app.keysagain.coach.plan.PlanText
import app.keysagain.coach.voice.ListenState
import app.keysagain.coach.voice.rememberCoachSpeaker
import app.keysagain.coach.voice.rememberSpeechInput
import app.keysagain.model.CoachMessage
import app.keysagain.model.CoachMessageKind
import app.keysagain.model.CoachSource
import app.keysagain.model.DailyPlan
import app.keysagain.model.PlanBlock
import app.keysagain.model.PlanBlockKind
import app.keysagain.ui.AppNavigator
import app.keysagain.ui.AppScreen
import app.keysagain.ui.EmptyState
import app.keysagain.ui.KeyNav
import app.keysagain.ui.NumericStyle
import app.keysagain.ui.OnKeyNav
import app.keysagain.ui.Routes
import app.keysagain.ui.Spacing
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

private enum class CoachTab(val label: String) { TODAY("Today"), CHAT("Chat"), INSIGHTS("Insights") }

@Composable
fun CoachRoute(nav: AppNavigator) {
    val vm: CoachViewModel = hiltViewModel()
    CoachScreen(vm, nav)
}

@Composable
fun CoachScreen(vm: CoachViewModel, nav: AppNavigator) {
    val plan by vm.plan.collectAsStateWithLifecycle()
    val messages by vm.messages.collectAsStateWithLifecycle()
    val sessions by vm.recentSessions.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val explanations by vm.explanations.collectAsStateWithLifecycle()
    val configured by vm.llmConfigured.collectAsStateWithLifecycle()
    val micEnabled by vm.voice.micEnabled.collectAsStateWithLifecycle()
    val speakEnabled by vm.voice.speakEnabled.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val speaker = rememberCoachSpeaker()
    val speech = rememberSpeechInput()
    val listen by speech.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val wide = currentWindowAdaptiveInfo().windowSizeClass.isWidthAtLeastBreakpoint(WindowSizeClass.WIDTH_DP_MEDIUM_LOWER_BOUND)
    var tab by rememberSaveable { mutableIntStateOf(CoachTab.TODAY.ordinal) }
    var selected by rememberSaveable { mutableIntStateOf(0) }
    var draft by rememberSaveable { mutableStateOf("") }

    LaunchedEffect(vm) {
        vm.events.collect { e ->
            when (e) {
                is CoachEvent.Navigate -> nav.goNow(e.route)
                is CoachEvent.Speak -> speaker.speak(e.text)
                is CoachEvent.Message -> snackbar.showSnackbar(e.text)
            }
        }
    }
    LaunchedEffect(listen) { (listen as? ListenState.Failed)?.let { snackbar.showSnackbar(it.message) } }

    fun startListening() {
        speaker.stop()
        speech.start { heard -> draft = ""; vm.send(heard, spoken = true) }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startListening() else scope.launch { snackbar.showSnackbar("Voice input needs the microphone permission") }
    }
    val onMic: () -> Unit = {
        when {
            listen is ListenState.Listening -> speech.stop()
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED -> startListening()
            else -> permission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    val blocks = plan?.blocks.orEmpty()
    val reports = remember(messages) { vm.reports(messages) }
    OnKeyNav { key ->
        val onToday = wide || tab == CoachTab.TODAY.ordinal
        when (key) {
            KeyNav.Next -> if (onToday && selected < blocks.lastIndex) selected++ else if (!wide) { tab = (tab + 1) % CoachTab.entries.size; selected = 0 }
            KeyNav.Previous -> if (onToday && selected > 0) selected-- else if (!wide) tab = (tab + CoachTab.entries.size - 1) % CoachTab.entries.size
            KeyNav.Confirm -> when {
                onToday && blocks.isNotEmpty() -> vm.openBlock(blocks[selected.coerceIn(0, blocks.lastIndex)])
                tab == CoachTab.CHAT.ordinal && micEnabled -> onMic()
                tab == CoachTab.INSIGHTS.ordinal -> vm.writeReport()
            }
            else -> Unit
        }
    }

    AppScreen(
        title = "Coach",
        onBack = nav::back,
        actions = {
            IconButton(onClick = { vm.voice.setMic(!micEnabled); if (micEnabled) speech.cancel() }) {
                Icon(if (micEnabled) Icons.Filled.Mic else Icons.Filled.MicOff, contentDescription = if (micEnabled) "Turn voice input off" else "Turn voice input on")
            }
            IconButton(onClick = { vm.voice.setSpeak(!speakEnabled); if (speakEnabled) speaker.stop() }) {
                Icon(if (speakEnabled) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff, contentDescription = if (speakEnabled) "Stop reading replies aloud" else "Read replies aloud")
            }
            IconButton(onClick = { vm.regeneratePlan() }, enabled = !busy.plan) {
                Icon(Icons.Filled.Refresh, contentDescription = "Make a new plan")
            }
        },
    ) { pad ->
        Box(Modifier.fillMaxSize().padding(pad)) {
            val chat: @Composable (Modifier) -> Unit = { m ->
                ChatPane(
                    messages = messages, sending = busy.sending, draft = draft, onDraft = { draft = it },
                    onSend = { vm.send(draft); draft = "" }, micEnabled = micEnabled, listen = listen, onMic = onMic,
                    modifier = m,
                )
            }
            Column(Modifier.fillMaxSize()) {
                if (!configured) OfflineBanner(onConnect = { nav.go(Routes.CONNECTIONS) })
                if (wide) {
                    Row(Modifier.fillMaxSize()) {
                        LazyColumn(Modifier.weight(1f).fillMaxHeight(), contentPadding = PaddingValues(Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                            todayItems(plan, busy.plan, selected, onSelect = { selected = it }, onToggle = vm::toggleDone, onOpen = vm::openBlock)
                            insightsItems(reports, sessions, explanations, busy, vm::explain, vm::writeReport)
                        }
                        VerticalDivider()
                        chat(Modifier.weight(1.2f).fillMaxHeight())
                    }
                } else {
                    PrimaryTabRow(selectedTabIndex = tab) {
                        CoachTab.entries.forEach { t -> Tab(selected = tab == t.ordinal, onClick = { tab = t.ordinal }, text = { Text(t.label) }) }
                    }
                    when (CoachTab.entries[tab]) {
                        CoachTab.TODAY -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                            todayItems(plan, busy.plan, selected, onSelect = { selected = it }, onToggle = vm::toggleDone, onOpen = vm::openBlock)
                        }
                        CoachTab.CHAT -> chat(Modifier.fillMaxSize())
                        CoachTab.INSIGHTS -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                            insightsItems(reports, sessions, explanations, busy, vm::explain, vm::writeReport)
                        }
                    }
                }
            }
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
        }
    }
}

@Composable
private fun OfflineBanner(onConnect: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(Modifier.fillMaxWidth().padding(horizontal = Spacing.m, vertical = Spacing.xs), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.CloudOff, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(Spacing.s))
            Text("Built-in coach: plans and answers come from your own practice.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            TextButton(onClick = onConnect) { Text("Connect Claude") }
        }
    }
}

// ---------------------------------------------------------------- today

private fun LazyListScope.todayItems(
    plan: DailyPlan?,
    loading: Boolean,
    selected: Int,
    onSelect: (Int) -> Unit,
    onToggle: (Int) -> Unit,
    onOpen: (PlanBlock) -> Unit,
) {
    item(key = "plan-header") { PlanHeader(plan, loading) }
    if (plan != null) {
        itemsIndexed(plan.blocks, key = { i, _ -> "block-$i" }) { i, b ->
            PlanBlockRow(b, selected = i == selected, onToggle = { onToggle(i) }, onOpen = { onSelect(i); onOpen(b) })
        }
    }
}

@Composable
private fun PlanHeader(plan: DailyPlan?, loading: Boolean) {
    Column(Modifier.fillMaxWidth().padding(bottom = Spacing.xs)) {
        Text(plan?.let { "Today · ${PlanText.date(it.epochDay)}" } ?: "Today", style = MaterialTheme.typography.headlineSmall)
        if (plan != null) {
            Spacer(Modifier.size(Spacing.xs))
            // Progress sits under the title so a long date or large text never squeezes it.
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                SourceChip(plan.source)
                Text(
                    "${plan.blocks.count { b -> b.done }} of ${plan.blocks.size} done · ${plan.blocks.sumOf { b -> b.minutes }} min",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            plan.note?.let { Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = Spacing.s)) }
        }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = Spacing.s))
        else if (plan == null) Text("Making today's plan…", style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun PlanBlockRow(block: PlanBlock, selected: Boolean, onToggle: () -> Unit, onOpen: () -> Unit) {
    Card(
        onClick = onOpen,
        modifier = Modifier.fillMaxWidth(),
        border = if (selected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
        colors = CardDefaults.cardColors(containerColor = if (block.done) MaterialTheme.colorScheme.surfaceContainer else MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Row(Modifier.padding(horizontal = Spacing.s, vertical = Spacing.s), verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = block.done, onCheckedChange = { onToggle() })
            Icon(kindIcon(block.kind), contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(Spacing.s))
            Column(Modifier.weight(1f)) {
                Text(PlanText.kindLabel(block.kind), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    block.title,
                    style = MaterialTheme.typography.bodyLarge,
                    textDecoration = if (block.done) TextDecoration.LineThrough else null,
                )
            }
            Text("${block.minutes} min", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = Spacing.s))
        }
    }
}

private fun kindIcon(kind: PlanBlockKind): ImageVector = when (kind) {
    PlanBlockKind.WARM_UP -> Icons.Filled.LocalFireDepartment
    PlanBlockKind.TECHNIQUE -> Icons.Filled.FitnessCenter
    PlanBlockKind.READING -> Icons.AutoMirrored.Filled.MenuBook
    PlanBlockKind.PIECE -> Icons.Filled.MusicNote
    PlanBlockKind.REVIEW -> Icons.Filled.History
    PlanBlockKind.THEORY -> Icons.Filled.School
    PlanBlockKind.EAR -> Icons.Filled.Hearing
    PlanBlockKind.FREE -> Icons.Filled.Piano
}

@Composable
private fun SourceChip(source: CoachSource) {
    val external = source == CoachSource.CLAUDE_APP || source == CoachSource.HERMES
    val color = when {
        external -> MaterialTheme.colorScheme.secondary
        source == CoachSource.IN_APP -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(shape = RoundedCornerShape(50), border = BorderStroke(1.dp, color), color = MaterialTheme.colorScheme.surface) {
        Row(Modifier.padding(horizontal = Spacing.s, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (source == CoachSource.LOCAL_RULES) Icons.Filled.CloudOff else Icons.Filled.AutoAwesome, contentDescription = null, tint = color, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(Spacing.xs))
            Text(PlanText.sourceLabel(source), style = MaterialTheme.typography.labelSmall, color = color)
        }
    }
}

// ---------------------------------------------------------------- insights

private fun LazyListScope.insightsItems(
    reports: List<CoachMessage>,
    sessions: List<SessionRow>,
    explanations: Map<String, String>,
    busy: CoachBusy,
    onExplain: (String) -> Unit,
    onReport: () -> Unit,
) {
    item(key = "reports-header") {
        Row(Modifier.fillMaxWidth().padding(top = Spacing.m), verticalAlignment = Alignment.CenterVertically) {
            Text("Weekly reports", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            OutlinedButton(onClick = onReport, enabled = !busy.report) {
                if (busy.report) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp) else Text("Last 7 days")
            }
        }
    }
    if (reports.isEmpty()) item(key = "reports-empty") { Text("Your first report arrives on Sunday evening, or ask for one now.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    items(reports.take(4), key = { "r-${it.id}" }) { r -> MessageCard(r, expandedByDefault = r == reports.first()) }

    item(key = "sessions-header") { Text("Recent sessions", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = Spacing.m)) }
    if (sessions.isEmpty()) item(key = "sessions-empty") { Text("Sessions you play show up here. Tap Explain on one to hear what went wrong and how to fix it.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    items(sessions, key = { "s-${it.id}" }) { s ->
        Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
            Column(Modifier.padding(Spacing.m)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(s.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(s.epochMs))} · ${s.minutes} min", style = MaterialTheme.typography.bodySmall)
                    }
                    s.score?.let { Text("$it%", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = Spacing.s)) }
                    val loading = s.id in busy.explaining
                    TextButton(onClick = { onExplain(s.id) }, enabled = !loading) {
                        if (loading) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp) else Text(if (s.id in explanations) "Again" else "Explain")
                    }
                }
                explanations[s.id]?.let {
                    HorizontalDivider(Modifier.padding(vertical = Spacing.s))
                    Text(it, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

// ---------------------------------------------------------------- chat

@Composable
private fun ChatPane(
    messages: List<CoachMessage>,
    sending: Boolean,
    draft: String,
    onDraft: (String) -> Unit,
    onSend: () -> Unit,
    micEnabled: Boolean,
    listen: ListenState,
    onMic: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val reversed = remember(messages) { messages.asReversed() }
    val listState = rememberLazyListState()
    LaunchedEffect(messages.size) { if (messages.isNotEmpty()) listState.animateScrollToItem(0) }
    Column(modifier.imePadding()) {
        LazyColumn(
            state = listState,
            reverseLayout = true,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(Spacing.m),
            verticalArrangement = Arrangement.spacedBy(Spacing.s),
        ) {
            if (sending) item(key = "typing") { Text("Coach is thinking…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            items(reversed, key = { it.id }) { m ->
                when (m.kind) {
                    CoachMessageKind.CHAT_USER -> Bubble(m, mine = true)
                    CoachMessageKind.CHAT_COACH -> Bubble(m, mine = false)
                    else -> MessageCard(m, expandedByDefault = false)
                }
            }
            if (messages.isEmpty()) item(key = "empty") {
                EmptyState(
                    title = "Ask your coach",
                    body = "Try \"Why do I keep rushing?\", \"What should I work on this week?\" or \"How do I practise the left hand in bar 12?\"",
                    icon = Icons.Filled.AutoAwesome,
                )
            }
        }
        HorizontalDivider()
        Row(Modifier.fillMaxWidth().padding(Spacing.s), verticalAlignment = Alignment.CenterVertically) {
            val listening = listen as? ListenState.Listening
            OutlinedTextField(
                value = draft,
                onValueChange = onDraft,
                modifier = Modifier.weight(1f),
                placeholder = { Text(listening?.let { it.partial.ifEmpty { "Listening…" } } ?: "Ask your coach") },
                maxLines = 4,
            )
            if (micEnabled) {
                IconButton(onClick = onMic) {
                    Icon(Icons.Filled.Mic, contentDescription = if (listening != null) "Stop listening" else "Speak", tint = if (listening != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            IconButton(onClick = onSend, enabled = draft.isNotBlank() && !sending) {
                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send")
            }
        }
    }
}

@Composable
private fun Bubble(m: CoachMessage, mine: Boolean) {
    Box(Modifier.fillMaxWidth(), contentAlignment = if (mine) Alignment.CenterEnd else Alignment.CenterStart) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = if (mine) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.widthIn(max = 520.dp),
        ) {
            Column(Modifier.padding(horizontal = Spacing.m, vertical = Spacing.s)) {
                Text(m.text, style = MaterialTheme.typography.bodyMedium)
                if (!mine && m.source != CoachSource.IN_APP) {
                    Text(PlanText.sourceLabel(m.source), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/** Plans, session feedback and reports in the history, collapsible, with their source. */
@Composable
private fun MessageCard(m: CoachMessage, expandedByDefault: Boolean) {
    var expanded by rememberSaveable(m.id) { mutableStateOf(expandedByDefault) }
    val label = when (m.kind) {
        CoachMessageKind.DAILY_PLAN -> "Daily plan"
        CoachMessageKind.FEEDBACK -> "Session feedback"
        CoachMessageKind.WEEKLY_REPORT -> "Weekly report"
        else -> "Coach"
    }
    Card(Modifier.fillMaxWidth().clickable { expanded = !expanded }, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.padding(Spacing.m)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                SourceChip(m.source)
            }
            Text(DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(m.epochMs)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                m.text,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = if (expanded) Int.MAX_VALUE else 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = Spacing.xs),
            )
        }
    }
}
