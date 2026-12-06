package app.keysagain.data

import app.keysagain.data.progress.ProgressMath
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Qualifier
import javax.inject.Singleton

/** Wall clock and the user's current zone (read each call, so travel and DST are handled). Fake it in tests. */
interface TimeSource {
    fun nowMs(): Long
    fun zone(): ZoneId
    fun today(): Long = ProgressMath.epochDay(nowMs(), zone())
}

@Singleton
class SystemTimeSource @Inject constructor() : TimeSource {
    override fun nowMs() = System.currentTimeMillis()
    override fun zone(): ZoneId = ZoneId.systemDefault()
}

/** Process-lifetime scope for fire-and-forget work (listener fan-out, Data Layer pushes). */
@Qualifier @Retention(AnnotationRetention.BINARY) annotation class DataScope

/** The :core:data Preferences DataStore (profile JSON, reminder settings). */
@Qualifier @Retention(AnnotationRetention.BINARY) annotation class DataPrefs
