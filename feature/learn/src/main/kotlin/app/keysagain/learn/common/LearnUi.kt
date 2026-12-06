package app.keysagain.learn.common

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Piano
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.filled.UsbOff
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.keysagain.model.ConnectionState
import app.keysagain.model.ConnectionType
import app.keysagain.model.SkillAxis
import app.keysagain.ui.KeyNav
import app.keysagain.ui.LocalFeedbackColors
import app.keysagain.ui.NumericStyle
import app.keysagain.ui.OnKeyNav
import app.keysagain.ui.Spacing
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Window width classes (Material breakpoints). */
enum class WidthClass { COMPACT, MEDIUM, EXPANDED }

data class LayoutInfo(val width: WidthClass, val landscape: Boolean, val maxWidth: Dp, val maxHeight: Dp) {
    /** Tablet-style two-pane layout. */
    val twoPane: Boolean get() = width == WidthClass.EXPANDED || (width == WidthClass.MEDIUM && landscape)
    val compactHeight: Boolean get() = maxHeight < 480.dp
}

/** Measures the available space and hands the layout class to [content]. */
@Composable
fun Adaptive(modifier: Modifier = Modifier, content: @Composable (LayoutInfo) -> Unit) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val w = when { maxWidth < 600.dp -> WidthClass.COMPACT; maxWidth < 840.dp -> WidthClass.MEDIUM; else -> WidthClass.EXPANDED }
        content(LayoutInfo(w, maxWidth > maxHeight, maxWidth, maxHeight))
    }
}

/**
 * Screen frame for learning screens. Unlike the shared AppScreen, the lowest-C Back key can be
 * disabled while a take is running (practice owns every key then).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LearnScreen(
    title: String,
    onBack: (() -> Unit)?,
    keyBackEnabled: Boolean = true,
    subtitle: String? = null,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) {
    OnKeyNav { if (it == KeyNav.Back && keyBackEnabled) onBack?.invoke() }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                },
                navigationIcon = { if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
                actions = actions,
            )
        },
        content = content,
    )
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier, trailing: @Composable (() -> Unit)? = null) {
    Row(modifier.fillMaxWidth().padding(top = Spacing.m, bottom = Spacing.s), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        trailing?.invoke()
    }
}

@Composable
fun ModuleCard(title: String, subtitle: String, icon: ImageVector, onClick: () -> Unit, modifier: Modifier = Modifier, accent: Color = MaterialTheme.colorScheme.primary, selected: Boolean = false) {
    Card(
        onClick = onClick, modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)),
        border = if (selected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
    ) {
        Row(Modifier.padding(Spacing.m), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(40.dp).clip(CircleShape).background(accent.copy(alpha = 0.15f)), contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = null, tint = accent)
            }
            Spacer(Modifier.width(Spacing.m))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
fun StatTile(label: String, value: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurface) {
    Surface(modifier, shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)) {
        Column(Modifier.padding(horizontal = Spacing.m, vertical = Spacing.s)) {
            Text(value, style = MaterialTheme.typography.titleLarge.merge(NumericStyle).copy(fontWeight = FontWeight.SemiBold), color = color, maxLines = 1)
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
    }
}

@Composable
fun ConnectionChip(state: ConnectionState, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val fb = LocalFeedbackColors.current
    val (label, icon, color) = when (state) {
        is ConnectionState.Connected -> Triple(state.deviceName, iconFor(state.type), fb.correct)
        is ConnectionState.Connecting -> Triple("Connecting…", iconFor(state.type), fb.late)
        is ConnectionState.Failed -> Triple("Connection failed", Icons.Filled.UsbOff, fb.wrong)
        ConnectionState.Disconnected -> Triple("Connect keyboard", Icons.Filled.UsbOff, fb.missed)
    }
    AssistChip(
        onClick = onClick, modifier = modifier.semantics { contentDescription = "Keyboard connection: $label" },
        label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = { Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(AssistChipDefaults.IconSize)) },
    )
}

private fun iconFor(t: ConnectionType): ImageVector = when (t) {
    ConnectionType.USB_MIDI, ConnectionType.USB_HOST_DRIVER -> Icons.Filled.Usb
    ConnectionType.BLUETOOTH_MIDI -> Icons.Filled.Bluetooth
    ConnectionType.MICROPHONE -> Icons.Filled.Mic
    ConnectionType.FAKE -> Icons.Filled.Piano
}

/** Large prompt text used by answer-on-the-keys screens. */
@Composable
fun PromptText(text: String, modifier: Modifier = Modifier, sub: String? = null) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
        if (sub != null) Text(sub, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}

enum class AnswerMark { NONE, RIGHT, WRONG }

/** Answer feedback banner: green for right, red for wrong. */
@Composable
fun AnswerBanner(mark: AnswerMark, text: String?, modifier: Modifier = Modifier) {
    val fb = LocalFeedbackColors.current
    val target = when (mark) { AnswerMark.RIGHT -> fb.correct; AnswerMark.WRONG -> fb.wrong; AnswerMark.NONE -> Color.Transparent }
    val bg by animateColorAsState(target.copy(alpha = if (mark == AnswerMark.NONE) 0f else 0.18f), label = "answer")
    Box(modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(bg).padding(Spacing.s), contentAlignment = Alignment.Center) {
        Text(text ?: " ", style = MaterialTheme.typography.titleMedium, color = if (mark == AnswerMark.NONE) MaterialTheme.colorScheme.onSurfaceVariant else target)
    }
}

/** Progress through a set of questions. */
@Composable
fun QuizProgress(done: Int, total: Int, correct: Int, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth()) {
        LinearProgressIndicator(progress = { if (total == 0) 0f else done.toFloat() / total }, modifier = Modifier.fillMaxWidth())
        Text("$done / $total · $correct correct", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Spacing.xs))
    }
}

val SkillAxis.label: String get() = when (this) {
    SkillAxis.TREBLE_READING -> "Treble"
    SkillAxis.BASS_READING -> "Bass"
    SkillAxis.RHYTHM -> "Rhythm"
    SkillAxis.TECHNIQUE -> "Technique"
    SkillAxis.HARMONY -> "Harmony"
    SkillAxis.EAR -> "Ear"
    SkillAxis.HAND_INDEPENDENCE -> "Hands"
    SkillAxis.REPERTOIRE -> "Repertoire"
}

/** Eight-axis skill radar (0..100). [previous] draws a faint comparison polygon. */
@Composable
fun SkillRadar(scores: Map<SkillAxis, Double>, modifier: Modifier = Modifier, previous: Map<SkillAxis, Double>? = null) {
    val axes = SkillAxis.entries
    val primary = MaterialTheme.colorScheme.primary
    val grid = MaterialTheme.colorScheme.outlineVariant
    val prevColor = MaterialTheme.colorScheme.secondary
    val labelStyle = MaterialTheme.typography.labelSmall
    val onSurface = MaterialTheme.colorScheme.onSurfaceVariant
    Box(modifier.semantics { contentDescription = "Skill radar: " + axes.joinToString { "${it.label} ${(scores[it] ?: 0.0).toInt()}" } }) {
        Canvas(Modifier.fillMaxSize().padding(28.dp)) {
            val c = Offset(size.width / 2, size.height / 2)
            val r = minOf(size.width, size.height) / 2
            fun point(i: Int, v: Double): Offset {
                val a = -PI / 2 + 2 * PI * i / axes.size
                val rr = r * (v / 100.0).coerceIn(0.0, 1.0).toFloat()
                return Offset(c.x + rr * cos(a).toFloat(), c.y + rr * sin(a).toFloat())
            }
            for (ring in 1..4) {
                val p = Path()
                for (i in axes.indices) { val pt = point(i, ring * 25.0); if (i == 0) p.moveTo(pt.x, pt.y) else p.lineTo(pt.x, pt.y) }
                p.close(); drawPath(p, grid, style = Stroke(1.dp.toPx()))
            }
            for (i in axes.indices) drawLine(grid, c, point(i, 100.0), 1.dp.toPx())
            fun poly(values: Map<SkillAxis, Double>, color: Color, fill: Boolean) {
                val p = Path()
                axes.forEachIndexed { i, ax -> val pt = point(i, values[ax] ?: 0.0); if (i == 0) p.moveTo(pt.x, pt.y) else p.lineTo(pt.x, pt.y) }
                p.close()
                if (fill) drawPath(p, color.copy(alpha = 0.25f))
                drawPath(p, color, style = Stroke(2.dp.toPx()))
            }
            previous?.let { poly(it, prevColor.copy(alpha = 0.7f), false) }
            poly(scores, primary, true)
        }
        // Axis labels around the chart.
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val w = maxWidth; val h = maxHeight
            axes.forEachIndexed { i, ax ->
                val a = -PI / 2 + 2 * PI * i / axes.size
                val rx = (w.value / 2 - 14) * cos(a).toFloat()
                val ry = (h.value / 2 - 10) * sin(a).toFloat()
                Text(
                    ax.label, style = labelStyle, color = onSurface,
                    modifier = Modifier.align(Alignment.Center).offset(rx.dp, ry.dp),
                )
            }
        }
    }
}


/** Simple horizontal bar for 0..1 values. */
@Composable
fun MeterBar(value: Float, color: Color, modifier: Modifier = Modifier, height: Dp = 8.dp) {
    Box(modifier.height(height).clip(RoundedCornerShape(height / 2)).background(MaterialTheme.colorScheme.surfaceVariant)) {
        Box(Modifier.fillMaxWidth(value.coerceIn(0f, 1f)).height(height).background(color))
    }
}

@Composable
fun EmptyState(title: String, body: String, modifier: Modifier = Modifier, action: @Composable (() -> Unit)? = null) {
    Column(modifier.fillMaxWidth().padding(Spacing.l), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        action?.invoke()
    }
}
