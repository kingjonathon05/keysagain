package app.keysagain.learn.practice

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.keysagain.learn.common.MeterBar
import app.keysagain.learn.common.StatTile
import app.keysagain.model.SessionSummary
import app.keysagain.ui.FeedbackColors
import app.keysagain.ui.LocalFeedbackColors
import app.keysagain.ui.NumericStyle
import app.keysagain.ui.Spacing
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

fun FeedbackKind.color(fb: FeedbackColors): Color = when (this) {
    FeedbackKind.GOOD -> fb.correct
    FeedbackKind.EARLY -> fb.early
    FeedbackKind.LATE -> fb.late
    FeedbackKind.WRONG, FeedbackKind.EXTRA -> fb.wrong
    FeedbackKind.MISSED -> fb.missed
    FeedbackKind.SHORT, FeedbackKind.LONG -> fb.late
    FeedbackKind.LOUD, FeedbackKind.SOFT -> fb.early
}

/**
 * Overlay drawn over the falling notes / sheet: count-in, latest per-note feedback, streak and a beat
 * indicator. The beat dots redraw every frame in the draw phase only (no recomposition, no allocation).
 */
@Composable
fun FeedbackOverlay(
    live: LiveState,
    beatPosition: () -> Double,
    countInBeatsLeft: () -> Int,
    beatsPerBar: Int,
    modifier: Modifier = Modifier,
) {
    val fb = LocalFeedbackColors.current
    val running = live.phase == Phase.COUNT_IN || live.phase == Phase.PLAYING
    var frame by remember { mutableLongStateOf(0L) }
    LaunchedEffect(running) { while (running) withFrameNanos { frame = it } }
    Box(modifier.fillMaxSize()) {
        // Latest feedback, top centre.
        val latest = live.feedback.firstOrNull()
        AnimatedContent(
            targetState = latest, modifier = Modifier.align(Alignment.TopCenter).padding(top = Spacing.m),
            transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "feedback",
        ) { item ->
            if (item != null && running) {
                val c = item.kind.color(fb)
                Surface(shape = RoundedCornerShape(20.dp), color = c.copy(alpha = 0.92f), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                    Row(Modifier.padding(horizontal = Spacing.m, vertical = Spacing.s), verticalAlignment = Alignment.CenterVertically) {
                        Text(item.title, color = Color.White, fontWeight = FontWeight.SemiBold)
                        item.detail?.let { Text("  $it", color = Color.White.copy(alpha = 0.9f), style = NumericStyle) }
                    }
                }
            }
        }
        // Streak, top end.
        if (running && live.streak >= 5) {
            Surface(Modifier.align(Alignment.TopEnd).padding(Spacing.m), shape = RoundedCornerShape(12.dp), color = fb.correct.copy(alpha = 0.18f)) {
                Text("${live.streak} in a row", color = fb.correct, modifier = Modifier.padding(horizontal = Spacing.s, vertical = Spacing.xs), style = MaterialTheme.typography.labelLarge)
            }
        }
        live.message?.let {
            Text(it, modifier = Modifier.align(Alignment.BottomCenter).padding(Spacing.m), style = MaterialTheme.typography.labelLarge, color = fb.correct)
        }
        // Count-in number, centre.
        if (live.phase == Phase.COUNT_IN) {
            // Re-evaluated every frame, but recomposes only when the number changes.
            val countIn by remember { derivedStateOf { frame; countInBeatsLeft() } }
            if (countIn > 0) {
                Surface(Modifier.align(Alignment.Center).size(120.dp), shape = RoundedCornerShape(60.dp), color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f)) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(countIn.toString(), fontSize = 64.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
        // Beat dots, bottom start.
        if (running) {
            val accent = MaterialTheme.colorScheme.primary
            val dim = MaterialTheme.colorScheme.outlineVariant
            Canvas(Modifier.align(Alignment.BottomStart).padding(Spacing.m).size(width = (beatsPerBar * 18).dp, height = 14.dp)) {
                frame
                val pos = beatPosition()
                if (!pos.isNaN()) {
                    val beat = floor(pos).toLong()
                    val inBar = Math.floorMod(beat, beatsPerBar.toLong()).toInt()
                    val frac = (pos - beat).toFloat()
                    val r = size.height / 2
                    for (i in 0 until beatsPerBar) {
                        val active = i == inBar
                        val alpha = if (active) 1f - frac * 0.6f else 1f
                        drawCircle(if (active) accent.copy(alpha = alpha) else dim, radius = if (i == 0) r else r * 0.75f, center = Offset(r + i * size.width / beatsPerBar, r))
                    }
                }
            }
        }
    }
}

/** Recent timing errors as dots around the on-time line (early above, late below). */
@Composable
fun TimingStrip(values: List<Double>, modifier: Modifier = Modifier, windowMs: Double = 60.0, rangeMs: Double = 200.0) {
    val fb = LocalFeedbackColors.current
    val grid = MaterialTheme.colorScheme.outlineVariant
    Canvas(modifier.semantics { contentDescription = "Recent timing: " + values.takeLast(8).joinToString { "${it.roundToInt()} ms" } }) {
        val midY = size.height / 2
        val band = (windowMs / rangeMs * midY).toFloat()
        drawRect(fb.correct.copy(alpha = 0.10f), topLeft = Offset(0f, midY - band), size = androidx.compose.ui.geometry.Size(size.width, band * 2))
        drawLine(grid, Offset(0f, midY), Offset(size.width, midY), 1.dp.toPx())
        if (values.isEmpty()) return@Canvas
        val step = size.width / maxOf(values.size, 16)
        values.forEachIndexed { i, v ->
            val y = midY + (v.coerceIn(-rangeMs, rangeMs) / rangeMs * midY).toFloat()
            val c = when { abs(v) <= windowMs -> fb.correct; v < 0 -> fb.early; else -> fb.late }
            drawCircle(c, radius = 4.dp.toPx(), center = Offset(step * (i + 0.5f), y))
        }
    }
}

/** Live counters + timing strip + feedback log (the tablet side pane, or a phone sheet). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LiveStatsPanel(live: LiveState, modifier: Modifier = Modifier) {
    val fb = LocalFeedbackColors.current
    Column(modifier, verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
            StatTile("correct", live.correct.toString(), color = fb.correct)
            StatTile("wrong", live.wrong.toString(), color = fb.wrong)
            StatTile("missed", live.missed.toString(), color = fb.missed)
            StatTile("early", live.early.toString(), color = fb.early)
            StatTile("late", live.late.toString(), color = fb.late)
            StatTile("best run", live.bestStreak.toString())
        }
        Text("Timing (early ↑ / late ↓)", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        TimingStrip(live.recentTimingMs, Modifier.fillMaxWidth().height(72.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)))
        live.lastPass?.let { p ->
            Text("Pass ${p.index} at ${p.tempoPercent}%: ${(p.summary.accuracy * 100).roundToInt()}% notes, ${(p.summary.timingScore * 100).roundToInt()}% on time", style = MaterialTheme.typography.bodySmall)
        }
        Text("Recent feedback", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (live.feedback.isEmpty()) Text("Nothing to fix yet.", style = MaterialTheme.typography.bodySmall)
        live.feedback.forEach { f ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).clip(RoundedCornerShape(5.dp)).background(f.kind.color(fb)))
                Spacer(Modifier.width(Spacing.s))
                Text(f.title, style = MaterialTheme.typography.bodyMedium)
                f.detail?.let { Text("  $it", style = MaterialTheme.typography.bodySmall.merge(NumericStyle), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
    }
}

/** End-of-take card. */
@Composable
fun TakeResultCard(
    score: Double,
    summary: SessionSummary,
    saved: Boolean,
    modifier: Modifier = Modifier,
    onAgain: () -> Unit,
    onLoopWeak: (() -> Unit)?,
    onPlayback: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    val fb = LocalFeedbackColors.current
    Card(modifier) {
        Column(Modifier.padding(Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${score.roundToInt()}", style = MaterialTheme.typography.displaySmall, color = if (score >= 85) fb.correct else if (score >= 60) fb.late else fb.wrong)
                Spacer(Modifier.width(Spacing.s))
                Column(Modifier.weight(1f)) {
                    Text(verdictLine(score), style = MaterialTheme.typography.titleMedium)
                    Text(if (saved) "Saved with recording" else "Not saved (nothing played)", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Metric("Notes", summary.accuracy, "${summary.notesCorrect}/${summary.notesExpected}", fb.correct)
            Metric("Timing", summary.timingScore, "±${summary.timingStdDevMs.roundToInt()} ms, mean ${summary.meanTimingErrorMs.roundToInt()} ms", fb.early)
            Metric("Dynamics", summary.dynamicsScore, null, fb.late)
            if (summary.weakMeasures.isNotEmpty()) Text("Weak bars: " + summary.weakMeasures.joinToString { (it + 1).toString() }, style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                Button(onClick = onAgain) { Text("Again") }
                if (onLoopWeak != null && summary.weakMeasures.isNotEmpty()) OutlinedButton(onClick = onLoopWeak) { Text("Loop weak bars") }
                if (onPlayback != null && saved) OutlinedButton(onClick = onPlayback) { Text("Playback") }
            }
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    }
}

@Composable
private fun Metric(label: String, value: Double, detail: String?, color: Color) {
    Column {
        Row { Text(label, style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f)); Text("${(value * 100).roundToInt()}%", style = NumericStyle) }
        MeterBar(value.toFloat(), color, Modifier.fillMaxWidth())
        detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

private fun verdictLine(score: Double) = when {
    score >= 95 -> "Superb — that's performance ready"
    score >= 85 -> "Very good"
    score >= 70 -> "Getting there"
    score >= 50 -> "Keep looping the tricky bars"
    else -> "Try it slower, hands separately"
}
