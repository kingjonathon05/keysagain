package app.keysagain.importer.common

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.keysagain.model.Hand
import app.keysagain.model.Score
import app.keysagain.notation.NoteDisplayState
import app.keysagain.notation.SheetMusicView
import app.keysagain.ui.KeyNav
import app.keysagain.ui.OnKeyNav
import app.keysagain.ui.Spacing

/** Width classes from the Material window-size breakpoints, measured from the space the screen actually gets. */
enum class WidthClass { COMPACT, MEDIUM, EXPANDED }

fun widthClassOf(width: Dp): WidthClass = when {
    width < 600.dp -> WidthClass.COMPACT
    width < 840.dp -> WidthClass.MEDIUM
    else -> WidthClass.EXPANDED
}

/**
 * One pane on phones in portrait; two panes side by side on tablets and phones in landscape
 * (medium+ width, or any width wider than tall).
 */
@Composable
fun AdaptivePanes(
    modifier: Modifier = Modifier,
    primaryWeight: Float = 0.45f,
    /** On a single-pane layout, show only [secondary] (e.g. while a task is running). */
    compactShowsSecondaryOnly: Boolean = false,
    primary: @Composable ColumnScope.() -> Unit,
    secondary: (@Composable ColumnScope.() -> Unit)?,
) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val twoPane = secondary != null && (widthClassOf(maxWidth) != WidthClass.COMPACT || maxWidth > maxHeight)
        if (twoPane) {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(Spacing.m)) {
                Column(Modifier.weight(primaryWeight).fillMaxSize().verticalScroll(rememberScrollState()).padding(Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.m), content = primary)
                Column(Modifier.weight(1f - primaryWeight).fillMaxSize().verticalScroll(rememberScrollState()).padding(Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.m), content = secondary!!)
            }
        } else {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
                if (!(compactShowsSecondaryOnly && secondary != null)) primary()
                secondary?.invoke(this)
            }
        }
    }
}

/**
 * Keyboard-as-controller for a list of on-screen actions: Next/Previous move the highlight, Confirm runs it.
 * Returns the highlighted index. Back is handled by AppScreen. [onKey] receives plain note keys.
 */
@Composable
fun rememberKeyNavActions(count: Int, onConfirm: (Int) -> Unit, onKey: ((KeyNav.Key) -> Unit)? = null): Int {
    var selected by remember { mutableIntStateOf(0) }
    if (count > 0 && selected >= count) selected = 0
    OnKeyNav { k ->
        when (k) {
            KeyNav.Next -> if (count > 0) selected = (selected + 1) % count
            KeyNav.Previous -> if (count > 0) selected = (selected - 1 + count) % count
            KeyNav.Confirm -> if (count > 0) onConfirm(selected)
            is KeyNav.Key -> onKey?.invoke(k)
            KeyNav.Back -> Unit
        }
    }
    return selected
}

/** Outline that shows which control the keyboard's Confirm key will press. */
@Composable
fun Modifier.keyFocus(selected: Boolean): Modifier =
    if (selected) border(BorderStroke(3.dp, MaterialTheme.colorScheme.secondary), RoundedCornerShape(12.dp)) else this

@Composable
fun ActionCard(title: String, body: String, icon: ImageVector?, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Card(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().keyFocus(selected),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = if (selected) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
    ) {
        Row(Modifier.padding(Spacing.m), horizontalArrangement = Arrangement.spacedBy(Spacing.m)) {
            if (icon != null) androidx.compose.material3.Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
fun ProgressPanel(stage: String, fraction: Float?, onCancel: (() -> Unit)? = null) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
        Text(stage, style = MaterialTheme.typography.titleMedium)
        if (fraction == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        else LinearProgressIndicator(progress = { fraction.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
        if (onCancel != null) OutlinedButton(onClick = onCancel) { Text("Cancel") }
    }
}

@Composable
fun MessageCard(title: String, message: String, isError: Boolean = false, content: @Composable ColumnScope.() -> Unit = {}) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (isError) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerLow,
        ),
        border = if (isError) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
    ) {
        Column(Modifier.padding(Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(message, style = MaterialTheme.typography.bodyMedium)
            content()
        }
    }
}

/** Engraved preview of a score (static cursor) with a one-line summary. */
@Composable
fun ScorePreview(score: Score, modifier: Modifier = Modifier, lines: Int = 2) {
    val state = remember(score) { NoteDisplayState(score = score, showFingering = false) }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
        Text(scoreSummary(score), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SheetMusicView(state = state, positionTick = { 0L }, modifier = Modifier.fillMaxWidth().height((160 * lines).dp), linesVisible = lines)
        if (score.chordSymbols.isNotEmpty()) {
            Text(
                "Chords: " + score.chordSymbols.take(16).joinToString("  ") { it.symbol } + if (score.chordSymbols.size > 16) " …" else "",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

fun scoreSummary(score: Score): String {
    val rh = score.notes.count { it.hand == Hand.RIGHT }
    val lh = score.notes.size - rh
    val bpm = score.tempos.firstOrNull()?.bpm?.let { "${it.toInt()} BPM" } ?: ""
    val ts = score.measures.firstOrNull()?.timeSignature?.let { "${it.numerator}/${it.denominator}" } ?: ""
    return listOf("${score.measures.size} bars", ts, bpm, "$rh right-hand notes", "$lh left-hand notes").filter { it.isNotBlank() }.joinToString(" · ")
}

@Composable
fun PrimaryButton(text: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Button(onClick = onClick, enabled = enabled, modifier = modifier.keyFocus(selected)) { Text(text) }
}

@Composable
fun SecondaryButton(text: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    OutlinedButton(onClick = onClick, enabled = enabled, modifier = modifier.keyFocus(selected)) { Text(text) }
}
