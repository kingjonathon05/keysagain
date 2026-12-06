package app.keysagain.midi.mic

/**
 * Online note decoding of Basic Pitch posteriorgrams (88 piano keys per frame, ~11.6 ms per frame). Mirrors
 * basic-pitch's offline rules in streaming form: an onset is a local peak of the onset posterior above
 * [onsetThreshold]; a note continues while its frame posterior stays above [frameThreshold]; strong frame
 * activation without an onset for [inferFrames] frames also starts a note (basic-pitch's "infer onsets").
 * Decisions lag one frame (peak picking needs the next frame). Allocation free after construction.
 */
class PolyphonicNoteTracker(
    private val sink: DetectedNoteSink,
    private val onsetThreshold: Float = 0.5f,
    private val frameThreshold: Float = 0.3f,
    private val offFrames: Int = 2,
    private val inferThreshold: Float = 0.7f,
    private val inferFrames: Int = 3,
    private val minRestrikeFrames: Int = 4,
) {
    private var prevOnset = FloatArray(KEYS)
    private var curOnset = FloatArray(KEYS)
    private val curNote = FloatArray(KEYS)
    private var curTime = 0L
    private var curVelocity = 64
    private var hasCur = false

    private val active = BooleanArray(KEYS)
    private val activeFrames = IntArray(KEYS)
    private val lowCount = IntArray(KEYS)
    private val lowStart = LongArray(KEYS)
    private val inferCount = IntArray(KEYS)
    private val inferStart = LongArray(KEYS)

    /** Feeds one frame; decides the previous one. Arrays are copied, the caller may reuse them. */
    fun onFrame(onset: FloatArray, note: FloatArray, timeNanos: Long, velocityHint: Int) {
        if (hasCur) decide(onset)
        // Shift: cur -> prev, new -> cur.
        val t = prevOnset; prevOnset = curOnset; curOnset = t
        System.arraycopy(onset, 0, curOnset, 0, KEYS)
        System.arraycopy(note, 0, curNote, 0, KEYS)
        curTime = timeNanos
        curVelocity = velocityHint
        hasCur = true
    }

    fun reset(timeNanos: Long) {
        for (p in 0 until KEYS) if (active[p]) { sink.noteOff(LOWEST + p, timeNanos); active[p] = false }
        hasCur = false
        prevOnset.fill(0f); curOnset.fill(0f)
        lowCount.fill(0); inferCount.fill(0)
    }

    private fun decide(nextOnset: FloatArray) {
        for (p in 0 until KEYS) {
            val o = curOnset[p]
            val isPeak = o >= onsetThreshold && o > prevOnset[p] && o >= nextOnset[p]
            val n = curNote[p]
            if (isPeak) {
                if (active[p]) {
                    if (activeFrames[p] < minRestrikeFrames) { activeFrames[p]++; continue }
                    sink.noteOff(LOWEST + p, curTime)
                }
                on(p, velocity(o), curTime)
                continue
            }
            if (active[p]) {
                activeFrames[p]++
                if (n < frameThreshold) {
                    if (lowCount[p] == 0) lowStart[p] = curTime
                    lowCount[p]++
                    if (lowCount[p] >= offFrames) {
                        sink.noteOff(LOWEST + p, lowStart[p])
                        active[p] = false
                    }
                } else {
                    lowCount[p] = 0
                }
            } else if (n >= inferThreshold) {
                if (inferCount[p] == 0) inferStart[p] = curTime
                inferCount[p]++
                if (inferCount[p] >= inferFrames) on(p, velocity(n), inferStart[p])
            } else {
                inferCount[p] = 0
            }
        }
    }

    private fun velocity(strength: Float): Int = (curVelocity * (0.6f + 0.4f * strength.coerceIn(0f, 1f))).toInt().coerceIn(1, 127)

    private fun on(p: Int, velocity: Int, t: Long) {
        sink.noteOn(LOWEST + p, velocity, t)
        active[p] = true
        activeFrames[p] = 0
        lowCount[p] = 0
        inferCount[p] = 0
    }

    companion object {
        const val KEYS = 88
        const val LOWEST = 21
    }
}
