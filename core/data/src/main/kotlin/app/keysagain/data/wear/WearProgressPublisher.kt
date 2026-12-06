package app.keysagain.data.wear

import android.content.Context
import android.util.Log
import app.keysagain.data.progress.ProgressListener
import app.keysagain.data.progress.ProgressSummary
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.tasks.await
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Data Layer contract between the phone and the :wear tile. The watch module keeps a copy of these
 * constants (it doesn't depend on :core:data); change both together.
 */
object WearContract {
    const val PATH_PROGRESS = "/keysagain/progress"
    const val KEY_STREAK = "streak"
    const val KEY_LONGEST = "longest"
    const val KEY_LAST_DAY = "lastPracticeEpochDay"
    const val KEY_TODAY_DAY = "todayEpochDay"
    const val KEY_TODAY_MIN = "todayMinutes"
    const val KEY_GOAL_MIN = "goalMinutes"
    const val KEY_WEEK_MIN = "weekMinutes"
    const val KEY_LEVEL = "level"
    const val KEY_UPDATED = "updatedEpochMs"
}

/**
 * Publishes streak and minutes as a DataItem. The Data Layer stores it and syncs whenever a watch
 * connects. Without Google Play services or a paired watch the call fails and is ignored.
 */
@Singleton
class WearProgressPublisher @Inject constructor(@ApplicationContext private val context: Context) : ProgressListener {
    override suspend fun onProgressChanged(summary: ProgressSummary) {
        try {
            val req = PutDataMapRequest.create(WearContract.PATH_PROGRESS).apply {
                dataMap.putInt(WearContract.KEY_STREAK, summary.streak.current)
                dataMap.putInt(WearContract.KEY_LONGEST, summary.streak.longest)
                dataMap.putLong(WearContract.KEY_LAST_DAY, summary.streak.lastPracticeEpochDay ?: Long.MIN_VALUE)
                dataMap.putLong(WearContract.KEY_TODAY_DAY, summary.todayEpochDay)
                dataMap.putInt(WearContract.KEY_TODAY_MIN, summary.todayMinutes)
                dataMap.putInt(WearContract.KEY_GOAL_MIN, summary.goalMinutes)
                dataMap.putInt(WearContract.KEY_WEEK_MIN, summary.weekMinutes)
                dataMap.putInt(WearContract.KEY_LEVEL, summary.level.level)
                dataMap.putLong(WearContract.KEY_UPDATED, System.currentTimeMillis())
            }.asPutDataRequest().setUrgent()
            Wearable.getDataClient(context).putDataItem(req).await()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.d("WearProgress", "Data Layer unavailable: ${e.message}")
        }
    }
}
