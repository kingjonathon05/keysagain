package app.keysagain.learn.placement

import app.keysagain.learn.common.PromptNote
import app.keysagain.learn.music.ChordIdentifier
import app.keysagain.learn.music.Key
import app.keysagain.learn.quiz.Answer
import app.keysagain.learn.quiz.Question
import app.keysagain.learn.quiz.QuestionBank
import app.keysagain.learn.quiz.Topic
import app.keysagain.model.Hand
import app.keysagain.model.NoteEvent
import app.keysagain.model.Score
import app.keysagain.model.SkillAxis
import app.keysagain.model.Stage
import kotlin.math.abs
import kotlin.random.Random

enum class PlacementSection(val axis: SkillAxis, val title: String, val intro: String) {
    TREBLE(SkillAxis.TREBLE_READING, "Treble reading", "Notes appear on the treble staff. Play each one where it is written."),
    BASS(SkillAxis.BASS_READING, "Bass reading", "Now the bass clef. Take your time — accuracy matters more than speed."),
    TECHNIQUE(SkillAxis.TECHNIQUE, "Scales", "Play each scale up and down with your right hand, as evenly as you can."),
    HARMONY(SkillAxis.HARMONY, "Chords", "Build each chord and hold it."),
    RHYTHM(SkillAxis.RHYTHM, "Rhythm", "Listen to the rhythm on middle C, then tap it back on middle C."),
    EAR(SkillAxis.EAR, "Ear", "Listen, then play back what you heard."),
}

/**
 * Adaptive staircase for one placement section: starts easy, goes up a level after each right answer,
 * and stops after [missesToStop] misses or [maxQuestions] questions.
 */
class Staircase(private val maxLevel: Int = QuestionBank.MAX_LEVEL, private val maxQuestions: Int = 7, private val missesToStop: Int = 2, startLevel: Int = 1) {
    var level = startLevel; private set
    var highestPassed = 0; private set
    var misses = 0; private set
    var asked = 0; private set
    val done: Boolean get() = misses >= missesToStop || asked >= maxQuestions || highestPassed >= maxLevel

    fun record(right: Boolean) {
        asked++
        if (right) {
            highestPassed = maxOf(highestPassed, level)
            level = (level + if (level < 3 && misses == 0) 2 else 1).coerceAtMost(maxLevel)
        } else {
            misses++
            level = (level - 1).coerceAtLeast(1)
        }
    }

    /** 0..100: highest level passed, with a little credit for attempts above it. */
    val score: Double get() = (highestPassed.toDouble() / maxLevel * 100).coerceIn(0.0, 100.0)
}

object PlacementQuestions {
    fun question(section: PlacementSection, level: Int, index: Int, rnd: Random): Question = when (section) {
        PlacementSection.TREBLE -> QuestionBank.generate(Topic.NOTES_TREBLE, level, rnd)
        PlacementSection.BASS -> QuestionBank.generate(Topic.NOTES_BASS, level, rnd)
        PlacementSection.TECHNIQUE -> QuestionBank.generate(Topic.SCALES, level, rnd)
        PlacementSection.HARMONY -> QuestionBank.generate(if (index % 3 == 2 && level >= 3) Topic.ROMAN_NUMERALS else Topic.CHORDS, level, rnd)
        PlacementSection.EAR -> QuestionBank.generate(if (index % 2 == 0) Topic.EAR_INTERVALS else Topic.EAR_CHORDS, level, rnd)
        PlacementSection.RHYTHM -> rhythm(level, rnd)
    }

    /** Rhythm echo on middle C; harder levels add eighths, dotted notes and syncopation. */
    fun rhythm(level: Int, rnd: Random): Question {
        val beat = 600L
        val vocab: List<List<Long>> = buildList {
            add(listOf(beat, beat, beat))
            add(listOf(beat * 2, beat, beat))
            if (level >= 2) add(listOf(beat, beat / 2, beat / 2, beat))
            if (level >= 3) add(listOf(beat / 2, beat / 2, beat, beat / 2, beat / 2))
            if (level >= 4) add(listOf(beat * 3 / 2, beat / 2, beat, beat))
            if (level >= 5) add(listOf(beat / 2, beat, beat / 2, beat, beat))
            if (level >= 6) add(listOf(beat * 3 / 4, beat / 4, beat / 2, beat / 2, beat))
            if (level >= 7) add(listOf(beat / 3, beat / 3, beat / 3, beat, beat / 2, beat / 2))
        }
        val iois = vocab[if (level <= 1) rnd.nextInt(2) else vocab.size - 1 - rnd.nextInt(minOf(2, vocab.size))]
        val notes = List(iois.size + 1) { 60 }
        var t = 0L
        val audio = notes.mapIndexed { i, p -> PromptNote(p, t, 150, 96).also { t += iois.getOrElse(i) { 0L } } }
        return Question("rhythm-$level-${rnd.nextInt(100000)}", "Tap this rhythm on middle C", Answer.Notes(notes, rhythmMs = iois), SkillAxis.RHYTHM,
            sub = "${notes.size} taps", audio = audio, explanation = "Listen to the long and short gaps.", level = level)
    }
}

/** What the muscle-memory probe found in free playing. */
data class ProbeResult(
    val notesPlayed: Int,
    val seconds: Double,
    val handsTogetherShare: Double,
    val scales: List<String>,
    val chords: List<String>,
    val recognised: List<Pair<String, Double>>, // title, confidence 0..1
    val longestPhrase: Int,
) {
    val handIndependenceScore: Double get() = (handsTogetherShare * 160).coerceIn(0.0, 100.0)
    val repertoireScore: Double get() = (recognised.sumOf { it.second } * 35 + longestPhrase * 1.2 + scales.size * 5).coerceIn(0.0, 100.0)
    val summary: String get() = buildList {
        if (recognised.isNotEmpty()) add("Recognised: " + recognised.joinToString { it.first })
        if (scales.isNotEmpty()) add("Scales: " + scales.distinct().joinToString())
        if (chords.isNotEmpty()) add("Chords: " + chords.distinct().take(8).joinToString())
        if (handsTogetherShare > 0.15) add("Hands together ${(handsTogetherShare * 100).toInt()}% of the time")
    }.joinToString("\n").ifEmpty { if (notesPlayed == 0) "Nothing played — that's fine, we'll start gently." else "Played $notesPlayed notes." }
}

/**
 * Muscle-memory probe analysis: names scales, chords and known pieces in free playing and measures
 * hands-together playing. Piece matching compares the melody's interval sequence with each library
 * score's right-hand melody (transposition-independent).
 */
object ProbeAnalysis {
    fun analyze(events: List<NoteEvent>, library: List<Pair<String, Score>>): ProbeResult {
        val ons = events.filterIsInstance<NoteEvent.NoteOn>().sortedBy { it.timeNanos }
        if (ons.isEmpty()) return ProbeResult(0, 0.0, 0.0, emptyList(), emptyList(), emptyList(), 0)
        val seconds = (ons.last().timeNanos - ons.first().timeNanos) / 1e9
        // Group near-simultaneous onsets (60 ms) into "moments".
        val moments = ArrayList<MutableList<Int>>()
        var lastT = Long.MIN_VALUE
        for (e in ons) {
            if (moments.isEmpty() || e.timeNanos - lastT > 60_000_000L) moments += mutableListOf(e.note) else moments.last() += e.note
            lastT = e.timeNanos
        }
        val held = HeldTracker(events)
        val together = ons.count { on -> val h = held.heldAt(on.timeNanos); h.any { it < 60 } && h.any { it >= 60 } }
        val chords = moments.filter { it.size >= 3 }.mapNotNull { ChordIdentifier.identify(it)?.takeIf { r -> r.exact }?.chord?.symbol() }
        val melody = moments.map { it.max() }
        return ProbeResult(
            notesPlayed = ons.size, seconds = seconds, handsTogetherShare = together.toDouble() / ons.size,
            scales = findScales(melody), chords = chords, recognised = recognise(melody, library), longestPhrase = longestStepwiseOrMelodic(melody),
        )
    }

    /** Runs of 7+ notes moving by step inside one major/harmonic-minor key, named by tonic. */
    fun findScales(melody: List<Int>): List<String> {
        val out = ArrayList<String>()
        var start = 0
        fun check(from: Int, to: Int) {
            if (to - from < 7) return
            val run = melody.subList(from, to)
            val pcs = run.map { it.mod(12) }.toSet()
            val key = Key.ALL.firstOrNull { k -> pcs.all { (it - k.tonic).mod(12) in k.scale } && run.first().mod(12) == k.tonic }
                ?: Key.ALL.firstOrNull { k -> pcs.all { (it - k.tonic).mod(12) in k.scale } && pcs.size >= 7 }
            if (key != null) out += key.name
        }
        for (i in 1 until melody.size) {
            val step = abs(melody[i] - melody[i - 1])
            if (step !in 1..3) { check(start, i); start = i }
        }
        check(start, melody.size)
        return out
    }

    private fun longestStepwiseOrMelodic(melody: List<Int>): Int {
        var best = 0; var cur = 0
        for (i in 1 until melody.size) { if (abs(melody[i] - melody[i - 1]) <= 7) cur++ else cur = 0; best = maxOf(best, cur) }
        return best + if (melody.isNotEmpty()) 1 else 0
    }

    /** Longest common run of melodic intervals with each score; >= 6 intervals counts as recognised. */
    fun recognise(melody: List<Int>, library: List<Pair<String, Score>>): List<Pair<String, Double>> {
        if (melody.size < 7) return emptyList()
        val played = IntArray(melody.size - 1) { melody[it + 1] - melody[it] }
        val out = ArrayList<Pair<String, Double>>()
        for ((title, score) in library) {
            val rh = score.notesFor(Hand.RIGHT).groupBy { it.startTick }.toSortedMap().values.map { g -> g.maxOf { it.pitch } }
            if (rh.size < 7) continue
            val ref = IntArray(rh.size - 1) { rh[it + 1] - rh[it] }
            val run = longestCommonRun(played, ref)
            if (run >= 6) out += title to (run / minOf(16.0, ref.size.toDouble())).coerceAtMost(1.0)
        }
        return out.sortedByDescending { it.second }.take(5)
    }

    fun longestCommonRun(a: IntArray, b: IntArray): Int {
        var best = 0
        val prev = IntArray(b.size + 1)
        val cur = IntArray(b.size + 1)
        for (i in 1..a.size) {
            for (j in 1..b.size) cur[j] = if (a[i - 1] == b[j - 1]) prev[j - 1] + 1 else 0
            for (j in 0..b.size) { if (cur[j] > best) best = cur[j]; prev[j] = cur[j] }
        }
        return best
    }

    private class HeldTracker(events: List<NoteEvent>) {
        private val spans: List<Triple<Int, Long, Long>> = run {
            val open = HashMap<Int, Long>(); val out = ArrayList<Triple<Int, Long, Long>>()
            val end = events.maxOfOrNull { it.timeNanos } ?: 0L
            for (e in events.sortedBy { it.timeNanos }) when (e) {
                is NoteEvent.NoteOn -> open[e.note] = e.timeNanos
                is NoteEvent.NoteOff -> open.remove(e.note)?.let { out += Triple(e.note, it, e.timeNanos) }
                else -> Unit
            }
            open.forEach { (n, t) -> out += Triple(n, t, end) }
            out
        }
        fun heldAt(t: Long): List<Int> = spans.filter { it.second <= t + 80_000_000L && it.third >= t }.map { it.first }
    }
}

/** Turns section scores + probe into the radar and a stage. */
object PlacementScoring {
    fun skills(sections: Map<PlacementSection, Double>, probe: ProbeResult?): Map<SkillAxis, Double> {
        val m = LinkedHashMap<SkillAxis, Double>()
        for (s in PlacementSection.entries) m[s.axis] = sections[s] ?: 0.0
        m[SkillAxis.HAND_INDEPENDENCE] = probe?.handIndependenceScore ?: ((m[SkillAxis.TECHNIQUE] ?: 0.0) * 0.6)
        m[SkillAxis.REPERTOIRE] = probe?.repertoireScore ?: 0.0
        return SkillAxis.entries.associateWith { (m[it] ?: 0.0).coerceIn(0.0, 100.0) }
    }

    /** Stage from the average of reading, technique and harmony (the gates' core skills). */
    fun stage(skills: Map<SkillAxis, Double>): Stage {
        val core = listOf(SkillAxis.TREBLE_READING, SkillAxis.BASS_READING, SkillAxis.TECHNIQUE, SkillAxis.HARMONY, SkillAxis.RHYTHM).map { skills[it] ?: 0.0 }.average()
        return when {
            core >= 80 -> Stage.BEYOND
            core >= 58 -> Stage.RECLAIM
            core >= 33 -> Stage.REBUILD
            else -> Stage.REAWAKEN
        }
    }
}

