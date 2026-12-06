package app.keysagain.notation.render

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.unit.dp
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import app.keysagain.model.Pitch
import app.keysagain.ui.LocalFeedbackColors
import kotlin.math.min

private val LABELS = Array(128) { Pitch.name(it) }
private val LETTERS = Array(128) { Pitch.name(it).dropLastWhile { c -> c.isDigit() || c == '-' } }

/**
 * Multi-touch piano strip. Each pointer plays one key; sliding across keys releases the old key
 * and presses the new one (glissando). A key held by two fingers is released when the last lifts.
 */
@Composable
internal fun PianoKeyboardCanvas(
    lowestNote: Int,
    highestNote: Int,
    highlighted: Map<Int, Color>,
    modifier: Modifier,
    labels: Boolean,
    onKeyDown: ((note: Int) -> Unit)?,
    onKeyUp: ((note: Int) -> Unit)?,
) {
    val geo = remember(lowestNote, highestNote) { KeyboardGeometry(lowestNote, highestNote) }
    val fb = LocalFeedbackColors.current
    val outline = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant
    val touched = remember { mutableStateMapOf<Long, Int>() }
    val down by rememberUpdatedState(onKeyDown)
    val up by rememberUpdatedState(onKeyUp)
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER } }
    val interactive = onKeyDown != null || onKeyUp != null
    // Never leave a note sounding when the keyboard leaves composition mid-touch.
    DisposableEffect(Unit) {
        onDispose {
            val held = touched.values.toSet()
            touched.clear()
            held.forEach { up?.invoke(it) }
        }
    }

    val input = if (!interactive) Modifier else Modifier.pointerInput(geo) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Main)
                val w = size.width.toFloat()
                val h = size.height.toFloat()
                for (c in event.changes) {
                    val id = c.id.value
                    val prev = touched[id]
                    if (c.pressed) {
                        val note = if (w > 0 && h > 0) geo.keyAt(c.position.x / w, c.position.y / h) else -1
                        if (note != prev) {
                            if (prev != null) {
                                touched.remove(id)
                                if (!touched.containsValue(prev)) up?.invoke(prev)
                            }
                            if (note >= 0) {
                                val already = touched.containsValue(note)
                                touched[id] = note
                                if (!already) down?.invoke(note)
                            }
                        }
                        c.consume()
                    } else if (prev != null) {
                        touched.remove(id)
                        if (!touched.containsValue(prev)) up?.invoke(prev)
                        c.consume()
                    }
                }
            }
        }
    }

    // Canvas (a Spacer) only honours fixed constraints, so a Box carries the default size.
    Box(modifier.fillMaxWidth().defaultMinSize(minHeight = 72.dp)) {
        Canvas(Modifier.matchParentSize().then(input).semantics { contentDescription = "Piano keyboard" }) {
            val w = size.width
            val h = size.height
            if (w <= 0f || h <= 0f) return@Canvas
            val whitePx = geo.whiteWidth * w
            val pressedColor = fb.keyHighlight
            val pressed = touched.values
            val nc = drawContext.canvas.nativeCanvas
            paint.textSize = min(whitePx * 0.42f, 13f * density)
            paint.color = labelColor.toArgb()
            for (n in geo.firstWhite..geo.lastWhite) {
                if (geo.isBlack[n] || geo.left[n].isNaN()) continue
                val x = geo.left[n] * w
                val c = highlighted[n] ?: if (n in pressed) pressedColor else fb.whiteKey
                drawRect(c, Offset(x, 0f), Size(whitePx, h))
                drawRect(outline, Offset(x, 0f), Size(whitePx, h), style = androidx.compose.ui.graphics.drawscope.Stroke(1f))
                if (labels && whitePx > 10f * density) {
                    val text = if (n % 12 == 0 || whitePx > 22f * density) (if (n % 12 == 0) LABELS[n] else LETTERS[n]) else null
                    if (text != null) nc.drawText(text, x + whitePx / 2, h - paint.textSize * 0.6f, paint)
                }
            }
            val bw = geo.blackWidth * w
            val bh = h * KeyboardGeometry.BLACK_HEIGHT
            for (n in geo.low..geo.high) {
                if (!geo.isBlack[n] || geo.left[n].isNaN()) continue
                val c = highlighted[n] ?: if (n in pressed) pressedColor else fb.blackKey
                drawRoundRect(c, Offset(geo.left[n] * w, 0f), Size(bw, bh), CornerRadius(2f * density))
            }
        }
    }
}
