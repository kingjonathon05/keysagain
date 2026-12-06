package app.keysagain.coach.analysis

import app.keysagain.model.Hand
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Inclusive range of printed bar numbers. */
@Serializable
data class BarRange(val first: Int, val last: Int) {
    override fun toString(): String = if (first == last) "bar $first" else "bars $first–$last"
}

@Serializable
enum class TimingDirection { EARLY, LATE }

@Serializable
enum class LoudnessDirection { LOUD, SOFT }

/**
 * One statistically supported observation about a performance. Serialised (compactly) into the prompt
 * so Claude phrases facts rather than inventing them; [MistakePhrasing] renders the same facts offline.
 * [weight] orders findings by how much fixing them would help.
 */
@Serializable
sealed interface Finding {
    val weight: Double

    /** A hand is consistently early/late on one beat of the bar ("left hand rushes on beat 3 in bars 9–12"). */
    @Serializable @SerialName("beat_timing")
    data class BeatTiming(
        val hand: Hand,
        val beat: Int,
        val direction: TimingDirection,
        val meanMs: Int,
        val bars: BarRange?,
        val notes: Int,
        override val weight: Double,
    ) : Finding

    /** A whole hand leans early/late (optionally only in a passage). */
    @Serializable @SerialName("hand_timing")
    data class HandTiming(
        val hand: Hand,
        val direction: TimingDirection,
        val meanMs: Int,
        val bars: BarRange?,
        val notes: Int,
        override val weight: Double,
    ) : Finding

    /** Timing scatters a lot around the beat even without a consistent lean. */
    @Serializable @SerialName("unsteady")
    data class Unsteady(val hand: Hand?, val spreadMs: Int, override val weight: Double) : Finding

    /** The pulse drifted over the run: later notes increasingly early (speeding up) or late (slowing down). */
    @Serializable @SerialName("tempo_drift")
    data class TempoDrift(val speedingUp: Boolean, val driftMs: Int, override val weight: Double) : Finding

    /** A passage with many wrong or missed notes. */
    @Serializable @SerialName("trouble_bars")
    data class TroubleBars(
        val bars: BarRange,
        val hand: Hand?,
        val wrong: Int,
        val missed: Int,
        val errorRate: Double,
        override val weight: Double,
    ) : Finding

    /** A hand plays consistently louder/softer than marked. */
    @Serializable @SerialName("dynamics")
    data class Dynamics(val hand: Hand, val direction: LoudnessDirection, val meanVelocityDelta: Int, override val weight: Double) : Finding

    /** The accompanying hand covers the melody. */
    @Serializable @SerialName("balance")
    data class Balance(val louderHand: Hand, val velocityGap: Int, override val weight: Double) : Finding

    /** Notes released too early (or held too long). */
    @Serializable @SerialName("duration")
    data class Duration(val hand: Hand, val tooShort: Boolean, val percent: Int, override val weight: Double) : Finding

    /** Many notes that are not in the score. */
    @Serializable @SerialName("extra_notes")
    data class ExtraNotes(val count: Int, val percentOfExpected: Int, override val weight: Double) : Finding
}

@Serializable
data class HandStats(
    val hand: Hand,
    val notes: Int,
    val correct: Int,
    val wrong: Int,
    val missed: Int,
    val meanTimingMs: Int,
    val spreadMs: Int,
    val earlyPercent: Int,
    val latePercent: Int,
    val meanVelocityDelta: Int,
)

@Serializable
data class MistakeAnalysis(
    val expected: Int,
    val correct: Int,
    val wrong: Int,
    val missed: Int,
    val extra: Int,
    val hands: List<HandStats>,
    val findings: List<Finding>,
) {
    val accuracyPercent: Int get() = if (expected == 0) 0 else Math.round(100.0 * correct / expected).toInt()
}
