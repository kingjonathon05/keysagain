package app.keysagain.progress

import app.keysagain.data.db.ReviewItemEntity
import app.keysagain.data.progress.DayTotal
import app.keysagain.model.NoteEvent
import app.keysagain.model.midi.SmfFile
import app.keysagain.progress.playback.RecordingPlayer
import app.keysagain.progress.reminder.ReminderScheduler
import app.keysagain.progress.ui.ProgressUiModel
import app.keysagain.progress.ui.RepertoireViewModel
import app.keysagain.progress.ui.columnsFor
import app.keysagain.progress.ui.practiceRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

class ProgressUiTest {
    private val today = LocalDate.of(2026, 12, 9).toEpochDay() // a Wednesday

    @Test fun `heatmap grid is weeks x 7, Monday-aligned, future cells flagged`() {
        val totals = listOf(DayTotal(today, 25 * 60_000, 1, 0.9, 10), DayTotal(today - 1, 60_000, 1, null, 1))
        val grid = ProgressUiModel.heatmap(totals, today, 4, 15, Locale.UK)
        assertEquals(28, grid.cells.size)
        assertEquals(DayOfWeek.MONDAY, LocalDate.ofEpochDay(grid.cell(0, 0).epochDay).dayOfWeek)
        val wed = grid.cell(3, 2)
        assertEquals(today, wed.epochDay); assertEquals(4, wed.level)
        assertEquals(1, grid.cell(3, 1).level)
        assertTrue(grid.cell(3, 3).inFuture); assertFalse(wed.inFuture)
        assertTrue(grid.monthLabels.isNotEmpty())
    }

    @Test fun `daily and weekly minute series`() {
        val totals = listOf(DayTotal(today, 30 * 60_000, 1, 0.9, 10), DayTotal(today - 7, 15 * 60_000, 1, 0.5, 1))
        val daily = ProgressUiModel.dailyMinutes(totals, today, 30)
        assertEquals(30, daily.y.size); assertEquals(30.0, daily.y.last(), 1e-9); assertEquals(15.0, daily.y[22], 1e-9)
        val weekly = ProgressUiModel.weeklyMinutes(totals, today, 4)
        assertEquals(listOf(0.0, 0.0, 15.0, 30.0), weekly.y)
        assertEquals(7, weekly.stepDays)
    }

    @Test fun `accuracy series skips unscored days`() {
        val totals = listOf(DayTotal(today, 1, 1, 0.9, 0), DayTotal(today - 2, 1, 1, 0.5, 0), DayTotal(today - 1, 1, 1, null, 0))
        val (daily, avg) = ProgressUiModel.accuracy(totals, today, 10)
        assertEquals(listOf(7, 9), daily.x)
        assertEquals(listOf(50.0, 90.0), daily.y)
        assertEquals(70.0, avg.y.last(), 1e-9)
    }

    @Test fun `relative due wording`() {
        assertEquals("Due today", ProgressUiModel.relativeDue(10, 10))
        assertEquals("Due tomorrow", ProgressUiModel.relativeDue(11, 10))
        assertEquals("Overdue by 3 days", ProgressUiModel.relativeDue(7, 10))
        assertEquals("Due in 3 weeks", ProgressUiModel.relativeDue(31, 10))
    }

    @Test fun `layout columns follow window size classes`() {
        assertEquals(1, columnsFor(411f)); assertEquals(2, columnsFor(800f)); assertEquals(3, columnsFor(1920f))
    }

    @Test fun `reminder fires at the next occurrence`() {
        val zone = ZoneId.of("Australia/Sydney")
        val before = ZonedDateTime.of(2026, 12, 6, 18, 30, 0, 0, zone)
        assertEquals(Duration.ofMinutes(30), ReminderScheduler.delayUntilNext(before, 19, 0))
        val after = ZonedDateTime.of(2026, 12, 6, 19, 0, 0, 0, zone)
        assertEquals(Duration.ofHours(24), ReminderScheduler.delayUntilNext(after, 19, 0))
        // Across the April DST change the wall-clock time is kept (23 h).
        val dst = ZonedDateTime.of(2027, 4, 3, 19, 0, 0, 0, zone)
        assertEquals(Duration.ofHours(25), ReminderScheduler.delayUntilNext(dst, 19, 0))
    }

    @Test fun `reminder wording`() {
        val (t1, b1) = ReminderScheduler.message(5, 0, 15, "C major scale")
        assertEquals("Keep your 5-day streak going", t1)
        assertTrue(b1.contains("15 minutes")); assertTrue(b1.contains("C major scale"))
        val (t2, b2) = ReminderScheduler.message(0, 10, 15, null)
        assertEquals("Nearly there for today", t2); assertTrue(b2.startsWith("5 more minutes"))
    }

    @Test fun `playback track flattens events in order`() {
        val smf = SmfFile.fromNoteEvents(listOf(
            NoteEvent.NoteOn(60, 90, 0), NoteEvent.Control(64, 127, 100_000_000),
            NoteEvent.NoteOff(60, 500_000_000), NoteEvent.PitchBend(100, 600_000_000),
        ))
        val t = RecordingPlayer.Track.from(smf)
        assertEquals(3, t.size)
        assertEquals(60, t.a[0]); assertEquals(90, t.b[0])
        assertEquals(64, t.a[1]); assertEquals(127, t.b[1])
        assertTrue("t=${t.timeNanos.toList()}", t.timeNanos[2] in 495_000_000L..501_000_000L) // SMF tick quantisation
        assertTrue(t.durationMs in 495L..500L)
    }

    @Test fun `repertoire splits due and upcoming`() {
        fun row(id: String, due: Long, kind: String = "PIECE") = ReviewItemEntity(id, kind, id, id, 6.0, 2.5, due, 2, today - 6, 4, today - 30)
        val s = RepertoireViewModel.build(listOf(row("b", today + 3), row("a", today - 1), row("c", today, "CHORD")), today)
        assertEquals(listOf("a", "c"), s.due.map { it.item.id })
        assertEquals(listOf("b"), s.upcoming.map { it.item.id })
        assertTrue(practiceRoute(s.due[0])!!.startsWith("studio?pieceId=a"))
        assertNull(practiceRoute(s.due[1]))
    }
}
