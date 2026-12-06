package app.keysagain.scoring.analysis

import app.keysagain.scoring.LoopPassResult
import kotlinx.serialization.Serializable

@Serializable
data class AutoSpeedUpConfig(
    /** Raise by this much after enough clean passes. */
    val stepPercent: Int = 5,
    /** Never go above this (the piece's target tempo; 100 = as written). */
    val targetPercent: Int = 100,
    /** Consecutive clean passes needed before each raise. */
    val cleanPassesNeeded: Int = 1,
    /** Fraction of notes that must be inside the on-time window for a pass to count as clean. */
    val minOnTimeFraction: Double = 0.9,
    /** Extra notes tolerated in a clean pass (grace notes, a brushed key). */
    val maxExtraNotes: Int = 0,
    /** After this many consecutive failed passes, lower the tempo (0 = never slow down). */
    val slowDownAfterFailures: Int = 3,
    val slowDownStepPercent: Int = 5,
    val minPercent: Int = 40,
)

@Serializable
data class SpeedDecision(val tempoPercent: Int, val changed: Boolean, val reason: Reason) {
    enum class Reason { RAISED, AT_TARGET, NEED_MORE_CLEAN_PASSES, NOT_CLEAN, LOWERED }
}

/**
 * Auto-speed-up for A–B loop practice: after [AutoSpeedUpConfig.cleanPassesNeeded] clean passes in a row the
 * tempo goes up by a step, capped at the target; optionally it comes down after repeated failures.
 * Feed it every [LoopPassResult] (e.g. from `PracticeScoringRun.passResults`) and apply the decision with
 * `PracticeScoringRun.setTempoPercent`, which takes effect from the next pass.
 */
class AutoSpeedUp(private val config: AutoSpeedUpConfig = AutoSpeedUpConfig()) {
    private var cleanStreak = 0
    private var failStreak = 0

    fun reset() {
        cleanStreak = 0
        failStreak = 0
    }

    fun onPass(result: LoopPassResult, currentPercent: Int = result.tempoPercent): SpeedDecision {
        val clean = result.isClean(config.minOnTimeFraction, config.maxExtraNotes)
        if (!clean) {
            cleanStreak = 0
            failStreak++
            if (config.slowDownAfterFailures > 0 && failStreak >= config.slowDownAfterFailures && currentPercent > config.minPercent) {
                failStreak = 0
                val lowered = (currentPercent - config.slowDownStepPercent).coerceAtLeast(config.minPercent)
                return SpeedDecision(lowered, lowered != currentPercent, SpeedDecision.Reason.LOWERED)
            }
            return SpeedDecision(currentPercent, false, SpeedDecision.Reason.NOT_CLEAN)
        }
        failStreak = 0
        cleanStreak++
        if (currentPercent >= config.targetPercent) return SpeedDecision(currentPercent, false, SpeedDecision.Reason.AT_TARGET)
        if (cleanStreak < config.cleanPassesNeeded) return SpeedDecision(currentPercent, false, SpeedDecision.Reason.NEED_MORE_CLEAN_PASSES)
        cleanStreak = 0
        val raised = (currentPercent + config.stepPercent).coerceAtMost(config.targetPercent)
        return SpeedDecision(raised, true, SpeedDecision.Reason.RAISED)
    }
}
