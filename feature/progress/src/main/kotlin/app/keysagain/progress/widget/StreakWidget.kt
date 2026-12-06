package app.keysagain.progress.widget

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.LocalSize
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.LinearProgressIndicator
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import app.keysagain.data.progress.ProgressListener
import app.keysagain.data.progress.ProgressSummary
import app.keysagain.progress.di.ProgressEntryPoint
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import javax.inject.Inject

/** Home-screen widget: streak, today's minutes against the goal, and the next block of today's plan. */
class StreakWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Responsive(setOf(SMALL, WIDE))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val ep = EntryPointAccessors.fromApplication(context, ProgressEntryPoint::class.java)
        val summary = runCatching { ep.progress().summary() }.getOrNull()
        val next = summary?.let { s ->
            runCatching { ep.coachStore().observePlan(s.todayEpochDay).first()?.blocks?.firstOrNull { !it.done } }.getOrNull()
        }
        val nextText = next?.let { "${it.title} · ${it.minutes} min" }
        val launch: Intent? = context.packageManager.getLaunchIntentForPackage(context.packageName)
        provideContent {
            GlanceTheme { WidgetContent(summary, nextText, launch) }
        }
    }

    companion object {
        val SMALL = DpSize(110.dp, 110.dp)
        val WIDE = DpSize(250.dp, 110.dp)
    }
}

@Composable
private fun WidgetContent(summary: ProgressSummary?, next: String?, launch: Intent?) {
    val wide = LocalSize.current.width >= StreakWidget.WIDE.width
    val colors = GlanceTheme.colors
    var root = GlanceModifier.fillMaxSize().background(colors.widgetBackground).cornerRadius(16.dp).padding(12.dp)
    if (launch != null) root = root.clickable(actionStartActivity(launch))
    Column(modifier = root, verticalAlignment = Alignment.CenterVertically) {
        if (summary == null) {
            Text("Keys Again", style = TextStyle(color = colors.onSurface, fontWeight = FontWeight.Bold))
            Text("Open the app to start", style = TextStyle(color = colors.onSurfaceVariant, fontSize = 12.sp))
            return@Column
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${summary.streak.current}", style = TextStyle(color = colors.primary, fontSize = 32.sp, fontWeight = FontWeight.Bold))
            Spacer(GlanceModifier.width(6.dp))
            Column {
                Text("day streak", style = TextStyle(color = colors.onSurface, fontSize = 13.sp, fontWeight = FontWeight.Medium))
                Text(
                    when {
                        summary.streak.practicedToday -> "Practised today"
                        summary.streak.atRisk -> "Play today to keep it"
                        else -> "Start a new streak"
                    },
                    style = TextStyle(color = colors.onSurfaceVariant, fontSize = 11.sp),
                )
            }
        }
        Spacer(GlanceModifier.height(8.dp))
        Text("${summary.todayMinutes} / ${summary.goalMinutes} min today", style = TextStyle(color = colors.onSurface, fontSize = 12.sp))
        Spacer(GlanceModifier.height(4.dp))
        LinearProgressIndicator(
            progress = (summary.todayMinutes.toFloat() / summary.goalMinutes.coerceAtLeast(1)).coerceIn(0f, 1f),
            modifier = GlanceModifier.fillMaxWidth().height(6.dp),
            color = colors.primary,
            backgroundColor = colors.surfaceVariant,
        )
        if (wide && next != null) {
            Spacer(GlanceModifier.height(8.dp))
            Text("Next: $next", style = TextStyle(color = colors.secondary, fontSize = 12.sp), maxLines = 1)
        }
    }
}

class StreakWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = StreakWidget()
}

/** Refreshes every placed widget whenever progress changes. */
class WidgetProgressListener @Inject constructor(@ApplicationContext private val context: Context) : ProgressListener {
    override suspend fun onProgressChanged(summary: ProgressSummary) {
        StreakWidget().updateAll(context)
    }
}
