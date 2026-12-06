package app.keysagain.data

import app.keysagain.data.progress.AchievementCatalog
import app.keysagain.data.progress.AchievementStats
import app.keysagain.data.progress.Streaks
import app.keysagain.data.progress.XpRules
import app.keysagain.model.Session
import app.keysagain.model.SessionMode
import app.keysagain.model.SessionSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreaksXpTest {
    @Test fun `streak counts consecutive days and survives until tomorrow`() {
        val days = longArrayOf(1, 2, 3, 7, 8, 9, 10)
        val today = Streaks.compute(days, 10)
        assertEquals(4, today.current); assertEquals(4, today.longest); assertTrue(today.practicedToday)
        val tomorrow = Streaks.compute(days, 11)
        assertEquals(4, tomorrow.current); assertTrue(tomorrow.atRisk)
        val broken = Streaks.compute(days, 12)
        assertEquals(0, broken.current); assertEquals(4, broken.longest)
    }

    @Test fun `longest streak can be in the past`() {
        val s = Streaks.compute(longArrayOf(1, 2, 3, 4, 5, 9), 9)
        assertEquals(1, s.current); assertEquals(5, s.longest)
    }

    @Test fun `empty history`() {
        val s = Streaks.compute(LongArray(0), 100)
        assertEquals(0, s.current); assertEquals(0, s.longest); assertFalse(s.practicedToday)
    }

    @Test fun `cached streak re-evaluated for a later day`() {
        val s = Streaks.compute(longArrayOf(5, 6, 7), 7)
        assertEquals(3, Streaks.asOf(s, 8).current)
        assertEquals(0, Streaks.asOf(s, 9).current)
        assertFalse(Streaks.asOf(s, 8).practicedToday)
    }

    private fun session(minutes: Long, mode: SessionMode = SessionMode.PRACTICE_FLOW, acc: Double? = null, notes: Int = 40) =
        Session("s", 0, minutes * 60_000, mode, summary = acc?.let { SessionSummary(notes, (notes * it).toInt(), 0, 0, 0, 0.0, 0.0, it, 1.0, 1.0) })

    @Test fun `xp rules`() {
        assertEquals(150, XpRules.sessionXp(session(15), false, 0))
        assertEquals(150 + 45, XpRules.sessionXp(session(15, acc = 0.9), false, 0))
        assertEquals(150 + 50 + 50, XpRules.sessionXp(session(15, acc = 1.0), false, 0))
        assertEquals(150 + 25, XpRules.sessionXp(session(15, SessionMode.REVIEW), false, 0))
        assertEquals(150 + 100 + 5 * 4, XpRules.sessionXp(session(15), true, 4))
        assertEquals(XpRules.MAX_MINUTES_PER_SESSION * 10 + 5 * 30, XpRules.sessionXp(session(500), false, 200))
        // Few notes: no accuracy bonus.
        assertEquals(50, XpRules.sessionXp(session(5, acc = 1.0, notes = 5), false, 0))
    }

    @Test fun `level curve`() {
        assertEquals(1, XpRules.levelFor(0).level)
        assertEquals(1, XpRules.levelFor(249).level)
        assertEquals(2, XpRules.levelFor(250).level)
        assertEquals(3, XpRules.levelFor(650).level)
        assertEquals(650, XpRules.xpToReach(3))
        assertEquals(7650, XpRules.xpToReach(10))
        for (l in 1..40) assertEquals(l, XpRules.levelFor(XpRules.xpToReach(l)).level)
        val mid = XpRules.levelFor(400)
        assertEquals(150, mid.xpIntoLevel); assertEquals(400, mid.xpForNextLevel); assertEquals(0.375f, mid.fraction, 1e-6f)
    }

    @Test fun `achievements are earned once`() {
        val stats = AchievementStats(totalSessions = 1, totalMinutes = 61, currentStreak = 3, longestStreak = 7, level = 5,
            piecesLearned = 1, reviewSessions = 0, placementDone = false, lastSessionCleanAccuracy = 0.99, lastSessionHour = 6)
        val earned = AchievementCatalog.newlyEarned(stats, emptySet())
        assertTrue(earned.containsAll(listOf("first_session", "minutes_60", "streak_3", "streak_7", "level_5", "piece_learned_1", "clean_take", "early_bird")))
        assertFalse("streak_30" in earned); assertFalse("night_owl" in earned)
        assertTrue(AchievementCatalog.newlyEarned(stats, earned.toSet()).isEmpty())
    }
}
