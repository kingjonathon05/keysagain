package app.keysagain.update.data

import app.keysagain.update.Fixtures
import app.keysagain.update.InstalledApp
import app.keysagain.update.ReleaseChannel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeStore(json: String? = null, prefs: UpdatePrefs = UpdatePrefs()) : UpdateStore {
    val state = MutableStateFlow(prefs)
    var json: String? = json
    override val prefs: StateFlow<UpdatePrefs> = state
    override suspend fun update(transform: (UpdatePrefs) -> UpdatePrefs) { state.value = transform(state.value) }
    override suspend fun readReleasesJson() = json
    override suspend fun writeReleasesJson(json: String) { this.json = json }
}

private class FakeSource(vararg results: FetchResult) : ReleaseSource {
    val queue = ArrayDeque(results.toList())
    val etagsSent = mutableListOf<String?>()
    override suspend fun fetch(etag: String?): FetchResult { etagsSent += etag; return queue.removeFirst() }
}

@OptIn(ExperimentalCoroutinesApi::class)
class UpdateRepositoryTest {
    private val installed = InstalledApp("app.keysagain", "1.3.0", 1_030_099)
    private val json = Fixtures.list(Fixtures.release("v1.4.0"), Fixtures.release("v1.5.0-beta.1", prerelease = true), Fixtures.release("v1.3.0"), Fixtures.release("v1.2.0"))
    private var now = 1_000_000_000L

    private fun TestScope.repo(source: ReleaseSource, store: UpdateStore) =
        UpdateRepository(source, store, installed, backgroundScope, clock = { now }, minIntervalMs = 15 * 60_000L)

    @Test fun `fresh result is parsed, cached, and offers the update`() = runTest(UnconfinedTestDispatcher()) {
        val store = FakeStore()
        val source = FakeSource(FetchResult.Fresh(json, "\"etag-1\""))
        val repo = repo(source, store)
        assertEquals(CheckResult.UPDATED, repo.check())
        val s = repo.state.value
        assertTrue(s.loaded)
        assertEquals("v1.4.0", s.update!!.tag)
        assertEquals(listOf("v1.2.0"), s.rollback.map { it.tag })
        assertEquals("v1.3.0", s.current!!.tag)
        assertTrue(s.showBanner)
        assertEquals(json, store.json)
        assertEquals("\"etag-1\"", store.state.value.etag)
        assertEquals(listOf<String?>(null), source.etagsSent) // no cached body yet, so no ETag
    }

    @Test fun `etag is sent when the body is cached and 304 keeps the cache`() = runTest(UnconfinedTestDispatcher()) {
        val store = FakeStore(json, UpdatePrefs(etag = "\"etag-1\"", lastSuccessEpochMs = 1, lastAttemptEpochMs = 1))
        val source = FakeSource(FetchResult.NotModified)
        val repo = repo(source, store)
        assertEquals(CheckResult.NOT_MODIFIED, repo.check(force = true))
        assertEquals(listOf<String?>("\"etag-1\""), source.etagsSent)
        assertEquals("v1.4.0", repo.state.value.update!!.tag)
        assertEquals(now, store.state.value.lastSuccessEpochMs)
    }

    @Test fun `stale etag without a cached body is dropped`() = runTest(UnconfinedTestDispatcher()) {
        val store = FakeStore(null, UpdatePrefs(etag = "\"etag-1\""))
        val source = FakeSource(FetchResult.Fresh(json, "\"etag-2\""))
        repo(source, store).check(force = true)
        assertEquals(listOf<String?>(null), source.etagsSent)
    }

    @Test fun `automatic checks are throttled, forced checks are not`() = runTest(UnconfinedTestDispatcher()) {
        val store = FakeStore()
        val source = FakeSource(FetchResult.Fresh(json, null), FetchResult.NotModified)
        val repo = repo(source, store)
        repo.check()
        now += 60_000
        assertEquals(CheckResult.SKIPPED, repo.check())
        assertEquals(CheckResult.NOT_MODIFIED, repo.check(force = true))
        assertEquals(2, source.etagsSent.size)
    }

    @Test fun `after a failure the next automatic check is not throttled`() = runTest(UnconfinedTestDispatcher()) {
        val source = FakeSource(FetchResult.Fresh(json, null), FetchResult.Failed(500, "x"), FetchResult.NotModified)
        val repo = repo(source, FakeStore())
        repo.check()
        now += 20 * 60_000
        assertEquals(CheckResult.FAILED, repo.check())
        now += 60_000
        assertEquals(CheckResult.NOT_MODIFIED, repo.check())
    }

    @Test fun `rate limit blocks every check until it resets`() = runTest(UnconfinedTestDispatcher()) {
        val store = FakeStore()
        val until = now + 30 * 60_000
        val source = FakeSource(FetchResult.RateLimited(until), FetchResult.Fresh(json, null))
        val repo = repo(source, store)
        assertEquals(CheckResult.RATE_LIMITED, repo.check(force = true))
        assertEquals(CheckProblem.RateLimited(until), repo.state.value.problem)
        now += 10 * 60_000
        assertEquals(CheckResult.RATE_LIMITED, repo.check(force = true))
        assertEquals(1, source.etagsSent.size)
        now = until + 1
        assertEquals(CheckResult.UPDATED, repo.check(force = true))
        assertNull(repo.state.value.problem)
    }

    @Test fun `network failure keeps cached releases and reports the problem`() = runTest(UnconfinedTestDispatcher()) {
        val store = FakeStore(json, UpdatePrefs(lastSuccessEpochMs = 1))
        val repo = repo(FakeSource(FetchResult.Failed(null, "timeout")), store)
        assertEquals(CheckResult.FAILED, repo.check(force = true))
        assertEquals("v1.4.0", repo.state.value.update!!.tag)
        assertTrue(repo.state.value.problem is CheckProblem.Offline)
    }

    @Test fun `bad json does not replace the cache`() = runTest(UnconfinedTestDispatcher()) {
        val store = FakeStore(json)
        val repo = repo(FakeSource(FetchResult.Fresh("""{"message":"oops"}""", "x")), store)
        assertEquals(CheckResult.FAILED, repo.check(force = true))
        assertEquals(json, store.json)
        assertEquals(CheckProblem.BadResponse, repo.state.value.problem)
    }

    @Test fun `beta channel switches the offered update`() = runTest(UnconfinedTestDispatcher()) {
        val repo = repo(FakeSource(FetchResult.Fresh(json, null)), FakeStore())
        repo.check()
        repo.setChannel(ReleaseChannel.BETA)
        assertEquals("v1.5.0-beta.1", repo.state.value.update!!.tag)
        assertEquals(ReleaseChannel.BETA, repo.state.value.channel)
    }

    @Test fun `dismiss hides the banner until a newer release, notifications fire once`() = runTest(UnconfinedTestDispatcher()) {
        val repo = repo(FakeSource(FetchResult.Fresh(json, null)), FakeStore())
        repo.check()
        val code = repo.state.value.update!!.versionCode
        assertTrue(repo.claimNotification(code))
        assertFalse(repo.claimNotification(code))
        repo.dismiss(code)
        assertFalse(repo.state.value.showBanner)
        repo.setChannel(ReleaseChannel.BETA)
        assertTrue(repo.state.value.showBanner) // the beta is newer than what was dismissed
    }
}
