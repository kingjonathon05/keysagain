package app.keysagain.coach

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject

/** Wall clock and time zone for day boundaries (injectable so tests can pin "today"). */
interface CoachClock {
    fun nowMs(): Long
    val zone: ZoneId

    fun today(): Long = dayOf(nowMs())
    fun dayOf(epochMs: Long): Long = Instant.ofEpochMilli(epochMs).atZone(zone).toLocalDate().toEpochDay()
    fun startOfDayMs(epochDay: Long): Long = LocalDate.ofEpochDay(epochDay).atStartOfDay(zone).toInstant().toEpochMilli()
}

class SystemCoachClock @Inject constructor() : CoachClock {
    override fun nowMs(): Long = System.currentTimeMillis()
    override val zone: ZoneId get() = ZoneId.systemDefault()
}
