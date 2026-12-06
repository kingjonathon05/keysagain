package app.keysagain.progress.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import app.keysagain.data.progress.ProgressMath
import app.keysagain.model.SkillAxis
import app.keysagain.model.SkillSnapshot
import java.time.format.DateTimeFormatter
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Eight-axis skill radar with a history slider. The selected snapshot is filled; the first snapshot is
 * outlined behind it so growth is visible at a glance. Paths, label layouts and trig are cached; the draw
 * pass only fills the reused paths.
 */
@Composable
fun SkillRadarWithHistory(history: List<SkillSnapshot>, modifier: Modifier = Modifier) {
    if (history.isEmpty()) {
        Text("Your skill radar appears after your first scored session.", style = MaterialTheme.typography.bodyMedium, modifier = modifier)
        return
    }
    var index by remember(history.size) { mutableIntStateOf(history.lastIndex) }
    val current = history[index.coerceIn(0, history.lastIndex)]
    val baseline = history.first()
    Column(modifier) {
        SkillRadar(
            values = remember(current) { ProgressUiModel.radarValues(current) },
            baseline = remember(baseline, index) { if (index > 0) ProgressUiModel.radarValues(baseline) else null },
            modifier = Modifier.fillMaxWidth().aspectRatio(1.15f),
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(ProgressMath.date(current.epochDay).format(DATE), style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
            if (index > 0) Text("Outline: ${ProgressMath.date(baseline.epochDay).format(DATE)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (history.size > 1) {
            Slider(
                value = index.toFloat(),
                onValueChange = { index = it.roundToInt().coerceIn(0, history.lastIndex) },
                valueRange = 0f..history.lastIndex.toFloat(),
                steps = (history.size - 2).coerceAtLeast(0),
                modifier = Modifier.semantics { contentDescription = "Skill history" },
            )
        }
    }
}

@Composable
fun SkillRadar(values: FloatArray, baseline: FloatArray?, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val measurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelSmall.copy(color = scheme.onSurfaceVariant)
    val axes = SkillAxis.entries
    val labels = remember(measurer, labelStyle) { axes.map { measurer.measure(ProgressUiModel.axisLabel(it), labelStyle) } }
    val cos = remember { FloatArray(axes.size) { cos(-Math.PI / 2 + 2 * Math.PI * it / axes.size).toFloat() } }
    val sin = remember { FloatArray(axes.size) { sin(-Math.PI / 2 + 2 * Math.PI * it / axes.size).toFloat() } }
    val valuePath = remember { Path() }
    val basePath = remember { Path() }
    val ringPath = remember { Path() }
    val description = remember(values) { axes.joinToString { "${ProgressUiModel.axisLabel(it)} ${(values[it.ordinal] * 100).roundToInt()}" } }

    Canvas(modifier.padding(8.dp).semantics { contentDescription = "Skill radar: $description" }) {
        val maxLabel = labels.maxOf { it.size.width }.toFloat()
        val r = (minOf(size.width - 2 * maxLabel, size.height - 4 * labels[0].size.height) / 2f).coerceAtLeast(10f)
        val cx = size.width / 2f; val cy = size.height / 2f
        // Grid rings.
        for (ring in 1..4) {
            val rr = r * ring / 4f
            ringPath.reset()
            for (i in axes.indices) { val x = cx + rr * cos[i]; val y = cy + rr * sin[i]; if (i == 0) ringPath.moveTo(x, y) else ringPath.lineTo(x, y) }
            ringPath.close()
            drawPath(ringPath, scheme.outlineVariant, style = Stroke(1.dp.toPx()))
        }
        for (i in axes.indices) drawLine(scheme.outlineVariant, Offset(cx, cy), Offset(cx + r * cos[i], cy + r * sin[i]), 1.dp.toPx())

        if (baseline != null) {
            fill(basePath, baseline, cx, cy, r, cos, sin)
            drawPath(basePath, scheme.secondary, style = Stroke(1.5.dp.toPx()))
        }
        fill(valuePath, values, cx, cy, r, cos, sin)
        drawPath(valuePath, scheme.primary.copy(alpha = 0.28f))
        drawPath(valuePath, scheme.primary, style = Stroke(2.dp.toPx()))
        for (i in axes.indices) {
            val v = values[i].coerceAtLeast(0.02f)
            drawCircle(scheme.primary, 3.dp.toPx(), Offset(cx + r * v * cos[i], cy + r * v * sin[i]))
        }
        // Labels just outside the rim.
        for (i in axes.indices) {
            val l = labels[i]
            val lx = cx + (r + 6.dp.toPx()) * cos[i]
            val ly = cy + (r + 6.dp.toPx()) * sin[i]
            val ox = when { cos[i] > 0.3f -> 0f; cos[i] < -0.3f -> -l.size.width.toFloat(); else -> -l.size.width / 2f }
            val oy = when { sin[i] > 0.3f -> 0f; sin[i] < -0.3f -> -l.size.height.toFloat(); else -> -l.size.height / 2f }
            drawText(l, topLeft = Offset(lx + ox, ly + oy))
        }
    }
}

private fun fill(path: Path, v: FloatArray, cx: Float, cy: Float, r: Float, cos: FloatArray, sin: FloatArray) {
    path.reset()
    for (i in v.indices) {
        val x = cx + r * v[i] * cos[i]; val y = cy + r * v[i] * sin[i]
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    path.close()
}

private val DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM yyyy")
