package app.keysagain.coach.plan

import app.keysagain.coach.analysis.Finding
import app.keysagain.coach.analysis.MistakePhrasing
import app.keysagain.coach.digest.CoachContext
import app.keysagain.model.CoachSource
import app.keysagain.model.DailyPlan
import app.keysagain.model.ExerciseSpec
import app.keysagain.model.Hand
import app.keysagain.model.Lesson
import app.keysagain.model.LessonType
import app.keysagain.model.PlanBlock
import app.keysagain.model.PlanBlockKind
import app.keysagain.model.ReviewKind
import app.keysagain.model.SkillAxis
import app.keysagain.model.Stage
import java.time.Instant
import java.time.ZoneId

/**
 * Deterministic daily planner used offline, when Claude isn't configured, or when its answer can't be used.
 *
 * Follows the plan's 15-minute template (warm-up 2, technique 3, reading 3, piece 5, review 2), scaled to
 * the player's daily minutes, and fills each block from the data: the key of the day rotates through the
 * stage's keys, technique targets the weakest technical axis, reading targets the weaker clef, the piece
 * block loops the bars the analysis flagged, the review block takes the most overdue item, and the current
 * Relearn Path lesson replaces the block it belongs to. Same input always gives the same plan.
 */
class LocalPlanner(private val zone: ZoneId = ZoneId.systemDefault()) {

    fun plan(ctx: CoachContext): DailyPlan {
        val day = ctx.today
        val stage = ctx.profile.stage
        val key = keyOfDay(stage, day)
        val focusHand = timingFocusHand(ctx)
        val lesson = ctx.currentLesson
        val piece = currentPiece(ctx)
        val review = ctx.due.firstOrNull()

        val total = ctx.profile.dailyMinutes.coerceIn(5, 120)
        val slots = ArrayList<Slot>(6)

        slots += Slot(PlanBlockKind.WARM_UP) { m -> warmUp(ctx, key, day, m, lesson) }
        slots += Slot(PlanBlockKind.TECHNIQUE) { _ -> technique(ctx, key, day, focusHand, lesson) }
        slots += Slot(PlanBlockKind.READING) { _ -> reading(ctx, day, lesson) }
        slots += Slot(PlanBlockKind.PIECE) { m -> pieceBlock(ctx, piece, lesson, m) }
        slots += Slot(PlanBlockKind.REVIEW) { _ -> reviewBlock(ctx, review) }

        // Extra time beyond the template goes to the piece, technique and reading, plus ear or theory.
        if (total > TEMPLATE_MINUTES) {
            val extra = total - TEMPLATE_MINUTES
            if (extra >= 4) {
                val ear = ctx.skill(SkillAxis.EAR)
                val harmony = ctx.skill(SkillAxis.HARMONY)
                val extraKind = if (ear <= harmony) PlanBlockKind.EAR else PlanBlockKind.THEORY
                slots.add(slots.size - 1, Slot(extraKind) { _ -> extraBlock(extraKind, key, stage) })
            }
        }
        val weights = slots.map { weightFor(it.kind, total) }
        val minutes = allocate(total, weights, minEach = if (total < 8) 0 else 1)

        val blocks = slots.indices.mapNotNull { i -> if (minutes[i] <= 0) null else slots[i].build(minutes[i]).copy(minutes = minutes[i]) }
        return DailyPlan(epochDay = day, blocks = blocks, note = note(ctx, review, piece), source = CoachSource.LOCAL_RULES)
    }

    // ------------------------------------------------------------------ blocks

    private fun warmUp(ctx: CoachContext, key: Key, day: Long, minutes: Int, lesson: Lesson?): PlanBlock {
        if (lesson?.type == LessonType.POSTURE) return PlanBlock(PlanBlockKind.WARM_UP, minutes, "${lesson.title} (posture check)", lesson.id)
        val rhythmWeak = ctx.skill(SkillAxis.RHYTHM) < 45 || ctx.tendencies.any { it.finding is Finding.TempoDrift || it.finding is Finding.Unsteady }
        val metronome = if (rhythmWeak) " with the metronome" else ""
        return if (ctx.profile.stage == Stage.REAWAKEN) {
            exerciseBlock(ctx, PlanBlockKind.WARM_UP, "Five-finger pattern in ${key.name}$metronome — hands separate, then together",
                "fivefinger", mapOf("key" to key.tonic, "mode" to key.mode, "hands" to "both"), day, 1)
        } else {
            exerciseBlock(ctx, PlanBlockKind.WARM_UP, "${key.name} scale, one octave, slow and even$metronome",
                "scale", mapOf("key" to key.tonic, "mode" to key.mode, "octaves" to "1", "hands" to "both", "tempo" to "60"), day, 1)
        }
    }

    private fun technique(ctx: CoachContext, key: Key, day: Long, focusHand: Hand?, lesson: Lesson?): PlanBlock {
        if (lesson != null && lesson.type == LessonType.TECHNIQUE) return PlanBlock(PlanBlockKind.TECHNIQUE, 0, lesson.title, lesson.id)
        val stage = ctx.profile.stage
        val bpm = when (stage) { Stage.REAWAKEN -> 60; Stage.REBUILD -> 72; Stage.RECLAIM -> 88; Stage.BEYOND -> 100 }
        val handNote = focusHand?.let { " — ${MistakePhrasing.hand(it)} alone first" } ?: ""
        val handsParam = when (focusHand) { Hand.LEFT -> "left"; Hand.RIGHT -> "right"; null -> if (stage == Stage.REAWAKEN) "separate" else "both" }
        val weakest = listOf(SkillAxis.TECHNIQUE, SkillAxis.HARMONY, SkillAxis.HAND_INDEPENDENCE).minBy { ctx.skill(it) }
        return when {
            weakest == SkillAxis.HARMONY && ctx.skill(SkillAxis.HARMONY) < ctx.skill(SkillAxis.TECHNIQUE) - 5 -> {
                val inversions = stage != Stage.REAWAKEN
                exerciseBlock(ctx, PlanBlockKind.TECHNIQUE,
                    "I–IV–V–I in ${key.name}${if (inversions) " with inversions, smooth voice-leading" else ", root position"}$handNote",
                    "chord-progression", mapOf("key" to key.tonic, "mode" to key.mode, "progression" to "I-IV-V-I", "inversions" to inversions.toString()), day, 2)
            }
            weakest == SkillAxis.HAND_INDEPENDENCE && ctx.skill(SkillAxis.HAND_INDEPENDENCE) < ctx.skill(SkillAxis.TECHNIQUE) - 5 && stage != Stage.REAWAKEN ->
                exerciseBlock(ctx, PlanBlockKind.TECHNIQUE, "${key.name} scale in contrary motion, 2 octaves at ♩=$bpm",
                    "scale", mapOf("key" to key.tonic, "mode" to key.mode, "octaves" to "2", "motion" to "contrary", "hands" to "both", "tempo" to bpm.toString()), day, 2)
            (stage == Stage.RECLAIM || stage == Stage.BEYOND) && day % 2 == 0L ->
                exerciseBlock(ctx, PlanBlockKind.TECHNIQUE, "${key.name} arpeggio, 2 octaves at ♩=${bpm - 16}$handNote",
                    "arpeggio", mapOf("key" to key.tonic, "mode" to key.mode, "octaves" to "2", "hands" to handsParam, "tempo" to (bpm - 16).toString()), day, 2)
            stage == Stage.BEYOND && day % 3 == 1L ->
                exerciseBlock(ctx, PlanBlockKind.TECHNIQUE, "${key.name} scale in thirds at ♩=$bpm$handNote",
                    "scale", mapOf("key" to key.tonic, "mode" to key.mode, "octaves" to "2", "motion" to "thirds", "hands" to handsParam, "tempo" to bpm.toString()), day, 2)
            else -> {
                val octaves = if (stage == Stage.REAWAKEN) 1 else 2
                val handsText = if (stage == Stage.REAWAKEN && focusHand == null) ", hands separate" else ""
                exerciseBlock(ctx, PlanBlockKind.TECHNIQUE, "${key.name} scale, $octaves ${if (octaves == 1) "octave" else "octaves"}$handsText at ♩=$bpm$handNote",
                    "scale", mapOf("key" to key.tonic, "mode" to key.mode, "octaves" to octaves.toString(), "hands" to handsParam, "tempo" to bpm.toString()), day, 2)
            }
        }
    }

    private fun reading(ctx: CoachContext, day: Long, lesson: Lesson?): PlanBlock {
        if (lesson != null && (lesson.type == LessonType.READING || lesson.type == LessonType.SIGHT_READING)) {
            return PlanBlock(PlanBlockKind.READING, 0, lesson.title, lesson.id)
        }
        if (lesson != null && (lesson.type == LessonType.THEORY || lesson.type == LessonType.EAR)) {
            val kind = if (lesson.type == LessonType.THEORY) PlanBlockKind.THEORY else PlanBlockKind.EAR
            return PlanBlock(kind, 0, lesson.title, lesson.id)
        }
        val treble = ctx.skill(SkillAxis.TREBLE_READING)
        val bass = ctx.skill(SkillAxis.BASS_READING)
        val clef = when { bass < treble - 5 -> "bass"; treble < bass - 5 -> "treble"; else -> "both" }
        val level = when (ctx.profile.stage) { Stage.REAWAKEN -> 1; Stage.REBUILD -> 2; Stage.RECLAIM -> 3; Stage.BEYOND -> 4 }
        val focus = when (clef) { "bass" -> " (bass clef focus)"; "treble" -> " (treble clef focus)"; else -> ", both hands" }
        return exerciseBlock(ctx, PlanBlockKind.READING, "Sight-read 8 fresh bars$focus — keep going, don't stop to fix",
            "sightread", mapOf("level" to level.toString(), "clef" to clef, "bars" to "8"), day, 3)
    }

    private fun pieceBlock(ctx: CoachContext, piece: PieceChoice?, lesson: Lesson?, minutes: Int): PlanBlock {
        if (lesson?.type == LessonType.GATE_TEST) {
            return PlanBlock(PlanBlockKind.PIECE, minutes, "Gate test: ${lesson.title}", lesson.id)
        }
        if (piece == null) {
            if (lesson != null && lesson.type == LessonType.PIECE) {
                val ref = lesson.contentRef.takeIf { it in ctx.pieceTitles } ?: lesson.id
                return PlanBlock(PlanBlockKind.PIECE, minutes, "Start ${lesson.title}: first 4 bars, hands separate", ref)
            }
            return PlanBlock(PlanBlockKind.FREE, minutes, "Play anything you still remember — the coach is listening for what's left")
        }
        val bars = piece.loopBars
        val tempo = piece.tempo
        val title = buildString {
            append(piece.title).append(": ")
            if (bars != null) append("loop ").append(bars).append(" at ").append(tempo).append("%, then play it through")
            else if (tempo < 100) append("play through at ").append(tempo).append("%, then try ").append((tempo + 10).coerceAtMost(100)).append("%")
            else append("full run-through, then polish the phrasing")
        }
        return PlanBlock(PlanBlockKind.PIECE, minutes, title, piece.id)
    }

    private fun reviewBlock(ctx: CoachContext, item: app.keysagain.model.ReviewItem?): PlanBlock {
        if (item == null) {
            val old = ctx.sessions.filter { it.pieceId != null }.groupBy { it.pieceId!! }
                .map { (id, l) -> id to l.maxOf { it.startEpochMs } }
                .filter { (_, last) -> ctx.today - dayOf(last) >= 5 }
                .minByOrNull { it.second }
            if (old != null) return PlanBlock(PlanBlockKind.REVIEW, 0, "Revisit ${ctx.pieceTitles[old.first] ?: "an older piece"} before it fades", old.first)
            return PlanBlock(PlanBlockKind.REVIEW, 0, "Play today's scale with your eyes closed — feel the shape")
        }
        val overdue = (ctx.today - item.dueEpochDay).toInt()
        val verb = when (item.kind) {
            ReviewKind.PIECE -> "Play through"
            ReviewKind.CHORD -> "Find and play"
            ReviewKind.INTERVAL -> "Hear and play"
            ReviewKind.SCALE -> "Play"
            ReviewKind.LESSON_SKILL -> "Refresh"
        }
        val due = if (overdue > 0) " ($overdue ${if (overdue == 1) "day" else "days"} overdue)" else ""
        return PlanBlock(PlanBlockKind.REVIEW, 0, "Review — $verb ${item.title}$due", item.id)
    }

    private fun extraBlock(kind: PlanBlockKind, key: Key, stage: Stage): PlanBlock = when (kind) {
        PlanBlockKind.EAR -> PlanBlock(PlanBlockKind.EAR, 0, if (stage == Stage.REAWAKEN) "Ear: hear an interval, play it back" else "Ear: chord qualities and short melodic dictation")
        else -> PlanBlock(PlanBlockKind.THEORY, 0, "Theory: the primary chords of ${key.name}, named and played")
    }

    private fun exerciseBlock(ctx: CoachContext, kind: PlanBlockKind, title: String, generator: String, params: Map<String, String>, day: Long, slot: Int): PlanBlock {
        val available = ctx.generators?.contains(generator) ?: true
        val ref = if (available) PlanRefs.exercise(ExerciseSpec("plan-$day-$slot", generator, params, seed = day * 31 + slot)) else null
        return PlanBlock(kind, 0, title, ref)
    }

    // ------------------------------------------------------------------ choices

    private data class PieceChoice(val id: String, val title: String, val loopBars: String?, val tempo: Int)

    /** The piece in progress: most recent piece practised in the last two weeks that isn't polished yet. */
    private fun currentPiece(ctx: CoachContext): PieceChoice? {
        val recent = ctx.sessions.filter { it.pieceId != null && ctx.today - dayOf(it.startEpochMs) <= 14 }
        val byPiece = recent.groupBy { it.pieceId!! }
        val lessonPiece = ctx.currentLesson?.takeIf { it.type == LessonType.PIECE }?.contentRef?.takeIf { it in ctx.pieceTitles }
        val inProgress = byPiece.map { (id, l) -> id to l.maxBy { it.startEpochMs } }
            .filter { (_, s) -> (s.overallScore ?: 0.0) < 92.0 }
            .maxByOrNull { it.second.startEpochMs }
        val (id, latest) = when {
            inProgress != null && (lessonPiece == null || (inProgress.second.overallScore ?: 0.0) < 85.0) -> inProgress
            lessonPiece != null -> lessonPiece to byPiece[lessonPiece]?.maxBy { it.startEpochMs }
            else -> byPiece.map { (id, l) -> id to l.maxBy { it.startEpochMs } }.maxByOrNull { it.second.startEpochMs } ?: return null
        }
        val score = latest?.overallScore
        val tempo = when {
            score == null -> 80
            score < 60 -> 60
            score < 75 -> 70
            score < 88 -> 85
            else -> 100
        }.let { t -> latest?.summary?.tempoPercent?.takeIf { it < 100 }?.let { prev -> if ((score ?: 0.0) >= 88) (prev + 10).coerceAtMost(100) else prev.coerceAtMost(t) } ?: t }
        val bars = loopBars(ctx, id, latest?.summary?.weakMeasures.orEmpty())
        return PieceChoice(id, ctx.pieceTitles[id] ?: "Current piece", bars, tempo)
    }

    /** The passage to loop: from the strongest finding for this piece, else the weak measures of the last run. */
    private fun loopBars(ctx: CoachContext, pieceId: String, weakMeasures: List<Int>): String? {
        val fromFinding = ctx.tendencies.filter { it.pieceId == pieceId }.firstNotNullOfOrNull { pf ->
            when (val f = pf.finding) {
                is Finding.BeatTiming -> f.bars
                is Finding.HandTiming -> f.bars
                is Finding.TroubleBars -> f.bars
                else -> null
            }
        }
        if (fromFinding != null) return fromFinding.toString()
        if (weakMeasures.isEmpty()) return null
        // Widest run of consecutive weak measures (allowing one gap), as printed bar numbers.
        val sorted = weakMeasures.distinct().sorted()
        var bestStart = sorted[0]; var bestEnd = sorted[0]; var s = sorted[0]; var e = sorted[0]
        for (i in 1 until sorted.size) {
            if (sorted[i] - e <= 2) e = sorted[i] else { s = sorted[i]; e = sorted[i] }
            if (e - s > bestEnd - bestStart) { bestStart = s; bestEnd = e }
        }
        val first = bestStart + 1
        val last = (bestEnd + 1).coerceAtLeast(first + 1).coerceAtMost(first + 7)
        return "bars $first–$last"
    }

    private fun timingFocusHand(ctx: CoachContext): Hand? = ctx.tendencies.firstNotNullOfOrNull { pf ->
        when (val f = pf.finding) {
            is Finding.BeatTiming -> f.hand
            is Finding.HandTiming -> f.hand
            is Finding.Unsteady -> f.hand
            else -> null
        }
    }

    private fun note(ctx: CoachContext, review: app.keysagain.model.ReviewItem?, piece: PieceChoice?): String {
        val parts = ArrayList<String>(4)
        val top = ctx.tendencies.firstOrNull()
        if (top != null) {
            val obs = MistakePhrasing.observation(top.finding).removePrefix("Your ").replaceFirstChar { it.lowercase() }
            parts += "Focus today: $obs"
        } else if (piece != null) {
            parts += "Focus today: steady, even playing in ${piece.title}."
        } else {
            parts += "Focus today: settle in and enjoy finding your way around the keys again."
        }
        val more = ctx.due.size - 1
        if (review != null && more > 0) parts += "$more more review ${if (more == 1) "item is" else "items are"} due — I picked the most overdue."
        val unfinished = ctx.yesterdayPlan?.blocks?.count { !it.done } ?: 0
        if (unfinished > 0 && ctx.yesterdayPlan?.blocks?.any { it.done } == true) parts += "You left $unfinished ${if (unfinished == 1) "block" else "blocks"} yesterday; today's plan picks up from there."
        val streak = ctx.streakDays { dayOf(it) }
        if (streak >= 3) parts += "That's a $streak-day streak — keep it going."
        return parts.joinToString(" ")
    }

    private fun dayOf(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate().toEpochDay()

    private class Slot(val kind: PlanBlockKind, val build: (Int) -> PlanBlock)

    private fun weightFor(kind: PlanBlockKind, total: Int): Double {
        val base = when (kind) {
            PlanBlockKind.WARM_UP -> 2.0
            PlanBlockKind.TECHNIQUE -> 3.0
            PlanBlockKind.READING -> 3.0
            PlanBlockKind.PIECE -> 5.0
            PlanBlockKind.REVIEW -> 2.0
            else -> 0.0
        }
        if (total <= TEMPLATE_MINUTES) return base
        val extra = (total - TEMPLATE_MINUTES).toDouble()
        val hasExtraBlock = extra >= 4
        return base + when (kind) {
            PlanBlockKind.PIECE -> extra * if (hasExtraBlock) 0.40 else 0.65
            PlanBlockKind.TECHNIQUE -> extra * 0.20
            PlanBlockKind.READING -> extra * 0.15
            PlanBlockKind.EAR, PlanBlockKind.THEORY -> extra * 0.25
            else -> 0.0
        }
    }

    data class Key(val name: String, val tonic: String, val mode: String)

    companion object {
        const val TEMPLATE_MINUTES = 15

        private val MAJORS = listOf("C", "G", "F", "D", "B♭", "A", "E♭", "E", "A♭", "B", "D♭", "F♯")
        private val MINORS = listOf("A", "E", "D", "B", "G", "F♯", "C", "C♯", "F", "G♯", "B♭", "E♭")

        /** Key of the day: rotates through the stage's keys so every key comes round regularly. */
        fun keyOfDay(stage: Stage, epochDay: Long): Key {
            val pool = when (stage) {
                Stage.REAWAKEN -> MAJORS.take(3).map { major(it) }
                Stage.REBUILD -> MAJORS.take(8).map { major(it) } + MINORS.take(4).map { minor(it) }
                Stage.RECLAIM, Stage.BEYOND -> MAJORS.flatMapIndexed { i, m -> listOf(major(m), minor(MINORS[i])) }
            }
            return pool[Math.floorMod(epochDay, pool.size.toLong()).toInt()]
        }

        private fun major(t: String) = Key("$t major", t.ascii(), "major")
        private fun minor(t: String) = Key("$t harmonic minor", t.ascii(), "harmonic-minor")
        private fun String.ascii() = replace("♭", "b").replace("♯", "#")

        /**
         * Splits [total] minutes in proportion to [weights] with the largest-remainder method so the parts
         * add up exactly; every slot with positive weight gets at least [minEach] when the total allows it.
         */
        fun allocate(total: Int, weights: List<Double>, minEach: Int = 1): IntArray {
            val n = weights.size
            val out = IntArray(n)
            if (n == 0 || total <= 0) return out
            val active = weights.indices.filter { weights[it] > 0 }
            val floor = if (minEach * active.size <= total) minEach else 0
            active.forEach { out[it] = floor }
            val remaining = total - floor * active.size
            val wSum = active.sumOf { weights[it] }
            if (wSum <= 0) return out
            val exact = DoubleArray(n) { if (weights[it] > 0) remaining * weights[it] / wSum else 0.0 }
            var given = 0
            for (i in active) { val f = exact[i].toInt(); out[i] += f; given += f }
            val order = active.sortedWith(compareByDescending<Int> { exact[it] - exact[it].toInt() }.thenByDescending { weights[it] })
            var left = remaining - given
            var k = 0
            while (left > 0) { out[order[k % order.size]]++; left--; k++ }
            return out
        }
    }
}
