package app.keysagain.coach.chat

import app.keysagain.coach.analysis.MistakePhrasing
import app.keysagain.coach.digest.CoachContext
import app.keysagain.coach.plan.PlanText
import app.keysagain.model.DailyPlan
import app.keysagain.model.SkillAxis
import java.time.Instant
import java.time.ZoneId

/**
 * Answers chat offline from local data. It can't hold a conversation, so it recognises the common
 * questions (today's plan, progress, mistakes, what to practise, streak) and answers those from the data,
 * and is honest about being offline for anything else.
 */
object LocalChatResponder {

    enum class Intent { PLAN, PROGRESS, MISTAKES, WHAT_NEXT, STREAK, REVIEW, GREETING, OTHER }

    fun intentOf(message: String): Intent {
        val m = message.lowercase()
        fun has(vararg w: String) = w.any { it in m }
        return when {
            has("streak", "how many days") -> Intent.STREAK
            has("review", "forget", "due") -> Intent.REVIEW
            has("mistake", "wrong", "why did", "what went", "explain", "rush", "drag", "timing", "late", "early") -> Intent.MISTAKES
            has("plan", "today", "schedule", "session") -> Intent.PLAN
            has("progress", "how am i", "how did", "improv", "better", "week", "report") -> Intent.PROGRESS
            has("what should", "practi", "work on", "next", "focus") -> Intent.WHAT_NEXT
            m.trim().let { it.length < 20 && has("hi", "hello", "hey", "thanks", "thank you") } -> Intent.GREETING
            else -> Intent.OTHER
        }
    }

    fun reply(message: String, ctx: CoachContext, todayPlan: DailyPlan?, offlineReason: String, zone: ZoneId = ZoneId.systemDefault()): String {
        val body = when (intentOf(message)) {
            Intent.PLAN -> todayPlan?.let { PlanText.render(it) } ?: "Open the Today tab and I'll put together a plan for you."
            Intent.PROGRESS -> progress(ctx)
            Intent.MISTAKES -> mistakes(ctx)
            Intent.WHAT_NEXT -> whatNext(ctx, todayPlan)
            Intent.STREAK -> {
                val streak = ctx.streakDays { ms -> Instant.ofEpochMilli(ms).atZone(zone).toLocalDate().toEpochDay() }
                if (streak > 0) "You're on a $streak-day streak. Keep it alive with even five minutes today." else "No streak running yet — five minutes today starts one."
            }
            Intent.REVIEW -> if (ctx.due.isEmpty()) "Nothing is due for review today — your old pieces are holding up."
                else "Due for review: " + ctx.due.take(4).joinToString(", ") { it.title } + (if (ctx.due.size > 4) " and ${ctx.due.size - 4} more." else ".") +
                    " Today's plan includes the most overdue one."
            Intent.GREETING -> "Hello! Ask me about today's plan, how your practice is going, or what went wrong in your last session."
            Intent.OTHER -> "I can't answer that one in depth right now. Here's where you are: ${whatNext(ctx, todayPlan)}"
        }
        return "$body\n\n($offlineReason)"
    }

    private fun progress(ctx: CoachContext): String {
        val scored = ctx.sessions.mapNotNull { it.overallScore }
        if (ctx.sessions.isEmpty()) return "There's no practice logged yet. Play a session and I'll start tracking how it's going."
        val recent = scored.take(5).takeIf { it.isNotEmpty() }?.average()
        val older = scored.drop(5).take(5).takeIf { it.isNotEmpty() }?.average()
        val parts = ArrayList<String>()
        parts += "${ctx.sessions.size} sessions in the last four weeks."
        if (recent != null && older != null) {
            val d = (recent - older).toInt()
            parts += when {
                d > 2 -> "Your recent scores average ${recent.toInt()}, up $d on the sessions before."
                d < -2 -> "Your recent scores average ${recent.toInt()}, down ${-d} — often that's just harder material."
                else -> "Your scores are steady around ${recent.toInt()}."
            }
        }
        val skills = ctx.skills
        if (skills.isNotEmpty()) {
            val best = skills.maxBy { it.value }; val worst = skills.minBy { it.value }
            parts += "Strongest: ${axis(best.key)} (${best.value.toInt()}); most room to grow: ${axis(worst.key)} (${worst.value.toInt()})."
        }
        return parts.joinToString(" ")
    }

    private fun mistakes(ctx: CoachContext): String {
        val top = ctx.tendencies.take(2)
        if (top.isEmpty()) return "I haven't spotted a consistent problem in your recent sessions — nice. Play a piece in flow mode and I'll look closer."
        return top.joinToString("\n\n") { pf ->
            val piece = pf.pieceId?.let { ctx.pieceTitles[it] }?.let { " (in $it)" } ?: ""
            MistakePhrasing.observation(pf.finding).removeSuffix(".") + "$piece. " + MistakePhrasing.fix(pf.finding)
        }
    }

    private fun whatNext(ctx: CoachContext, plan: DailyPlan?): String {
        val focus = ctx.tendencies.firstOrNull()?.let { MistakePhrasing.fix(it.finding).removePrefix("Try this: ").replaceFirstChar { c -> c.uppercase() } }
        val first = plan?.blocks?.firstOrNull { !it.done }?.let { "Next in today's plan: ${it.title} (${it.minutes} min)." }
        return listOfNotNull(first, focus).joinToString(" ").ifEmpty { "Start with today's plan — warm-up first." }
    }

    private fun axis(a: SkillAxis) = a.name.lowercase().replace('_', ' ')
}
