package app.keysagain.data

import app.keysagain.data.progress.DayTotal
import app.keysagain.data.progress.ProgressMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate

class ProgressMathTest {
    @Test fun `week starts on Monday`() {
        for (d in 0L..30L) {
            val start = LocalDate.ofEpochDay(ProgressMath.weekStart(LocalDate.of(2026, 12, 1).toEpochDay() + d))
            assertEquals(DayOfWeek.MONDAY, start.dayOfWeek)
        }
        val wed = LocalDate.of(2026, 12, 9).toEpochDay()
        assertEquals(LocalDate.of(2026, 12, 7).toEpochDay(), ProgressMath.weekStart(wed))
    }

    @Test fun `dense fills gaps and weekly aggregates`() {
        val mon = LocalDate.of(2026, 12, 7).toEpochDay()
        val totals = listOf(DayTotal(mon, 600_000, 1, 0.8, 100), DayTotal(mon + 2, 1_200_000, 3, 0.6, 200), DayTotal(mon + 8, 60_000, 1, null, 10))
        val dense = ProgressMath.dense(totals, mon, mon + 9)
        assertEquals(10, dense.size); assertEquals(0L, dense[1].totalMs)
        val weeks = ProgressMath.weekly(dense)
        assertEquals(2, weeks.size)
        assertEquals(30.0, weeks[0].minutes, 1e-9)
        assertEquals(2, weeks[0].activeDays)
        assertEquals((0.8 * 1 + 0.6 * 3) / 4, weeks[0].avgAccuracy!!, 1e-9)
        assertNull(weeks[1].avgAccuracy)
    }

    @Test fun `moving average skips nulls`() {
        val ma = ProgressMath.movingAverage(listOf(1.0, null, 3.0, 5.0), 2)
        assertEquals(listOf(1.0, 1.0, 3.0, 4.0), ma)
    }

    @Test fun `heatmap intensity relative to goal`() {
        assertEquals(0, ProgressMath.intensity(0, 15))
        assertEquals(1, ProgressMath.intensity(60_000, 15))
        assertEquals(2, ProgressMath.intensity(8 * 60_000, 15))
        assertEquals(3, ProgressMath.intensity(15 * 60_000, 15))
        assertEquals(4, ProgressMath.intensity(25 * 60_000, 15))
    }
}
