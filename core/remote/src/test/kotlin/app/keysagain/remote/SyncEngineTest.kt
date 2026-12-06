package app.keysagain.remote

import app.keysagain.model.CoachMessage
import app.keysagain.model.CoachMessageKind
import app.keysagain.model.CoachSource
import app.keysagain.model.DailyPlan
import app.keysagain.model.Piece
import app.keysagain.model.PlanBlock
import app.keysagain.model.PlanBlockKind
import app.keysagain.model.ReviewItem
import app.keysagain.model.ReviewKind
import app.keysagain.model.ScoreSource
import app.keysagain.model.Session
import app.keysagain.model.SessionMode
import app.keysagain.model.SkillAxis
import app.keysagain.model.SkillSnapshot
import app.keysagain.model.Song
import app.keysagain.model.WishlistStatus
import app.keysagain.model.remote.BackendStatus
import app.keysagain.model.remote.LlmCompleteRequest
import app.keysagain.model.remote.LlmCompleteResponse
import app.keysagain.model.remote.PairRequest
import app.keysagain.model.remote.PairResponse
import app.keysagain.model.remote.SessionRecord
import app.keysagain.model.remote.SpotifyLoginUrl
import app.keysagain.model.remote.SpotifyStatus
import app.keysagain.model.remote.Stamped
import app.keysagain.model.remote.SyncPullResponse
import app.keysagain.model.remote.SyncPushRequest
import app.keysagain.model.remote.SyncPushResponse
import app.keysagain.remote.api.BackendApi
import app.keysagain.remote.api.BackendException
import app.keysagain.remote.api.Endpoint
import app.keysagain.remote.settings.RemoteSettingsStore
import app.keysagain.remote.settings.RemoteState
import app.keysagain.remote.sync.InMemoryLedgerStore
import app.keysagain.remote.sync.SyncEngine
import app.keysagain.testing.FakeCoachStore
import app.keysagain.testing.FakePieceLibrary
import app.keysagain.testing.FakeProfileRepository
import app.keysagain.testing.FakeReviewRepository
import app.keysagain.testing.FakeSessionRepository
import app.keysagain.testing.FakeSongRepository
import app.keysagain.testing.TestScores
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

class InMemorySettings(initial: RemoteState = RemoteState()) : RemoteSettingsStore {
    override val state = MutableStateFlow(initial)
    override suspend fun current() = state.value
    override suspend fun update(transform: (RemoteState) -> RemoteState) { state.value = transform(state.value) }
}

/** Records pushes and serves scripted pulls. */
class FakeBackendApi : BackendApi {
    val pushes = mutableListOf<SyncPushRequest>()
    var pullResponse: (Long) -> SyncPullResponse = { SyncPullResponse(it, serverTimeMs = 0) }
    var pullSince = mutableListOf<Long>()
    var failWith: BackendException? = null

    override suspend fun push(ep: Endpoint, req: SyncPushRequest): SyncPushResponse {
        failWith?.let { throw it }
        pushes += req
        val n = req.sessions.size + req.skillSnapshots.size + req.reviewItems.size + req.plans.size + req.songs.size + (if (req.profile != null) 1 else 0)
        return SyncPushResponse(n, 0, 0)
    }
    override suspend fun pull(ep: Endpoint, since: Long): SyncPullResponse { pullSince += since; return pullResponse(since) }
    override suspend fun pair(baseUrl: String, req: PairRequest): PairResponse = error("unused")
    override suspend fun status(ep: Endpoint): BackendStatus = error("unused")
    override suspend fun complete(ep: Endpoint, req: LlmCompleteRequest): LlmCompleteResponse = error("unused")
    override suspend fun spotifyLoginUrl(ep: Endpoint): SpotifyLoginUrl = error("unused")
    override suspend fun spotifyStatus(ep: Endpoint): SpotifyStatus = error("unused")
    override suspend fun spotifyImport(ep: Endpoint): SpotifyStatus = error("unused")
    override suspend fun spotifyDisconnect(ep: Endpoint): SpotifyStatus = error("unused")
}

class SyncEngineTest {
    private val now = 1_765_000_000_000L
    private val today = java.time.Instant.ofEpochMilli(now).atZone(ZoneOffset.UTC).toLocalDate().toEpochDay()
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }

    private val api = FakeBackendApi()
    private val settings = InMemorySettings(RemoteState("https://b", "dev_1", "kad_t"))
    private val ledger = InMemoryLedgerStore()
    private val sessions = FakeSessionRepository()
    private val profiles = FakeProfileRepository()
    private val reviews = FakeReviewRepository()
    private val songs = FakeSongRepository()
    private val coach = FakeCoachStore()
    private val pieces = FakePieceLibrary(listOf(Piece("ode", "Ode to Joy", source = ScoreSource.BUILT_IN) to TestScores.odeToJoy))
    private var clock = now
    private val engine = SyncEngine(api, settings, ledger, sessions, profiles, reviews, songs, coach, pieces, json, { clock }, { ZoneOffset.UTC })

    @Test
    fun `not paired means nothing happens`() = runTest {
        settings.update { RemoteState() }
        assertTrue(engine.sync().skipped)
        assertTrue(api.pushes.isEmpty())
    }

    @Test
    fun `first sync pushes everything, second pushes only changes`() = runTest {
        sessions.save(Session("s1", now - 1000, 600_000, SessionMode.PRACTICE_FLOW, pieceId = "ode", overallScore = 82.0), emptyList())
        profiles.saveSkillSnapshot(SkillSnapshot(today, mapOf(SkillAxis.RHYTHM to 50.0, SkillAxis.EAR to 40.0)))
        reviews.upsert(ReviewItem("r1", ReviewKind.PIECE, "ode", "Ode to Joy", dueEpochDay = today))
        coach.savePlan(DailyPlan(today, listOf(PlanBlock(PlanBlockKind.WARM_UP, 2, "Warm-up"))))
        songs.upsert(listOf(Song("t1", "Clocks", "Coldplay")))

        val first = engine.sync()
        val p = api.pushes.single()
        assertEquals(1, p.sessions.size)
        assertEquals("Ode to Joy", p.sessions[0].value.pieceTitle)
        assertEquals(now, p.sessions[0].updatedAtMs)
        assertEquals(1, p.skillSnapshots.size); assertEquals(1, p.reviewItems.size)
        assertEquals(1, p.plans.size); assertEquals(1, p.songs.size)
        assertTrue(p.profile != null)
        assertEquals(6, first.pushed)

        clock += 60_000
        engine.sync()
        assertEquals("nothing changed, nothing sent", 1, api.pushes.size)

        // Same content, map order swapped: still no push.
        profiles.saveSkillSnapshot(SkillSnapshot(today, linkedMapOf(SkillAxis.EAR to 40.0, SkillAxis.RHYTHM to 50.0)))
        reviews.grade("r1", 5, today)
        engine.sync()
        val second = api.pushes.last()
        assertEquals(1, second.reviewItems.size)
        assertTrue(second.skillSnapshots.isEmpty())
        assertEquals(now + 60_000, second.reviewItems[0].updatedAtMs)
        assertEquals(now, settings.current().lastSyncMs!! - 60_000)
    }

    @Test
    fun `pull applies newer remote plans and songs, skips older ones, and advances the cursor`() = runTest {
        val localPlan = DailyPlan(today, listOf(PlanBlock(PlanBlockKind.PIECE, 10, "Local piece")))
        coach.savePlan(localPlan)
        engine.sync() // local plan stamped `now`

        val remoteNewer = DailyPlan(today, listOf(PlanBlock(PlanBlockKind.TECHNIQUE, 5, "From Claude")), source = CoachSource.CLAUDE_APP)
        val remoteOlderTomorrow = DailyPlan(today + 1, listOf(PlanBlock(PlanBlockKind.REVIEW, 5, "From Hermes")), source = CoachSource.HERMES)
        val logged = SessionRecord(Session("log-1", now, 1_200_000, SessionMode.FREE_PLAY), note = "Scales")
        val msg = CoachMessage("m1", now, CoachMessageKind.FEEDBACK, "Logged 20 min", CoachSource.HERMES, listOf("log-1"))
        api.pullResponse = { since ->
            if (since == 0L) SyncPullResponse(7, serverTimeMs = 0)
            else SyncPullResponse(
                cursor = 12,
                plans = listOf(Stamped(remoteNewer, now + 5_000), Stamped(remoteOlderTomorrow, now - 5_000)),
                songs = listOf(Stamped(Song("manual:abc", "Clocks", "Coldplay", WishlistStatus.WANT), now)),
                sessions = listOf(Stamped(logged, now)),
                messages = listOf(Stamped(msg, now)),
                serverTimeMs = 0,
            )
        }
        settings.update { it.copy(pullCursor = 7) }
        clock += 10_000
        val r = engine.sync()
        assertEquals(listOf(0L, 7L), api.pullSince)
        assertEquals(12, settings.current().pullCursor)
        assertEquals("From Claude", coach.observePlan(today).first()!!.blocks[0].title)
        assertEquals(CoachSource.HERMES, coach.observePlan(today + 1).first()!!.source) // no local copy, so applied
        assertEquals("Clocks", songs.songs.value.single().title)
        assertEquals(SessionMode.FREE_PLAY, sessions.session("log-1")!!.mode)
        assertEquals("Logged 20 min", coach.messages.value.single().text)
        assertEquals(5, r.pulled)

        // Pulled records are now in the ledger, so the next push doesn't echo them back.
        api.pullResponse = { SyncPullResponse(12, serverTimeMs = 0) }
        val before = api.pushes.size
        engine.sync()
        assertEquals(before, api.pushes.size)
    }

    @Test
    fun `a stale remote plan does not overwrite a newer local edit`() = runTest {
        coach.savePlan(DailyPlan(today, listOf(PlanBlock(PlanBlockKind.PIECE, 10, "Mine"))))
        clock = now + 100_000
        api.pullResponse = { SyncPullResponse(3, plans = listOf(Stamped(DailyPlan(today, listOf(PlanBlock(PlanBlockKind.EAR, 3, "Theirs"))), now)), serverTimeMs = 0) }
        engine.sync()
        assertEquals("Mine", coach.observePlan(today).first()!!.blocks[0].title)
    }

    @Test
    fun `failures are recorded and rethrown`() = runTest {
        sessions.save(Session("s1", now, 1000, SessionMode.LESSON), emptyList())
        api.failWith = BackendException(0, "network", "offline")
        assertTrue(runCatching { engine.sync() }.exceptionOrNull() is BackendException)
        assertEquals("offline", settings.current().lastSyncError)
        assertNull(settings.current().lastSyncMs)
        api.failWith = null
        engine.sync()
        assertNull(settings.current().lastSyncError)
        assertEquals(1, api.pushes.single().sessions.size)
    }

    @Test
    fun `large histories are pushed in batches`() = runTest {
        repeat(450) { sessions.save(Session("s$it", now - it * 1000L, 1000, SessionMode.FREE_PLAY), emptyList()) }
        engine.sync()
        assertEquals(listOf(200, 200, 50), api.pushes.map { it.sessions.size })
        assertTrue(api.pushes[0].profile != null)
        assertNull(api.pushes[1].profile)
    }
}
