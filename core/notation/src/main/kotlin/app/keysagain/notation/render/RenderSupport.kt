package app.keysagain.notation.render

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import app.keysagain.model.Score
import app.keysagain.model.TempoChange
import app.keysagain.model.Verdict
import app.keysagain.ui.FeedbackColors

/**
 * Tick to milliseconds with arrays and binary search: unlike [app.keysagain.model.TempoMap] it
 * never allocates, so it is safe to call from draw at 120 fps.
 */
internal class TickClock(ticksPerQuarter: Int, tempos: List<TempoChange>) {
    private val tick: LongArray
    private val startMs: DoubleArray
    private val msPerTick: DoubleArray

    init {
        val list = tempos.sortedBy { it.tick }.let { if (it.isEmpty() || it.first().tick != 0L) listOf(TempoChange(0, it.firstOrNull()?.bpm ?: 100.0)) + it else it }
        tick = LongArray(list.size) { list[it].tick }
        msPerTick = DoubleArray(list.size) { 60_000.0 / list[it].bpm.coerceAtLeast(1.0) / ticksPerQuarter.coerceAtLeast(1) }
        startMs = DoubleArray(list.size)
        for (i in 1 until list.size) startMs[i] = startMs[i - 1] + (tick[i] - tick[i - 1]) * msPerTick[i - 1]
    }

    constructor(score: Score) : this(score.ticksPerQuarter, score.tempos)

    fun ms(t: Long): Double {
        var lo = 0
        var hi = tick.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (tick[mid] <= t) lo = mid else hi = mid - 1
        }
        return startMs[lo] + (t - tick[lo]) * msPerTick[lo]
    }
}

/** Colour for a judged note; the worst verdict wins. */
internal fun verdictColor(verdicts: Set<Verdict>, fb: FeedbackColors): Color = when {
    Verdict.MISSED in verdicts -> fb.missed
    Verdict.WRONG_NOTE in verdicts -> fb.wrong
    Verdict.EARLY in verdicts -> fb.early
    Verdict.LATE in verdicts -> fb.late
    else -> fb.correct
}

internal fun heatColor(rate: Float, fb: FeedbackColors): Int {
    val r = rate.coerceIn(0f, 1f)
    val a = fb.correct
    val b = if (r < 0.5f) fb.late else fb.wrong
    val t = if (r < 0.5f) r * 2f else (r - 0.5f) * 2f
    val from = if (r < 0.5f) a else fb.late
    return Color(
        red = from.red + (b.red - from.red) * t,
        green = from.green + (b.green - from.green) * t,
        blue = from.blue + (b.blue - from.blue) * t,
        alpha = 0.22f + 0.18f * r,
    ).toArgb()
}

/**
 * Invalidates draw (never composition) on display frames while the position moves or the view
 * animates. Read [MutableLongState.longValue] inside a draw block to subscribe.
 */
@Composable
internal fun rememberFrameInvalidator(positionTick: () -> Long, animating: () -> Boolean): MutableLongState {
    val frame = remember { mutableLongStateOf(0L) }
    val tickFn by rememberUpdatedState(positionTick)
    val animFn by rememberUpdatedState(animating)
    LaunchedEffect(Unit) {
        var last = Long.MIN_VALUE
        while (true) {
            withFrameNanos { now ->
                val t = tickFn()
                if (t != last || animFn()) {
                    last = t
                    frame.longValue = now
                }
            }
        }
    }
    return frame
}
