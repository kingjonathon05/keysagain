package app.keysagain.midi.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.keysagain.model.Pitch
import app.keysagain.ui.LocalFeedbackColors

/** Number of white keys in [low]..[high]. */
internal fun whiteKeyCount(low: Int, high: Int): Int {
    var n = 0
    for (k in low..high) if (!Pitch.isBlack(k)) n++
    return n
}

/**
 * A compact piano strip for the connection and calibration screens: shows held notes, an optional highlighted
 * range, and (when [onPress] is set) plays notes on touch. Drawing iterates ints only (no allocation per frame).
 */
@Composable
fun KeyboardStrip(
    held: Set<Int>,
    modifier: Modifier = Modifier,
    lowest: Int = 21,
    highest: Int = 108,
    markedLow: Int? = null,
    markedHigh: Int? = null,
    height: Dp = 64.dp,
    onPress: ((Int) -> Unit)? = null,
    onRelease: ((Int) -> Unit)? = null,
) {
    val colors = LocalFeedbackColors.current
    val low = if (Pitch.isBlack(lowest)) lowest - 1 else lowest
    val high = if (Pitch.isBlack(highest)) highest + 1 else highest
    val whites = remember(low, high) { whiteKeyCount(low, high) }
    val outline = colors.blackKey.copy(alpha = 0.35f)
    val outside = Color.Black.copy(alpha = 0.28f)

    val input = if (onPress != null) Modifier.pointerInput(low, high) {
        awaitEachGesture {
            val down = awaitFirstDown()
            val note = noteAt(down.position, size.width.toFloat(), size.height.toFloat(), low, high, whites)
            if (note >= 0) {
                onPress(note)
                do {
                    val event = awaitPointerEvent()
                } while (event.changes.any { it.pressed })
                onRelease?.invoke(note)
            }
        }
    } else Modifier

    Canvas(
        modifier.fillMaxWidth().height(height).semantics { contentDescription = "Keyboard, ${held.size} keys held" }.then(input),
    ) {
        val w = size.width / whites
        val blackW = w * 0.62f
        val blackH = size.height * 0.62f
        var x = 0f
        // White keys.
        for (k in low..high) {
            if (Pitch.isBlack(k)) continue
            val on = held.contains(k)
            drawRect(if (on) colors.keyHighlight else colors.whiteKey, Offset(x, 0f), Size(w, size.height))
            drawRect(outline, Offset(x + w - 1f, 0f), Size(1f, size.height))
            x += w
        }
        // Black keys on top.
        x = 0f
        for (k in low..high) {
            if (Pitch.isBlack(k)) {
                val on = held.contains(k)
                drawRoundRect(if (on) colors.keyHighlight else colors.blackKey, Offset(x - blackW / 2, 0f), Size(blackW, blackH), CornerRadius(2f, 2f))
            } else {
                x += w
            }
        }
        // Shade keys outside the marked range, over both white and black keys.
        if (markedLow != null || markedHigh != null) {
            x = 0f
            for (k in low..high) {
                if (Pitch.isBlack(k)) continue
                if ((markedLow != null && k < markedLow) || (markedHigh != null && k > markedHigh)) drawRect(outside, Offset(x, 0f), Size(w, size.height))
                x += w
            }
        }
    }
}

/** Which key is under [p]. Black keys win where they overlap white keys. */
internal fun noteAt(p: Offset, width: Float, height: Float, low: Int, high: Int, whites: Int): Int {
    val w = width / whites
    val whiteIndex = (p.x / w).toInt().coerceIn(0, whites - 1)
    var idx = 0
    var whiteNote = low
    for (k in low..high) {
        if (Pitch.isBlack(k)) continue
        if (idx == whiteIndex) { whiteNote = k; break }
        idx++
    }
    if (p.y < height * 0.62f) {
        val within = p.x - whiteIndex * w
        if (within < w * 0.31f && whiteNote - 1 >= low && Pitch.isBlack(whiteNote - 1)) return whiteNote - 1
        if (within > w * 0.69f && whiteNote + 1 <= high && Pitch.isBlack(whiteNote + 1)) return whiteNote + 1
    }
    return whiteNote
}
