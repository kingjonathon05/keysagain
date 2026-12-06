package app.keysagain.wear

import androidx.wear.tiles.TileService
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.WearableListenerService

/** Receives the phone's progress DataItem, caches it and asks the system to refresh the tile. */
class ProgressListenerService : WearableListenerService() {
    override fun onDataChanged(dataEvents: DataEventBuffer) {
        var changed = false
        for (event in dataEvents) {
            if (event.type != DataEvent.TYPE_CHANGED) continue
            val item = event.dataItem
            if (item.uri.path != WearKeys.PATH_PROGRESS) continue
            val progress = PhoneProgress.from(DataMapItem.fromDataItem(item).dataMap)
            val cache = ProgressCache(this)
            val old = cache.read()
            if (old == null || progress.updatedEpochMs >= old.updatedEpochMs) { cache.write(progress); changed = true }
        }
        if (changed) TileService.getUpdater(this).requestUpdate(StreakTileService::class.java)
    }
}
