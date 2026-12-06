package app.keysagain.notation.render

import android.content.Context
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RenderNode
import android.graphics.Typeface
import android.util.Log
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import app.keysagain.model.Hand
import app.keysagain.model.HandsSetting
import app.keysagain.notation.NoteDisplayState
import app.keysagain.notation.R
import app.keysagain.notation.engrave.DrawOp
import app.keysagain.notation.engrave.EngravedScore
import app.keysagain.notation.engrave.Engraver
import app.keysagain.notation.engrave.TextStyle
import app.keysagain.notation.notate.NotatedScore
import app.keysagain.notation.notate.Notator
import app.keysagain.ui.FeedbackColors
import app.keysagain.ui.LocalFeedbackColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Minimum staff spaces per line, so a line always holds a couple of measures. */
private const val MIN_LINE_SP = 36f
private const val MIN_SP_DP = 5f
private const val SCROLL_TAU_S = 0.12f
private const val INK_WIDTH_SP = 0.22f
private const val ERASER_RADIUS_SP = 1.2f

internal class SheetLayout(val notated: NotatedScore, val engraved: EngravedScore, val sp: Float, val widthPx: Float) {
    val systemHeightPx = engraved.systemHeight * sp
    val contentHeight = engraved.systems.size * systemHeightPx

    /** Staff-space size that fits [lines] systems in [heightPx] while keeping a usable line width. */
    companion object {
        fun staffSpace(systemHeightSp: Float, widthPx: Float, heightPx: Float, lines: Int, minPx: Float): Float {
            val byHeight = if (heightPx.isFinite() && heightPx > 0f) heightPx / (lines.coerceAtLeast(1) * systemHeightSp) else Float.MAX_VALUE
            val byWidth = widthPx / MIN_LINE_SP
            return max(minPx, min(byHeight, byWidth))
        }
    }
}

private class SheetPaints(typeface: Typeface) {
    val music = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.typeface = typeface; style = Paint.Style.FILL }
    val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.BUTT }
    val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    val chord = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) }
    val measureNo = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC) }
    val words = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD_ITALIC) }
    val overlay = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    val tmpPath = Path()

    fun setSize(sp: Float) {
        music.textSize = 4f * sp
        chord.textSize = 1.75f * sp
        measureNo.textSize = 1.2f * sp
        words.textSize = 1.5f * sp
    }
}

/** Colours derived from the display state; rebuilt on state change, read per frame. */
private class SheetColors(state: NoteDisplayState, fb: FeedbackColors, ink: Color, measureCount: Int) {
    val head: IntArray
    val glow: BooleanArray
    val heat = IntArray(measureCount)

    init {
        val maxId = state.score.notes.maxOfOrNull { it.id } ?: -1
        head = IntArray(maxId + 1)
        glow = BooleanArray(maxId + 1)
        if (state.hands != HandsSetting.BOTH) {
            val dim = ink.copy(alpha = 0.35f).toArgb()
            for (n in state.score.notes) {
                val active = (state.hands == HandsSetting.LEFT) == (n.hand == Hand.LEFT)
                if (!active && n.id >= 0) head[n.id] = dim
            }
        }
        for ((id, v) in state.results) if (id in head.indices) head[id] = verdictColor(v, fb).toArgb()
        for (id in state.nextExpected) if (id in glow.indices) glow[id] = true
        for ((m, rate) in state.heatmap) if (m in heat.indices) heat[m] = heatColor(rate, fb)
    }
}

/** Growable primitive buffers for the stroke being drawn. */
private class StrokeBuilder {
    var measure = IntArray(64); var fx = FloatArray(64); var y = FloatArray(64); var size = 0
    fun add(m: Int, f: Float, yy: Float) {
        if (size == measure.size) {
            measure = measure.copyOf(size * 2); fx = fx.copyOf(size * 2); y = y.copyOf(size * 2)
        }
        measure[size] = m; fx[size] = f; y[size] = yy; size++
    }
    fun clear() { size = 0 }
}

/** Mutable view state that must not trigger recomposition. */
private class SheetRuntime {
    var layout: SheetLayout? = null
    var scroll = Float.NaN
    var userScroll = Float.NaN
    var effectiveScroll = 0f
    var lastNanos = 0L
    var lastSystem = -1
    var animating = false
    var dirty = false

    var nodes: Array<RenderNode?> = emptyArray()
    var nodeLayout: SheetLayout? = null
    var nodeInk = 0

    // Ink
    var scoreId: String? = null
    val strokes = ArrayList<InkStroke>()
    val paths = ArrayList<Path>()
    var pathsLayout: SheetLayout? = null
    var pathsDirty = true
    val current = StrokeBuilder()
    val currentPath = Path()
    var drawing = false
    var erasing = false
    var penColor = 0

    fun contentPoint(x: Float, y: Float): Triple<Int, Float, Float>? {
        val l = layout ?: return null
        val eng = l.engraved
        if (eng.systems.isEmpty()) return null
        val cy = y + effectiveScroll
        val si = floor(cy / l.systemHeightPx).toInt().coerceIn(0, eng.systems.size - 1)
        val sys = eng.systems[si]
        val xs = x / l.sp
        val m = sys.measureAtX(xs)
        val k = m - sys.firstMeasure
        val left = sys.measureLeft[k]
        val right = sys.measureRight[k]
        val f = if (right > left) (xs - left) / (right - left) else 0f
        return Triple(m, f, (cy - si * l.systemHeightPx) / l.sp)
    }

    /** Content-space pixel position of an anchored point, or NaN x when it no longer exists. */
    fun toContent(l: SheetLayout, m: Int, f: Float, ySp: Float, out: FloatArray) {
        val eng = l.engraved
        if (m !in eng.systemOfMeasure.indices) { out[0] = Float.NaN; return }
        val si = eng.systemOfMeasure[m]
        val sys = eng.systems[si]
        val k = m - sys.firstMeasure
        val left = sys.measureLeft[k]
        val right = sys.measureRight[k]
        out[0] = (left + f * (right - left)) * l.sp
        out[1] = si * l.systemHeightPx + ySp * l.sp
    }

    private val tmp = FloatArray(2)

    fun rebuildPaths(l: SheetLayout) {
        paths.clear()
        for (s in strokes) paths += pathFor(l, s.measure, s.fx, s.y, s.size)
        pathsLayout = l
        pathsDirty = false
    }

    fun pathFor(l: SheetLayout, m: IntArray, fx: FloatArray, y: FloatArray, n: Int): Path {
        val p = Path()
        var started = false
        for (i in 0 until n) {
            toContent(l, m[i], fx[i], y[i], tmp)
            if (tmp[0].isNaN()) continue
            if (!started) { p.moveTo(tmp[0], tmp[1]); p.lineTo(tmp[0] + 0.01f, tmp[1]); started = true } else p.lineTo(tmp[0], tmp[1])
        }
        return p
    }

    fun begin(x: Float, y: Float, eraser: Boolean) {
        drawing = true
        erasing = eraser
        current.clear()
        currentPath.reset()
        add(x, y)
    }

    fun add(x: Float, y: Float) {
        if (!drawing) return
        if (erasing) { eraseAt(x, y); return }
        val a = contentPoint(x, y) ?: return
        current.add(a.first, a.second, a.third)
        val cy = y + effectiveScroll
        if (current.size == 1) { currentPath.moveTo(x, cy); currentPath.lineTo(x + 0.01f, cy) } else currentPath.lineTo(x, cy)
        dirty = true
    }

    fun cancel() { drawing = false; current.clear(); currentPath.reset(); dirty = true }

    /** Ends the stroke; returns true when the stroke list changed. */
    fun end(): Boolean {
        if (!drawing) return false
        drawing = false
        if (erasing) return true
        if (current.size == 0) return false
        strokes += InkStroke(penColor, INK_WIDTH_SP, current.measure.copyOf(current.size), current.fx.copyOf(current.size), current.y.copyOf(current.size))
        current.clear()
        currentPath.reset()
        pathsDirty = true
        dirty = true
        return true
    }

    private fun eraseAt(x: Float, y: Float) {
        val l = layout ?: return
        val cx = x
        val cy = y + effectiveScroll
        val r = ERASER_RADIUS_SP * l.sp
        val it = strokes.iterator()
        var removed = false
        while (it.hasNext()) {
            val s = it.next()
            for (i in 0 until s.size) {
                toContent(l, s.measure[i], s.fx[i], s.y[i], tmp)
                if (!tmp[0].isNaN() && hypot(tmp[0] - cx, tmp[1] - cy) <= r) { it.remove(); removed = true; break }
            }
        }
        if (removed) { pathsDirty = true; dirty = true }
    }
}

private fun loadBravura(context: Context): Typeface = try {
    context.resources.getFont(R.font.bravura)
} catch (e: Exception) {
    Log.w("SheetMusicView", "Bravura font unavailable; music glyphs will not render", e)
    Typeface.DEFAULT
}

@Composable
internal fun SheetMusicCanvas(
    state: NoteDisplayState,
    positionTick: () -> Long,
    modifier: Modifier,
    linesVisible: Int,
    onMeasureTap: (Int) -> Unit,
    annotationsEnabled: Boolean,
) {
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val scheme = MaterialTheme.colorScheme
    val fb = LocalFeedbackColors.current
    val paints = remember { SheetPaints(loadBravura(context)) }
    val store = remember { AnnotationStore(context) }
    val scope = rememberCoroutineScope()
    val rt = remember { SheetRuntime() }
    val tap by rememberUpdatedState(onMeasureTap)

    val notated by produceState<NotatedScore?>(null, state.score) {
        value = withContext(Dispatchers.Default) { Notator.notate(state.score) }
    }

    val scoreId = state.score.id
    LaunchedEffect(scoreId) {
        val loaded = withContext(Dispatchers.IO) { store.load(scoreId) }
        rt.scoreId = scoreId
        rt.strokes.clear()
        rt.strokes += loaded
        rt.pathsDirty = true
        rt.dirty = true
    }

    val ink = scheme.onSurface
    val inkArgb = ink.toArgb()
    rt.penColor = scheme.primary.toArgb()

    BoxWithConstraints(modifier.clipToBounds().background(scheme.surface).semantics { contentDescription = "Sheet music" }) {
        val ns = notated ?: return@BoxWithConstraints
        val widthPx = constraints.maxWidth.toFloat()
        val bounded = constraints.hasBoundedHeight
        val heightPx = if (bounded) constraints.maxHeight.toFloat() else Float.POSITIVE_INFINITY
        val sysHeightSp = remember(ns) { Engraver.vertical(ns).height }
        val sp = SheetLayout.staffSpace(sysHeightSp, widthPx, heightPx, linesVisible, MIN_SP_DP * density)
        val layout by produceState<SheetLayout?>(null, ns, widthPx, sp) {
            value = if (widthPx <= 0f) null else withContext(Dispatchers.Default) { SheetLayout(ns, Engraver.engrave(ns, widthPx / sp), sp, widthPx) }
        }
        val l = layout ?: return@BoxWithConstraints
        rt.layout = l
        val colors = remember(state, fb, ink, l) { SheetColors(state, fb, ink, ns.measures.size) }
        val frame = rememberFrameInvalidator(positionTick) { rt.animating || rt.dirty }

        val canvasModifier = (if (bounded) Modifier.fillMaxSize() else Modifier.fillMaxWidth().height(with(LocalDensity.current) { (l.systemHeightPx * linesVisible.coerceAtLeast(1)).toDp() }))
            .then(
                if (annotationsEnabled) Modifier.pointerInput(l) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val eraser = down.type == PointerType.Eraser || currentEvent.buttons.isSecondaryPressed
                        rt.begin(down.position.x, down.position.y, eraser)
                        down.consume()
                        var multi = false
                        var lastY = 0f
                        while (true) {
                            val ev = awaitPointerEvent()
                            var pressedCount = 0
                            var sumY = 0f
                            for (c in ev.changes) if (c.pressed) { pressedCount++; sumY += c.position.y }
                            if (pressedCount == 0) break
                            if (pressedCount >= 2) {
                                val avg = sumY / pressedCount
                                if (!multi) { rt.cancel(); multi = true } else {
                                    val base = if (rt.userScroll.isNaN()) rt.effectiveScroll else rt.userScroll
                                    rt.userScroll = base - (avg - lastY)
                                    rt.dirty = true
                                }
                                lastY = avg
                                ev.changes.forEach { it.consume() }
                                continue
                            }
                            if (multi) continue
                            for (c in ev.changes) if (c.id == down.id) {
                                for (h in c.historical) rt.add(h.position.x, h.position.y)
                                rt.add(c.position.x, c.position.y)
                                c.consume()
                            }
                        }
                        if (!multi && rt.end()) {
                            val id = rt.scoreId
                            val snapshot = rt.strokes.toList()
                            if (id != null) scope.launch(Dispatchers.IO) { runCatching { store.save(id, snapshot) } }
                        }
                    }
                } else Modifier
                    .pointerInput(l) {
                        detectTapGestures(onTap = { o -> rt.contentPoint(o.x, o.y)?.let { tap(it.first) } })
                    }
                    .pointerInput(l) {
                        detectVerticalDragGestures(
                            onVerticalDrag = { change, dy ->
                                val base = if (rt.userScroll.isNaN()) rt.effectiveScroll else rt.userScroll
                                rt.userScroll = base - dy
                                rt.dirty = true
                                change.consume()
                            },
                        )
                    },
            )

        val cursorColor = scheme.primary.copy(alpha = 0.30f).toArgb()
        val cursorLine = scheme.primary.toArgb()
        val loopColor = scheme.tertiary.copy(alpha = 0.12f).toArgb()
        val glowColor = fb.keyHighlight.copy(alpha = 0.55f).toArgb()
        Canvas(canvasModifier) {
            frame.longValue
            drawSheet(l, rt, paints, colors, state, positionTick(), inkArgb, cursorColor, cursorLine, loopColor, glowColor, frame.longValue)
        }
    }
}

private fun DrawScope.drawSheet(
    l: SheetLayout,
    rt: SheetRuntime,
    paints: SheetPaints,
    colors: SheetColors,
    state: NoteDisplayState,
    tick: Long,
    inkArgb: Int,
    cursorArgb: Int,
    cursorLineArgb: Int,
    loopArgb: Int,
    glowArgb: Int,
    nowNanos: Long,
) {
    rt.dirty = false
    val eng = l.engraved
    if (eng.systems.isEmpty()) return
    val nc = drawContext.canvas.nativeCanvas
    val sp = l.sp
    val sysH = l.systemHeightPx
    val h = size.height
    paints.setSize(sp)

    // Auto-scroll: keep the current system at the top, eased.
    val sysIdx = eng.systemForTick(tick)
    if (sysIdx != rt.lastSystem) { rt.lastSystem = sysIdx; rt.userScroll = Float.NaN }
    val maxScroll = max(0f, l.contentHeight - h)
    val target = min(sysIdx * sysH, maxScroll)
    val dt = if (rt.lastNanos == 0L || nowNanos <= rt.lastNanos) 0.016f else ((nowNanos - rt.lastNanos) / 1e9f).coerceIn(0f, 0.1f)
    rt.lastNanos = nowNanos
    if (rt.scroll.isNaN()) rt.scroll = target
    rt.scroll += (target - rt.scroll) * (1f - exp(-dt / SCROLL_TAU_S))
    if (abs(target - rt.scroll) < 0.5f) rt.scroll = target
    rt.animating = rt.scroll != target
    if (!rt.userScroll.isNaN()) rt.userScroll = rt.userScroll.coerceIn(0f, maxScroll)
    val scroll = if (rt.userScroll.isNaN()) rt.scroll else rt.userScroll
    rt.effectiveScroll = scroll

    if (rt.nodeLayout !== l || rt.nodeInk != inkArgb) {
        for (n in rt.nodes) n?.discardDisplayList()
        rt.nodes = arrayOfNulls(eng.systems.size)
        rt.nodeLayout = l
        rt.nodeInk = inkArgb
    }

    val first = floor(scroll / sysH).toInt().coerceIn(0, eng.systems.size - 1)
    val last = floor((scroll + h) / sysH).toInt().coerceIn(0, eng.systems.size - 1)
    val staffTop = (eng.staffTops[0] - 1.5f) * sp
    val staffBottom = (eng.staffBottom + 1.5f) * sp
    val loopStart = state.loopStartTick
    val loopEnd = state.loopEndTick
    for (i in first..last) {
        val sys = eng.systems[i]
        val y0 = i * sysH - scroll
        val top = y0 + staffTop
        val bottom = y0 + staffBottom

        // Heatmap
        for (k in sys.measureLeft.indices) {
            val c = colors.heat[sys.firstMeasure + k]
            if (c == 0) continue
            paints.overlay.color = c
            nc.drawRect(sys.measureLeft[k] * sp, top, sys.measureRight[k] * sp, bottom, paints.overlay)
        }
        // Loop region
        if (loopStart != null && loopEnd != null && loopEnd > loopStart && loopStart < sys.endTick && loopEnd > sys.startTick) {
            val xa = if (loopStart <= sys.startTick) sys.contentLeft else sys.xForTick(loopStart) - 0.8f
            val xb = if (loopEnd >= sys.endTick) sys.contentRight else sys.xForTick(loopEnd) - 0.8f
            paints.overlay.color = loopArgb
            nc.drawRect(xa * sp, top, xb * sp, bottom, paints.overlay)
        }

        // Static engraving
        var node = rt.nodes[i]
        if (node == null && nc.isHardwareAccelerated) {
            node = RenderNode("system$i").also { rn ->
                rn.setPosition(0, 0, l.widthPx.toInt().coerceAtLeast(1), sysH.toInt().coerceAtLeast(1))
                val rc = rn.beginRecording()
                renderOps(rc, sys.ops, sp, paints, inkArgb)
                rn.endRecording()
            }
            rt.nodes[i] = node
        }
        nc.save()
        nc.translate(0f, y0)
        if (node != null && nc.isHardwareAccelerated) nc.drawRenderNode(node) else renderOps(nc, sys.ops, sp, paints, inkArgb)
        nc.restore()

        // Noteheads, with verdict colours and next-note glow
        val r = 1.15f * sp
        for (k in sys.headX.indices) {
            val id = sys.headNoteId[k]
            val x = sys.headX[k] * sp
            val y = y0 + sys.headY[k] * sp
            if (id >= 0 && id < colors.glow.size && colors.glow[id]) {
                paints.overlay.color = glowArgb
                nc.drawCircle(x + 0.59f * sp, y, r, paints.overlay)
            }
            val c = if (id >= 0 && id < colors.head.size) colors.head[id] else 0
            paints.music.color = if (c == 0) inkArgb else c
            nc.drawText(sys.headGlyph, k, 1, x, y, paints.music)
        }
        if (state.showFingering) {
            paints.music.color = inkArgb
            for (k in sys.fingerX.indices) nc.drawText(sys.fingerGlyph, k, 1, sys.fingerX[k] * sp, y0 + sys.fingerY[k] * sp, paints.music)
        }

        // Cursor
        if (i == sysIdx) {
            val cx = sys.xForTick(tick) * sp
            paints.overlay.color = cursorArgb
            nc.drawRect(cx - 0.6f * sp, top, cx + 0.6f * sp, bottom, paints.overlay)
            paints.overlay.color = cursorLineArgb
            nc.drawRect(cx - 0.06f * sp, top, cx + 0.06f * sp, bottom, paints.overlay)
        }
    }

    // Ink annotations (content coordinates)
    if (rt.pathsDirty || rt.pathsLayout !== l) rt.rebuildPaths(l)
    if (rt.paths.isNotEmpty() || rt.drawing) {
        nc.save()
        nc.translate(0f, -scroll)
        for (k in rt.paths.indices) {
            val s = rt.strokes[k]
            paints.ink.color = s.color
            paints.ink.strokeWidth = s.width * sp
            nc.drawPath(rt.paths[k], paints.ink)
        }
        if (rt.drawing && !rt.erasing) {
            paints.ink.color = rt.penColor
            paints.ink.strokeWidth = INK_WIDTH_SP * sp
            nc.drawPath(rt.currentPath, paints.ink)
        }
        nc.restore()
    }
}

/** Replays engraved ops onto a canvas (recorded once per system into a RenderNode). */
private fun renderOps(c: AndroidCanvas, ops: List<DrawOp>, sp: Float, p: SheetPaints, ink: Int) {
    p.line.color = ink
    p.fill.color = ink
    p.music.color = ink
    p.chord.color = ink
    p.measureNo.color = ink
    p.words.color = ink
    for (op in ops) when (op) {
        is DrawOp.Line -> {
            p.line.strokeWidth = op.width * sp
            c.drawLine(op.x1 * sp, op.y1 * sp, op.x2 * sp, op.y2 * sp, p.line)
        }
        is DrawOp.Glyph -> {
            val s = op.glyph.toString()
            if (op.scaleY == 1f) c.drawText(s, op.x * sp, op.y * sp, p.music) else {
                c.save()
                c.translate(op.x * sp, op.y * sp)
                c.scale(1f + (op.scaleY - 1f) * 0.3f, op.scaleY)
                c.drawText(s, 0f, 0f, p.music)
                c.restore()
            }
        }
        is DrawOp.Beam -> {
            val t = op.thickness * sp * if (op.down) 1f else -1f
            val path = p.tmpPath
            path.reset()
            path.moveTo(op.x1 * sp, op.y1 * sp)
            path.lineTo(op.x2 * sp, op.y2 * sp)
            path.lineTo(op.x2 * sp, op.y2 * sp + t)
            path.lineTo(op.x1 * sp, op.y1 * sp + t)
            path.close()
            c.drawPath(path, p.fill)
        }
        is DrawOp.Tie -> {
            val len = hypot(op.x2 - op.x1, op.y2 - op.y1)
            val height = (len * 0.12f).coerceIn(0.5f, 1.4f)
            val dir = if (op.up) -1f else 1f
            val mx = (op.x1 + op.x2) / 2 * sp
            val my = (op.y1 + op.y2) / 2 * sp
            val path = p.tmpPath
            path.reset()
            path.moveTo(op.x1 * sp, op.y1 * sp)
            path.quadTo(mx, my + dir * 2f * height * sp, op.x2 * sp, op.y2 * sp)
            path.quadTo(mx, my + dir * 2f * (height - 0.2f) * sp, op.x1 * sp, op.y1 * sp)
            path.close()
            c.drawPath(path, p.fill)
        }
        is DrawOp.Text -> {
            val paint = when (op.style) {
                TextStyle.CHORD -> p.chord
                TextStyle.MEASURE_NUMBER -> p.measureNo
                TextStyle.WORDS -> p.words
            }
            paint.textAlign = if (op.centered) Paint.Align.CENTER else Paint.Align.LEFT
            c.drawText(op.text, op.x * sp, op.y * sp, paint)
        }
    }
}
