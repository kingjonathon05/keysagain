package app.keysagain.importer.simplify

import app.keysagain.content.arrange.ArrangementSimplifier
import app.keysagain.model.ArrangementLevel
import app.keysagain.model.Score
import javax.inject.Inject

/**
 * Arrangement simplifier: makes EASY / MEDIUM versions of a score. The importer's seam onto the production
 * simplifier, which lives in :core:content ([ArrangementSimplifier]); bound in [app.keysagain.importer.ImporterModule].
 */
interface Simplifier {
    /** Returns a new score (same measures, tempo, key and chord symbols) arranged at [level]. FULL returns the notes unchanged. */
    fun simplify(score: Score, level: ArrangementLevel): Score
}

/** [Simplifier] over :core:content's [ArrangementSimplifier]; keeps the source id and title (callers rename). */
class ContentSimplifier @Inject constructor() : Simplifier {
    override fun simplify(score: Score, level: ArrangementLevel): Score {
        if (level == ArrangementLevel.FULL) return score
        return ArrangementSimplifier.simplify(score, level).copy(id = score.id, title = score.title)
    }
}
