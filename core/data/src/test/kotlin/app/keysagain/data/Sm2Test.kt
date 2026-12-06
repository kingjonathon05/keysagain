package app.keysagain.data

import app.keysagain.data.progress.Sm2
import app.keysagain.model.ReviewItem
import app.keysagain.model.ReviewKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Sm2Test {
    private val today = 20_000L
    private fun item(reps: Int = 0, interval: Double = 0.0, ease: Double = 2.5) =
        ReviewItem("p:1", ReviewKind.PIECE, "1", "Minuet", interval, ease, today, reps)

    @Test fun `first three successful reviews go 1, 6, then interval x ease`() {
        val r1 = Sm2.review(item(), 4, today)
        assertEquals(1, r1.repetitions); assertEquals(1.0, r1.intervalDays, 1e-9); assertEquals(today + 1, r1.dueEpochDay)
        val r2 = Sm2.review(r1, 4, today + 1)
        assertEquals(6.0, r2.intervalDays, 1e-9); assertEquals(today + 7, r2.dueEpochDay)
        val r3 = Sm2.review(r2, 4, today + 7)
        assertEquals(6.0 * r2.ease, r3.intervalDays, 1e-9)
        assertEquals(today + 7 + 15, r3.dueEpochDay) // 6 x 2.5 = 15
    }

    @Test fun `ease follows the SM-2 formula`() {
        assertEquals(2.6, Sm2.nextEase(2.5, 5), 1e-9)
        assertEquals(2.5, Sm2.nextEase(2.5, 4), 1e-9)
        assertEquals(2.36, Sm2.nextEase(2.5, 3), 1e-9)
        assertEquals(Sm2.MIN_EASE, Sm2.nextEase(1.3, 3), 1e-9)
    }

    @Test fun `a lapse restarts repetitions and keeps ease`() {
        val r = Sm2.review(item(reps = 5, interval = 40.0, ease = 2.2), 2, today)
        assertEquals(0, r.repetitions); assertEquals(1.0, r.intervalDays, 1e-9)
        assertEquals(2.2, r.ease, 1e-9); assertEquals(today + 1, r.dueEpochDay)
    }

    @Test fun `grades are clamped`() {
        assertEquals(Sm2.review(item(), 5, today), Sm2.review(item(), 9, today))
        assertEquals(Sm2.review(item(), 0, today), Sm2.review(item(), -3, today))
    }

    @Test fun `score maps to grades`() {
        assertEquals(5, Sm2.gradeFromScore(97.0)); assertEquals(4, Sm2.gradeFromScore(86.0))
        assertEquals(3, Sm2.gradeFromScore(70.0)); assertEquals(2, Sm2.gradeFromScore(55.0))
        assertEquals(1, Sm2.gradeFromScore(30.0)); assertEquals(0, Sm2.gradeFromScore(5.0))
    }

    @Test fun `retention decays after review`() {
        val r = Sm2.review(Sm2.review(item(), 5, today), 5, today + 1) // interval 6, due today+7
        val fresh = Sm2.retention(r, today + 1)
        val due = Sm2.retention(r, today + 7)
        assertTrue(fresh > due)
        assertEquals(0.9, due, 1e-9)
    }
}
