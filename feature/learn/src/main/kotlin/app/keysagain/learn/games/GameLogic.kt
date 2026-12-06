package app.keysagain.learn.games

import app.keysagain.learn.quiz.Question
import app.keysagain.learn.quiz.QuestionBank
import app.keysagain.learn.quiz.Topic
import kotlin.math.abs
import kotlin.random.Random

/** The daily challenge: the same ten questions for everyone on a given day. */
object DailyChallenge {
    private val TOPICS = listOf(Topic.NOTES_TREBLE, Topic.NOTES_BASS, Topic.INTERVALS, Topic.CHORDS, Topic.KEY_SIGNATURES, Topic.CHORD_SYMBOLS, Topic.ROMAN_NUMERALS, Topic.CIRCLE_OF_FIFTHS)
    const val SIZE = 10

    fun seed(epochDay: Long): Long = epochDay * 7_919L + 104_729L

    fun questions(epochDay: Long): List<Question> {
        val rnd = Random(seed(epochDay))
        return List(SIZE) { i ->
            val topic = TOPICS[rnd.nextInt(TOPICS.size)]
            val level = 2 + (i * 5) / SIZE // ramps 2..6
            QuestionBank.generate(topic, level, rnd, id = "daily-$epochDay-$i")
        }
    }

    /** Points: 100 per right answer plus up to 50 for speed (full bonus under 2 s, none after 10 s). */
    fun points(right: Boolean, answerMs: Long): Int {
        if (!right) return 0
        val bonus = ((10_000 - answerMs.coerceIn(2_000, 10_000)) / 8_000.0 * 50).toInt()
        return 100 + bonus
    }

    fun exerciseId(epochDay: Long) = "daily-$epochDay"
}

/** Note-reading arcade rules: lives, combo multiplier and a shrinking time limit. */
object Arcade {
    const val LIVES = 3
    fun timeLimitMs(correctSoFar: Int): Long = (5_000L - correctSoFar * 150L).coerceAtLeast(1_200L)
    fun level(correctSoFar: Int): Int = (1 + correctSoFar / 5).coerceAtMost(QuestionBank.MAX_LEVEL)
    fun points(combo: Int, answerMs: Long, limitMs: Long): Int {
        val speed = ((limitMs - answerMs).coerceAtLeast(0) * 10 / limitMs.coerceAtLeast(1)).toInt()
        return (10 + speed) * (1 + combo / 5)
    }
}

enum class Judgement(val label: String, val points: Int) { PERFECT("Perfect", 100), GOOD("Good", 50), MISS("Miss", 0) }

/**
 * Rhythm game round: target hit times on a beat grid, judged against key-press timestamps
 * (NoteEvent nanos, same clock). Allocation-free judging; arrays sized up front.
 */
class RhythmRound(val bpm: Double, val beats: DoubleArray, val startNanos: Long, private val perfectMs: Double = 50.0, private val goodMs: Double = 110.0, private val windowMs: Double = 200.0) {
    val beatNanos: Long = (60_000_000_000.0 / bpm).toLong()
    val targets: LongArray = LongArray(beats.size) { startNanos + (beats[it] * beatNanos).toLong() }
    val errorsMs: DoubleArray = DoubleArray(beats.size)
    val judged: Array<Judgement?> = arrayOfNulls(beats.size)
    var extras = 0; private set
    var combo = 0; private set
    var bestCombo = 0; private set
    var score = 0; private set
    private var first = 0

    val endNanos: Long get() = (targets.lastOrNull() ?: startNanos) + (windowMs * 1e6).toLong()
    val finished get() = judged.all { it != null }

    /** Judges a key press; returns the judgement or null for a stray press. */
    fun onHit(t: Long): Judgement? {
        var best = -1
        var bestAbs = Double.MAX_VALUE
        for (i in first until targets.size) {
            if (judged[i] != null) continue
            val d = (t - targets[i]) / 1e6
            if (d < -windowMs) break
            if (abs(d) <= windowMs && abs(d) < bestAbs) { best = i; bestAbs = abs(d) }
        }
        if (best < 0) { extras++; combo = 0; return null }
        val d = (t - targets[best]) / 1e6
        val j = when { abs(d) <= perfectMs -> Judgement.PERFECT; abs(d) <= goodMs -> Judgement.GOOD; else -> Judgement.MISS }
        judged[best] = j
        errorsMs[best] = d
        record(j)
        return j
    }

    /** Marks targets whose window has passed as missed. */
    fun tick(now: Long) {
        while (first < targets.size && (judged[first] != null || now - targets[first] > windowMs * 1e6)) {
            if (judged[first] == null) { judged[first] = Judgement.MISS; record(Judgement.MISS) }
            first++
        }
    }

    private fun record(j: Judgement) {
        score += j.points * (1 + combo / 8)
        combo = if (j == Judgement.MISS) 0 else combo + 1
        bestCombo = maxOf(bestCombo, combo)
    }

    val accuracy: Double get() = if (judged.isEmpty()) 0.0 else judged.count { it == Judgement.PERFECT || it == Judgement.GOOD }.toDouble() / judged.size

    companion object {
        /** Rhythm patterns (beat offsets within a 4/4 bar), by difficulty. */
        val PATTERNS: List<List<Double>> = listOf(
            listOf(0.0, 1.0, 2.0, 3.0),
            listOf(0.0, 2.0, 3.0),
            listOf(0.0, 1.0, 1.5, 2.0, 3.0),
            listOf(0.0, 0.5, 1.0, 2.0, 2.5, 3.0),
            listOf(0.0, 1.5, 2.0, 3.0),
            listOf(0.0, 0.75, 1.5, 2.0, 3.0),
            listOf(0.5, 1.5, 2.5, 3.5),
            listOf(0.0, 0.5, 1.0, 1.5, 2.0, 2.5, 3.0, 3.5),
        )

        fun build(level: Int, bars: Int, rnd: Random): DoubleArray {
            val pool = PATTERNS.take((2 + level).coerceIn(2, PATTERNS.size))
            val out = ArrayList<Double>()
            for (b in 0 until bars) pool[rnd.nextInt(pool.size)].forEach { out += b * 4 + it }
            return out.toDoubleArray()
        }
    }
}
