package app.keysagain.wear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TileStateTest {
    private fun p(streak: Int, last: Long?, publishedFor: Long, minutes: Int) =
        PhoneProgress(streak, streak, last, publishedFor, minutes, 15, minutes, 3, 0)

    @Test fun `practised today`() {
        val s = TileState.of(p(4, 100, 100, 20), 100)
        assertEquals(4, s.streak); assertTrue(s.practicedToday); assertFalse(s.atRisk)
        assertEquals(20, s.todayMinutes); assertEquals(1f, s.goalFraction)
    }

    @Test fun `phone data from yesterday keeps the streak but resets today's minutes`() {
        val s = TileState.of(p(4, 100, 100, 20), 101)
        assertEquals(4, s.streak); assertTrue(s.atRisk); assertEquals(0, s.todayMinutes)
    }

    @Test fun `a missed day breaks the streak`() {
        val s = TileState.of(p(4, 100, 100, 20), 102)
        assertEquals(0, s.streak); assertFalse(s.atRisk)
    }

    @Test fun `no data`() {
        assertEquals(TileState.EMPTY, TileState.of(null, 5))
    }
}
