package app.keysagain.content.placement

import app.keysagain.content.curriculum.ContentCurriculum
import app.keysagain.model.SkillAxis
import app.keysagain.model.Stage
import kotlin.math.roundToInt

data class DomainOutcome(
    val domain: PlacementDomain,
    /** 0..10 (10 = passed the hardest item). Fractional when the first failed level was a near miss. */
    val ability: Double,
    val highestPassed: Int,
    val lowestFailed: Int?,
    val itemsTaken: Int,
)

data class PlacementResult(
    /** 0..100 per axis (all eight). */
    val skills: Map<SkillAxis, Double>,
    val domains: Map<PlacementDomain, DomainOutcome>,
    val recommendedStage: Stage,
    val recommendedLessonId: String,
    /** Rough AMEB grade equivalent (0 = Preliminary). */
    val estimatedAmebGrade: Double,
    val itemsTaken: Int,
    val estimatedMinutes: Double,
    /** True when [SkillAxis.REPERTOIRE] came from the muscle-memory probe rather than an estimate. */
    val repertoireMeasured: Boolean,
    val summary: String,
)

/**
 * Adaptive placement test (~15 minutes): for each domain, items get harder until the player misses, then the
 * test brackets the level (binary search between the highest pass and the lowest miss). A domain ends after
 * two misses, a bracketed level, six items, or its share of the time budget.
 *
 * Usage: `while (true) { val item = test.next() ?: break; ...play...; test.submit(result) }` then [result].
 * Not thread-safe; drive it from one coroutine.
 */
class PlacementTest(
    private val curriculum: ContentCurriculum,
    domains: List<PlacementDomain> = PlacementDomain.entries,
    /** Optional starting level per domain (e.g. from a self-assessment). Default 2. */
    startLevels: Map<PlacementDomain, Int> = emptyMap(),
    val budgetSeconds: Int = 15 * 60,
    private val maxItemsPerDomain: Int = 6,
    private val itemFor: (PlacementDomain, Int, Int) -> PlacementItem = { d, l, v -> PlacementItemBank.item(d, l, v) },
) {
    private class DomainState(val domain: PlacementDomain, var level: Int) {
        var step = 2
        var highestPass = 0
        var lowestFail = PlacementItemBank.MAX_LEVEL + 1
        var nearMiss = 0.0
        var misses = 0
        var items = 0
        var seconds = 0
        var done = false
        val variants = IntArray(PlacementItemBank.MAX_LEVEL + 1)
    }

    private val states = domains.map { DomainState(it, (startLevels[it] ?: 2).coerceIn(1, PlacementItemBank.MAX_LEVEL)) }
    private val perDomainBudget = budgetSeconds / domains.size.coerceAtLeast(1)
    private var index = 0
    private var current: PlacementItem? = null
    private var totalSeconds = 0

    val isFinished: Boolean get() = states.all { it.done }
    val elapsedEstimateSeconds: Int get() = totalSeconds
    val currentDomain: PlacementDomain? get() = states.getOrNull(index)?.domain

    /** The item to present now (the same item until [submit] is called), or null when the test is over. */
    fun next(): PlacementItem? {
        current?.let { return it }
        while (index < states.size) {
            val s = states[index]
            if (!s.done) {
                val item = itemFor(s.domain, s.level, s.variants[s.level]++)
                if (s.items > 0 && s.seconds + item.estimatedSeconds > perDomainBudget * 1.3) { s.done = true; index++; continue }
                current = item
                return item
            }
            index++
        }
        return null
    }

    fun submit(result: PlacementItemResult) {
        val item = current ?: throw IllegalStateException("No item in progress; call next() first")
        current = null
        val s = states.first { it.domain == item.domain }
        s.items++
        s.seconds += item.estimatedSeconds
        totalSeconds += item.estimatedSeconds
        if (result.isPass(item.domain)) {
            s.highestPass = maxOf(s.highestPass, item.level)
            if (item.level >= PlacementItemBank.MAX_LEVEL) { s.done = true }
            else {
                val target = if (s.misses == 0) item.level + s.step else (s.highestPass + s.lowestFail) / 2
                s.level = target.coerceIn(s.highestPass + 1, minOf(PlacementItemBank.MAX_LEVEL, s.lowestFail - 1).coerceAtLeast(s.highestPass + 1))
            }
        } else {
            s.misses++
            if (item.level < s.lowestFail) { s.lowestFail = item.level; s.nearMiss = result.accuracy }
            s.step = 1
            s.level = ((s.highestPass + s.lowestFail) / 2).coerceAtLeast(s.highestPass + 1)
            if (s.misses >= 2) s.done = true
        }
        if (s.highestPass + 1 >= s.lowestFail) s.done = true
        if (s.items >= maxItemsPerDomain || s.level > PlacementItemBank.MAX_LEVEL) s.done = true
        if (s.done && states[index] === s) index++
    }

    /** Abandons the rest of the current domain (e.g. the user taps "skip"); it is scored from what was played. */
    fun skipDomain() {
        val s = states.getOrNull(index) ?: return
        s.done = true
        current = null
        index++
    }

    fun outcome(domain: PlacementDomain): DomainOutcome? = states.firstOrNull { it.domain == domain }?.let { s ->
        val partial = if (s.lowestFail == s.highestPass + 1) (s.nearMiss * 0.5).coerceIn(0.0, 0.5) else 0.0
        DomainOutcome(s.domain, (s.highestPass + partial).coerceAtMost(10.0), s.highestPass, s.lowestFail.takeIf { it <= PlacementItemBank.MAX_LEVEL }, s.items)
    }

    /** Builds the skill radar and recommendation. [probe] (muscle-memory probe) supplies the repertoire axis when given. */
    fun result(probe: ProbeResult? = null): PlacementResult {
        val outcomes = states.associate { it.domain to outcome(it.domain)!! }
        fun ability(d: PlacementDomain) = outcomes[d]?.ability ?: 0.0
        val treble = ability(PlacementDomain.TREBLE_READING)
        val bass = ability(PlacementDomain.BASS_READING)
        val rhythm = ability(PlacementDomain.RHYTHM)
        val scales = ability(PlacementDomain.SCALES)
        val chords = ability(PlacementDomain.CHORDS)
        val ear = ability(PlacementDomain.EAR)
        // Scale items from level 3 up are hands together, so they evidence coordination; reading both clefs does too.
        val handIndependence = 0.5 * minOf(treble, bass) + 0.5 * (if (scales >= 3) scales else scales * 0.5)
        val core = listOf(treble, bass, rhythm, scales, chords).average()
        val repertoire = probe?.let { repertoireScore(it) }
        val skills = linkedMapOf(
            SkillAxis.TREBLE_READING to treble * 10,
            SkillAxis.BASS_READING to bass * 10,
            SkillAxis.RHYTHM to rhythm * 10,
            SkillAxis.TECHNIQUE to scales * 10,
            SkillAxis.HARMONY to chords * 10,
            SkillAxis.EAR to ear * 10,
            SkillAxis.HAND_INDEPENDENCE to handIndependence * 10,
            SkillAxis.REPERTOIRE to (repertoire ?: core * 10 * 0.6),
        ).mapValues { (_, v) -> (v.coerceIn(0.0, 100.0) * 10).roundToInt() / 10.0 }

        val stage = when {
            core < 3.0 -> Stage.REAWAKEN
            core < 5.5 -> Stage.REBUILD
            core < 7.5 -> Stage.RECLAIM
            else -> Stage.BEYOND
        }
        val measured = skills.filterKeys { it != SkillAxis.REPERTOIRE || repertoire != null }
        val mean = measured.values.average()
        val weakest = measured.minByOrNull { it.value }
        val stageLessons = curriculum.lessonsFor(stage)
        val lesson = if (weakest != null && weakest.value < mean - 15) curriculum.firstLessonFor(stage, weakest.key) ?: stageLessons.first() else stageLessons.first()
        val grade = ((core - 2.0) * 1.0).coerceIn(0.0, 8.0)
        val items = states.sumOf { it.items }
        val summary = buildString {
            append("Placed in ${stage.name.lowercase().replaceFirstChar { it.uppercase() }} (about AMEB ")
            append(if (grade < 1) "Preliminary" else "Grade ${grade.toInt()}")
            append("). Strongest: ${measured.maxByOrNull { it.value }?.key?.label()}; ")
            append("to rebuild first: ${weakest?.key?.label()}.")
            if (probe != null && probe.pieces.isNotEmpty()) append(" You still remember ${probe.pieces.joinToString { it.title }}.")
        }
        return PlacementResult(skills, outcomes, stage, lesson.id, (grade * 2).roundToInt() / 2.0, items, totalSeconds / 60.0, repertoire != null, summary)
    }

    private fun repertoireScore(probe: ProbeResult): Double {
        if (probe.pieces.isEmpty()) return if (probe.scales.isNotEmpty() || probe.arpeggios.isNotEmpty()) 15.0 else 5.0
        val bestGrade = probe.pieces.maxOf { it.amebGrade ?: 0.0 }
        return (25.0 + bestGrade * 12.0 + (probe.pieces.size - 1) * 5.0).coerceAtMost(100.0)
    }

    private fun SkillAxis.label(): String = name.lowercase().replace('_', ' ')
}
