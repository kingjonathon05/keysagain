package app.keysagain.midi.mic

/** Notes found in audio. Times are raw System.nanoTime() of the audio frame where the note starts/ends. */
interface DetectedNoteSink {
    fun noteOn(note: Int, velocity: Int, timeNanos: Long)
    fun noteOff(note: Int, timeNanos: Long)
}

/** Maps an RMS level in dBFS to a MIDI velocity: [floorDb] -> 8, [ceilDb] -> 127. */
fun velocityFromDb(db: Double, floorDb: Double = -50.0, ceilDb: Double = -8.0): Int {
    val t = ((db - floorDb) / (ceilDb - floorDb)).coerceIn(0.0, 1.0)
    return (8 + t * 119).toInt().coerceIn(1, 127)
}
