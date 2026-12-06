package app.keysagain.midi.calibration

import app.keysagain.model.Pitch
import kotlin.math.abs

/** Key range from "press your lowest and highest key", snapped to standard keyboard sizes. */
object KeyRange {
    data class Preset(val keys: Int, val lowest: Int, val highest: Int) {
        val label get() = "$keys keys (${Pitch.name(lowest)}–${Pitch.name(highest)})"
    }

    val PRESETS = listOf(
        Preset(49, 36, 84),   // C2..C6
        Preset(61, 36, 96),   // C2..C7 (Yamaha DGX-305)
        Preset(76, 28, 103),  // E1..G7
        Preset(88, 21, 108),  // A0..C8
    )

    /** How far a pressed key may be from a preset's end and still count as that preset (transpose/octave shift aside). */
    const val TOLERANCE = 2

    data class Result(val lowest: Int, val highest: Int, val preset: Preset?) {
        val keys get() = highest - lowest + 1
    }

    fun fromPresses(a: Int, b: Int): Result {
        val low = minOf(a, b).coerceIn(0, 127)
        val high = maxOf(a, b).coerceIn(0, 127)
        val match = PRESETS.firstOrNull { abs(it.lowest - low) <= TOLERANCE && abs(it.highest - high) <= TOLERANCE }
        if (match != null) return Result(match.lowest, match.highest, match)
        // A keyboard transposed by whole octaves still has a standard size: keep its real ends.
        val sized = PRESETS.firstOrNull { abs((it.highest - it.lowest) - (high - low)) <= TOLERANCE }
        return Result(low, high, sized?.takeIf { it.highest - it.lowest == high - low })
    }

    fun preset(keys: Int): Preset? = PRESETS.firstOrNull { it.keys == keys }
}
