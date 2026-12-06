package app.keysagain

import app.keysagain.model.ScoringEngine
import app.keysagain.scoring.DefaultScoringEngine
import app.keysagain.testing.PerformanceReplay
import app.keysagain.testing.ScoringFixtures
import app.keysagain.testing.ScoringGoldens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The plan's integration check: every recorded performance in core/testing/src/main/resources/performances is
 * replayed through the ScoringEngine the app ships (the class Hilt binds in :core:scoring's ScoringModule) and its
 * SessionSummary must match the committed golden JSON exactly.
 *
 * Run with `./gradlew :app:testDebugUnitTest` (also part of `testDebugUnitTest`). After an intentional scoring
 * change, regenerate the goldens with
 * `KEYSAGAIN_UPDATE_FIXTURES=1 ./gradlew :core:scoring:testDebugUnitTest --tests '*RecordedPerformancesTest*' --rerun`
 * and review the diff.
 */
class RecordedPerformancesIntegrationTest {
    private val engine: ScoringEngine = DefaultScoringEngine()

    @Test fun everyRecordedPerformanceMatchesItsGoldenSummary() {
        assertTrue("no recorded performances found", ScoringFixtures.all.size >= 20)
        val mismatches = ScoringGoldens.verifyAll(engine)
        assertTrue(mismatches.joinToString("\n\n"), mismatches.isEmpty())
    }

    @Test fun replaysAreDeterministic() {
        for (f in ScoringFixtures.all) {
            val a = PerformanceReplay.replay(engine, f).summary
            val b = PerformanceReplay.replay(engine, f).summary
            assertEquals(f.name, a, b)
        }
    }
}
