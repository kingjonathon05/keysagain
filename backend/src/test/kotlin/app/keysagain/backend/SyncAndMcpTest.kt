package app.keysagain.backend

import app.keysagain.model.CoachSource
import app.keysagain.model.DailyPlan
import app.keysagain.model.PlanBlock
import app.keysagain.model.PlanBlockKind
import app.keysagain.model.ReviewItem
import app.keysagain.model.ReviewKind
import app.keysagain.model.Session
import app.keysagain.model.SessionMode
import app.keysagain.model.SessionSummary
import app.keysagain.model.SkillAxis
import app.keysagain.model.SkillSnapshot
import app.keysagain.model.Song
import app.keysagain.model.UserProfile
import app.keysagain.model.WishlistStatus
import app.keysagain.model.remote.PairResponse
import app.keysagain.model.remote.SessionRecord
import app.keysagain.model.remote.Stamped
import app.keysagain.model.remote.SyncPullResponse
import app.keysagain.model.remote.SyncPushRequest
import app.keysagain.model.remote.SyncPushResponse
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.modelcontextprotocol.kotlin.sdk.types.McpJson
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

class SyncAndMcpTest {

    private suspend fun ApplicationTestBuilder.push(dev: PairResponse, req: SyncPushRequest): SyncPushResponse {
        val res = client.post("/api/sync/push") {
            header(HttpHeaders.Authorization, "Bearer ${dev.deviceToken}")
            contentType(ContentType.Application.Json)
            setBody(McpJson.encodeToString(SyncPushRequest.serializer(), req))
        }
        check(res.status == HttpStatusCode.OK) { res.bodyAsText() }
        return McpJson.decodeFromString(SyncPushResponse.serializer(), res.bodyAsText())
    }

    private suspend fun ApplicationTestBuilder.pull(dev: PairResponse, since: Long): SyncPullResponse {
        val res = getAuthed("/api/sync/pull?since=$since", dev.deviceToken)
        check(res.status == HttpStatusCode.OK) { res.bodyAsText() }
        return McpJson.decodeFromString(SyncPullResponse.serializer(), res.bodyAsText())
    }

    private fun session(id: String, startMs: Long, minutes: Int, score: Double, piece: String? = "ode", weak: List<Int> = emptyList()) = SessionRecord(
        Session(
            id, startMs, minutes * 60_000L, SessionMode.PRACTICE_FLOW, pieceId = piece, overallScore = score,
            summary = SessionSummary(40, 36, 2, 2, 1, -30.0, 20.0, 0.9, 0.8, 0.7, weakMeasures = weak),
        ),
        pieceTitle = piece?.let { "Ode to Joy" },
    )

    @Test
    fun `last write wins on push`() {
        val e = TestEnv()
        e.run {
            val dev = pairDevice(e)
            val plan = DailyPlan(20_000, listOf(PlanBlock(PlanBlockKind.WARM_UP, 2, "Five-finger")))
            assertEquals(1, push(dev, SyncPushRequest(plans = listOf(Stamped(plan, 2000)))).accepted)
            val older = push(dev, SyncPushRequest(plans = listOf(Stamped(plan.copy(note = "old"), 1000))))
            assertEquals(0, older.accepted); assertEquals(1, older.stale)
            assertEquals(1, push(dev, SyncPushRequest(plans = listOf(Stamped(plan.copy(note = "new"), 3000)))).accepted)
            assertEquals("new", e.backend.records.get(app.keysagain.backend.sync.RecordType.PLAN, "20000", DailyPlan.serializer())!!.stamped.value.note)
        }
    }

    @Test
    fun `pull returns changes from MCP and Spotify but not the device's own writes`() {
        val e = TestEnv()
        e.run {
            val phone = pairDevice(e, "Phone")
            val tablet = pairDevice(e, "Tablet")
            push(phone, SyncPushRequest(sessions = listOf(Stamped(session("s1", e.now.get(), 10, 80.0), e.now.get()))))
            val first = pull(phone, 0)
            assertTrue(first.sessions.isEmpty())
            assertEquals(1, pull(tablet, 0).sessions.size)

            val claude = oauthLogin("Claude")
            val r = callTool(claude.access, "set_daily_plan", """{"date":"today","blocks":[{"kind":"warm_up","minutes":3,"title":"C major scale"},{"kind":"PIECE","minutes":10,"title":"Ode to Joy bars 9-12"}],"note":"Focus on the left hand"}""")
            assertFalse(r.toString(), r["isError"]?.jsonPrimitive?.boolean ?: false)
            callTool(claude.access, "add_song_to_wishlist", """{"title":"Clocks","artist":"Coldplay"}""")

            val second = pull(phone, first.cursor)
            assertEquals(1, second.plans.size)
            assertEquals(CoachSource.CLAUDE_APP, second.plans[0].value.source)
            assertEquals("Focus on the left hand", second.plans[0].value.note)
            assertEquals(13, second.plans[0].value.blocks.sumOf { it.minutes })
            assertEquals("Clocks", second.songs.single().value.title)
            assertTrue(pull(phone, second.cursor).plans.isEmpty())
        }
    }

    @Test
    fun `tools list has every tool`() {
        val e = TestEnv()
        e.run {
            val t = oauthLogin()
            val (_, body) = mcp(t.access, "tools/list")
            val names = McpJson.parseToJsonElement(body).jsonObject["result"]!!.jsonObject["tools"]!!.jsonArray.map { it.jsonObject["name"]!!.jsonPrimitive.content }.toSet()
            assertEquals(
                setOf(
                    "get_practice_summary", "get_session_details", "get_skill_radar", "get_daily_plan", "set_daily_plan", "add_song_to_wishlist", "list_repertoire_due", "log_practice",
                    "search_notes", "save_notes", "list_library", "list_spotify_picks", "find_notes_for_playlist", "find_all_status",
                ),
                names,
            )
        }
    }

    @Test
    fun `initialize handshake works`() {
        val e = TestEnv()
        e.run {
            val t = oauthLogin()
            val (status, body) = mcp(t.access, "initialize", """{"protocolVersion":"2025-11-25","capabilities":{},"clientInfo":{"name":"test","version":"1"}}""")
            assertEquals(body, HttpStatusCode.OK, status)
            assertTrue(body.contains("keys-again"))
        }
    }

    @Test
    fun `read tools summarise synced data`() {
        val e = TestEnv()
        e.run {
            val dev = pairDevice(e)
            val now = e.now.get()
            val today = Instant.ofEpochMilli(now).atZone(ZoneOffset.UTC).toLocalDate().toEpochDay()
            push(
                dev,
                SyncPushRequest(
                    sessions = listOf(
                        Stamped(session("a", now - 3_600_000, 15, 70.0, weak = listOf(8, 9)), now),
                        Stamped(session("b", now - 86_400_000, 20, 90.0, weak = listOf(8)), now),
                        Stamped(session("old", now - 30 * 86_400_000L, 20, 50.0), now),
                    ),
                    skillSnapshots = listOf(
                        Stamped(SkillSnapshot(today - 30, mapOf(SkillAxis.RHYTHM to 40.0, SkillAxis.EAR to 60.0)), now),
                        Stamped(SkillSnapshot(today, mapOf(SkillAxis.RHYTHM to 55.0, SkillAxis.EAR to 58.0)), now),
                    ),
                    reviewItems = listOf(
                        Stamped(ReviewItem("r1", ReviewKind.PIECE, "ode", "Ode to Joy", dueEpochDay = today - 2), now),
                        Stamped(ReviewItem("r2", ReviewKind.SCALE, "g", "G major", dueEpochDay = today + 3), now),
                    ),
                    profile = Stamped(UserProfile(dailyMinutes = 20), now),
                ),
            )
            val t = oauthLogin()
            val summary = callTool(t.access, "get_practice_summary", """{"days":7}""")["structuredContent"]!!.jsonObject
            assertEquals(2, summary["sessions"]!!.jsonPrimitive.int)
            assertEquals(35.0, summary["totalMinutes"]!!.jsonPrimitive.content.toDouble(), 0.01)
            assertEquals(2, summary["currentStreakDays"]!!.jsonPrimitive.int)
            assertEquals(80.0, summary["averageScore"]!!.jsonPrimitive.content.toDouble(), 0.01)
            assertEquals(9, summary["pieces"]!!.jsonArray[0].jsonObject["weakBars"]!!.jsonArray[0].jsonPrimitive.int) // bar index 8 -> bar 9

            val details = callTool(t.access, "get_session_details", """{"session_id":"a"}""")["structuredContent"]!!.jsonObject
            assertTrue(details["summary"]!!.jsonObject["timingTendency"]!!.jsonPrimitive.content.startsWith("rushing"))
            val missing = callTool(t.access, "get_session_details", """{"session_id":"nope"}""")
            assertTrue(missing["isError"]!!.jsonPrimitive.boolean)

            val radar = callTool(t.access, "get_skill_radar", "{}")["structuredContent"]!!.jsonObject
            assertEquals("EAR", radar["strongestAxis"]!!.jsonPrimitive.content)
            assertTrue(radar.toString().contains("15.0")) // rhythm +15 over the month

            val due = callTool(t.access, "list_repertoire_due", "{}")["structuredContent"]!!.jsonObject
            assertEquals(1, due["dueCount"]!!.jsonPrimitive.int)
            assertEquals(2, due["items"]!!.jsonArray[0].jsonObject["daysOverdue"]!!.jsonPrimitive.int)
        }
    }

    @Test
    fun `hermes writes are marked HERMES and log_practice reaches the phone`() {
        val e = TestEnv()
        e.run {
            val dev = pairDevice(e)
            val hermes = oauthLogin("Hermes Agent", "http://localhost:8765/callback")
            callTool(hermes.access, "set_daily_plan", """{"date":"tomorrow","blocks":[{"kind":"REVIEW","minutes":5,"title":"Old pieces"}]}""")
            val log = callTool(hermes.access, "log_practice", """{"minutes":25,"note":"Scales on the upright at Mum's"}""")["structuredContent"]!!.jsonObject
            assertEquals(25.0, log["minutesToday"]!!.jsonPrimitive.content.toDouble(), 0.01)

            val pulled = pull(dev, 0)
            assertEquals(CoachSource.HERMES, pulled.plans.single().value.source)
            val s = pulled.sessions.single().value
            assertEquals(SessionMode.FREE_PLAY, s.session.mode)
            assertEquals(25 * 60_000L, s.session.durationMs)
            assertEquals("Scales on the upright at Mum's", s.note)
            assertEquals(CoachSource.HERMES, pulled.messages.single().value.source)

            val plan = callTool(hermes.access, "get_daily_plan", """{"date":"tomorrow"}""")["structuredContent"]!!.jsonObject
            assertEquals("HERMES", plan["source"]!!.jsonPrimitive.content)
            val bad = callTool(hermes.access, "set_daily_plan", """{"date":"someday","blocks":[]}""")
            assertTrue(bad["isError"]!!.jsonPrimitive.boolean)
        }
    }

    @Test
    fun `wishlist add does not override a phone edit`() {
        val e = TestEnv()
        e.run {
            val dev = pairDevice(e)
            push(dev, SyncPushRequest(songs = listOf(Stamped(Song("4uLU6hMCjMI75M1A2tKUQC", "Never Gonna", "Rick", WishlistStatus.LEARNING), e.now.get()))))
            val t = oauthLogin()
            val r = callTool(t.access, "add_song_to_wishlist", """{"title":"Never Gonna","artist":"Rick","spotify_track_id":"spotify:track:4uLU6hMCjMI75M1A2tKUQC"}""")["structuredContent"]!!.jsonObject
            assertFalse(r["added"]!!.jsonPrimitive.boolean)
        }
    }
}
