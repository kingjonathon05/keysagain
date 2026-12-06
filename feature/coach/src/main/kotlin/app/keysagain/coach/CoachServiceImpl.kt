package app.keysagain.coach

import android.util.Log
import app.keysagain.coach.analysis.MistakeAnalysis
import app.keysagain.coach.analysis.MistakePhrasing
import app.keysagain.coach.chat.LocalChatResponder
import app.keysagain.coach.digest.CoachContext
import app.keysagain.coach.digest.DigestBuilder
import app.keysagain.coach.plan.LocalPlanner
import app.keysagain.coach.plan.PlanJsonParser
import app.keysagain.coach.plan.PlanParseResult
import app.keysagain.coach.plan.PlanText
import app.keysagain.coach.plan.PlanValidation
import app.keysagain.coach.prompt.CoachPrompts
import app.keysagain.coach.report.WeeklyReport
import app.keysagain.coach.report.WeeklyStats
import app.keysagain.model.CoachLlm
import app.keysagain.model.CoachMessage
import app.keysagain.model.CoachMessageKind
import app.keysagain.model.CoachService
import app.keysagain.model.CoachSource
import app.keysagain.model.CoachStore
import app.keysagain.model.DailyPlan
import app.keysagain.model.LlmMessage
import app.keysagain.model.SessionRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The in-app coach. Claude (through [CoachLlm]) writes plans, explanations, chat replies and reports from a
 * compact digest; every feature has a deterministic local path used when Claude isn't configured, is
 * offline, errors, times out, or returns something unusable. All output is stored in [CoachStore].
 */
@Singleton
class CoachServiceImpl @Inject constructor(
    private val store: CoachStore,
    private val llm: CoachLlm,
    private val sessions: SessionRepository,
    private val loader: CoachContextLoader,
    private val clock: CoachClock,
) : CoachService {

    private val planner = LocalPlanner(clock.zone)
    private val planMutex = Mutex()
    private val analysisJson = Json { encodeDefaults = false; explicitNulls = false; classDiscriminator = "type" }

    override fun observeMessages(): Flow<List<CoachMessage>> = store.observeMessages()

    override fun observePlan(epochDay: Long): Flow<DailyPlan?> = store.observePlan(epochDay)

    override suspend fun savePlan(plan: DailyPlan) = store.savePlan(plan)

    // ------------------------------------------------------------------ daily plan

    override suspend fun planFor(epochDay: Long, regenerate: Boolean): DailyPlan = planMutex.withLock {
        if (!regenerate) store.observePlan(epochDay).first()?.let { return@withLock it }
        val ctx = loader.load(forDay = epochDay)
        val plan = claudePlan(ctx) ?: planner.plan(ctx)
        store.savePlan(plan)
        store.add(
            CoachMessage(
                id = newId("plan"), epochMs = clock.nowMs(), kind = CoachMessageKind.DAILY_PLAN,
                text = PlanText.render(plan), source = plan.source,
            ),
        )
        plan
    }

    /** Asks Claude for the plan, validating and repairing the JSON; one retry with the reason; null on failure. */
    internal suspend fun claudePlan(ctx: CoachContext): DailyPlan? {
        if (!llm.isConfigured.value) return null
        val digest = DigestBuilder.encode(DigestBuilder.build(ctx, clock.zone))
        val dayLabel = LocalDate.ofEpochDay(ctx.today).format(DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.ENGLISH))
        val generators = ctx.generators ?: PlanJsonParser.STANDARD_GENERATORS
        val validation = PlanValidation(ctx.today, ctx.profile.dailyMinutes, ctx.knownRefs, generators)
        val messages = mutableListOf(LlmMessage("user", CoachPrompts.dailyPlanRequest(digest, dayLabel, ctx.profile.dailyMinutes, generators)))
        repeat(2) { attempt ->
            val reply = complete(CoachPrompts.SYSTEM, messages, PLAN_TOKENS) ?: return null
            when (val r = PlanJsonParser.parse(reply, validation, CoachSource.IN_APP)) {
                is PlanParseResult.Ok -> {
                    if (r.repairs.isNotEmpty()) Log.i(TAG, "plan repaired: ${r.repairs.joinToString()}")
                    return r.plan
                }
                is PlanParseResult.Invalid -> {
                    Log.w(TAG, "plan attempt ${attempt + 1} invalid: ${r.reason}")
                    messages += LlmMessage("assistant", reply.take(4000))
                    messages += LlmMessage("user", CoachPrompts.planRetry(r.reason))
                }
            }
        }
        return null
    }

    // ------------------------------------------------------------------ explanations

    override suspend fun explain(sessionId: String): String {
        val session = sessions.session(sessionId)
            ?: return "I can't find that session any more."
        val analysis = loader.analyze(session)
        val title = loader.pieceTitle(session.pieceId)
        val tempo = session.summary?.tempoPercent
        val local = MistakePhrasing.explanation(analysis, title, tempo)
        val claude = if (analysis.expected > 0) claudeExplain(analysis, title, session) else null
        val text = claude ?: local
        store.add(
            CoachMessage(
                id = newId("explain"), epochMs = clock.nowMs(), kind = CoachMessageKind.FEEDBACK, text = text,
                source = if (claude != null) CoachSource.IN_APP else CoachSource.LOCAL_RULES, linkedSessionIds = listOf(sessionId),
            ),
        )
        return text
    }

    @Serializable
    private data class SessionBrief(val what: String?, val mode: String, val minutes: Int, val score: Int?, val tempoPercent: Int?, val hands: String?)

    private suspend fun claudeExplain(analysis: MistakeAnalysis, title: String?, session: app.keysagain.model.Session): String? {
        if (!llm.isConfigured.value) return null
        val brief = SessionBrief(
            what = title, mode = session.mode.name.lowercase(), minutes = (session.durationMs / 60_000).toInt(),
            score = session.overallScore?.toInt(), tempoPercent = session.summary?.tempoPercent, hands = session.summary?.hands?.name?.lowercase(),
        )
        val prompt = CoachPrompts.explainRequest(
            analysisJson.encodeToString(MistakeAnalysis.serializer(), analysis),
            analysisJson.encodeToString(SessionBrief.serializer(), brief),
        )
        return complete(CoachPrompts.SYSTEM, listOf(LlmMessage("user", prompt)), EXPLAIN_TOKENS)?.let(::clean)
    }

    // ------------------------------------------------------------------ chat

    override suspend fun chat(message: String): CoachMessage {
        val text = message.trim()
        require(text.isNotEmpty()) { "empty message" }
        store.add(CoachMessage(newId("u"), clock.nowMs(), CoachMessageKind.CHAT_USER, text, CoachSource.IN_APP))
        val ctx = loader.load()
        val todayPlan = store.observePlan(ctx.today).first()

        var reply: String? = null
        if (llm.isConfigured.value) {
            val history = chatHistory(store.observeMessages().first())
            var system = CoachPrompts.chatSystem(DigestBuilder.encode(DigestBuilder.build(ctx, clock.zone)))
            todayPlan?.let { system += "\n\n<todays_plan>\n${PlanText.render(it)}\n</todays_plan>" }
            reply = complete(system, history, CHAT_TOKENS)?.let(::clean)
        }
        val out = if (reply != null) {
            CoachMessage(newId("c"), clock.nowMs(), CoachMessageKind.CHAT_COACH, reply, CoachSource.IN_APP)
        } else {
            val why = if (llm.isConfigured.value) "Couldn't reach the coach just now, so this answer comes from your practice data"
                else "Claude isn't connected yet (Settings → Spotify, Claude and Hermes), so this answer comes from your practice data"
            CoachMessage(newId("c"), clock.nowMs(), CoachMessageKind.CHAT_COACH, LocalChatResponder.reply(text, ctx, todayPlan, why, clock.zone), CoachSource.LOCAL_RULES)
        }
        store.add(out)
        return out
    }

    /** Last chat turns as alternating user/assistant messages starting with the user (Claude API rules). */
    internal fun chatHistory(all: List<CoachMessage>): List<LlmMessage> {
        val turns = all.filter { it.kind == CoachMessageKind.CHAT_USER || it.kind == CoachMessageKind.CHAT_COACH }
            .sortedBy { it.epochMs }.takeLast(CHAT_TURNS)
        val out = ArrayList<LlmMessage>(turns.size)
        for (m in turns) {
            val role = if (m.kind == CoachMessageKind.CHAT_USER) "user" else "assistant"
            if (out.isEmpty() && role == "assistant") continue
            val last = out.lastOrNull()
            if (last != null && last.role == role) out[out.size - 1] = LlmMessage(role, last.content + "\n\n" + m.text)
            else out += LlmMessage(role, m.text.take(MAX_TURN_CHARS))
        }
        return out
    }

    // ------------------------------------------------------------------ weekly report

    override suspend fun weeklyReport(weekStartEpochDay: Long): CoachMessage {
        val today = clock.today()
        val ctx = loader.load(forDay = today, sinceEpochDay = weekStartEpochDay - 7)
        val stats = WeeklyReport.compute(ctx, weekStartEpochDay, clock.zone)
        val claude = claudeReport(stats, ctx)
        val weekIds = ctx.sessions.filter { clock.dayOf(it.startEpochMs) in weekStartEpochDay..(weekStartEpochDay + 6) }.map { it.id }
        val msg = CoachMessage(
            id = "$WEEKLY_ID_PREFIX$weekStartEpochDay-${UUID.randomUUID().toString().take(8)}",
            epochMs = clock.nowMs(),
            kind = CoachMessageKind.WEEKLY_REPORT,
            text = claude ?: WeeklyReport.localText(stats, ctx),
            source = if (claude != null) CoachSource.IN_APP else CoachSource.LOCAL_RULES,
            linkedSessionIds = weekIds,
        )
        store.add(msg)
        return msg
    }

    private suspend fun claudeReport(stats: WeeklyStats, ctx: CoachContext): String? {
        if (!llm.isConfigured.value) return null
        val statsJson = DigestBuilder.json.encodeToString(WeeklyStats.serializer(), stats)
        val digest = DigestBuilder.encode(DigestBuilder.build(ctx, clock.zone))
        return complete(CoachPrompts.SYSTEM, listOf(LlmMessage("user", CoachPrompts.weeklyReportRequest(statsJson, digest))), REPORT_TOKENS)?.let(::clean)
    }

    // ------------------------------------------------------------------ helpers

    /** One Claude call with a timeout; null on any failure so callers fall back. Cancellation propagates. */
    private suspend fun complete(system: String, messages: List<LlmMessage>, maxTokens: Int): String? = try {
        withTimeoutOrNull(LLM_TIMEOUT_MS) { llm.complete(system, messages, maxTokens) }?.takeIf { it.isNotBlank() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "coach LLM call failed: ${e.javaClass.simpleName}: ${e.message}")
        null
    }

    /** Strips formatting Claude sometimes adds despite instructions; null if nothing usable is left. */
    internal fun clean(raw: String): String? {
        var t = raw.trim().removePrefix("```").removeSuffix("```").trim()
        t = t.lines().joinToString("\n") { line -> line.replace(HEADING, "").replace("**", "") }
        t = t.replace(Regex("\n{3,}"), "\n\n").trim()
        if (t.length > MAX_REPLY_CHARS) t = t.take(MAX_REPLY_CHARS).substringBeforeLast(' ') + "…"
        return t.takeIf { it.isNotEmpty() }
    }

    private fun newId(prefix: String) = "$prefix-${clock.nowMs()}-${UUID.randomUUID().toString().take(8)}"

    companion object {
        private const val TAG = "Coach"
        const val WEEKLY_ID_PREFIX = "weekly-"
        private const val LLM_TIMEOUT_MS = 60_000L
        private const val PLAN_TOKENS = 900
        private const val EXPLAIN_TOKENS = 400
        private const val CHAT_TOKENS = 600
        private const val REPORT_TOKENS = 600
        private const val CHAT_TURNS = 16
        private const val MAX_TURN_CHARS = 2000
        private const val MAX_REPLY_CHARS = 2400
        private val HEADING = Regex("^#{1,6}\\s+")
    }
}
