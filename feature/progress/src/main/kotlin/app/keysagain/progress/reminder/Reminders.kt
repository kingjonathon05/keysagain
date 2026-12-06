package app.keysagain.progress.reminder

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.keysagain.data.repo.ReminderSettings
import app.keysagain.progress.R
import app.keysagain.progress.di.ProgressEntryPoint
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.flow.first
import java.time.Duration
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

/**
 * Daily practice reminder. One-shot work re-enqueued after each run, so the time stays exact across DST
 * changes (a 24 h periodic request would drift by an hour). WorkManager keeps it across reboots.
 */
object ReminderScheduler {
    const val WORK_NAME = "keysagain.practice_reminder"
    const val CHANNEL_ID = "practice_reminders"
    private const val NOTIFICATION_ID = 7301

    /** Delay from [now] until the next [hour]:[minute] (strictly in the future). */
    fun delayUntilNext(now: ZonedDateTime, hour: Int, minute: Int): Duration {
        var next = now.withHour(hour).withMinute(minute).withSecond(0).withNano(0)
        if (!next.isAfter(now)) next = next.plusDays(1)
        return Duration.between(now, next)
    }

    fun apply(context: Context, settings: ReminderSettings) {
        val wm = WorkManager.getInstance(context)
        if (!settings.enabled) { wm.cancelUniqueWork(WORK_NAME); return }
        val delay = delayUntilNext(ZonedDateTime.now(ZoneId.systemDefault()), settings.hour, settings.minute)
        val request = OneTimeWorkRequestBuilder<ReminderWorker>()
            .setInitialDelay(delay.toMillis(), TimeUnit.MILLISECONDS)
            .addTag(WORK_NAME)
            .build()
        wm.enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.REPLACE, request)
    }

    fun canNotify(context: Context): Boolean =
        (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
            NotificationManagerCompat.from(context).areNotificationsEnabled()

    fun ensureChannel(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Practice reminders", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "A daily nudge to keep your streak going"
                },
            )
        }
    }

    fun notify(context: Context, title: String, text: String) {
        if (!canNotify(context)) return
        ensureChannel(context)
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
        val pi = launch?.let { PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) }
        val n = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_progress_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .apply { if (pi != null) setContentIntent(pi) }
            .build()
        try {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, n)
        } catch (_: SecurityException) {
            // Permission revoked between the check and the post.
        }
    }

    /** Reminder wording from today's state. */
    fun message(streak: Int, todayMinutes: Int, goalMinutes: Int, nextBlock: String?): Pair<String, String> {
        val title = when {
            streak > 1 -> "Keep your $streak-day streak going"
            todayMinutes > 0 -> "Nearly there for today"
            else -> "Time for the piano"
        }
        val remaining = (goalMinutes - todayMinutes).coerceAtLeast(1)
        val body = buildString {
            append(if (todayMinutes > 0) "$remaining more minutes reaches today's goal." else "$goalMinutes minutes is all it takes today.")
            if (nextBlock != null) append(" Next up: ").append(nextBlock).append('.')
        }
        return title to body
    }
}

/** Posts the reminder (unless today's goal is met and the user asked to skip), then schedules tomorrow's. */
class ReminderWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val ep = EntryPointAccessors.fromApplication(applicationContext, ProgressEntryPoint::class.java)
        val settings = ep.settings().reminder.first()
        if (!settings.enabled) return Result.success()
        try {
            val summary = ep.progress().summary()
            if (!(settings.skipIfPracticed && summary.goalMet)) {
                val plan = ep.coachStore().observePlan(summary.todayEpochDay).first()
                val next = plan?.blocks?.firstOrNull { !it.done }?.title
                val (title, body) = ReminderScheduler.message(summary.streak.current, summary.todayMinutes, summary.goalMinutes, next)
                ReminderScheduler.notify(applicationContext, title, body)
            }
        } finally {
            ReminderScheduler.apply(applicationContext, settings)
        }
        return Result.success()
    }
}
