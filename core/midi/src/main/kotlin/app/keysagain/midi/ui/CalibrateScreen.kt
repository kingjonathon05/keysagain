package app.keysagain.midi.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.keysagain.midi.calibration.KeyRange
import app.keysagain.midi.calibration.VelocityCurve
import app.keysagain.model.ConnectionState
import app.keysagain.model.ConnectionType
import app.keysagain.model.Pitch
import app.keysagain.ui.AppNavigator
import app.keysagain.ui.AppScreen
import app.keysagain.ui.KeyNav
import app.keysagain.ui.NumericStyle
import app.keysagain.ui.OnKeyNav
import app.keysagain.ui.Routes
import app.keysagain.ui.Spacing

/** Routes.CALIBRATE: first-run keyboard setup wizard. */
@Composable
fun CalibrateScreen(nav: AppNavigator, vm: CalibrateViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val held by vm.held.collectAsStateWithLifecycle()
    val fake by vm.fake.collectAsStateWithLifecycle()
    val goBack = { if (!vm.previous()) nav.back() }

    OnKeyNav { k ->
        if (ui.capturing) return@OnKeyNav  // every key is an answer right now
        when (k) {
            KeyNav.Confirm -> primaryAction(ui, vm, nav)
            else -> Unit
        }
    }

    // While capturing, the lowest C must not mean "Back": no AppScreen back key, a Cancel button instead.
    AppScreen(
        title = "Set up your keyboard",
        onBack = if (ui.capturing) null else goBack,
        actions = { if (ui.capturing) TextButton(onClick = { vm.previous() }) { Text("Cancel") } },
    ) { pad ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(pad)) {
            val wide = maxWidth >= 600.dp
            Row(Modifier.fillMaxSize()) {
                if (wide) {
                    StepList(ui.step, Modifier.width(220.dp).padding(Spacing.m))
                }
                Column(
                    Modifier.weight(1f).fillMaxSize().verticalScroll(rememberScrollState()).padding(Spacing.m),
                    verticalArrangement = Arrangement.spacedBy(Spacing.m),
                ) {
                    if (!wide) {
                        Text("Step ${ui.step.ordinal + 1} of ${CalStep.entries.size}: ${ui.step.title}", style = MaterialTheme.typography.labelLarge)
                        LinearProgressIndicator(progress = { (ui.step.ordinal + 1f) / CalStep.entries.size }, modifier = Modifier.fillMaxWidth())
                    }
                    Card(Modifier.fillMaxWidth().widthIn(max = 720.dp)) {
                        Column(Modifier.padding(Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
                            when (ui.step) {
                                CalStep.DETECT -> DetectStep(ui, onConnect = { nav.go(Routes.CONNECT) })
                                CalStep.RANGE -> RangeStep(ui, held, vm, demo = fake != null)
                                CalStep.LATENCY -> LatencyStep(ui, vm)
                                CalStep.VELOCITY -> VelocityStep(ui, vm)
                                CalStep.SAVE -> SaveStep(ui, vm)
                            }
                        }
                    }
                    if (fake != null && ui.step != CalStep.RANGE && ui.capturing) DemoKeys(held, vm, soft = ui.step == CalStep.VELOCITY && ui.velocityPhase == VelocityPhase.SOFT)
                    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                        if (ui.step != CalStep.DETECT && !ui.capturing) OutlinedButton(onClick = { vm.previous() }) { Text("Back") }
                        if (!ui.capturing) Button(onClick = { primaryAction(ui, vm, nav) }, enabled = primaryEnabled(ui)) { Text(primaryLabel(ui)) }
                    }
                    if (!ui.capturing && ui.connected != null) {
                        Text("Tip: the highest C on your keyboard also presses this button.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

private fun primaryLabel(ui: CalibrateUi): String = when (ui.step) {
    CalStep.DETECT -> "Start"
    CalStep.RANGE -> if (ui.range == null) "Skip" else "Next"
    CalStep.LATENCY -> when (ui.latencyPhase) {
        LatencyPhase.READY -> "Start clicks"
        LatencyPhase.FAILED -> "Try again"
        else -> "Next"
    }
    CalStep.VELOCITY -> if (ui.curve == null) "Skip" else "Next"
    CalStep.SAVE -> "Save profile"
}

private fun primaryEnabled(ui: CalibrateUi): Boolean = when (ui.step) {
    CalStep.DETECT -> ui.connected != null
    else -> true
}

private fun primaryAction(ui: CalibrateUi, vm: CalibrateViewModel, nav: AppNavigator) {
    if (!primaryEnabled(ui)) return
    when (ui.step) {
        CalStep.LATENCY -> when (ui.latencyPhase) {
            LatencyPhase.READY, LatencyPhase.FAILED -> vm.startLatency()
            else -> vm.next()
        }
        CalStep.SAVE -> vm.save { nav.back() }
        else -> vm.next()
    }
}

@Composable
private fun StepList(current: CalStep, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
        CalStep.entries.forEach { s ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(28.dp).clip(CircleShape).background(if (s.ordinal <= current.ordinal) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("${s.ordinal + 1}", color = if (s.ordinal <= current.ordinal) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.width(Spacing.s))
                Text(s.title, fontWeight = if (s == current) FontWeight.SemiBold else FontWeight.Normal)
            }
        }
    }
}

@Composable
private fun ColumnScope.DetectStep(ui: CalibrateUi, onConnect: () -> Unit) {
    Text("Your keyboard", style = MaterialTheme.typography.headlineSmall)
    when (val c = ui.connection) {
        is ConnectionState.Connected -> {
            Text(if (c.type == ConnectionType.FAKE) "Demo mode: the fake keyboard stands in for a real one, with touch keys on screen." else "${c.deviceName} is connected over ${c.type.label()}.")
            if (ui.existing != null) Text("It already has a profile. Recalibrating replaces its settings; you can skip any step to keep the current value.", style = MaterialTheme.typography.bodyMedium)
            Text("Next you'll press the lowest and highest keys, tap along to some clicks, then play softly and loudly. It takes about a minute.", style = MaterialTheme.typography.bodyMedium)
        }
        is ConnectionState.Connecting -> Text("Connecting to ${c.deviceName}…")
        else -> {
            Text("No keyboard is connected yet. Plug in your keyboard with a USB cable, or choose Bluetooth or the microphone.")
            OutlinedButton(onClick = onConnect) { Text("Connection settings") }
        }
    }
}

/** Touch keys for the demo keyboard (no hardware): soft presses for the "softest" step, firm otherwise. */
@Composable
private fun DemoKeys(held: Set<Int>, vm: CalibrateViewModel, soft: Boolean) {
    Text("Demo keyboard: tap the keys", style = MaterialTheme.typography.bodySmall)
    KeyboardStrip(held, lowest = 48, highest = 72, height = 96.dp, onPress = { vm.pressKey(it, if (soft) 24 else 104) }, onRelease = vm::releaseKey)
}

@Composable
private fun ColumnScope.RangeStep(ui: CalibrateUi, held: Set<Int>, vm: CalibrateViewModel, demo: Boolean) {
    Text("Key range", style = MaterialTheme.typography.headlineSmall)
    Text(
        when (ui.rangePhase) {
            RangePhase.LOWEST -> "Press the lowest key on your keyboard."
            RangePhase.HIGHEST -> "Now press the highest key."
            RangePhase.DONE -> ui.range?.let { r ->
                (r.preset?.let { "${it.keys}-key keyboard" } ?: "${r.keys} keys") + ": ${Pitch.name(r.lowest)} to ${Pitch.name(r.highest)}"
            } ?: ""
        },
        style = MaterialTheme.typography.titleMedium,
    )
    if (ui.pressedLowest != null && ui.rangePhase == RangePhase.HIGHEST) Text("Lowest: ${Pitch.name(ui.pressedLowest)}", style = NumericStyle)
    KeyboardStrip(
        held, lowest = 21, highest = 108, markedLow = ui.range?.lowest ?: ui.pressedLowest, markedHigh = ui.range?.highest, height = 72.dp,
        onPress = if (demo) ({ vm.pressKey(it, 90) }) else null,
        onRelease = if (demo) vm::releaseKey else null,
    )
    Text("Or pick your keyboard's size:", style = MaterialTheme.typography.bodyMedium)
    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
        listOf(61, 76, 88).forEach { k ->
            FilterChip(selected = ui.range?.preset?.keys == k, onClick = { vm.choosePreset(k) }, label = { Text("$k keys") })
        }
    }
    if (ui.rangePhase == RangePhase.DONE) TextButton(onClick = vm::redoRange) { Text("Press the keys again") }
    if (ui.range == null && ui.existing != null) Text("Skipping keeps ${ui.existing.keyCount} keys.", style = MaterialTheme.typography.bodySmall)
    else if (ui.range == null) Text("Skipping uses ${KeyRange.PRESETS[1].label}.", style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun ColumnScope.LatencyStep(ui: CalibrateUi, vm: CalibrateViewModel) {
    Text("Timing", style = MaterialTheme.typography.headlineSmall)
    when (ui.latencyPhase) {
        LatencyPhase.NOT_NEEDED -> Text("The microphone's notes are timed from the audio clock itself, so there's nothing to calibrate here.")
        LatencyPhase.READY -> {
            Text("You'll hear 4 count-in clicks, then ${CalibrateViewModel.LATENCY_BEATS} more. Tap any one key exactly on each click after the count-in.")
            Text("Use the phone speaker or wired headphones: Bluetooth headphones add their own delay.", style = MaterialTheme.typography.bodySmall)
        }
        LatencyPhase.COUNT_IN, LatencyPhase.TAPPING -> {
            Text(if (ui.latencyPhase == LatencyPhase.COUNT_IN) "Get ready…" else "Tap along: ${ui.beatsDone} / ${CalibrateViewModel.LATENCY_BEATS}", style = MaterialTheme.typography.titleMedium)
            BeatPulse(ui.beat, ui.beatsDone, ui.latencyPhase == LatencyPhase.COUNT_IN)
            Text("Taps heard: ${ui.taps}", style = NumericStyle)
        }
        LatencyPhase.DONE -> ui.latency?.let { r ->
            Text("Your keyboard's notes arrive ${fmt(r.offsetMs)} ms ${if (r.offsetMs >= 0) "late" else "early"}; the app will correct for it.", style = MaterialTheme.typography.titleMedium)
            Text("Based on ${r.usedTaps} taps, spread ±${fmt(r.stdDevMs)} ms.", style = NumericStyle)
            if (!r.isConsistent) Text("The taps were quite uneven. Try again for a more accurate result.", color = MaterialTheme.colorScheme.error)
            TextButton(onClick = vm::startLatency) { Text("Measure again") }
        }
        LatencyPhase.FAILED -> Text(ui.latencyMessage ?: "That didn't work.", color = MaterialTheme.colorScheme.error)
    }
    if (ui.latencyPhase == LatencyPhase.READY || ui.latencyPhase == LatencyPhase.FAILED) {
        TextButton(onClick = vm::skipLatency) { Text(if (ui.existing != null) "Skip (keep ${fmt(ui.existing.latencyOffsetMs)} ms)" else "Skip") }
    }
}

@Composable
private fun BeatPulse(beat: Int, count: Int, countIn: Boolean) {
    val scale = remember { Animatable(1f) }
    LaunchedEffect(count, beat) {
        if (beat < 0) return@LaunchedEffect
        scale.snapTo(1.35f)
        scale.animateTo(1f, tween(250))
    }
    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.m), verticalAlignment = Alignment.CenterVertically) {
        for (i in 0 until 4) {
            val on = i == beat
            Box(
                Modifier.size(28.dp).scale(if (on) scale.value else 1f).clip(CircleShape)
                    .background(
                        when {
                            on && countIn -> MaterialTheme.colorScheme.secondary
                            on -> MaterialTheme.colorScheme.primary
                            else -> MaterialTheme.colorScheme.surfaceVariant
                        },
                    ),
            )
        }
    }
}

@Composable
private fun ColumnScope.VelocityStep(ui: CalibrateUi, vm: CalibrateViewModel) {
    Text("Touch", style = MaterialTheme.typography.headlineSmall)
    when (ui.velocityPhase) {
        VelocityPhase.SOFT -> {
            Text("Play ${CalibrateViewModel.VELOCITY_SAMPLES} notes as softly as you can while still making a sound.", style = MaterialTheme.typography.titleMedium)
            Progress(ui.soft.size)
        }
        VelocityPhase.LOUD -> {
            Text("Now play ${CalibrateViewModel.VELOCITY_SAMPLES} notes as loudly as you comfortably can.", style = MaterialTheme.typography.titleMedium)
            Progress(ui.loud.size)
        }
        VelocityPhase.DONE -> {
            val soft = VelocityCurve.median(ui.soft)
            val loud = VelocityCurve.median(ui.loud)
            Text("Softest ≈ $soft, loudest ≈ $loud (raw). Your soft playing now reads as pp and your loud playing as ff.")
            ui.curve?.let { CurvePreview(it) }
            TextButton(onClick = vm::redoVelocity) { Text("Play again") }
        }
    }
}

@Composable
private fun Progress(n: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
        for (i in 0 until CalibrateViewModel.VELOCITY_SAMPLES) {
            Box(Modifier.size(16.dp).clip(CircleShape).background(if (i < n) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant))
        }
    }
}

@Composable
private fun CurvePreview(curve: List<Int>) {
    val line = MaterialTheme.colorScheme.primary
    val grid = MaterialTheme.colorScheme.outlineVariant
    Canvas(Modifier.fillMaxWidth(0.6f).aspectRatio(1.6f)) {
        val w = size.width
        val h = size.height
        drawLine(grid, Offset(0f, h), Offset(w, 0f))  // identity for reference
        val path = Path()
        for (i in 0 until 128) {
            val x = i / 127f * w
            val y = h - curve[i] / 127f * h
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, line, style = Stroke(width = 3.dp.toPx()))
    }
    Text("Raw velocity → app velocity", style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun ColumnScope.SaveStep(ui: CalibrateUi, vm: CalibrateViewModel) {
    val draft = vm.draft()
    Text("Save", style = MaterialTheme.typography.headlineSmall)
    OutlinedTextField(value = ui.name, onValueChange = vm::setName, label = { Text("Keyboard name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    if (draft != null) {
        Text("${draft.keyCount} keys: ${Pitch.name(draft.lowestNote)}–${Pitch.name(draft.highestNote)}", style = NumericStyle)
        Text(
            if (draft.connectionType == ConnectionType.MICROPHONE) "Timing: from the audio clock"
            else "Latency offset: ${fmt(draft.latencyOffsetMs)} ms",
            style = NumericStyle,
        )
        Text(if (draft.velocityCurve.size == 128) "Touch: calibrated" else "Touch: as the keyboard sends it", style = NumericStyle)
        Spacer(Modifier.height(Spacing.xs))
        Text("This profile is used whenever this keyboard connects.", style = MaterialTheme.typography.bodySmall)
    }
}
