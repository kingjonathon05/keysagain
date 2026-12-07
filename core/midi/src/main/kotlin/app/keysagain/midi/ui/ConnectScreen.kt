package app.keysagain.midi.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.keysagain.audio.AudioOutputInfo
import app.keysagain.midi.connection.ActivePath
import app.keysagain.midi.connection.InputCandidate
import app.keysagain.midi.fake.FakeKeyboardPath
import app.keysagain.midi.mic.MicMode
import app.keysagain.model.ConnectionState
import app.keysagain.model.ConnectionType
import app.keysagain.model.KeyboardProfile
import app.keysagain.ui.AppNavigator
import app.keysagain.ui.AppScreen
import app.keysagain.ui.KeyNav
import app.keysagain.ui.NumericStyle
import app.keysagain.ui.OnKeyNav
import app.keysagain.ui.Routes
import app.keysagain.ui.SectionCard
import app.keysagain.ui.Spacing
import java.util.Locale

/** Routes.CONNECT: which path is active, every available input, switching, mic and background settings. */
@Composable
fun ConnectScreen(nav: AppNavigator, vm: ConnectViewModel = hiltViewModel()) {
    val candidates by vm.candidates.collectAsStateWithLifecycle()
    val active by vm.active.collectAsStateWithLifecycle()
    val connection by vm.connection.collectAsStateWithLifecycle()
    val pinned by vm.pinned.collectAsStateWithLifecycle()
    val micAuto by vm.micAuto.collectAsStateWithLifecycle()
    val micMode by vm.micMode.collectAsStateWithLifecycle()
    val error by vm.lastError.collectAsStateWithLifecycle()
    val fake by vm.fake.collectAsStateWithLifecycle()
    val held by vm.held.collectAsStateWithLifecycle()
    val profile by vm.activeProfile.collectAsStateWithLifecycle()
    val profiles by vm.keyboardProfiles.collectAsStateWithLifecycle()
    val scanning by vm.scanning.collectAsStateWithLifecycle()
    val recent by vm.recent.collectAsStateWithLifecycle()
    val battery by vm.batteryExempt.collectAsStateWithLifecycle()
    val audio by vm.audioInfo.collectAsStateWithLifecycle()

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.refreshSystemState() }

    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        vm.refreshSystemState()
        if (it.keys.any { p -> p.contains("BLUETOOTH") || p.contains("LOCATION") } && it.values.all { g -> g }) vm.scan()
    }
    val blePermissions = remember { vm.connections.ble.requiredPermissions() }
    fun grant(c: InputCandidate) = when (c.type) {
        ConnectionType.MICROPHONE -> permissions.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
        ConnectionType.BLUETOOTH_MIDI -> permissions.launch(blePermissions)
        else -> vm.select(c.id)  // USB: selecting asks Android for permission
    }

    // Keyboard as controller: Next/Previous move through the inputs, Confirm picks one.
    val rows = listOf<String?>(null) + candidates.map { it.id }
    var focus by rememberSaveable { mutableIntStateOf(-1) }
    OnKeyNav { k ->
        when (k) {
            KeyNav.Next -> focus = (focus + 1).coerceAtMost(rows.size - 1)
            KeyNav.Previous -> focus = (focus - 1).coerceAtLeast(0)
            KeyNav.Confirm -> if (focus in rows.indices) vm.select(rows[focus])
            else -> Unit
        }
    }
    val focusedId = rows.getOrNull(focus)

    AppScreen("Keyboard connection", onBack = nav::back, actions = {
        IconButton(onClick = vm::reconnect) { Icon(Icons.Filled.Refresh, contentDescription = "Reconnect") }
    }) { pad ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(pad)) {
            val status: @Composable ColumnScope.() -> Unit = {
                StatusCard(connection, active, profile, error, audio, onCalibrate = { nav.go(Routes.CALIBRATE) }, onReconnect = vm::reconnect)
                LiveCard(held, recent, profile, fake, onTest = vm::testSound, onPress = vm::pressKey, onRelease = vm::releaseKey)
                if (fake != null) DemoCard(fake!!, onPlay = vm::replayDemo, onStop = vm::stopDemo)
            }
            val inputs: @Composable ColumnScope.() -> Unit = {
                InputsCard(
                    candidates, active, pinned, focusedId, focus == 0, scanning,
                    bleSupported = vm.connections.ble.isSupported,
                    onSelect = vm::select, onGrant = ::grant, onScan = {
                        if (vm.connections.ble.hasScanPermission()) vm.scan() else permissions.launch(blePermissions)
                    },
                )
                MicCard(micAuto, micMode, onAuto = vm::setMicAuto, onMode = vm::setMicMode)
                ProfilesCard(profiles, profile, onActivate = vm::setActiveProfile, onDelete = vm::deleteProfile, onAdd = { nav.go(Routes.CALIBRATE) })
                BackgroundCard(battery, onBattery = vm::requestBatteryExemption, onNotifications = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) permissions.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
                })
            }
            if (maxWidth >= 600.dp) {
                // Medium / expanded width: status and live input beside the input list.
                Row(Modifier.fillMaxSize().padding(horizontal = Spacing.m), horizontalArrangement = Arrangement.spacedBy(Spacing.m)) {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.m), content = status)
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.m), content = inputs)
                }
            } else {
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Spacing.m),
                    verticalArrangement = Arrangement.spacedBy(Spacing.section),
                ) {
                    status()
                    inputs()
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StatusCard(
    connection: ConnectionState,
    active: ActivePath?,
    profile: KeyboardProfile?,
    error: String?,
    audio: AudioOutputInfo,
    onCalibrate: () -> Unit,
    onReconnect: () -> Unit,
) {
    var showAudio by rememberSaveable { mutableStateOf(false) }
    SectionCard(title = null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val type = when (connection) {
                    is ConnectionState.Connected -> connection.type
                    is ConnectionState.Connecting -> connection.type
                    is ConnectionState.Failed -> connection.type
                    ConnectionState.Disconnected -> null
                }
                Icon(type?.icon() ?: PianoIcon, contentDescription = null, Modifier.size(32.dp))
                Spacer(Modifier.width(Spacing.m))
                Column(Modifier.weight(1f)) {
                    Text(
                        when (connection) {
                            is ConnectionState.Connected -> connection.deviceName
                            is ConnectionState.Connecting -> "Connecting to ${connection.deviceName}…"
                            is ConnectionState.Failed -> "Couldn't connect"
                            ConnectionState.Disconnected -> "No keyboard connected"
                        },
                        style = MaterialTheme.typography.titleLarge,
                    )
                    Text(
                        when (connection) {
                            is ConnectionState.Connected -> buildString {
                                append(connection.type.howConnected())
                                append(if (connection.canSendMidi) " · sound plays through the keyboard" else " · sound plays on the phone")
                            }
                            is ConnectionState.Connecting -> connection.type.label()
                            is ConnectionState.Failed -> connection.message
                            ConnectionState.Disconnected -> "Plug in your keyboard with a USB cable, or pick another input below."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (connection is ConnectionState.Connecting) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            }
            if (error != null && connection !is ConnectionState.Failed) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            if (connection is ConnectionState.Connected) {
                Text(
                    if (profile != null) "Set up as ${profile.name} · ${profile.keyCount} keys" +
                        (if (profile.velocityCurve.size == 128) " · touch calibrated" else "")
                    else "Not set up yet. A two-minute setup makes timing and touch accurate.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (!audio.nativeAvailable) {
                Text("Phone sound isn't available on this device.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            } else if (audio.running && showAudio) {
                Text(
                    "Phone sound: ${fmt(audio.latencyMs)} ms delay · ${audio.sampleRate} Hz · buffer ${audio.bufferFrames} (burst ${audio.framesPerBurst})" +
                        (if (audio.exclusive) " · exclusive" else " · shared") + (if (audio.soundFont) "" else " · basic piano sound"),
                    style = NumericStyle.copy(fontSize = MaterialTheme.typography.bodySmall.fontSize),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                // Setup needs a connected keyboard, so it only appears once there is one.
                if (connection is ConnectionState.Connected) Button(onClick = onCalibrate) { Text(if (profile == null) "Set up keyboard" else "Recalibrate") }
                OutlinedButton(onClick = onReconnect) { Text("Try again") }
                if (audio.running) TextButton(onClick = { showAudio = !showAudio }) { Text(if (showAudio) "Hide sound details" else "Sound details") }
            }
    }
}

@Composable
private fun LiveCard(
    held: Set<Int>,
    recent: List<String>,
    profile: KeyboardProfile?,
    fake: FakeKeyboardPath?,
    onTest: () -> Unit,
    onPress: (Int) -> Unit,
    onRelease: (Int) -> Unit,
) {
    SectionCard("Live input") {
        val low = profile?.lowestNote ?: 36
        val high = profile?.highestNote ?: 96
        KeyboardStrip(
            held, lowest = low, highest = high,
            onPress = if (fake != null) onPress else null,
            onRelease = if (fake != null) onRelease else null,
        )
        if (fake != null) Text("Tap the keys to play the demo keyboard.", style = MaterialTheme.typography.bodySmall)
        if (recent.isEmpty()) {
            Text("Play a few notes to check they come through.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            recent.take(4).forEachIndexed { i, line ->
                Text(line, style = NumericStyle, color = if (i == 0) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        TextButton(onClick = onTest) { Text("Test sound") }
    }
}

@Composable
private fun DemoCard(fake: FakeKeyboardPath, onPlay: (String, Boolean) -> Unit, onStop: () -> Unit) {
    val playing by fake.playing.collectAsStateWithLifecycle()
    var loop by remember { mutableStateOf(false) }
    SectionCard("Demo recordings") {
        fake.demos().forEach { title ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), fontWeight = if (title == playing) FontWeight.SemiBold else FontWeight.Normal)
                TextButton(onClick = { if (title == playing) onStop() else onPlay(title, loop) }) { Text(if (title == playing) "Stop" else "Play") }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Loop", Modifier.weight(1f))
            Switch(checked = loop, onCheckedChange = { loop = it })
        }
    }
}

@Composable
private fun InputsCard(
    candidates: List<InputCandidate>,
    active: ActivePath?,
    pinned: String?,
    focusedId: String?,
    autoFocused: Boolean,
    scanning: Boolean,
    bleSupported: Boolean,
    onSelect: (String?) -> Unit,
    onGrant: (InputCandidate) -> Unit,
    onScan: () -> Unit,
) {
    SectionCard("Choose an input") {
        InputRow(
            title = "Automatic", detail = "Uses whatever is connected: USB first, then Bluetooth, then the microphone",
            selected = pinned == null, focused = autoFocused, onClick = { onSelect(null) },
        )
        candidates.forEach { c ->
            val isActive = active?.candidateId == c.id
            InputRow(
                title = c.name,
                detail = buildString {
                    append(c.detail.ifBlank { c.type.label() })
                    if (isActive) append(" · in use")
                },
                selected = pinned == c.id,
                focused = focusedId == c.id && !autoFocused,
                enabled = c.available || c.needsPermission,
                onAllow = if (c.needsPermission) ({ onGrant(c) }) else null,
                onClick = { if (c.needsPermission && !c.available) onGrant(c) else onSelect(c.id) },
            )
        }
        if (bleSupported) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = onScan, enabled = !scanning) { Text(if (scanning) "Searching…" else "Find Bluetooth keyboards") }
                if (scanning) { Spacer(Modifier.width(Spacing.s)); CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) }
            }
        }
    }
}

@Composable
private fun InputRow(
    title: String,
    detail: String,
    selected: Boolean,
    focused: Boolean,
    onClick: () -> Unit,
    enabled: Boolean = true,
    onAllow: (() -> Unit)? = null,
) {
    // A flat, full-width row (not a card inside a card); the keyboard-focus ring is drawn round it.
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)
    Row(
        Modifier.fillMaxWidth()
            .then(if (focused) Modifier.border(BorderStroke(2.dp, MaterialTheme.colorScheme.primary), shape) else Modifier)
            .clip(shape)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled, modifier = Modifier.padding(horizontal = Spacing.s))
        Column(Modifier.weight(1f).padding(vertical = Spacing.xs)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (onAllow != null) TextButton(onClick = onAllow) { Text("Allow") }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MicCard(auto: Boolean, mode: MicMode, onAuto: (Boolean) -> Unit, onMode: (MicMode) -> Unit) {
    SectionCard("Microphone") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Use the microphone when no keyboard is connected")
                Text("Works with any piano. Less precise than MIDI: chords and fast runs are harder to hear.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = auto, onCheckedChange = onAuto)
        }
        Text("What to listen for", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = Spacing.xs))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            listOf(MicMode.AUTO to "Automatic", MicMode.SINGLE_NOTES to "Single notes (quickest)", MicMode.CHORDS to "Chords").forEach { (m, label) ->
                FilterChip(selected = mode == m, onClick = { onMode(m) }, label = { Text(label) })
            }
        }
    }
}

@Composable
private fun ProfilesCard(
    profiles: List<KeyboardProfile>,
    active: KeyboardProfile?,
    onActivate: (String) -> Unit,
    onDelete: (String) -> Unit,
    onAdd: () -> Unit,
) {
    SectionCard("Your keyboards") {
        if (profiles.isEmpty()) Text("None yet. Setting up a keyboard saves its key range, timing and touch.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        profiles.forEach { p ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = active?.id == p.id, onClick = { onActivate(p.id) })
                Column(Modifier.weight(1f).clickable { onActivate(p.id) }) {
                    Text(p.name)
                    Text("${p.connectionType.label()} · ${p.keyCount} keys", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(onClick = { onDelete(p.id) }) { Icon(Icons.Filled.Delete, contentDescription = "Delete ${p.name}") }
            }
        }
        OutlinedButton(onClick = onAdd) { Text(if (profiles.isEmpty()) "Set up a keyboard" else "Set up another keyboard") }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BackgroundCard(batteryExempt: Boolean, onBattery: () -> Unit, onNotifications: () -> Unit) {
    SectionCard("Practise without interruptions") {
        Text(
            if (batteryExempt) "All set: your keyboard and the metronome keep running when the screen turns off."
            else "Android may pause your keyboard connection and the metronome when the screen turns off. Allow background use to stop that.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
            if (!batteryExempt) Button(onClick = onBattery) { Text("Allow background use") }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) OutlinedButton(onClick = onNotifications) { Text("Allow notifications") }
        }
    }
}

internal fun fmt(v: Double): String = String.format(Locale.US, "%.1f", v)
