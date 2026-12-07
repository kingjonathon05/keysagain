package app.keysagain.notation.render

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import app.keysagain.model.Hand
import app.keysagain.model.HandsSetting
import app.keysagain.model.Score
import app.keysagain.notation.NoteDisplayState
import app.keysagain.ui.FeedbackColors
import app.keysagain.ui.LocalFeedbackColors
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Precomputed falling-notes data for a score: tie chains merged into single bars, times in ms,
 * everything in primitive arrays sorted by start.
 */
internal class FallingModel(score: Score) {
    val clock = TickClock(score)
    val size: Int
    val pitch: IntArray
    val startMs: DoubleArray
    val endMs: DoubleArray
    val isLeft: BooleanArray
    val finger: IntArray
    val noteId: IntArray
    val maxDurMs: Double
    val measureMs: DoubleArray
    val measureLabel: Array<String>
    /** ScoreNote id -> index into the arrays (tied continuations map to their chain head). */
    val indexOfId: IntArray

    init {
        val sorted = score.notes.sortedWith(compareBy({ it.startTick }, { it.pitch }))
        val heads = ArrayList<Int>()
        val ends = ArrayList<Long>()
        val chainOf = HashMap<Int, Int>()
        val open = HashMap<Int, Int>()
        for ((i, n) in sorted.withIndex()) {
            val key = (n.hand.ordinal shl 8) or n.pitch
            val prev = open[key]
            if (n.tiedFromPrevious && prev != null && ends[prev] == n.startTick) {
                ends[prev] = n.endTick
                chainOf[n.id] = prev
                continue
            }
            open[key] = heads.size
            chainOf[n.id] = heads.size
            heads += i
            ends += n.endTick
        }
        size = heads.size
        pitch = IntArray(size) { sorted[heads[it]].pitch }
        startMs = DoubleArray(size) { clock.ms(sorted[heads[it]].startTick) }
        endMs = DoubleArray(size) { clock.ms(ends[it]) }
        isLeft = BooleanArray(size) { sorted[heads[it]].hand == Hand.LEFT }
        finger = IntArray(size) { sorted[heads[it]].finger ?: 0 }
        noteId = IntArray(size) { sorted[heads[it]].id }
        var maxDur = 0.0
        for (i in 0 until size) maxDur = max(maxDur, endMs[i] - startMs[i])
        maxDurMs = maxDur
        measureMs = DoubleArray(score.measures.size) { clock.ms(score.measures[it].startTick) }
        measureLabel = Array(score.measures.size) { score.measures[it].number.toString() }
        val maxId = score.notes.maxOfOrNull { it.id } ?: -1
        indexOfId = IntArray(maxId + 1) { -1 }
        for ((id, idx) in chainOf) if (id >= 0) indexOfId[id] = idx
    }

    /** First index whose bar could still be visible at [fromMs]. */
    fun firstVisible(fromMs: Double): Int {
        val target = fromMs - maxDurMs
        var lo = 0
        var hi = size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (startMs[mid] < target) lo = mid + 1 else hi = mid
        }
        return lo
    }
}

/** Per-state colours, rebuilt only when the display state changes (never per frame). */
private class FallingColors(model: FallingModel, state: NoteDisplayState, fb: FeedbackColors) {
    val fill = IntArray(model.size)
    val glow = BooleanArray(model.size)
    val held = BooleanArray(128)

    init {
        val right = fb.rightHand.toArgb()
        val left = fb.leftHand.toArgb()
        val dimRight = fb.rightHand.copy(alpha = 0.28f).toArgb()
        val dimLeft = fb.leftHand.copy(alpha = 0.28f).toArgb()
        for (i in 0 until model.size) {
            val active = when (state.hands) {
                HandsSetting.BOTH -> true
                HandsSetting.LEFT -> model.isLeft[i]
                HandsSetting.RIGHT -> !model.isLeft[i]
            }
            fill[i] = if (model.isLeft[i]) (if (active) left else dimLeft) else (if (active) right else dimRight)
        }
        for ((id, verdicts) in state.results) {
            val idx = model.indexOfId.getOrNull(id) ?: continue
            if (idx >= 0) fill[idx] = verdictColor(verdicts, fb).toArgb()
        }
        for (id in state.nextExpected) {
            val idx = model.indexOfId.getOrNull(id) ?: continue
            if (idx >= 0) glow[idx] = true
        }
        for (n in state.heldNotes) if (n in 0..127) held[n] = true
    }
}

/** Mutable per-frame scratch space (no allocation in draw). */
private class FallingScratch {
    val keyLit = IntArray(128)
    val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.LEFT }
}

private val DIGITS = arrayOf("0", "1", "2", "3", "4", "5")

@Composable
internal fun FallingNotesCanvas(
    state: NoteDisplayState,
    positionTick: () -> Long,
    lowestNote: Int,
    highestNote: Int,
    modifier: Modifier,
    lookaheadMs: Double,
) {
    val fb = LocalFeedbackColors.current
    val scheme = MaterialTheme.colorScheme
    val model = remember(state.score) { FallingModel(state.score) }
    val colors = remember(model, state, fb) { FallingColors(model, state, fb) }
    val geo = remember(lowestNote, highestNote) { KeyboardGeometry(lowestNote, highestNote) }
    val scratch = remember { FallingScratch() }
    val frame = rememberFrameInvalidator(positionTick) { colors.glow.isNotEmpty() && state.nextExpected.isNotEmpty() }
    val background = scheme.background
    val gridColor = scheme.onBackground.copy(alpha = 0.07f)
    val measureColor = scheme.onBackground.copy(alpha = 0.18f)
    val loopColor = scheme.primary.copy(alpha = 0.10f)
    val loopEdge = scheme.primary.copy(alpha = 0.7f)
    val hitColor = scheme.onBackground.copy(alpha = 0.35f)
    val labelArgb = scheme.onBackground.copy(alpha = 0.45f).toArgb()
    val textArgb = Color.White.toArgb()
    val lookahead = lookaheadMs.coerceAtLeast(250.0)

    Canvas(modifier.fillMaxSize().semantics { contentDescription = "Falling notes" }) {
        frame.longValue // subscribe: redraw only
        drawFalling(
            model, colors, geo, scratch, state, positionTick(), lookahead, fb,
            background, gridColor, measureColor, loopColor, loopEdge, hitColor, labelArgb, textArgb,
        )
    }
}

private fun DrawScope.drawFalling(
    model: FallingModel,
    colors: FallingColors,
    geo: KeyboardGeometry,
    scratch: FallingScratch,
    state: NoteDisplayState,
    tick: Long,
    lookaheadMs: Double,
    fb: FeedbackColors,
    background: Color,
    gridColor: Color,
    measureColor: Color,
    loopColor: Color,
    loopEdge: Color,
    hitColor: Color,
    labelArgb: Int,
    textArgb: Int,
) {
    val w = size.width
    val h = size.height
    if (w <= 0f || h <= 0f) return
    val whitePx = geo.whiteWidth * w
    val kbH = min(h * 0.22f, whitePx * 5.2f)
    val hitY = h - kbH
    val nowMs = model.clock.ms(tick)
    val pxPerMs = (hitY / lookaheadMs).toFloat()
    val nc = drawContext.canvas.nativeCanvas

    drawRect(background)

    // Octave guides at every C and F.
    for (n in geo.firstWhite..geo.lastWhite) {
        val pc = n % 12
        if ((pc == 0 || pc == 5) && !geo.left[n].isNaN()) {
            val x = geo.left[n] * w
            drawLine(gridColor, Offset(x, 0f), Offset(x, hitY), strokeWidth = if (pc == 0) 2f else 1f)
        }
    }

    clipRect(0f, 0f, w, hitY) {
        // Loop region
        val ls = state.loopStartTick
        val le = state.loopEndTick
        if (ls != null && le != null && le > ls) {
            val y1 = (hitY - (model.clock.ms(le) - nowMs) * pxPerMs).toFloat()
            val y0 = (hitY - (model.clock.ms(ls) - nowMs) * pxPerMs).toFloat()
            drawRect(loopColor, Offset(0f, y1), Size(w, y0 - y1))
            drawLine(loopEdge, Offset(0f, y0), Offset(w, y0), strokeWidth = 3f)
            drawLine(loopEdge, Offset(0f, y1), Offset(w, y1), strokeWidth = 3f)
        }

        // Measure lines with numbers
        scratch.labelPaint.color = labelArgb
        scratch.labelPaint.textSize = min(whitePx * 0.9f, 14f * density)
        val maxMs = nowMs + lookaheadMs
        for (i in model.measureMs.indices) {
            val ms = model.measureMs[i]
            if (ms < nowMs - 50) continue
            if (ms > maxMs) break
            val y = (hitY - (ms - nowMs) * pxPerMs).toFloat()
            drawLine(measureColor, Offset(0f, y), Offset(w, y), strokeWidth = 1.5f)
            nc.drawText(model.measureLabel[i], 4f * density, y - 3f * density, scratch.labelPaint)
        }

        // Notes
        val radius = CornerRadius(min(whitePx * 0.18f, 6f * density))
        val glowPulse = 0.35f + 0.25f * sin((System.nanoTime() % 1_000_000_000L) / 1e9f * 2f * Math.PI.toFloat())
        val glowColor = fb.keyHighlight.copy(alpha = glowPulse)
        scratch.textPaint.color = textArgb
        scratch.textPaint.textSize = min(geo.blackWidth * w * 0.9f, 15f * density)
        val textH = scratch.textPaint.textSize
        var i = model.firstVisible(nowMs)
        while (i < model.size) {
            val start = model.startMs[i]
            if (start > maxMs) break
            val end = model.endMs[i]
            val p = model.pitch[i]
            if (end < nowMs || !geo.contains(p)) { i++; continue }
            val x = geo.left[p] * w + 1f
            val bw = (geo.right[p] - geo.left[p]) * w - 2f
            val top = (hitY - (end - nowMs) * pxPerMs).toFloat()
            val bottom = min(hitY, (hitY - (start - nowMs) * pxPerMs).toFloat())
            val bh = max(2f, bottom - top)
            if (colors.glow[i]) {
                val g = 4f * density
                drawRoundRect(glowColor, Offset(x - g, top - g), Size(bw + 2 * g, bh + 2 * g), radius)
            }
            drawRoundRect(Color(colors.fill[i]), Offset(x, top), Size(bw, bh), radius)
            val f = model.finger[i]
            if (state.showFingering && f in 1..5 && bh > textH * 1.4f) {
                nc.drawText(DIGITS[f], x + bw / 2, bottom - textH * 0.35f, scratch.textPaint)
            }
            if (start <= nowMs && end > nowMs) scratch.keyLit[p] = colors.fill[i]
            i++
        }
    }

    // Hit line
    drawLine(hitColor, Offset(0f, hitY), Offset(w, hitY), strokeWidth = 2f * density)

    // Keyboard strip
    val lit = scratch.keyLit
    val whiteArgb = fb.whiteKey.toArgb()
    val heldArgb = fb.keyHighlight.toArgb()
    // Key bed: shows through the 1 px gaps so white keys read as separate keys on a light background.
    drawRect(fb.blackKey.copy(alpha = 0.28f), Offset(0f, hitY), Size(w, kbH))
    for (n in geo.firstWhite..geo.lastWhite) {
        if (geo.isBlack[n] || geo.left[n].isNaN()) continue
        val x = geo.left[n] * w
        val c = when {
            colors.held[n] -> heldArgb
            lit[n] != 0 -> lit[n]
            else -> whiteArgb
        }
        drawRect(Color(c), Offset(x + 0.5f, hitY), Size(whitePx - 1f, kbH))
        // Soft shade at the front edge of each white key.
        drawRect(fb.blackKey.copy(alpha = 0.06f), Offset(x + 0.5f, hitY + kbH * 0.88f), Size(whitePx - 1f, kbH * 0.12f))
    }
    val blackH = kbH * KeyboardGeometry.BLACK_HEIGHT
    val blackArgb = fb.blackKey.toArgb()
    for (n in geo.low..geo.high) {
        if (!geo.isBlack[n] || geo.left[n].isNaN()) continue
        val x = geo.left[n] * w
        val c = when {
            colors.held[n] -> heldArgb
            lit[n] != 0 -> lit[n]
            else -> blackArgb
        }
        drawRoundRect(Color(c), Offset(x, hitY), Size(geo.blackWidth * w, blackH), CornerRadius(2f * density))
    }
    java.util.Arrays.fill(lit, 0)
}
