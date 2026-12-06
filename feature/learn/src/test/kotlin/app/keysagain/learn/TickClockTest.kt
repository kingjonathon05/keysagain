package app.keysagain.learn

import app.keysagain.learn.practice.TickClock
import app.keysagain.model.TempoChange
import org.junit.Assert.assertEquals
import org.junit.Test

class TickClockTest {
    @Test fun convertsAcrossTempoChanges() {
        val c = TickClock(480, listOf(TempoChange(0, 120.0), TempoChange(960, 60.0)))
        assertEquals(0.0, c.tickToMs(0), 1e-9)
        assertEquals(500.0, c.tickToMs(480), 1e-9)
        assertEquals(1000.0, c.tickToMs(960), 1e-9)
        assertEquals(2000.0, c.tickToMs(1440), 1e-9)
        for (t in listOf(0L, 100L, 480L, 959L, 960L, 2000L)) assertEquals(t, c.msToTick(c.tickToMs(t)))
        assertEquals(-480L, c.msToTick(-500.0)) // count-in extrapolates at the opening tempo
        assertEquals(60.0, c.bpmAt(1000), 1e-9)
        assertEquals(120.0, c.initialBpm, 1e-9)
    }

    @Test fun missingTempoAtZeroDefaults() {
        val c = TickClock(480, listOf(TempoChange(480, 60.0)))
        assertEquals(600.0, c.tickToMs(480), 1e-6) // 100 bpm before the first change
    }
}
