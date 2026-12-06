package app.keysagain.importer.posture

import kotlin.math.acos
import kotlin.math.sqrt

/** MediaPipe hand landmark indices. */
object HandLandmark {
    const val WRIST = 0
    const val THUMB_CMC = 1; const val THUMB_MCP = 2; const val THUMB_IP = 3; const val THUMB_TIP = 4
    const val INDEX_MCP = 5; const val INDEX_PIP = 6; const val INDEX_DIP = 7; const val INDEX_TIP = 8
    const val MIDDLE_MCP = 9; const val MIDDLE_PIP = 10; const val MIDDLE_DIP = 11; const val MIDDLE_TIP = 12
    const val RING_MCP = 13; const val RING_PIP = 14; const val RING_DIP = 15; const val RING_TIP = 16
    const val PINKY_MCP = 17; const val PINKY_PIP = 18; const val PINKY_DIP = 19; const val PINKY_TIP = 20
    const val COUNT = 21

    /** Bone pairs for drawing the skeleton. */
    val CONNECTIONS = intArrayOf(
        0, 1, 1, 2, 2, 3, 3, 4,
        0, 5, 5, 6, 6, 7, 7, 8,
        5, 9, 9, 10, 10, 11, 11, 12,
        9, 13, 13, 14, 14, 15, 15, 16,
        13, 17, 0, 17, 17, 18, 18, 19, 19, 20,
    )
}

enum class PostureIssue(val bit: Int, val title: String, val tip: String) {
    FLAT_FINGERS(1, "Flat fingers", "Curve your fingers as if holding a ball; play on the fingertips, not the pads."),
    COLLAPSED_WRIST(2, "Wrist dropping", "Lift your wrist level with your knuckles; keep the forearm, wrist and hand in one line."),
    TENSE_THUMB(4, "Stiff thumb", "Let the thumb hang relaxed and slightly bent; play with its side tip and don't stick it out."),
    ;

    companion object {
        fun fromMask(mask: Int): List<PostureIssue> = entries.filter { mask and it.bit != 0 }
    }
}

/** Thresholds for [PostureAnalyzer]. Angles in degrees; ratios relative to palm length. */
data class PostureThresholds(
    /** A finger whose PIP+DIP bend is below this is flat. Relaxed playing curvature is usually 50–90°. */
    val flatFingerBendDeg: Float = 30f,
    /** How many of index/middle/ring must be flat to flag the hand. */
    val flatFingerCount: Int = 2,
    /** Wrist below the knuckle line by more than this fraction of palm length (image down = gravity). */
    val wristDropRatio: Float = 0.30f,
    /** Thumb counts as locked straight above this IP angle and MCP angle. */
    val thumbStraightDeg: Float = 168f,
    /** Thumb sticking out: angle between thumb and the hand's forward axis. */
    val thumbSplayDeg: Float = 70f,
)

/** Per-hand measurements written by [PostureAnalyzer.analyze]; reused across frames (no allocation). */
class PostureReading {
    val fingerBend = FloatArray(4) // index, middle, ring, pinky: (180-PIP) + (180-DIP)
    var wristDrop = 0f
    var thumbIpDeg = 0f
    var thumbMcpDeg = 0f
    var thumbSplayDeg = 0f
    var issues = 0
}

/**
 * Posture heuristics from 21 hand landmarks.
 *
 * Joint angles come from 3D world landmarks (metres, hand-centred; camera-aligned axes), which are robust to
 * foreshortening. The wrist check uses the vertical axis (y grows downward, as in the image), which assumes the
 * phone stands on the music rest facing the player — the setup the screen asks for.
 *
 * [analyze] allocates nothing, so it can run on every camera frame.
 */
class PostureAnalyzer(var thresholds: PostureThresholds = PostureThresholds()) {

    /** [lm] holds 21 xyz triples starting at [offset]. */
    fun analyze(lm: FloatArray, offset: Int, out: PostureReading): Int {
        val t = thresholds
        var flat = 0
        for (f in 0 until 4) {
            val mcp = HandLandmark.INDEX_MCP + 4 * f
            val pip = angle(lm, offset, mcp, mcp + 1, mcp + 2)
            val dip = angle(lm, offset, mcp + 1, mcp + 2, mcp + 3)
            out.fingerBend[f] = (180f - pip) + (180f - dip)
            if (f < 3 && out.fingerBend[f] < t.flatFingerBendDeg) flat++
        }

        val palm = dist(lm, offset, HandLandmark.WRIST, HandLandmark.MIDDLE_MCP).coerceAtLeast(1e-6f)
        val knuckleY = (y(lm, offset, HandLandmark.INDEX_MCP) + y(lm, offset, HandLandmark.MIDDLE_MCP) +
            y(lm, offset, HandLandmark.RING_MCP) + y(lm, offset, HandLandmark.PINKY_MCP)) / 4f
        out.wristDrop = (y(lm, offset, HandLandmark.WRIST) - knuckleY) / palm

        out.thumbMcpDeg = angle(lm, offset, HandLandmark.THUMB_CMC, HandLandmark.THUMB_MCP, HandLandmark.THUMB_IP)
        out.thumbIpDeg = angle(lm, offset, HandLandmark.THUMB_MCP, HandLandmark.THUMB_IP, HandLandmark.THUMB_TIP)
        out.thumbSplayDeg = angleBetween(
            lm, offset,
            HandLandmark.THUMB_MCP, HandLandmark.THUMB_TIP,
            HandLandmark.WRIST, HandLandmark.MIDDLE_MCP,
        )

        var issues = 0
        if (flat >= t.flatFingerCount) issues = issues or PostureIssue.FLAT_FINGERS.bit
        if (out.wristDrop > t.wristDropRatio) issues = issues or PostureIssue.COLLAPSED_WRIST.bit
        val locked = out.thumbIpDeg > t.thumbStraightDeg && out.thumbMcpDeg > t.thumbStraightDeg - 8f
        if (locked || out.thumbSplayDeg > t.thumbSplayDeg) issues = issues or PostureIssue.TENSE_THUMB.bit
        out.issues = issues
        return issues
    }

    private fun y(lm: FloatArray, o: Int, i: Int) = lm[o + i * 3 + 1]

    private fun dist(lm: FloatArray, o: Int, a: Int, b: Int): Float {
        val dx = lm[o + a * 3] - lm[o + b * 3]
        val dy = lm[o + a * 3 + 1] - lm[o + b * 3 + 1]
        val dz = lm[o + a * 3 + 2] - lm[o + b * 3 + 2]
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    /** Interior angle at [b] between segments b→a and b→c, degrees (180 = straight). */
    fun angle(lm: FloatArray, o: Int, a: Int, b: Int, c: Int): Float {
        val ux = lm[o + a * 3] - lm[o + b * 3]; val uy = lm[o + a * 3 + 1] - lm[o + b * 3 + 1]; val uz = lm[o + a * 3 + 2] - lm[o + b * 3 + 2]
        val vx = lm[o + c * 3] - lm[o + b * 3]; val vy = lm[o + c * 3 + 1] - lm[o + b * 3 + 1]; val vz = lm[o + c * 3 + 2] - lm[o + b * 3 + 2]
        return vecAngle(ux, uy, uz, vx, vy, vz)
    }

    /** Angle between directions a1→a2 and b1→b2, degrees. */
    private fun angleBetween(lm: FloatArray, o: Int, a1: Int, a2: Int, b1: Int, b2: Int): Float {
        val ux = lm[o + a2 * 3] - lm[o + a1 * 3]; val uy = lm[o + a2 * 3 + 1] - lm[o + a1 * 3 + 1]; val uz = lm[o + a2 * 3 + 2] - lm[o + a1 * 3 + 2]
        val vx = lm[o + b2 * 3] - lm[o + b1 * 3]; val vy = lm[o + b2 * 3 + 1] - lm[o + b1 * 3 + 1]; val vz = lm[o + b2 * 3 + 2] - lm[o + b1 * 3 + 2]
        return vecAngle(ux, uy, uz, vx, vy, vz)
    }

    private fun vecAngle(ux: Float, uy: Float, uz: Float, vx: Float, vy: Float, vz: Float): Float {
        val nu = sqrt(ux * ux + uy * uy + uz * uz); val nv = sqrt(vx * vx + vy * vy + vz * vz)
        if (nu < 1e-9f || nv < 1e-9f) return 180f
        val c = ((ux * vx + uy * vy + uz * vz) / (nu * nv)).coerceIn(-1f, 1f)
        return Math.toDegrees(acos(c).toDouble()).toFloat()
    }
}

/**
 * Debounces per-frame issue masks: an issue is reported once it appears in at least [onFraction] of the last
 * [window] frames, and cleared when it drops below [offFraction] (hysteresis). Allocation-free.
 */
class PostureSmoother(private val window: Int = 20, private val onFraction: Float = 0.6f, private val offFraction: Float = 0.3f) {
    private val ring = IntArray(window)
    private var pos = 0
    private var filled = 0
    private val counts = IntArray(PostureIssue.entries.size)
    var current = 0; private set

    fun reset() { ring.fill(0); pos = 0; filled = 0; counts.fill(0); current = 0 }

    fun update(mask: Int): Int {
        if (filled == window) {
            val old = ring[pos]
            for (i in counts.indices) if (old and (1 shl i) != 0) counts[i]--
        } else filled++
        ring[pos] = mask
        pos = (pos + 1) % window
        for (i in counts.indices) if (mask and (1 shl i) != 0) counts[i]++
        var next = current
        for (i in counts.indices) {
            val frac = counts[i].toFloat() / window
            val bit = 1 shl i
            if (frac >= onFraction) next = next or bit
            else if (frac <= offFraction) next = next and bit.inv()
        }
        current = next
        return current
    }
}
