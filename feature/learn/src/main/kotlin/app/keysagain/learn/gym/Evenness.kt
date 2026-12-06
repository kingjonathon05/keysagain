package app.keysagain.learn.gym

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import app.keysagain.model.Hand
import app.keysagain.model.ScoredNote
import app.keysagain.ui.LocalFeedbackColors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class NotePoint(val index: Int, val pitch: Int, val finger: Int?, val hand: Hand?, val deviationMs: Double, val velocity: Int)

data class FingerStat(val hand: Hand, val finger: Int, val count: Int, val meanDeviationMs: Double, val timingSdMs: Double, val meanVelocity: Double, val velocitySd: Double)

data class Evenness(
    val points: List<NotePoint>,
    val fingers: List<FingerStat>,
    /** Timing spread around the player's own average offset (ms). */
    val timingSdMs: Double,
    val velocitySd: Double,
    val meanVelocity: Double,
    /** 0..100, higher is more even. */
    val score: Double,
    val weakestFinger: FingerStat?,
)

/**
 * Evenness analysis for technique runs: timing deviation and loudness per note and per finger.
 * Timing is measured relative to the player's mean offset, so a constant lag doesn't count as uneven.
 */
object EvennessAnalysis {
    fun analyze(notes: List<ScoredNote>): Evenness {
        val matched = notes.filter { it.expectedNoteId != null && it.playedPitch != null && it.playedPitch == it.expectedPitch && it.timingErrorMs != null && it.velocity != null }
            .sortedBy { it.playedAtNanos ?: 0L }
        if (matched.isEmpty()) return Evenness(emptyList(), emptyList(), 0.0, 0.0, 0.0, 0.0, null)
        val meanOffset = matched.sumOf { it.timingErrorMs!! } / matched.size
        val points = matched.mapIndexed { i, n -> NotePoint(i, n.playedPitch!!, n.finger, n.hand, n.timingErrorMs!! - meanOffset, n.velocity!!) }
        val timingSd = sd(points.map { it.deviationMs })
        val velocities = points.map { it.velocity.toDouble() }
        val velSd = sd(velocities)
        val fingers = points.filter { it.finger != null && it.hand != null }.groupBy { it.hand!! to it.finger!! }.map { (k, list) ->
            FingerStat(k.first, k.second, list.size, list.map { it.deviationMs }.average(), sd(list.map { it.deviationMs }),
                list.map { it.velocity.toDouble() }.average(), sd(list.map { it.velocity.toDouble() }))
        }.sortedWith(compareBy({ it.hand }, { it.finger }))
        val meanVel = velocities.average()
        // A finger stands out when it is consistently off the beat or off the average loudness.
        val weakest = fingers.filter { it.count >= 2 }.maxByOrNull { abs(it.meanDeviationMs) / 20.0 + abs(it.meanVelocity - meanVel) / 8.0 }
        val score = (100.0 - timingSd * 0.9 - velSd * 1.2).coerceIn(0.0, 100.0)
        return Evenness(points, fingers, timingSd, velSd, meanVel, score, weakest)
    }

    fun sd(v: List<Double>): Double {
        if (v.size < 2) return 0.0
        val m = v.average()
        return sqrt(v.sumOf { (it - m) * (it - m) } / (v.size - 1))
    }
}

/** Signed per-note timing deviation bars (early up, late down). */
@Composable
fun TimingBars(points: List<NotePoint>, modifier: Modifier = Modifier, rangeMs: Double = 120.0) {
    val fb = LocalFeedbackColors.current
    val axis = MaterialTheme.colorScheme.outlineVariant
    Column(modifier) {
        Text("Timing per note (vs your average)", style = MaterialTheme.typography.labelMedium)
        Canvas(Modifier.fillMaxWidth().height(120.dp).semantics { contentDescription = "Timing deviation per note" }) {
            val mid = size.height / 2
            drawLine(axis, Offset(0f, mid), Offset(size.width, mid), 1.dp.toPx())
            if (points.isEmpty()) return@Canvas
            val w = size.width / points.size
            points.forEachIndexed { i, p ->
                val h = (p.deviationMs.coerceIn(-rangeMs, rangeMs) / rangeMs * mid).toFloat()
                val color = when { abs(p.deviationMs) < 20 -> fb.correct; p.deviationMs < 0 -> fb.early; else -> fb.late }
                val top = if (h < 0) mid + h else mid
                drawRect(color, topLeft = Offset(i * w + w * 0.15f, top), size = Size(w * 0.7f, abs(h).coerceAtLeast(1.5f)))
            }
        }
    }
}

/** Velocity per note as a line, with the average dashed. */
@Composable
fun VelocityLine(points: List<NotePoint>, meanVelocity: Double, modifier: Modifier = Modifier) {
    val line = MaterialTheme.colorScheme.primary
    val axis = MaterialTheme.colorScheme.outlineVariant
    Column(modifier) {
        Text("Loudness per note", style = MaterialTheme.typography.labelMedium)
        Canvas(Modifier.fillMaxWidth().height(100.dp).semantics { contentDescription = "Velocity per note" }) {
            if (points.size < 2) return@Canvas
            val lo = (points.minOf { it.velocity } - 10).coerceAtLeast(0).toFloat()
            val hi = (points.maxOf { it.velocity } + 10).coerceAtMost(127).toFloat()
            fun y(v: Double) = size.height - ((v.toFloat() - lo) / max(1f, hi - lo)) * size.height
            val avgY = y(meanVelocity)
            drawLine(axis, Offset(0f, avgY), Offset(size.width, avgY), 1.dp.toPx(), pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(8f, 8f)))
            val step = size.width / (points.size - 1)
            val path = Path()
            points.forEachIndexed { i, p -> val x = i * step; val yy = y(p.velocity.toDouble()); if (i == 0) path.moveTo(x, yy) else path.lineTo(x, yy) }
            drawPath(path, line, style = Stroke(2.dp.toPx()))
        }
    }
}

/** Per-finger bars: timing spread and loudness difference from average. */
@Composable
fun FingerChart(fingers: List<FingerStat>, meanVelocity: Double, modifier: Modifier = Modifier) {
    val fb = LocalFeedbackColors.current
    val label = MaterialTheme.colorScheme.onSurfaceVariant
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.labelSmall
    Column(modifier) {
        Text("By finger (timing spread / loudness vs average)", style = MaterialTheme.typography.labelMedium)
        if (fingers.isEmpty()) { Text("Fingering isn't known for this exercise.", style = MaterialTheme.typography.bodySmall); return }
        Canvas(Modifier.fillMaxWidth().height(140.dp).semantics { contentDescription = fingers.joinToString { "${it.hand.name.first()}${it.finger}: ±${it.timingSdMs.roundToInt()} ms, ${(it.meanVelocity - meanVelocity).roundToInt()} velocity" } }) {
            val labelH = 16.dp.toPx()
            val chartH = size.height - labelH
            val mid = chartH / 2
            val slot = size.width / fingers.size
            val maxSd = max(30.0, fingers.maxOf { it.timingSdMs })
            fingers.forEachIndexed { i, f ->
                val x = i * slot
                val sdH = (f.timingSdMs / maxSd * mid).toFloat()
                drawRect((if (f.hand == Hand.RIGHT) fb.rightHand else fb.leftHand), topLeft = Offset(x + slot * 0.15f, mid - sdH), size = Size(slot * 0.3f, sdH))
                val dv = (f.meanVelocity - meanVelocity).coerceIn(-30.0, 30.0)
                val vh = (abs(dv) / 30.0 * mid).toFloat()
                drawRect(if (dv >= 0) fb.late else fb.early, topLeft = Offset(x + slot * 0.55f, if (dv >= 0) mid - vh else mid), size = Size(slot * 0.3f, vh.coerceAtLeast(1.5f)))
                val t = measurer.measure("${if (f.hand == Hand.RIGHT) "R" else "L"}${f.finger}", TextStyle(fontSize = style.fontSize, color = label))
                drawText(t, topLeft = Offset(x + slot / 2 - t.size.width / 2f, chartH + 2f))
            }
            drawLine(Color.Gray.copy(alpha = 0.4f), Offset(0f, mid), Offset(size.width, mid), 1f)
        }
    }
}
