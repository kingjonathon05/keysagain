package app.keysagain.remote.sync

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.startup.Initializer
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.keysagain.model.SessionRepository
import app.keysagain.remote.api.BackendException
import app.keysagain.remote.settings.RemoteSettingsStore
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

@EntryPoint
@InstallIn(SingletonComponent::class)
interface RemoteSyncEntryPoint {
    fun syncEngine(): SyncEngine
    fun syncTrigger(): SessionSyncTrigger
    fun remoteSettings(): RemoteSettingsStore
}

/**
 * Background sync. A plain CoroutineWorker that reaches Hilt through an entry point, so it works with WorkManager's
 * default factory and with a HiltWorkerFactory alike (no changes to the app's Application class needed).
 */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val engine = EntryPointAccessors.fromApplication(applicationContext, RemoteSyncEntryPoint::class.java).syncEngine()
        return try {
            val r = engine.sync()
            Log.i(TAG, "Sync done: pushed=${r.pushed} pulled=${r.pulled} stale=${r.stale} skipped=${r.skipped}")
            Result.success()
        } catch (e: BackendException) {
            Log.w(TAG, "Sync failed (${e.httpStatus} ${e.code}): ${e.message}")
            if (e.isTransient && runAttemptCount < 5) Result.retry() else Result.failure()
        }
    }

    companion object {
        const val TAG = "KeysAgainSync"
    }
}

/** Enqueues sync work. */
object SyncScheduler {
    private const val PERIODIC = "keysagain-sync-periodic"
    private const val NOW = "keysagain-sync-now"

    private val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    fun schedulePeriodic(context: Context) {
        val req = PeriodicWorkRequestBuilder<SyncWorker>(6, TimeUnit.HOURS, 1, TimeUnit.HOURS)
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, req)
    }

    /** One sync soon. [delaySeconds] batches bursts (e.g. several sessions saved back to back). */
    fun syncSoon(context: Context, delaySeconds: Long = 0) {
        val req = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(constraints)
            .setInitialDelay(delaySeconds, TimeUnit.SECONDS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(NOW, ExistingWorkPolicy.REPLACE, req)
    }

    fun observeNow(context: Context): Flow<Boolean> =
        WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(NOW)
            .map { infos -> infos.any { it.state == WorkInfo.State.RUNNING } }

    fun cancelAll(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(PERIODIC)
        WorkManager.getInstance(context).cancelUniqueWork(NOW)
    }
}

/** Requests a sync shortly after each new practice session is saved. */
class SessionSyncTrigger(
    private val context: Context,
    private val sessions: SessionRepository,
    private val settings: RemoteSettingsStore,
    private val scope: CoroutineScope,
) {
    @Volatile private var started = false

    @OptIn(FlowPreview::class)
    fun start() {
        if (started) return
        started = true
        scope.launch {
            sessions.observeSessions(0)
                .map { list -> list.size to (list.maxOfOrNull { it.startEpochMs } ?: 0L) }
                .distinctUntilChanged()
                .drop(1) // the first emission is what's already stored
                .debounce(5_000)
                .filter { settings.current().isPaired }
                .collect { SyncScheduler.syncSoon(context, delaySeconds = 30) }
        }
    }
}

/**
 * Runs at process start via androidx.startup. Defers to the main looper so the app's Application.onCreate
 * (and Hilt, and any custom WorkManager configuration) is ready first.
 */
class SyncInitializer : Initializer<Unit> {
    override fun create(context: Context) {
        val app = context.applicationContext
        Handler(Looper.getMainLooper()).post {
            try {
                SyncScheduler.schedulePeriodic(app)
                EntryPointAccessors.fromApplication(app, RemoteSyncEntryPoint::class.java).syncTrigger().start()
            } catch (e: Exception) {
                // Never crash the app over background sync (e.g. WorkManager disabled in instrumentation tests).
                Log.w(SyncWorker.TAG, "Could not start background sync", e)
            }
        }
    }

    override fun dependencies(): List<Class<out Initializer<*>>> = emptyList()
}
