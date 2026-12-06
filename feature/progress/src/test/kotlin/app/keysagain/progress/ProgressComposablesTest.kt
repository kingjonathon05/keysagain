package app.keysagain.progress

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import app.keysagain.data.progress.DayTotal
import app.keysagain.model.SkillAxis
import app.keysagain.model.SkillSnapshot
import app.keysagain.progress.ui.AccuracyChart
import app.keysagain.progress.ui.CalendarHeatmap
import app.keysagain.progress.ui.MinutesChart
import app.keysagain.progress.ui.ProgressUiModel
import app.keysagain.progress.ui.SkillRadarWithHistory
import app.keysagain.ui.KeysAgainTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProgressComposablesTest {
    @get:Rule val rule = createComposeRule()

    private val today = LocalDate.of(2026, 12, 9).toEpochDay()
    private val totals = (0 until 60).filter { it % 3 != 0 }.map { DayTotal(today - it, (5 + it % 25) * 60_000L, 1, 0.6 + (it % 10) / 30.0, 50) }

    @Test fun chartsHeatmapAndRadarRender() {
        val history = (0 until 5).map { d -> SkillSnapshot(today - 10 + d, SkillAxis.entries.associateWith { 30.0 + 10 * d + it.ordinal }) }
        rule.setContent {
            KeysAgainTheme {
                Column(Modifier.width(400.dp)) {
                    CalendarHeatmap(ProgressUiModel.heatmap(totals, today, 26, 15))
                    MinutesChart(ProgressUiModel.dailyMinutes(totals, today, 30))
                    MinutesChart(ProgressUiModel.weeklyMinutes(totals, today, 12))
                    val (d, a) = ProgressUiModel.accuracy(totals, today, 30)
                    AccuracyChart(d, a)
                    SkillRadarWithHistory(history)
                }
            }
        }
        rule.onNodeWithContentDescription("Practice calendar", substring = true).assertIsDisplayed()
        rule.onNodeWithContentDescription("Skill radar", substring = true).assertIsDisplayed()
        rule.onNodeWithContentDescription("Skill history").assertIsDisplayed()
    }

    @Test fun emptyStatesRender() {
        rule.setContent {
            KeysAgainTheme {
                Column {
                    CalendarHeatmap(ProgressUiModel.heatmap(emptyList(), today, 26, 15))
                    MinutesChart(ProgressUiModel.dailyMinutes(emptyList(), today, 30))
                    val (d, a) = ProgressUiModel.accuracy(emptyList(), today, 30)
                    AccuracyChart(d, a)
                    SkillRadarWithHistory(emptyList())
                }
            }
        }
        rule.onNodeWithText("No scored sessions in this period yet.").assertIsDisplayed()
        rule.onNodeWithText("0 practice days").assertIsDisplayed()
        rule.onNodeWithContentDescription("Practice calendar", substring = true).performClick()
    }
}
