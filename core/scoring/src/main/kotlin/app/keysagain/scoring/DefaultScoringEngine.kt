package app.keysagain.scoring

import app.keysagain.model.Score
import app.keysagain.model.ScoringEngine
import app.keysagain.model.ScoringOptions
import app.keysagain.model.SessionSummary
import app.keysagain.scoring.engine.ExpectedTrack
import app.keysagain.scoring.engine.FlowScoringRun
import app.keysagain.scoring.engine.WaitScoringRun
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The production [ScoringEngine]. Stateless; each [start] builds an independent run.
 * [ScoringOptions.mode] == PRACTICE_WAIT selects wait mode; every other mode scores in flow mode.
 */
@Singleton
class DefaultScoringEngine(private val tolerances: ScoringTolerances) : ScoringEngine {
    @Inject constructor() : this(ScoringTolerances())

    override fun start(score: Score, options: ScoringOptions, sessionId: String, startNanos: Long): PracticeScoringRun {
        val track = ExpectedTrack(score, options)
        return if (options.isWaitMode) {
            WaitScoringRun(track, options, tolerances, sessionId, startNanos)
        } else {
            FlowScoringRun(track, options, tolerances, sessionId, startNanos)
        }
    }
}

/** 0..100 overall score for a [SessionSummary]: accuracy weighs most, then timing, then dynamics. */
fun SessionSummary.overallScore(): Double = (100.0 * (0.6 * accuracy + 0.3 * timingScore + 0.1 * dynamicsScore)).coerceIn(0.0, 100.0)
