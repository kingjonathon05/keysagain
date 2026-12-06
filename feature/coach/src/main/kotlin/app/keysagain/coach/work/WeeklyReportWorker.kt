package app.keysagain.coach.work

import android.content.Context
import androidx.startup.Initializer
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkManagerInitializer
import androidx.work.WorkerParameters
import app.keysagain.coach.CoachClock
import app.keysagain.coach.CoachServiceImpl
import app.keysagain.model.CoachMessageKind
import app.keysagain.model.CoachService
import app.keysagain.model.CoachStore
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.TemporalAdjusters
import java.util.concurrent.TimeUnit

/**
 * Writes the weekly progress report every Sunday evening for the week Monday–Sunday just finished.
 * Uses a Hilt entry point (no HiltWorkerFactory needed in the app). Skips if a report for the week exists.
 */
class WeeklyReportWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Deps {
        fun coachService(): CoachService
        fun coachStore(): CoachStore
        fun coachClock(): CoachClock
    }

    override suspend fun doWork(): Result {
        val deps = EntryPointAccessors.fromApplication(applicationContext, Deps::class.java)
        val clock = deps.coachClock()
        val weekStart = WeeklyReportSchedule.reportWeekStart(LocalDate.ofEpochDay(clock.today())).toEpochDay()
        val prefix = "${CoachServiceImpl.WEEKLY_ID_PREFIX}$weekStart-"
        val exists = deps.coachStore().observeMessages().first().any { it.kind == CoachMessageKind.WEEKLY_REPORT && it.id.startsWith(prefix) }
        if (exists) return Result.success()
        return try {
            deps.coachService().weeklyReport(weekStart)
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (runAttemptCount < 2) Result.retry() else Result.failure()
        }
    }
}

object WeeklyReportSchedule {
    const val WORK_NAME = "coach-weekly-report"
    private val RUN_AT: LocalTime = LocalTime.of(19, 0)

    /** The Monday of the week a report written on [today] covers: this week on Sunday, else last week. */
    fun reportWeekStart(today: LocalDate): LocalDate {
        val thisMonday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        return if (today.dayOfWeek == DayOfWeek.SUNDAY) thisMonday else thisMonday.minusWeeks(1)
    }

    /** Delay until the next Sunday at 19:00 local time. */
    fun initialDelay(now: ZonedDateTime): Duration {
        var next = now.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY)).with(RUN_AT)
        if (!next.isAfter(now)) next = next.plusWeeks(1)
        return Duration.between(now, next)
    }

    /** Idempotent: keeps an existing schedule. */
    fun ensureScheduled(context: Context) {
        val delay = initialDelay(ZonedDateTime.now(ZoneId.systemDefault()))
        val request = PeriodicWorkRequestBuilder<WeeklyReportWorker>(7, TimeUnit.DAYS, 3, TimeUnit.HOURS)
            .setInitialDelay(delay.toMillis(), TimeUnit.MILLISECONDS)
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
            .addTag(WORK_NAME)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
    }
}

/** Schedules the weekly report at app start (AndroidX Startup, after WorkManager is initialised). */
class WeeklyReportInitializer : Initializer<Unit> {
    override fun create(context: Context) {
        runCatching { WeeklyReportSchedule.ensureScheduled(context) }
    }

    override fun dependencies(): List<Class<out Initializer<*>>> = listOf(WorkManagerInitializer::class.java)
}
