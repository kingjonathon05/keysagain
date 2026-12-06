package app.keysagain.wear

import android.net.Uri
import androidx.concurrent.futures.CallbackToFutureAdapter
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DimensionBuilders.degrees
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.DimensionBuilders.sp
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.Wearable
import com.google.common.util.concurrent.ListenableFuture
import java.time.LocalDate

/**
 * Streak tile: the streak in large type, today's minutes against the goal as an arc around the edge.
 * Renders from the cached DataItem; on a cold start (nothing cached) it asks the Data Layer first.
 */
class StreakTileService : TileService() {

    override fun onTileRequest(requestParams: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> =
        CallbackToFutureAdapter.getFuture { completer ->
            val cache = ProgressCache(this)
            val cached = cache.read()
            if (cached != null) {
                completer.set(tile(TileState.of(cached, LocalDate.now().toEpochDay())))
            } else {
                val uri = Uri.Builder().scheme("wear").path(WearKeys.PATH_PROGRESS).build()
                Wearable.getDataClient(this).getDataItems(uri).addOnCompleteListener { task ->
                    var progress: PhoneProgress? = null
                    if (task.isSuccessful) {
                        val buffer = task.result
                        try {
                            for (item in buffer) progress = PhoneProgress.from(DataMapItem.fromDataItem(item).dataMap)
                        } finally {
                            buffer.release()
                        }
                    }
                    progress?.let(cache::write)
                    completer.set(tile(TileState.of(progress, LocalDate.now().toEpochDay())))
                }
            }
            "streak-tile"
        }

    override fun onTileResourcesRequest(requestParams: RequestBuilders.ResourcesRequest): ListenableFuture<ResourceBuilders.Resources> =
        CallbackToFutureAdapter.getFuture { completer ->
            completer.set(ResourceBuilders.Resources.Builder().setVersion(RESOURCES_VERSION).build())
            "streak-tile-resources"
        }

    private fun tile(state: TileState): TileBuilders.Tile =
        TileBuilders.Tile.Builder()
            .setResourcesVersion(RESOURCES_VERSION)
            .setFreshnessIntervalMillis(FRESHNESS_MS) // re-evaluated hourly so "today" rolls over at midnight
            .setTileTimeline(TimelineBuilders.Timeline.fromLayoutElement(layout(state)))
            .build()

    private fun layout(s: TileState): LayoutElementBuilders.LayoutElement {
        val accent = if (s.atRisk) AMBER else GOLD
        val center = LayoutElementBuilders.Column.Builder()
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .addContent(text(s.streak.toString(), 44f, accent, bold = true))
            .addContent(text("day streak", 14f, WHITE))
            .addContent(LayoutElementBuilders.Spacer.Builder().setHeight(dp(6f)).build())
            .addContent(text("${s.todayMinutes} / ${s.goalMinutes} min", 13f, GREY))
            .addContent(
                text(
                    when {
                        s.practicedToday -> "Practised today"
                        s.atRisk -> "Play today to keep it"
                        else -> "Start a streak today"
                    },
                    12f, if (s.atRisk) AMBER else GREY,
                ),
            )
            .build()

        val track = LayoutElementBuilders.ArcLine.Builder().setLength(degrees(360f)).setThickness(dp(6f)).setColor(argb(TRACK)).build()
        val progress = LayoutElementBuilders.ArcLine.Builder().setLength(degrees(360f * s.goalFraction)).setThickness(dp(6f)).setColor(argb(GOLD)).build()

        return LayoutElementBuilders.Box.Builder()
            .setWidth(expand()).setHeight(expand())
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .addContent(LayoutElementBuilders.Arc.Builder().setAnchorAngle(degrees(0f)).addContent(track).build())
            .addContent(LayoutElementBuilders.Arc.Builder().setAnchorAngle(degrees(0f)).setAnchorType(LayoutElementBuilders.ARC_ANCHOR_START).addContent(progress).build())
            .addContent(center)
            .build()
    }

    private fun text(value: String, size: Float, color: Int, bold: Boolean = false): LayoutElementBuilders.Text =
        LayoutElementBuilders.Text.Builder()
            .setText(value)
            .setMaxLines(1)
            .setFontStyle(
                LayoutElementBuilders.FontStyle.Builder()
                    .setSize(sp(size))
                    .setColor(argb(color))
                    .setWeight(if (bold) LayoutElementBuilders.FONT_WEIGHT_BOLD else LayoutElementBuilders.FONT_WEIGHT_NORMAL)
                    .build(),
            )
            .build()

    private companion object {
        const val RESOURCES_VERSION = "1"
        const val FRESHNESS_MS = 60 * 60 * 1000L
        const val GOLD = 0xFFE6B866.toInt()
        const val AMBER = 0xFFFFB050.toInt()
        const val WHITE = 0xFFECEAE4.toInt()
        const val GREY = 0xFFC4C3BD.toInt()
        const val TRACK = 0xFF262932.toInt()
    }
}
