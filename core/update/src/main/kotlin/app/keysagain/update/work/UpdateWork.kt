package app.keysagain.update.work

import android.app.Activity
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.startup.Initializer
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.keysagain.update.R
import app.keysagain.update.Release
import app.keysagain.update.ReleaseNotes
import app.keysagain.update.data.CheckResult
import app.keysagain.update.data.UpdateRepository
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.TimeUnit

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface UpdateWorkEntryPoint {
    fun updateRepository(): UpdateRepository
}

/**
 * Checks GitHub for a new release. Runs once per app launch and once a day (both need a network connection).
 * The daily run posts a notification for a new update (once per version, only if notifications are allowed);
 * the launch run doesn't, because the home banner already shows it.
 *
 * A plain CoroutineWorker (no @HiltWorker), so it works with WorkManager's default factory or a HiltWorkerFactory.
 */
class UpdateCheckWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val repo = EntryPointAccessors.fromApplication(applicationContext, UpdateWorkEntryPoint::class.java).updateRepository()
        val periodic = inputData.getBoolean(KEY_PERIODIC, false)
        return when (repo.check(force = false)) {
            CheckResult.FAILED -> if (runAttemptCount < 3) Result.retry() else Result.success()
            else -> {
                if (periodic) {
                    val update = repo.state.value.update
                    if (update != null && repo.claimNotification(update.versionCode)) UpdateNotifier.notify(applicationContext, update)
                }
                Result.success()
            }
        }
    }

    internal companion object {
        const val KEY_PERIODIC = "periodic"
    }
}

object UpdateScheduler {
    private const val DAILY = "keysagain-update-daily"
    private const val LAUNCH = "keysagain-update-launch"

    /** Enqueues the daily check (kept if already scheduled) and a one-off check for this launch. */
    fun schedule(context: Context) {
        val wm = WorkManager.getInstance(context)
        val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        wm.enqueueUniquePeriodicWork(
            DAILY,
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<UpdateCheckWorker>(1, TimeUnit.DAYS, 3, TimeUnit.HOURS)
                .setConstraints(online)
                .setInputData(workDataOf(UpdateCheckWorker.KEY_PERIODIC to true))
                .build(),
        )
        wm.enqueueUniqueWork(
            LAUNCH,
            ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<UpdateCheckWorker>().setConstraints(online).build(),
        )
    }
}

/**
 * Started by androidx.startup (see this module's manifest), so the app shell needs no wiring.
 * WorkManager is only touched after the first Activity is created, i.e. after Application.onCreate, so this works
 * whether the app uses WorkManager's default initializer or an on-demand Configuration.Provider (HiltWorkerFactory).
 */
class UpdateInitializer : Initializer<Unit> {
    override fun create(context: Context) {
        val app = context.applicationContext as? Application ?: return
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                app.unregisterActivityLifecycleCallbacks(this)
                runCatching { UpdateScheduler.schedule(app) }
            }
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }

    override fun dependencies(): List<Class<out Initializer<*>>> = emptyList()
}

object UpdateNotifier {
    private const val CHANNEL = "keysagain_updates"
    private const val NOTIFICATION_ID = 0x0A11
    /** Extra on the launch intent; the app shell can route it to Routes.UPDATES. */
    const val EXTRA_OPEN_ROUTE = "app.keysagain.OPEN_ROUTE"

    fun notify(context: Context, release: Release) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (!nm.areNotificationsEnabled()) return
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "App updates", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "New versions of Keys Again published on GitHub"
            },
        )
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            ?.putExtra(EXTRA_OPEN_ROUTE, app.keysagain.ui.Routes.UPDATES)
        val content = launch?.let { PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) }
        val summary = ReleaseNotes.plainText(release.notes, 400).ifBlank { "Tap to see what's new." }
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_update_notification)
            .setContentTitle("Keys Again ${release.version} is available")
            .setContentText(summary.lineSequence().firstOrNull().orEmpty())
            .setStyle(Notification.BigTextStyle().bigText(summary))
            .setContentIntent(content)
            .setAutoCancel(true)
            .build()
        nm.notify(NOTIFICATION_ID, notification)
    }
}
