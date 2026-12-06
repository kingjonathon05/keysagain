package app.keysagain.coach

import app.keysagain.model.Hand
import app.keysagain.model.Score
import app.keysagain.model.ScoredNote
import app.keysagain.model.Verdict
import app.keysagain.testing.TestScores
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import kotlin.math.abs

/** Builds judged performances of a 16-bar, two-hand, quarter-note score for analysis tests. */
object TestPerformances {
    const val BARS = 16

    /** RH ids 0..63, LH ids 64..127; each bar has four quarter notes per hand. */
    val sixteenBars: Score = TestScores.fromPitches(
        "sixteen",
        rightHand = List(BARS * 4) { 60 + (it % 8) },
        leftHand = List(BARS * 4) { 48 + (it % 5) },
    )

    /**
     * One ScoredNote per score note. [timing] gives the signed error (ms) for (hand, barIndex, beat 1..4);
     * [verdictsFor] can add pitch verdicts; velocities default to the expected 64.
     */
    fun perform(
        sessionId: String = "s1",
        timing: (Hand, Int, Int) -> Double = { _, _, _ -> 0.0 },
        wrong: (Hand, Int, Int) -> Boolean = { _, _, _ -> false },
        velocity: (Hand) -> Int = { 64 },
        withMeasureIndex: Boolean = true,
    ): List<ScoredNote> = sixteenBars.notes.map { n ->
        val i = if (n.hand == Hand.RIGHT) n.id else n.id - BARS * 4
        val bar = i / 4
        val beat = i % 4 + 1
        // Small deterministic jitter so data isn't perfectly flat.
        val jitter = ((i * 7 + if (n.hand == Hand.LEFT) 3 else 0) % 5 - 2) * 2.0
        val t = timing(n.hand, bar, beat) + jitter
        val isWrong = wrong(n.hand, bar, beat)
        val verdicts = buildSet {
            if (isWrong) add(Verdict.WRONG_NOTE)
            if (t <= -60) add(Verdict.EARLY) else if (t >= 60) add(Verdict.LATE)
        }
        ScoredNote(
            sessionId = sessionId,
            expectedNoteId = n.id,
            expectedPitch = n.pitch,
            playedPitch = if (isWrong) n.pitch + 1 else n.pitch,
            timingErrorMs = t,
            velocity = velocity(n.hand),
            expectedVelocity = 64,
            durationMs = 500.0,
            expectedDurationMs = 500.0,
            hand = n.hand,
            finger = null,
            measureIndex = if (withMeasureIndex) n.measureIndex else null,
            verdicts = verdicts,
            playedAtNanos = 1_000_000_000L + n.startTick * 1_250_000L + (t * 1_000_000).toLong(),
        )
    }

    /** "Left hand rushes on beat 3 in bars 9–12" by about [ms]. */
    fun lhRushesBeat3(sessionId: String = "s1", ms: Double = 60.0) =
        perform(sessionId, timing = { h, bar, beat -> if (h == Hand.LEFT && beat == 3 && bar in 8..11) -ms else 0.0 })

    fun isClose(a: Int, b: Int, tol: Int) = abs(a - b) <= tol

    val zone: ZoneId = ZoneOffset.UTC
    /** Monday 7 December 2026, 10:00 UTC. */
    val now: ZonedDateTime = ZonedDateTime.of(2026, 12, 7, 10, 0, 0, 0, ZoneOffset.UTC)

    fun clock(at: ZonedDateTime = now) = object : CoachClock {
        override fun nowMs() = at.toInstant().toEpochMilli()
        override val zone: ZoneId = ZoneOffset.UTC
    }
}
