package app.keysagain.progress.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.keysagain.data.progress.ProgressMath
import java.time.format.DateTimeFormatter
import kotlin.math.floor
import kotlin.math.min

/**
 * Practice-calendar heatmap: weeks as columns, Monday at the top. Tap (or hover with a mouse on DeX)
 * a day to see its total.
 */
@Composable
fun CalendarHeatmap(grid: HeatmapGrid, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val levels = remember(scheme) {
        arrayOf(
            scheme.surfaceVariant,
            scheme.primary.copy(alpha = 0.30f),
            scheme.primary.copy(alpha = 0.55f),
            scheme.primary.copy(alpha = 0.80f),
            scheme.primary,
        )
    }
    val outline = scheme.secondary
    var selected by remember(grid) { mutableStateOf<HeatCell?>(null) }
    val activeDays = grid.cells.count { it.totalMs > 0 }

    Column(modifier) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val density = LocalDensity.current
            val labelGap = 28.dp
            val widthPx = with(density) { (maxWidth - labelGap).toPx() }
            val cellPx = min(widthPx / grid.weeks, with(density) { 22.dp.toPx() })
            val gapPx = cellPx * 0.18f
            val heightDp = with(density) { (cellPx * 7).toDp() }

            Row {
                Column(Modifier.width(labelGap).height(heightDp)) {
                    val rowH = heightDp / 7
                    listOf("M", "", "W", "", "F", "", "S").forEach {
                        Box(Modifier.height(rowH), contentAlignment = Alignment.CenterStart) {
                            Text(it, style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
                        }
                    }
                }
                Canvas(
                    Modifier
                        .width(with(density) { (cellPx * grid.weeks).toDp() })
                        .height(heightDp)
                        .semantics { contentDescription = "Practice calendar, $activeDays days practised in ${grid.weeks} weeks" }
                        .pointerInput(grid, cellPx) {
                            awaitPointerEventScope {
                                while (true) {
                                    val e = awaitPointerEvent()
                                    if (e.type == PointerEventType.Press || e.type == PointerEventType.Move || e.type == PointerEventType.Enter) {
                                        val p = e.changes.first().position
                                        val w = floor(p.x / cellPx).toInt(); val d = floor(p.y / cellPx).toInt()
                                        if (w in 0 until grid.weeks && d in 0..6) {
                                            val c = grid.cell(w, d)
                                            if (!c.inFuture) selected = c
                                        }
                                    }
                                }
                            }
                        },
                ) {
                    val size = Size(cellPx - gapPx, cellPx - gapPx)
                    val radius = CornerRadius(cellPx * 0.2f)
                    for (w in 0 until grid.weeks) {
                        for (d in 0 until 7) {
                            val c = grid.cell(w, d)
                            if (c.inFuture) continue
                            val tl = Offset(w * cellPx, d * cellPx)
                            drawRoundRect(levels[c.level], tl, size, radius)
                            if (selected?.epochDay == c.epochDay) drawRoundRect(outline, tl, size, radius, style = Stroke(width = gapPx.coerceAtLeast(1.5f)))
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            val sel = selected
            Text(
                if (sel == null) if (activeDays == 1) "1 practice day" else "$activeDays practice days" else "${ProgressMath.date(sel.epochDay).format(DAY_FORMAT)}: ${ProgressUiModel.formatMinutes(sel.totalMs)}",
                style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, modifier = Modifier.weight(1f),
            )
            Text("Less", style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
            levels.forEach { Box(Modifier.padding(horizontal = 2.dp).size(10.dp).background(it, RoundedCornerShape(2.dp))) }
            Text("More", style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
        }
    }
}

private val DAY_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE d MMM")

