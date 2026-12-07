package app.keysagain.progress.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.patrykandpatrick.vico.compose.cartesian.CartesianChartHost
import com.patrykandpatrick.vico.compose.cartesian.axis.HorizontalAxis
import com.patrykandpatrick.vico.compose.cartesian.axis.VerticalAxis
import com.patrykandpatrick.vico.compose.cartesian.data.CartesianChartModelProducer
import com.patrykandpatrick.vico.compose.cartesian.data.CartesianLayerRangeProvider
import com.patrykandpatrick.vico.compose.cartesian.data.CartesianValueFormatter
import com.patrykandpatrick.vico.compose.cartesian.data.columnModel
import com.patrykandpatrick.vico.compose.cartesian.data.lineModel
import com.patrykandpatrick.vico.compose.cartesian.layer.ColumnCartesianLayer
import com.patrykandpatrick.vico.compose.cartesian.layer.LineCartesianLayer
import com.patrykandpatrick.vico.compose.cartesian.layer.rememberColumnCartesianLayer
import com.patrykandpatrick.vico.compose.cartesian.layer.rememberLine
import com.patrykandpatrick.vico.compose.cartesian.layer.rememberLineCartesianLayer
import com.patrykandpatrick.vico.compose.cartesian.rememberCartesianChart
import com.patrykandpatrick.vico.compose.common.Fill
import com.patrykandpatrick.vico.compose.common.ProvideVicoTheme
import com.patrykandpatrick.vico.compose.common.component.rememberLineComponent
import com.patrykandpatrick.vico.compose.m3.common.rememberM3VicoTheme
import kotlin.math.roundToInt

/** Practice minutes per day or per week (Vico column chart). */
@Composable
fun MinutesChart(series: TrendSeries, modifier: Modifier = Modifier) {
    if (series.y.none { it > 0.0 }) {
        // An all-zero chart rendered axis labels like "1m 0m 0m 0m"; say it plainly instead.
        Text("No practice in this period yet. Minutes you play show up here.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier)
        return
    }
    // Whole-minute steps on the axis: round the top up to a multiple of 5 (at least 10 minutes).
    val top = remember(series) { (kotlin.math.ceil((series.y.maxOrNull() ?: 0.0) / 5.0) * 5.0).coerceAtLeast(10.0) }
    val producer = remember { CartesianChartModelProducer() }
    LaunchedEffect(series) {
        producer.runTransaction { columnModel { series(series.x, series.y) } }
    }
    val formatter = remember(series.startDay, series.stepDays) {
        CartesianValueFormatter { _, x, _ -> ProgressUiModel.dayLabel(series.startDay, x.roundToInt(), series.stepDays) }
    }
    val spacing = if (series.stepDays == 1) 7 else 2
    ProvideVicoTheme(rememberM3VicoTheme()) {
        CartesianChartHost(
            rememberCartesianChart(
                rememberColumnCartesianLayer(
                    ColumnCartesianLayer.ColumnProvider.series(
                        rememberLineComponent(fill = Fill(MaterialTheme.colorScheme.primary), thickness = if (series.stepDays == 1) 6.dp else 14.dp),
                    ),
                    rangeProvider = remember(top) { CartesianLayerRangeProvider.fixed(minY = 0.0, maxY = top) },
                ),
                startAxis = VerticalAxis.rememberStart(valueFormatter = CartesianValueFormatter.decimal(0, suffix = "m")),
                bottomAxis = HorizontalAxis.rememberBottom(
                    valueFormatter = formatter,
                    itemPlacer = remember(spacing) { HorizontalAxis.ItemPlacer.aligned(spacing = { spacing }) },
                ),
            ),
            producer,
            modifier.fillMaxWidth().height(200.dp),
        )
    }
}

/** Daily accuracy dots-and-line with a 7-day moving average (Vico line chart). */
@Composable
fun AccuracyChart(daily: TrendSeries, average: TrendSeries, modifier: Modifier = Modifier) {
    if (daily.isEmpty) {
        Text("No scored sessions in this period yet.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier)
        return
    }
    val producer = remember { CartesianChartModelProducer() }
    LaunchedEffect(daily, average) {
        producer.runTransaction {
            lineModel {
                series(daily.x, daily.y)
                if (!average.isEmpty) series(average.x, average.y)
            }
        }
    }
    val formatter = remember(daily.startDay) { CartesianValueFormatter { _, x, _ -> ProgressUiModel.dayLabel(daily.startDay, x.roundToInt(), 1) } }
    val scheme = MaterialTheme.colorScheme
    ProvideVicoTheme(rememberM3VicoTheme()) {
        CartesianChartHost(
            rememberCartesianChart(
                rememberLineCartesianLayer(
                    lineProvider = LineCartesianLayer.LineProvider.series(
                        LineCartesianLayer.rememberLine(fill = LineCartesianLayer.LineFill.single(Fill(scheme.primary.copy(alpha = 0.45f)))),
                        LineCartesianLayer.rememberLine(fill = LineCartesianLayer.LineFill.single(Fill(scheme.secondary))),
                    ),
                    rangeProvider = remember { CartesianLayerRangeProvider.fixed(minY = 0.0, maxY = 100.0) },
                ),
                startAxis = VerticalAxis.rememberStart(valueFormatter = CartesianValueFormatter.decimal(0, suffix = "%")),
                bottomAxis = HorizontalAxis.rememberBottom(
                    valueFormatter = formatter,
                    itemPlacer = remember { HorizontalAxis.ItemPlacer.aligned(spacing = { 7 }) },
                ),
            ),
            producer,
            modifier.fillMaxWidth().height(200.dp),
        )
    }
}
