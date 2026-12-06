package app.keysagain.coach

import app.keysagain.coach.work.WeeklyReportSchedule
import app.keysagain.model.CoachMessage
import app.keysagain.model.CoachMessageKind
import app.keysagain.model.CoachSource
import app.keysagain.model.DailyPlan
import app.keysagain.model.Piece
import app.keysagain.model.PlanBlock
import app.keysagain.model.PlanBlockKind
import app.keysagain.model.ScoreSource
import app.keysagain.model.Session
import app.keysagain.model.SessionMode
import app.keysagain.model.SessionSummary
import app.keysagain.model.UserProfile
import app.keysagain.testing.FakeCoachLlm
import app.keysagain.testing.FakeCoachStore
import app.keysagain.testing.FakePieceLibrary
import app.keysagain.testing.FakeProfileRepository
import app.keysagain.testing.FakeReviewRepository
import app.keysagain.testing.FakeSessionRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.Optional

class CoachServiceImplTest {
    private val clock = TestPerformances.clock()
    private val today = clock.today()
    private val sessions = FakeSessionRepository()
    private val profiles = FakeProfileRepository(UserProfile(dailyMinutes = 15))
    private val reviews = FakeReviewRepository()
    private val pieces = FakePieceLibrary(listOf(Piece("sixteen", "Sixteen Bars", source = ScoreSource.BUILT_IN) to TestPerformances.sixteenBars))
    private val store = FakeCoachStore()
    private val llm = FakeCoachLlm()
    private val loader = CoachContextLoader(sessions, profiles, reviews, pieces, store, Optional.empty(), Optional.empty(), clock)
    private val service = CoachServiceImpl(store, llm, sessions, loader, clock)

    private val validPlan = """{"note":"LH timing.","blocks":[{"kind":"WARM_UP","minutes":2,"title":"Five-finger in G"},{"kind":"TECHNIQUE","minutes":3,"title":"G scale"},{"kind":"READING","minutes":3,"title":"Sight-read"},{"kind":"PIECE","minutes":5,"title":"Sixteen Bars, loop 9–12","ref":"sixteen"},{"kind":"REVIEW","minutes":2,"title":"Old piece"}]}"""

    private suspend fun saveRushingSession(id: String = "s1", daysAgo: Int = 0) {
        val session = Session(
            id = id, startEpochMs = clock.nowMs() - daysAgo * 86_400_000L - 3_600_000L, durationMs = 540_000, mode = SessionMode.PRACTICE_FLOW,
            pieceId = "sixteen", overallScore = 74.0,
            summary = SessionSummary(128, 120, 4, 4, 0, -8.0, 30.0, 0.94, 0.7, 0.9, weakMeasures = listOf(8, 9, 10, 11)),
        )
        sessions.save(session, TestPerformances.lhRushesBeat3(id))
    }

    @Test
    fun `plan from Claude is validated saved and logged`() = runTest {
        saveRushingSession()
        llm.reply = { validPlan }
        val plan = service.planFor(today)
        assertEquals(CoachSource.IN_APP, plan.source)
        assertEquals(5, plan.blocks.size)
        assertEquals("sixteen", plan.blocks[3].ref)
        assertEquals(1, llm.calls.size)
        val prompt = llm.calls[0].second.single().content
        assertTrue(prompt, prompt.contains("LH rushes beat 3, bars 9–12"))
        assertEquals(plan, store.plans.value[today])
        assertEquals(CoachMessageKind.DAILY_PLAN, store.messages.value.single().kind)
        // Cached on the second call.
        assertEquals(plan, service.planFor(today))
        assertEquals(1, llm.calls.size)
    }

    @Test
    fun `invalid reply is retried once with the reason`() = runTest {
        var n = 0
        llm.reply = { if (n++ == 0) "I think you should practise scales." else validPlan }
        val plan = service.planFor(today)
        assertEquals(CoachSource.IN_APP, plan.source)
        assertEquals(2, llm.calls.size)
        val retry = llm.calls[1].second
        assertEquals(listOf("user", "assistant", "user"), retry.map { it.role })
        assertTrue(retry.last().content.contains("couldn't be used"))
    }

    @Test
    fun `two invalid replies fall back to the local planner`() = runTest {
        llm.reply = { "no json here" }
        val plan = service.planFor(today)
        assertEquals(CoachSource.LOCAL_RULES, plan.source)
        assertEquals(2, llm.calls.size)
        assertEquals(15, plan.blocks.sumOf { it.minutes })
    }

    @Test
    fun `not configured uses local rules without calling Claude`() = runTest {
        llm.isConfigured.value = false
        val plan = service.planFor(today)
        assertEquals(CoachSource.LOCAL_RULES, plan.source)
        assertTrue(llm.calls.isEmpty())
    }

    @Test
    fun `errors fall back to local rules`() = runTest {
        llm.reply = { throw java.io.IOException("offline") }
        assertEquals(CoachSource.LOCAL_RULES, service.planFor(today).source)
    }

    @Test
    fun `externally set plans are kept with their source`() = runTest {
        val external = DailyPlan(today, listOf(PlanBlock(PlanBlockKind.PIECE, 15, "Plan from Hermes")), "Set via MCP", CoachSource.HERMES)
        store.savePlan(external)
        assertEquals(external, service.planFor(today))
        assertTrue(llm.calls.isEmpty())
        // Regenerating replaces it on request.
        llm.reply = { validPlan }
        assertEquals(CoachSource.IN_APP, service.planFor(today, regenerate = true).source)
    }

    @Test
    fun `explain offline uses the local analysis`() = runTest {
        llm.isConfigured.value = false
        saveRushingSession()
        val text = service.explain("s1")
        assertTrue(text, text.contains("left hand rushes on beat 3 in bars 9–12"))
        assertTrue(text, text.contains("Sixteen Bars"))
        val msg = store.messages.value.single()
        assertEquals(CoachMessageKind.FEEDBACK, msg.kind)
        assertEquals(listOf("s1"), msg.linkedSessionIds)
        assertEquals(CoachSource.LOCAL_RULES, msg.source)
    }

    @Test
    fun `explain with Claude sends measured findings and stores the phrasing`() = runTest {
        saveRushingSession()
        llm.reply = { "## Nice work\nYour **left hand** rushes on beat 3 in bars 9–12." }
        val text = service.explain("s1")
        assertEquals("Nice work\nYour left hand rushes on beat 3 in bars 9–12.", text)
        val prompt = llm.calls.single().second.single().content
        assertTrue(prompt, prompt.contains("\"type\":\"beat_timing\""))
        assertTrue(prompt, prompt.contains("\"beat\":3"))
        assertEquals(CoachSource.IN_APP, store.messages.value.single().source)
    }

    @Test
    fun `chat stores both sides and sends history with the digest`() = runTest {
        saveRushingSession()
        llm.reply = { "Slow the left hand down and count beat 3 aloud." }
        val reply = service.chat("Why do I keep rushing?")
        assertEquals(CoachMessageKind.CHAT_COACH, reply.kind)
        assertEquals(listOf(CoachMessageKind.CHAT_USER, CoachMessageKind.CHAT_COACH), store.messages.value.map { it.kind })
        val (system, msgs) = llm.calls.single()
        assertTrue(system.contains("<practice_data>"))
        assertTrue(system.contains("LH rushes beat 3"))
        assertEquals("Why do I keep rushing?", msgs.last().content)
        assertEquals("user", msgs.first().role)
    }

    @Test
    fun `chat offline answers from local data`() = runTest {
        llm.isConfigured.value = false
        saveRushingSession()
        val reply = service.chat("what went wrong with my timing?")
        assertEquals(CoachSource.LOCAL_RULES, reply.source)
        assertTrue(reply.text, reply.text.contains("left hand rushes on beat 3"))
        assertTrue(reply.text, reply.text.contains("Claude isn't connected"))
    }

    @Test
    fun `chat history alternates and starts with the user`() {
        fun m(kind: CoachMessageKind, t: String, at: Long) = CoachMessage("$at", at, kind, t)
        val h = service.chatHistory(
            listOf(
                m(CoachMessageKind.CHAT_COACH, "stray", 1), m(CoachMessageKind.CHAT_USER, "a", 2), m(CoachMessageKind.CHAT_USER, "b", 3),
                m(CoachMessageKind.DAILY_PLAN, "plan", 4), m(CoachMessageKind.CHAT_COACH, "c", 5), m(CoachMessageKind.CHAT_USER, "d", 6),
            ),
        )
        assertEquals(listOf("user", "assistant", "user"), h.map { it.role })
        assertEquals("a\n\nb", h[0].content)
    }

    @Test
    fun `weekly report offline summarises the week`() = runTest {
        llm.isConfigured.value = false
        saveRushingSession("s1", daysAgo = 1)
        saveRushingSession("s2", daysAgo = 2)
        val weekStart = today - 6
        val msg = service.weeklyReport(weekStart)
        assertEquals(CoachMessageKind.WEEKLY_REPORT, msg.kind)
        assertTrue(msg.id.startsWith("weekly-$weekStart-"))
        assertTrue(msg.text, msg.text.contains("2 days for 18 minutes across 2 sessions"))
        assertTrue(msg.text, msg.text.contains("left hand rushes on beat 3"))
        assertEquals(setOf("s1", "s2"), msg.linkedSessionIds.toSet())
    }

    @Test
    fun `weekly report with Claude`() = runTest {
        saveRushingSession()
        llm.reply = { "Great week." }
        val msg = service.weeklyReport(today - 6)
        assertEquals("Great week.", msg.text)
        assertEquals(CoachSource.IN_APP, msg.source)
        assertTrue(llm.calls.single().second.single().content.contains("\"sessions\":1"))
    }

    @Test
    fun `weekly schedule covers the right week and runs on Sunday evening`() {
        val sunday = LocalDate.of(2026, 12, 13)
        assertEquals(LocalDate.of(2026, 12, 7), WeeklyReportSchedule.reportWeekStart(sunday))
        assertEquals(LocalDate.of(2026, 11, 30), WeeklyReportSchedule.reportWeekStart(LocalDate.of(2026, 12, 7)))
        assertEquals(LocalDate.of(2026, 11, 30), WeeklyReportSchedule.reportWeekStart(LocalDate.of(2026, 12, 10)))
        val delay = WeeklyReportSchedule.initialDelay(ZonedDateTime.of(2026, 12, 13, 20, 0, 0, 0, ZoneOffset.UTC))
        assertEquals(167L, delay.toHours())
        assertNotEquals(0L, WeeklyReportSchedule.initialDelay(TestPerformances.now).toMinutes())
    }
}
