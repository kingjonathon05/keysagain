package app.keysagain.coach.plan

import app.keysagain.model.CoachSource
import app.keysagain.model.DailyPlan
import app.keysagain.model.PlanBlockKind
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Human-readable renderings of plans and sources, shared by the chat history, TTS and offline replies. */
object PlanText {
    private val dateFmt = DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault())

    fun kindLabel(kind: PlanBlockKind) = when (kind) {
        PlanBlockKind.WARM_UP -> "Warm-up"
        PlanBlockKind.TECHNIQUE -> "Technique"
        PlanBlockKind.READING -> "Reading"
        PlanBlockKind.PIECE -> "Piece"
        PlanBlockKind.REVIEW -> "Review"
        PlanBlockKind.THEORY -> "Theory"
        PlanBlockKind.EAR -> "Ear"
        PlanBlockKind.FREE -> "Free play"
    }

    fun sourceLabel(source: CoachSource) = when (source) {
        CoachSource.IN_APP -> "Coach"
        CoachSource.CLAUDE_APP -> "From the Claude app"
        CoachSource.HERMES -> "From Hermes"
        CoachSource.LOCAL_RULES -> "Built-in planner"
    }

    fun date(epochDay: Long): String = LocalDate.ofEpochDay(epochDay).format(dateFmt)

    fun render(plan: DailyPlan): String = buildString {
        append("Plan for ").append(date(plan.epochDay)).append(" (").append(plan.blocks.sumOf { it.minutes }).append(" min)")
        if (plan.source == CoachSource.CLAUDE_APP || plan.source == CoachSource.HERMES) append(" — ").append(sourceLabel(plan.source).lowercase())
        append('\n')
        for (b in plan.blocks) {
            append("• ").append(kindLabel(b.kind)).append(", ").append(b.minutes).append(" min: ").append(b.title)
            if (b.done) append(" ✓")
            append('\n')
        }
        plan.note?.let { append('\n').append(it) }
    }.trimEnd()
}
